import { app, safeStorage } from 'electron'
import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync, chmodSync } from 'node:fs'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'
import type { CalEvent, Calendar, Project, Settings, Task } from '@shared/types'
import { DEFAULT_SETTINGS } from '@shared/types'

/** Where everything lives: ~/.config/Lamboorg Calendar (or $XDG_CONFIG_HOME). */
export const dataDir = () => app.getPath('userData')

function readJson<T>(file: string, fallback: T): T {
  try {
    return JSON.parse(readFileSync(file, 'utf8')) as T
  } catch {
    return fallback
  }
}

/** Write to a temp file, then rename: a crash never leaves half a file behind. */
export function writeJsonAtomic(file: string, value: unknown, mode = 0o600): void {
  mkdirSync(dataDir(), { recursive: true })
  const tmp = `${file}.tmp`
  writeFileSync(tmp, JSON.stringify(value), { mode })
  renameSync(tmp, file)
}

export interface Meta {
  deviceId: string
  calendarLastSync: number
  calendarError: string | null
  taskLastSync: number
  taskError: string | null
  emptyStreaks: Record<string, number>
  /** Times at which reminders were already shown (key -> ms), so restarts don't repeat them. */
  fired: Record<string, number>
}

interface DataFile {
  tasks: Task[]
  projects: Project[]
  calendars: Calendar[]
  events: CalEvent[]
  meta: Meta
}

type Listener = (what: { tasks?: boolean; calendar?: boolean; settings?: boolean }) => void

/** All app data, kept in memory and saved to disk shortly after each change. */
export class Store {
  tasks: Task[] = []
  projects: Project[] = []
  calendars: Calendar[] = []
  events: CalEvent[] = []
  meta: Meta
  settings: Settings
  private saveTimer: NodeJS.Timeout | null = null
  private listeners: Listener[] = []

  constructor() {
    const d = readJson<Partial<DataFile>>(this.file, {})
    this.tasks = d.tasks ?? []
    this.projects = d.projects ?? []
    this.calendars = d.calendars ?? []
    this.events = d.events ?? []
    this.meta = {
      deviceId: d.meta?.deviceId ?? 'linux-' + randomUUID(),
      calendarLastSync: d.meta?.calendarLastSync ?? 0,
      calendarError: d.meta?.calendarError ?? null,
      taskLastSync: d.meta?.taskLastSync ?? 0,
      taskError: d.meta?.taskError ?? null,
      emptyStreaks: d.meta?.emptyStreaks ?? {},
      fired: d.meta?.fired ?? {}
    }
    const s = readJson<Partial<Settings>>(this.settingsFile, {})
    this.settings = { ...DEFAULT_SETTINGS, ...s, taskSync: { ...DEFAULT_SETTINGS.taskSync, ...(s.taskSync ?? {}) } }
    if (!existsSync(this.file)) this.save(true)
  }

  private get file() {
    return join(dataDir(), 'data.json')
  }
  private get settingsFile() {
    return join(dataDir(), 'settings.json')
  }

  onChange(l: Listener): void {
    this.listeners.push(l)
  }

  changed(what: { tasks?: boolean; calendar?: boolean; settings?: boolean }): void {
    this.save()
    for (const l of this.listeners) l(what)
  }

  save(now = false): void {
    if (this.saveTimer) clearTimeout(this.saveTimer)
    this.saveTimer = null
    const write = () => {
      const cutoff = Date.now() - 3 * 86_400_000
      for (const [k, t] of Object.entries(this.meta.fired)) if (t < cutoff) delete this.meta.fired[k]
      writeJsonAtomic(this.file, { tasks: this.tasks, projects: this.projects, calendars: this.calendars, events: this.events, meta: this.meta })
    }
    if (now) write()
    else this.saveTimer = setTimeout(write, 400)
  }

  flush(): void {
    if (this.saveTimer) this.save(true)
  }

  updateSettings(patch: Partial<Settings>): Settings {
    this.settings = { ...this.settings, ...patch, taskSync: { ...this.settings.taskSync, ...(patch.taskSync ?? {}) } }
    writeJsonAtomic(this.settingsFile, this.settings, 0o644)
    for (const l of this.listeners) l({ settings: true })
    return this.settings
  }
}

/**
 * Secrets (Proton session, key password, sync passphrase, links) encrypted with the desktop
 * keyring through Electron's safeStorage (GNOME Keyring / KWallet). If no keyring is running
 * they're stored readable only by you (mode 600).
 */
export class Secrets {
  private values: Record<string, string> = {}

  constructor() {
    const raw = readJson<{ enc?: boolean; data?: string; values?: Record<string, string> }>(this.file, {})
    try {
      if (raw.enc && raw.data && safeStorage.isEncryptionAvailable()) this.values = JSON.parse(safeStorage.decryptString(Buffer.from(raw.data, 'base64')))
      else if (raw.values) this.values = raw.values
    } catch {
      this.values = {}
    }
  }

  private get file() {
    return join(dataDir(), 'secrets.json')
  }

  get(key: string): string | null {
    return this.values[key] ?? null
  }

  set(key: string, value: string | null): void {
    if (value == null) delete this.values[key]
    else this.values[key] = value
    const json = JSON.stringify(this.values)
    const enc = safeStorage.isEncryptionAvailable() && safeStorage.getSelectedStorageBackend?.() !== 'basic_text'
    writeJsonAtomic(this.file, enc ? { enc: true, data: safeStorage.encryptString(json).toString('base64') } : { values: this.values })
    try {
      chmodSync(this.file, 0o600)
    } catch {
      /* ignore */
    }
  }

  keys(): string[] {
    return Object.keys(this.values)
  }
}
