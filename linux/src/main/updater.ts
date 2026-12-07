import { app } from 'electron'
import { createHash } from 'node:crypto'
import { createWriteStream, promises as fs } from 'node:fs'
import { Readable } from 'node:stream'
import { pipeline } from 'node:stream/promises'
import type { UpdateStatus } from '@shared/types'

/**
 * Updates the AppImage in place from GitHub releases tagged linux-v* (the Android app's
 * releases live in the same repo, so electron-updater's "latest release" can't be used).
 */
const REPO = 'Lamboorg/lamboorg-calendar'

function newer(a: string, b: string): boolean {
  const pa = a.split(/[.-]/).map((x) => parseInt(x, 10) || 0)
  const pb = b.split(/[.-]/).map((x) => parseInt(x, 10) || 0)
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    if ((pa[i] ?? 0) !== (pb[i] ?? 0)) return (pa[i] ?? 0) > (pb[i] ?? 0)
  }
  return false
}

interface Asset {
  name: string
  size: number
  browser_download_url: string
  digest?: string
}

export class Updater {
  status: UpdateStatus = { state: 'idle' }
  private asset: Asset | null = null
  private timer: NodeJS.Timeout | null = null

  constructor(private onStatus: (s: UpdateStatus) => void) {}

  get supported(): boolean {
    return !!process.env.APPIMAGE && app.isPackaged
  }

  private set(s: UpdateStatus): void {
    this.status = s
    this.onStatus(s)
  }

  startAuto(enabled: boolean): void {
    if (this.timer) clearInterval(this.timer)
    this.timer = null
    if (!enabled || !this.supported) return
    setTimeout(() => void this.check(true), 15_000)
    this.timer = setInterval(() => void this.check(true), 6 * 3_600_000)
  }

  async check(autoDownload = false): Promise<void> {
    if (!this.supported) return this.set({ state: 'unsupported', message: 'Updates work in the AppImage build.' })
    if (this.status.state === 'downloading' || this.status.state === 'ready') return
    this.set({ state: 'checking' })
    try {
      const r = await fetch(`https://api.github.com/repos/${REPO}/releases?per_page=30`, {
        headers: { Accept: 'application/vnd.github+json', 'User-Agent': 'lamboorg-calendar' },
        signal: AbortSignal.timeout(30_000)
      })
      if (!r.ok) throw new Error(`GitHub answered ${r.status}`)
      const releases = (await r.json()) as { tag_name: string; draft: boolean; prerelease: boolean; assets: Asset[] }[]
      const arch = process.arch === 'arm64' ? 'arm64' : 'x86_64'
      const rel = releases.find((x) => !x.draft && !x.prerelease && x.tag_name.startsWith('linux-v'))
      const version = rel?.tag_name.replace(/^linux-v/, '')
      const asset = rel?.assets.find((a) => a.name.endsWith(`-${arch}.AppImage`))
      if (!rel || !version || !asset || !newer(version, app.getVersion())) return this.set({ state: 'none' })
      this.asset = asset
      this.set({ state: 'available', version })
      if (autoDownload) await this.download()
    } catch (e) {
      this.set({ state: 'error', message: (e as Error).message })
    }
  }

  async download(): Promise<void> {
    const target = process.env.APPIMAGE
    const asset = this.asset
    const version = this.status.version
    if (!target || !asset) return
    const tmp = `${target}.download`
    this.set({ state: 'downloading', version, percent: 0 })
    try {
      const r = await fetch(asset.browser_download_url, { headers: { 'User-Agent': 'lamboorg-calendar' } })
      if (!r.ok || !r.body) throw new Error(`Download failed (${r.status})`)
      const hash = createHash('sha256')
      let got = 0
      let lastPct = -1
      const body = Readable.fromWeb(r.body as never)
      body.on('data', (c: Buffer) => {
        got += c.length
        hash.update(c)
        const pct = Math.floor((got / asset.size) * 100)
        if (pct !== lastPct) {
          lastPct = pct
          this.set({ state: 'downloading', version, percent: pct })
        }
      })
      await pipeline(body, createWriteStream(tmp, { mode: 0o755 }))
      if (got !== asset.size) throw new Error('Download was cut short')
      if (asset.digest?.startsWith('sha256:') && asset.digest.slice(7) !== hash.digest('hex')) throw new Error('Download checksum mismatch')
      await fs.chmod(tmp, 0o755)
      await fs.rename(tmp, target)
      this.set({ state: 'ready', version })
    } catch (e) {
      await fs.rm(tmp, { force: true }).catch(() => undefined)
      this.set({ state: 'error', message: (e as Error).message })
    }
  }

  restart(): void {
    const target = process.env.APPIMAGE
    if (!target) return
    app.relaunch({ execPath: target, args: process.argv.slice(1).filter((a) => a !== '--hidden') })
    app.exit(0)
  }
}
