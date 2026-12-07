import { ProtonApi, ProtonError, type Json, type ProtonSession, type Raw, SessionStore } from './api'
import { hashPassword, mailboxPassword, proofs, readModulus } from './srp'
import { unlock } from './pgp'

/**
 * Proton sign-in (same flow as Android ProtonLogin.kt): SRP, then human verification,
 * 2FA (TOTP) and the mailbox password when the account has them.
 */
export type Step =
  | { kind: 'verification'; url: string; token: string; methods: string[] }
  | { kind: 'twoFactor' }
  | { kind: 'mailboxPassword' }
  | { kind: 'done'; session: ProtonSession }

interface Pending {
  username: string
  password: string
  uid: string
  accessToken: string
  refreshToken: string
  twoPasswordMode: boolean
  twoFactorPending: boolean
}

class NeedsVerification extends Error {
  constructor(readonly step: Step & { kind: 'verification' }) {
    super('verification')
  }
}

const temp = (p: Pending): ProtonSession => ({ uid: p.uid, accessToken: p.accessToken, refreshToken: p.refreshToken, keyPassword: '' })

export class ProtonLogin {
  private pending: Pending | null = null
  private verification: { token: string; type: string } | null = null

  constructor(
    private api: ProtonApi,
    private sessions: SessionStore
  ) {}

  reset(): void {
    this.pending = null
    this.verification = null
  }

  private hvHeaders(): Record<string, string> {
    return this.verification ? { 'x-pm-human-verification-token': this.verification.token, 'x-pm-human-verification-token-type': this.verification.type } : {}
  }

  async start(username: string, password: string): Promise<Step> {
    this.pending = null
    const user = username.trim()
    const hv = this.hvHeaders()
    // The verification token is single-use and belongs to POST /auth/v4; sending it earlier would use it up.
    const infoBody = { Username: user, Intent: 'Proton' }
    let info = await this.api.raw('POST', '/auth/v4/info', { body: infoBody })
    if (info.body.Code === 9001 && Object.keys(hv).length) info = await this.api.raw('POST', '/auth/v4/info', { body: infoBody, headers: hv })
    const hvStep = this.humanVerification(info)
    if (hvStep) return hvStep
    this.ensureOk(info, "Couldn't start sign-in", 'info')
    if ((info.body.Version ?? 4) < 3) throw new ProtonError(0, info.status, 'This account uses an old login format. Sign in once on proton.me, then try again.')
    const modulus = await readModulus(info.body.Modulus ?? '')
    const hashed = hashPassword(password, info.body.Salt ?? '', modulus)
    const p = proofs(modulus, Buffer.from(info.body.ServerEphemeral ?? '', 'base64'), hashed)

    const auth = await this.api.raw('POST', '/auth/v4', {
      body: {
        Username: user,
        ClientEphemeral: p.clientEphemeral.toString('base64'),
        ClientProof: p.clientProof.toString('base64'),
        SRPSession: info.body.SRPSession ?? '',
        PersistentCookies: 0
      },
      headers: hv
    })
    const hadToken = this.verification != null
    this.verification = null
    const hv2 = this.humanVerification(auth)
    if (hv2) return hv2
    const code = auth.body.Code
    if (code === 9001 || (hadToken && [12087, 12088, 9002].includes(code)))
      throw new ProtonError(9001, auth.status, `Proton didn't accept the verification [auth, code ${code}, HTTP ${auth.status}]`)
    if (code === 8002) throw new ProtonError(8002, auth.status, 'Wrong email or password')
    this.ensureOk(auth, 'Sign-in failed', 'auth')
    const serverProof = auth.body.ServerProof ? Buffer.from(auth.body.ServerProof, 'base64') : null
    if (!serverProof || !serverProof.equals(p.expectedServerProof)) throw new ProtonError(0, auth.status, "Proton's server proof didn't match; sign-in stopped for safety")
    const tf: Json | undefined = auth.body['2FA'] ?? auth.body.TwoFactor
    const enabled: number = (typeof tf === 'object' ? tf?.Enabled : undefined) ?? (typeof auth.body.TwoFactor === 'number' ? auth.body.TwoFactor : 0) ?? 0
    const totp = (typeof tf === 'object' && tf?.TOTP === 1) || (enabled & 1) === 1
    if (enabled !== 0 && !totp)
      throw new ProtonError(0, auth.status, 'This account only has a security key as second factor. Add an authenticator app (TOTP) in Proton’s settings to sign in here.')
    if (!auth.body.UID || !auth.body.AccessToken) throw new ProtonError(0, auth.status, 'No session from Proton')
    const pending: Pending = {
      username: user,
      password,
      uid: auth.body.UID,
      accessToken: auth.body.AccessToken,
      refreshToken: auth.body.RefreshToken ?? '',
      twoPasswordMode: (auth.body.PasswordMode ?? 1) === 2,
      twoFactorPending: enabled !== 0
    }
    this.pending = pending
    return this.guard(() => this.next(pending))
  }

