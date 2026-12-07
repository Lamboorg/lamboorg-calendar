import { createHash } from 'node:crypto'
import type { LanPeer, TaskSyncStatus } from '@shared/types'
import { decodeDoc, encodeDoc, mergeEventMeta, mergeProjects, mergeSettings, mergeTasks, mergeTimeEntries, type TaskDoc } from '@shared/merge'
import type { Secrets, Store } from '../store'
import { decrypt, DEFAULT_ITERATIONS, deriveKey, encrypt, newHeader, readHeader, WrongPassphraseError, type Header } from './crypto'
import { HttpFileBackend, LocalFileBackend, SyncConfigError, type SyncBackend } from './backends'
import { LanSync } from './lan'
import type { ProtonApi } from '../proton/api'
import type { Keyring } from '../proton/keyring'
import { ProtonDriveBackend } from './drive'

const KEY_PASSPHRASE = 'sync_passphrase'
const KEY_SECRET = 'sync_secret'

/**
 * Keeps to-dos and projects in sync with your other devices through one encrypted file
 * (Proton Drive, WebDAV, the Lamboorg server / Cloudflare Worker, a local file) and directly
 * with devices on the same network. Same format and merge as the Android app.
 */
export class TaskSync {
  running = false
  readonly lan: LanSync
  private keyCache = new Map<string, Buffer>()
  private chain: Promise<unknown> = Promise.resolve()
  private timer: NodeJS.Timeout | null = null
  /** Set while merging, so our own writes don't trigger another sync. */
  private applying = false

  constructor(
    private store: Store,
    private secrets: Secrets,
    private api: ProtonApi,
    private keyring: Keyring,
    private onState: () => void
  ) {
    this.lan = new LanSync(store.meta.deviceId, (b) => this.mergeIncoming(b), (peer) => {
      this.onState()
      if (peer) this.requestSync(500)
    })
  }

  get passphrase(): string | null {
    return this.secrets.get(KEY_PASSPHRASE) || null
  }

  status(): TaskSyncStatus {
    return {
      running: this.running,
      lastSync: this.store.meta.taskLastSync,
      error: this.store.meta.taskError,
      hasPassphrase: !!this.passphrase,
      hasSecret: !!this.secrets.get(KEY_SECRET),
      peers: this.lan.peers
    }
  }

  setPassphrase(p: string): void {
    this.secrets.set(KEY_PASSPHRASE, p)
    this.keyCache.clear()
    for (const k of this.secrets.keys()) if (k.startsWith('synckey:')) this.secrets.set(k, null)
    this.secrets.set('taskSyncSalt', null)
    this.restartLan()
  }

  setSecret(s: string): void {
    this.secrets.set(KEY_SECRET, s)
  }

  enabled(): boolean {
    const c = this.store.settings.taskSync
    return !!this.passphrase && (c.method !== 'off' || c.lan)
  }

  restartLan(): void {
    this.lan.stop()
    if (this.passphrase && this.store.settings.taskSync.lan) void this.lan.start()
  }

  private backend(): SyncBackend | null {
    const c = this.store.settings.taskSync
    const secret = this.secrets.get(KEY_SECRET) ?? ''
    switch (c.method) {
      case 'webdav':
        return HttpFileBackend.webDav(c.url.trim(), c.user.trim(), secret)
      case 'server':
        return HttpFileBackend.server(c.url.trim(), secret)
      case 'file':
        return c.filePath ? new LocalFileBackend(c.filePath) : null
      case 'proton_drive':
        return new ProtonDriveBackend(this.api, this.keyring)
      default:
        return null
    }
  }

  /** Debounced sync after a local change. */
  requestSync(delayMs = 3000): void {
    if (this.applying || !this.enabled()) return
    if (this.timer) clearTimeout(this.timer)
    this.timer = setTimeout(() => void this.syncNow(), delayMs)
  }

  syncNow(): Promise<void> {
    const run = this.chain.then(() => this.run())
    this.chain = run.catch(() => undefined)
    return run
  }

  private async run(): Promise<void> {
    if (!this.enabled()) return
    this.running = true
    this.onState()
    const errors: string[] = []
    const b = this.backend()
    if (b) await this.syncFile(b).catch((e: Error) => errors.push(`${b.label}: ${e.message}`))
    if (this.store.settings.taskSync.lan)
      for (const peer of [...this.lan.peers]) await this.syncPeer(peer).catch((e: Error) => errors.push(`${peer.name}: ${e.message}`))
    const err = errors.length ? errors.join('\n') : null
    if (!err) this.store.meta.taskLastSync = Date.now()
    this.store.meta.taskError = err
    this.running = false
    this.store.save()
    this.onState()
    if (err) throw new Error(err)
  }

