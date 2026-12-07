import { lookup } from 'node:dns/promises'
import { isIP } from 'node:net'
import { promises as fs } from 'node:fs'
import { dirname } from 'node:path'

/** Where the encrypted to-do file lives (same contract as Android's SyncBackend). */
export interface Remote {
  bytes: Buffer
  version: string | null
}

export interface SyncBackend {
  label: string
  read(): Promise<Remote | null>
  /** false = someone else wrote it since [expectedVersion]; merge again. */
  write(bytes: Buffer, expectedVersion: string | null, isNew: boolean): Promise<boolean>
}

export class SyncConfigError extends Error {}

function isPrivateIp(ip: string): boolean {
  if (isIP(ip) === 4) {
    const [a, b] = ip.split('.').map(Number)
    return a === 10 || a === 127 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) || (a === 169 && b === 254) || (a === 100 && (b & 0xc0) === 64)
  }
  const v = ip.toLowerCase()
  return v === '::1' || v.startsWith('fe80:') || v.startsWith('fc') || v.startsWith('fd')
}

/** Plain http only inside your own network (home server, Tailscale); everything else needs https. */
export async function checkUrlAllowed(url: string): Promise<void> {
  let u: URL
  try {
    u = new URL(url)
  } catch {
    throw new SyncConfigError("That URL doesn't look right")
  }
  if (u.protocol === 'https:') return
  if (u.protocol !== 'http:') throw new SyncConfigError('Use an https:// address')
  const host = u.hostname.replace(/^\[|\]$/g, '')
  if (/\.(local|lan|home\.arpa|ts\.net)$/.test(host)) return
  try {
    const ip = isIP(host) ? host : (await lookup(host)).address
    if (isPrivateIp(ip)) return
  } catch {
    /* fall through */
  }
  throw new SyncConfigError('Use https:// for servers outside your home network')
}

/** One file over HTTP with ETags: WebDAV (Nextcloud …) or the Lamboorg server / Cloudflare Worker. */
export class HttpFileBackend implements SyncBackend {
  constructor(
    private url: string,
    private authorization: string | null,
    readonly label: string,
    private webDav: boolean
  ) {}

  static webDav(url: string, user: string, password: string): HttpFileBackend {
    return new HttpFileBackend(url, user ? 'Basic ' + Buffer.from(`${user}:${password}`).toString('base64') : null, 'WebDAV', true)
  }

  static server(url: string, token: string): HttpFileBackend {
    return new HttpFileBackend(url, token ? `Bearer ${token}` : null, 'Sync server', false)
  }

  private headers(extra: Record<string, string> = {}): Record<string, string> {
    return { ...(this.authorization ? { Authorization: this.authorization } : {}), ...extra }
  }

  async read(): Promise<Remote | null> {
    await checkUrlAllowed(this.url)
    const r = await fetch(this.url, { headers: this.headers({ 'Cache-Control': 'no-cache' }), signal: AbortSignal.timeout(60_000) })
    if (r.status === 404) return null
    if (r.status === 401 || r.status === 403) throw new SyncConfigError(`${this.label} refused the login (${r.status})`)
    if (!r.ok) throw new Error(`${this.label} answered ${r.status}`)
    const bytes = Buffer.from(await r.arrayBuffer())
    return bytes.length ? { bytes, version: r.headers.get('ETag') } : null
  }

  async write(bytes: Buffer, expectedVersion: string | null, isNew: boolean): Promise<boolean> {
    await checkUrlAllowed(this.url)
    const put = async () => {
      const h = this.headers({ 'Content-Type': 'application/octet-stream' })
      if (expectedVersion) h['If-Match'] = expectedVersion
      else if (isNew) h['If-None-Match'] = '*'
      return (await fetch(this.url, { method: 'PUT', headers: h, body: new Uint8Array(bytes), signal: AbortSignal.timeout(60_000) })).status
    }
    let code = await put()
    if (code === 409 && this.webDav) {
      const parent = this.url.slice(0, this.url.lastIndexOf('/') + 1)
      await fetch(parent, { method: 'MKCOL', headers: this.headers() }).catch(() => undefined)
      code = await put()
    }
    if (code >= 200 && code < 300) return true
    if (code === 412) return false
    if (code === 401 || code === 403) throw new SyncConfigError(`${this.label} refused the login (${code})`)
    throw new Error(`${this.label} answered ${code} when saving`)
  }
}

/**
 * A file on this computer, e.g. inside a Syncthing or Nextcloud-desktop folder.
 * Versions are the file's modification time, so two writers notice each other.
 */
export class LocalFileBackend implements SyncBackend {
  readonly label = 'Sync file'
  constructor(private path: string) {}

  async read(): Promise<Remote | null> {
    try {
      const [bytes, st] = await Promise.all([fs.readFile(this.path), fs.stat(this.path)])
      return bytes.length ? { bytes, version: String(st.mtimeMs) } : null
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code === 'ENOENT') return null
      throw new SyncConfigError(`Can't open the sync file: ${(e as Error).message}`)
    }
  }

  async write(bytes: Buffer, expectedVersion: string | null): Promise<boolean> {
    if (expectedVersion) {
      const st = await fs.stat(this.path).catch(() => null)
      if (st && String(st.mtimeMs) !== expectedVersion) return false
    }
    await fs.mkdir(dirname(this.path), { recursive: true })
    const tmp = `${this.path}.lamboorg-tmp`
    await fs.writeFile(tmp, bytes)
    await fs.rename(tmp, this.path)
    return true
  }
}