  /** After the verification page hands back a token: resume where Proton asked for it. */
  async withVerification(token: string, type: string, username: string, password: string): Promise<Step> {
    this.verification = { token, type }
    const p = this.pending
    if (!p) return this.start(username, password)
    return this.guard(() => this.next(p))
  }

  async submitTwoFactor(code: string): Promise<Step> {
    const p = this.pending
    if (!p) throw new ProtonError(0, 0, 'Sign-in expired, start again')
    return this.guard(async () => {
      const r = await this.authed('POST', '/auth/v4/2fa', p, { TwoFactorCode: code.replace(/\D/g, '') })
      if (r.status < 200 || r.status >= 300 || (r.body.Code ?? 1000) !== 1000)
        throw new ProtonError(r.body.Code ?? 0, r.status, `${r.body.Error ?? 'Wrong code'} [2fa, code ${r.body.Code}, HTTP ${r.status}]`)
      p.twoFactorPending = false
      return this.next(p)
    })
  }

  async submitMailboxPassword(pw: string): Promise<Step> {
    const p = this.pending
    if (!p) throw new ProtonError(0, 0, 'Sign-in expired, start again')
    return this.guard(() => this.finish(p, pw))
  }

  private async guard(f: () => Promise<Step>): Promise<Step> {
    try {
      return await f()
    } catch (e) {
      if (e instanceof NeedsVerification) return e.step
      throw e
    }
  }

  private async authed(method: string, path: string, p: Pending, body?: unknown): Promise<Raw> {
    const headers = this.hvHeaders()
    this.verification = null
    const r = await this.api.raw(method, path, { body, session: temp(p), headers })
    const hv = this.humanVerification(r)
    if (hv) throw new NeedsVerification(hv)
    return r
  }

  private next(p: Pending): Promise<Step> {
    if (p.twoFactorPending) return Promise.resolve({ kind: 'twoFactor' })
    if (p.twoPasswordMode) return Promise.resolve({ kind: 'mailboxPassword' })
    return this.finish(p, p.password)
  }

  private async finish(p: Pending, keyPasswordSource: string): Promise<Step> {
    const userRes = await this.authed('GET', '/core/v4/users', p)
    this.ensureOk(userRes, "Couldn't load your account", 'user')
    const user = userRes.body.User
    const keys: Json[] = user?.Keys ?? []
    const primary = keys.find((k) => k.Primary === 1) ?? keys[0]
    if (!primary) throw new ProtonError(0, 0, 'Your account has no keys yet. Sign in once on proton.me first.')
    const saltsRes = await this.authed('GET', '/core/v4/keys/salts', p)
    this.ensureOk(saltsRes, "Couldn't load key salts", 'salts')
    const salt: string | undefined = (saltsRes.body.KeySalts ?? []).find((s: Json) => s.ID === primary.ID)?.KeySalt
    const keyPassword = salt ? mailboxPassword(keyPasswordSource, salt) : keyPasswordSource
    try {
      await unlock(primary.PrivateKey, keyPassword)
    } catch {
      throw new ProtonError(0, 0, p.twoPasswordMode ? 'Wrong mailbox password' : "Couldn't unlock your keys with this password")
    }
    const session: ProtonSession = {
      uid: p.uid,
      accessToken: p.accessToken,
      refreshToken: p.refreshToken,
      keyPassword,
      email: user?.Email ?? user?.Name ?? p.username
    }
    this.sessions.set(session)
    this.pending = null
    return { kind: 'done', session }
  }

  private humanVerification(r: Raw): (Step & { kind: 'verification' }) | null {
    if (r.body.Code !== 9001) return null
    const d = r.body.Details
    const token: string | undefined = d?.HumanVerificationToken
    if (!token) return null
    const methods: string[] = (d.HumanVerificationMethods ?? []).length ? d.HumanVerificationMethods : ['captcha']
    // Email code first when allowed, and Proton's compact "embed" page (same as the phone).
    const ordered = [...methods].sort((a, b) => (a === 'email' ? 0 : 1) - (b === 'email' ? 0 : 1))
    const url = `https://verify.proton.me/?methods=${ordered.join(',')}&token=${encodeURIComponent(token)}&embed=true`
    return { kind: 'verification', url, token, methods: ordered }
  }

  private ensureOk(r: Raw, what: string, step: string): void {
    const code = r.body.Code ?? (r.status >= 200 && r.status < 300 ? 1000 : 0)
    if (r.status < 200 || r.status >= 300 || (code !== 1000 && code !== 1001)) throw new ProtonError(code, r.status, `${r.body.Error ?? what} [${step}, code ${code}, HTTP ${r.status}]`)
  }
}
