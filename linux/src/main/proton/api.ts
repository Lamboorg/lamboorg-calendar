import * as electron from 'electron'

/** Proton API access with token refresh and back-off (port of ProtonApi.kt). */

export const API_BASE = 'https://drive-api.proton.me'
/** Third-party clients signing in with SRP send "Other". */
export const APP_VERSION = 'Other'

export type J = Record<string, any>
export type Json = J

export interface ProtonSession {
  uid: string
  accessToken: string
  refreshToken: string
  keyPassword: string
  email?: string
}

export class ProtonError extends Error {
  constructor(
    readonly code: number,
    readonly httpStatus: number,
    message: string,
    readonly body?: J
  ) {
    super(message)
  }
}

export class AuthRequiredError extends Error {
  constructor(message = 'Sign in to Proton again') {
    super(message)
  }
}

export interface SessionStore {
  get(): ProtonSession | null
  set(s: ProtonSession | null): void
}

export interface Raw {
  status: number
  body: J
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

let protonSession: Electron.Session | null | undefined

/**
 * Requests to Proton go through Chromium's network stack (like a normal desktop app) with
 * cookies kept between runs and an honest user agent, instead of Node's bare "node" client.
 * Falls back to Node's fetch outside Electron (tests).
 */
export function protonFetch(url: string, init: RequestInit): Promise<Response> {
  if (protonSession === undefined) {
    try {
      const ses = electron.session?.fromPartition?.('persist:proton') ?? null
      ses?.setUserAgent(`LamboorgCalendar/${electron.app?.getVersion?.() ?? '0'} (Linux)`)
      protonSession = ses
    } catch {
      protonSession = null
    }
  }
  return protonSession?.fetch ? protonSession.fetch(url, init) : fetch(url, init)
}

export class ProtonApi {
  private refreshing: Promise<ProtonSession> | null = null

  constructor(
    private readonly sessions: SessionStore,
    private readonly base = API_BASE
  ) {}

  url(path: string, query: J = {}): string {
    const u = new URL(this.base.replace(/\/$/, '') + path)
    for (const [k, v] of Object.entries(query)) if (v !== undefined && v !== null) u.searchParams.set(k, String(v))
    return u.toString()
  }

  /** Request without the stored session (sign-in flow), or with an explicit one. */
  async raw(method: string, path: string, opts: { query?: J; body?: unknown; session?: ProtonSession; headers?: Record<string, string> } = {}): Promise<Raw> {
    const headers: Record<string, string> = {
      'x-pm-appversion': APP_VERSION,
      Accept: 'application/vnd.protonmail.v1+json',
      ...opts.headers
    }
    if (opts.session) {
      headers['x-pm-uid'] = opts.session.uid
      headers.Authorization = `Bearer ${opts.session.accessToken}`
    }
    let body: string | undefined
    if (opts.body !== undefined || (method !== 'GET' && method !== 'DELETE')) {
      headers['Content-Type'] = 'application/json; charset=utf-8'
      body = JSON.stringify(opts.body ?? {})
    }
    const res = await protonFetch(this.url(path, opts.query), { method, headers, body, signal: AbortSignal.timeout(60_000) })
    const text = await res.text()
    let json: J = {}
    try {
      json = text ? JSON.parse(text) : {}
    } catch {
      json = {}
    }
    return { status: res.status, body: json }
  }

  get = (path: string, query: J = {}) => this.call('GET', path, query)
  post = (path: string, body: unknown) => this.call('POST', path, {}, body)
  put = (path: string, body: unknown) => this.call('PUT', path, {}, body)
  delete = (path: string) => this.call('DELETE', path, {})

  async call(method: string, path: string, query: J = {}, body?: unknown): Promise<J> {
    let session = this.sessions.get()
    if (!session) throw new AuthRequiredError()
    for (let attempt = 1; ; attempt++) {
      const r = await this.raw(method, path, { query, body, session })
      if (r.status === 401 && attempt <= 2) {
        session = await this.refresh(session)
        continue
      }
      if ((r.status === 429 || r.status === 503) && attempt <= 3) {
        await sleep(2000 * attempt)
        continue
      }
      const code = typeof r.body.Code === 'number' ? r.body.Code : r.status >= 200 && r.status < 300 ? 1000 : 0
      if (r.status >= 200 && r.status < 300 && (code === 1000 || code === 1001)) return r.body
      throw new ProtonError(code, r.status, r.body.Error ?? `HTTP ${r.status} on ${path}`, r.body)
    }
  }

  private refresh(old: ProtonSession): Promise<ProtonSession> {
    if (!this.refreshing) {
      this.refreshing = this.doRefresh(old).finally(() => {
        this.refreshing = null
      })
    }
    return this.refreshing
  }

  private async doRefresh(old: ProtonSession): Promise<ProtonSession> {
    const current = this.sessions.get()
    if (!current) throw new AuthRequiredError()
    if (current.accessToken !== old.accessToken) return current
    const r = await this.raw('POST', '/auth/v4/refresh', {
      body: { ResponseType: 'token', GrantType: 'refresh_token', RefreshToken: current.refreshToken, RedirectURI: 'https://protonmail.ch' },
      session: current
    })
    if (r.status < 200 || r.status >= 300) {
      if (r.status >= 400 && r.status < 500 && r.status !== 429) {
        this.sessions.set(null)
        throw new AuthRequiredError()
      }
      throw new ProtonError(r.body.Code ?? 0, r.status, `Token refresh failed (${r.status})`)
    }
    const next: ProtonSession = {
      ...current,
      uid: r.body.UID ?? current.uid,
      accessToken: r.body.AccessToken,
      refreshToken: r.body.RefreshToken ?? current.refreshToken
    }
    if (!next.accessToken) throw new ProtonError(0, r.status, 'No access token')
    this.sessions.set(next)
    return next
  }

  async signOut(): Promise<void> {
    const s = this.sessions.get()
    if (s) await this.raw('DELETE', '/auth/v4', { session: s }).catch(() => undefined)
    this.sessions.set(null)
  }
}
