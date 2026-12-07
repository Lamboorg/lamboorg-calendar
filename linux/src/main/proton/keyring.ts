import { AuthRequiredError, ProtonApi, ProtonError, SessionStore, type Json } from './api'
import { decryptArmoredText, unlock, type Key } from './pgp'

/** Unlocked user and address keys of the signed-in account. */
export class Keyring {
  private user: Key[] | null = null
  private addresses = new Map<string, Key[]>()
  private emails = new Map<string, string>()
  private loading: Promise<void> | null = null

  constructor(
    private api: ProtonApi,
    private sessions: SessionStore
  ) {}

  clear(): void {
    this.user = null
    this.addresses.clear()
    this.emails.clear()
  }

  async userKeys(): Promise<Key[]> {
    if (this.user) return this.user
    const session = this.sessions.get()
    if (!session) throw new AuthRequiredError()
    const keys: Json[] = (await this.api.get('/core/v4/users')).User?.Keys ?? []
    const sorted = [...keys].sort((a, b) => (b.Primary ?? 0) - (a.Primary ?? 0))
    const out: Key[] = []
    for (const k of sorted) {
      try {
        out.push(await unlock(k.PrivateKey, session.keyPassword))
      } catch {
        /* inactive key */
      }
    }
    if (!out.length) throw new ProtonError(0, 0, 'Could not unlock your Proton keys')
    this.user = out
    return out
  }

  private loadAddresses(): Promise<void> {
    if (!this.loading)
      this.loading = this.doLoad().finally(() => {
        this.loading = null
      })
    return this.loading
  }

  private async doLoad(): Promise<void> {
    const session = this.sessions.get()
    if (!session) throw new AuthRequiredError()
    const users = await this.userKeys()
    const list: Json[] = (await this.api.get('/core/v4/addresses')).Addresses ?? []
    for (const a of list) {
      if (!a.ID) continue
      if (a.Email) this.emails.set(a.ID, a.Email)
      const rings: Key[] = []
      for (const k of [...(a.Keys ?? [])].sort((x: Json, y: Json) => (y.Primary ?? 0) - (x.Primary ?? 0))) {
        try {
          const pass = k.Token ? await decryptArmoredText(k.Token, users) : session.keyPassword
          rings.push(await unlock(k.PrivateKey, pass))
        } catch {
          /* inactive key */
        }
      }
      if (rings.length) this.addresses.set(a.ID, rings)
    }
  }

  async addressKeys(addressId: string): Promise<Key[]> {
    if (!this.addresses.has(addressId)) await this.loadAddresses()
    const k = this.addresses.get(addressId)
    if (!k) throw new ProtonError(0, 0, `No usable key for address ${addressId}`)
    return k
  }

  async addressEmail(addressId: string): Promise<string | null> {
    if (!this.addresses.size) await this.loadAddresses()
    return this.emails.get(addressId) ?? null
  }

  async addressIds(): Promise<Set<string>> {
    if (!this.addresses.size) await this.loadAddresses()
    return new Set(this.addresses.keys())
  }

  async allAddressKeys(): Promise<Key[]> {
    if (!this.addresses.size) await this.loadAddresses()
    return [...this.addresses.values()].flat()
  }
}
