import { createServer, type Server } from 'node:http'
import { hostname } from 'node:os'
import { Bonjour, type Browser, type Service } from 'bonjour-service'
import type { LanPeer } from '@shared/types'
import { NotSyncFileError, WrongPassphraseError } from './crypto'

/**
 * Direct sync with Lamboorg devices on the same network, found over mDNS as _lamboorg._tcp
 * (same protocol as the Android LanSync.kt): a peer PUTs its encrypted to-dos to
 * /lamboorg/tasks, we merge and answer with the merged, encrypted list.
 */
export class LanSync {
  peers: LanPeer[] = []
  private server: Server | null = null
  private bonjour: Bonjour | null = null
  private browser: Browser | null = null
  private running = false

  constructor(
    private deviceId: string,
    private mergeIncoming: (blob: Buffer) => Promise<Buffer>,
    private onPeers: (found: LanPeer | null) => void
  ) {}

  async start(): Promise<void> {
    if (this.running) return
    this.running = true
    try {
      const server = createServer((req, res) => {
        const reply = (code: number, body: Buffer = Buffer.alloc(0)) => {
          res.writeHead(code, { 'Content-Type': 'application/octet-stream', 'Content-Length': body.length, Connection: 'close' })
          res.end(body)
        }
        if (req.method === 'GET' && req.url === '/lamboorg/hello') return reply(200, Buffer.from(`lamboorg ${this.deviceId}`))
        if (req.method !== 'PUT' || req.url !== '/lamboorg/tasks') return reply(404)
        const chunks: Buffer[] = []
        let size = 0
        req.on('data', (c: Buffer) => {
          size += c.length
          if (size > 5_000_000) req.destroy()
          else chunks.push(c)
        })
        req.on('end', () => {
          this.mergeIncoming(Buffer.concat(chunks))
            .then((answer) => reply(200, answer))
            .catch((e) => reply(e instanceof WrongPassphraseError ? 403 : e instanceof NotSyncFileError ? 400 : 500))
        })
      })
      server.requestTimeout = 15_000
      await new Promise<void>((resolve, reject) => {
        server.once('error', reject)
        server.listen(0, '0.0.0.0', () => resolve())
      })
      this.server = server
      const port = (server.address() as { port: number }).port
      this.bonjour = new Bonjour()
      this.bonjour.publish({ name: `Lamboorg ${hostname()}`, type: 'lamboorg', protocol: 'tcp', port, txt: { id: this.deviceId } })
      this.browser = this.bonjour.find({ type: 'lamboorg', protocol: 'tcp' })
      this.browser.on('up', (s: Service) => this.found(s))
      this.browser.on('down', (s: Service) => {
        this.peers = this.peers.filter((p) => p.name !== s.name)
        this.onPeers(null)
      })
    } catch {
      this.stop()
    }
  }

  private found(s: Service): void {
    const txt = (s.txt ?? {}) as Record<string, unknown>
    const id = typeof txt.id === 'string' ? txt.id : Buffer.isBuffer(txt.id) ? txt.id.toString('utf8') : null
    const addrs: string[] = s.addresses ?? []
    const host = addrs.find((a) => /^\d+\.\d+\.\d+\.\d+$/.test(a)) ?? addrs[0] ?? s.referer?.address
    if (!id || id === this.deviceId || !host) return
    const peer: LanPeer = { id, name: s.name, host, port: s.port }
    this.peers = [...this.peers.filter((p) => p.id !== id), peer]
    this.onPeers(peer)
  }

  stop(): void {
    this.running = false
    try {
      this.browser?.stop()
      this.bonjour?.unpublishAll()
      this.bonjour?.destroy()
    } catch {
      /* ignore */
    }
    this.browser = null
    this.bonjour = null
    this.server?.close()
    this.server = null
    this.peers = []
    this.onPeers(null)
  }

  async exchange(peer: LanPeer, blob: Buffer): Promise<Buffer> {
    const host = peer.host.includes(':') ? `[${peer.host}]` : peer.host
    const r = await fetch(`http://${host}:${peer.port}/lamboorg/tasks`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/octet-stream' },
      body: new Uint8Array(blob),
      signal: AbortSignal.timeout(20_000)
    })
    if (r.status === 403) throw new WrongPassphraseError()
    if (!r.ok) throw new Error(`answered ${r.status}`)
    return Buffer.from(await r.arrayBuffer())
  }
}