  private async syncFile(b: SyncBackend): Promise<void> {
    const pass = this.passphrase
    if (!pass) throw new SyncConfigError('Set a sync passphrase first')
    for (let attempt = 0; attempt < 4; attempt++) {
      const remote = await b.read()
      const header = remote ? readHeader(remote.bytes) : this.localHeader()
      const key = await this.key(pass, header)
      const remoteDoc = remote ? decodeDoc(decrypt(remote.bytes, key).toString('utf8')) : null
      const result = this.applyMerge(remoteDoc)
      if (remote && !result.remoteNeedsUpdate) return
      const blob = encrypt(Buffer.from(this.encode()), key, header)
      if (await b.write(blob, remote?.version ?? null, !remote)) return
    }
    throw new Error('Someone else kept writing at the same time, try again')
  }

  private async syncPeer(peer: LanPeer): Promise<void> {
    const pass = this.passphrase
    if (!pass) throw new SyncConfigError('Set a sync passphrase first')
    const header = this.localHeader()
    const blob = encrypt(Buffer.from(this.encode()), await this.key(pass, header), header)
    const answer = await this.lan.exchange(peer, blob)
    this.applyMerge(decodeDoc(decrypt(answer, await this.key(pass, readHeader(answer))).toString('utf8')))
  }

  /** Another device on the network sent its to-dos. */
  async mergeIncoming(blob: Buffer): Promise<Buffer> {
    const pass = this.passphrase
    if (!pass) throw new WrongPassphraseError()
    const header = readHeader(blob)
    const key = await this.key(pass, header)
    this.applyMerge(decodeDoc(decrypt(blob, key).toString('utf8')))
    this.store.meta.taskLastSync = Date.now()
    this.store.meta.taskError = null
    this.onState()
    return encrypt(Buffer.from(this.encode()), key, header)
  }

  private encode(): string {
    const s = this.store
    return encodeDoc({ tasks: s.tasks, projects: s.projects, timeEntries: s.timeEntries, eventMeta: s.eventMeta, synced: s.synced }, s.meta.deviceId)
  }

  private applyMerge(remote: TaskDoc | null): { remoteNeedsUpdate: boolean } {
    const now = Date.now()
    const s = this.store
    const t = mergeTasks(s.tasks, remote?.tasks ?? [], now)
    const p = mergeProjects(s.projects, remote?.projects ?? [], now)
    const te = mergeTimeEntries(s.timeEntries, remote?.timeEntries ?? [], now)
    const em = mergeEventMeta(s.eventMeta, remote?.eventMeta ?? [])
    const st = mergeSettings(s.synced, remote?.settings ?? null)
    const tasksChanged =
      t.localChanges.length > 0 || p.localChanges.length > 0 || te.localChanges.length > 0 || t.merged.length !== s.tasks.length || p.merged.length !== s.projects.length || te.merged.length !== s.timeEntries.length
    const calendarChanged = em.localChanges.length > 0
    if (tasksChanged || calendarChanged || st.localChanged) {
      s.tasks = t.merged
      s.projects = p.merged
      s.timeEntries = te.merged
      s.eventMeta = em.merged
      s.synced = st.merged
      this.applying = true
      try {
        s.changed({ tasks: tasksChanged || st.localChanged, calendar: calendarChanged })
      } finally {
        this.applying = false
      }
    }
    return { remoteNeedsUpdate: remote == null || t.remoteNeedsUpdate || p.remoteNeedsUpdate || te.remoteNeedsUpdate || em.remoteNeedsUpdate || st.remoteNeedsUpdate }
  }

  private localHeader(): Header {
    const saved = this.secrets.get('taskSyncSalt')
    if (saved) return { iterations: DEFAULT_ITERATIONS, salt: Buffer.from(saved, 'base64') }
    const h = newHeader()
    this.secrets.set('taskSyncSalt', h.salt.toString('base64'))
    return h
  }

  /** PBKDF2 is slow on purpose, so derived keys are cached (in the encrypted secrets). */
  private async key(pass: string, h: Header): Promise<Buffer> {
    const tag = createHash('sha256').update(pass).digest('hex').slice(0, 16)
    const id = `${h.salt.toString('base64')}:${h.iterations}:${tag}`
    const hit = this.keyCache.get(id)
    if (hit) return hit
    const stored = this.secrets.get(`synckey:${id}`)
    if (stored) {
      const k = Buffer.from(stored, 'base64')
      this.keyCache.set(id, k)
      return k
    }
    const k = await deriveKey(pass, h)
    this.keyCache.set(id, k)
    this.secrets.set(`synckey:${id}`, k.toString('base64'))
    return k
  }
}
