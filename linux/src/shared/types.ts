// Data model shared by the main process and the UI. Field names match the Android app
// and the sync file (docs/SYNC_FORMAT.md), so the two clients can exchange it as-is.

export type ThemeName = 'light' | 'dark'

/** A to-do. Times are epoch ms. Date-only tasks are stored at 09:00 local with dueHasTime = false. */
export interface Task {
  uuid: string
  title: string
  notes: string
  dueUtc: number | null
  dueHasTime: boolean
  remindAtUtc: number | null
  done: boolean
  doneAt: number | null
  createdAt: number
  /** Last edit of title/notes/due/reminder/project/deletion. */
  updatedAt: number
  /** Last change of the done flag (merged on its own). */
  doneChangedAt: number
  deleted: boolean
  deletedAt: number | null
  /** null = Inbox */
  projectId: string | null
  /** Urgent: the reminder rings as a full-screen alarm. */
  urgent: boolean
}

/** One stretch of work on a task (the timer). endUtc null = still running. */
export interface TimeEntry {
  uuid: string
  taskUuid: string
  startUtc: number
  endUtc: number | null
  updatedAt: number
  deleted: boolean
  deletedAt: number | null
}

/**
 * Our own reminder settings for a calendar event, keyed by the event's iCal UID. Works for
 * read-only calendars too, and travels in the sync file.
 */
export interface EventMeta {
  key: string
  /** Minutes before start; null = use the event's / calendar's own reminders. */
  reminders: number[] | null
  urgent: boolean
  updatedAt: number
}

/** Settings shared by all your devices through the sync file. */
export interface SyncedSettings {
  /** Minutes before due for new tasks (0 = at due time, date-only tasks: 09:00); null = none. */
  defaultTaskReminder: number | null
  /** Minutes before start for new events; null = the calendar's own defaults. */
  defaultEventReminder: number[] | null
  /** Snooze length for alarms and reminders, minutes. */
  snoozeMinutes: number
  updatedAt: number
}

/** What the full-screen alarm shows. */
export interface AlarmInfo {
  key: string
  title: string
  body: string
  /** When the event starts / the task is due, for the big clock line. */
  at: number
  kind: 'task' | 'event'
  taskId: string | null
  open: { kind: 'task'; id: string } | { kind: 'event'; date: string }
  snoozeMinutes: number
  color: string
}

export const DEFAULT_SYNCED: SyncedSettings = { defaultTaskReminder: 0, defaultEventReminder: null, snoozeMinutes: 10, updatedAt: 0 }

export interface Project {
  uuid: string
  name: string
  /** ARGB as a signed 32-bit int, like Android. */
  color: number
  createdAt: number
  updatedAt: number
  sortOrder: number
  archived: boolean
  deleted: boolean
  deletedAt: number | null
}

export type CalendarSource = 'proton' | 'ics' | 'local'

export interface Calendar {
  /** "proton:<id>", "ics:<uuid>" or "local:<uuid>" */
  id: string
  source: CalendarSource
  remoteId: string | null
  name: string
  color: number
  visible: boolean
  writable: boolean
  memberId: string | null
  addressId: string | null
  /** Default reminders, minutes before start. */
  defaultPartDay: number[]
  defaultFullDay: number[]
  sortOrder: number
}

export const Pending = { NONE: 0, CREATE: 1, UPDATE: 2, DELETE: 3 } as const
export type PendingState = (typeof Pending)[keyof typeof Pending]

export interface CalEvent {
  id: string
  calendarId: string
  remoteId: string | null
  uid: string
  title: string
  location: string
  description: string
  allDay: boolean
  /** All-day events use UTC midnight of their date; end is exclusive. */
  startUtc: number
  endUtc: number
  timeZone: string
  rrule: string | null
  exdates: number[]
  recurrenceId: number | null
  /** Minutes before start; null = calendar defaults. */
  reminders: number[] | null
  status: string
  sequence: number
  createdUtc: number
  color: number | null
  pending: PendingState
  updatedAt: number
  remoteModifyTime: number
  sharedKeyPacket: string | null
  calendarKeyPacket: string | null
  rawSharedSigned: string | null
  rawSharedEncrypted: string | null
  rawCalendarSigned: string | null
  rawCalendarEncrypted: string | null
  editable: boolean
}

/** One occurrence of an event, ready to draw. */
export interface EventInstance {
  key: string
  uid: string
  eventId: string
  calendarId: string
  title: string
  location: string
  allDay: boolean
  start: number
  end: number
  color: number
  calendarName: string
  recurring: boolean
  editable: boolean
}

export type SyncMethod = 'off' | 'proton_drive' | 'webdav' | 'server' | 'file'

export interface TaskSyncConfig {
  method: SyncMethod
  url: string
  user: string
  filePath: string
  lan: boolean
}

export interface Settings {
  theme: ThemeName
  closeToTray: boolean
  autostart: boolean
  notifications: boolean
  autoUpdate: boolean
  /** 1 = Monday … 7 = Sunday */
  weekStart: number
  clock24: boolean
  tooltipDelay: number
  /** Show finished tasks at the bottom of lists. */
  showDone: boolean
  /** Language for hold-to-talk. */
  voiceLang: 'en' | 'ja'
  /** Ding when a task is ticked off. */
  completionSound: boolean
  taskSync: TaskSyncConfig
}

export const DEFAULT_SETTINGS: Settings = {
  theme: 'dark',
  closeToTray: true,
  autostart: false,
  notifications: true,
  autoUpdate: true,
  weekStart: 1,
  clock24: true,
  tooltipDelay: 600,
  showDone: true,
  voiceLang: 'en',
  completionSound: true,
  taskSync: { method: 'off', url: '', user: '', filePath: '', lan: true }
}

export interface Account {
  email: string
}

export interface SyncState {
  running: boolean
  lastSync: number
  error: string | null
}

export interface LanPeer {
  id: string
  name: string
  host: string
  port: number
}

export interface TaskSyncStatus extends SyncState {
  hasPassphrase: boolean
  hasSecret: boolean
  peers: LanPeer[]
}

export type SignInStep =
  | { kind: 'idle' }
  | { kind: 'working' }
  | { kind: 'verification'; url: string }
  | { kind: 'twoFactor' }
  | { kind: 'mailboxPassword' }
  | { kind: 'failed'; message: string }

export interface UpdateStatus {
  state: 'idle' | 'checking' | 'available' | 'downloading' | 'ready' | 'none' | 'error' | 'unsupported'
  version?: string
  percent?: number
  message?: string
}

/** Everything the UI renders, pushed from the main process on every change. */
export interface Snapshot {
  tasks: Task[]
  projects: Project[]
  timeEntries: TimeEntry[]
  eventMeta: EventMeta[]
  synced: SyncedSettings
  calendars: Calendar[]
  account: Account | null
  calendarSync: SyncState
  taskSync: TaskSyncStatus
  signIn: SignInStep
  icsLinks: { id: string; name: string }[]
  version: string
}

export const PROJECT_COLORS = [
  0xffe11d2e, 0xffff8a00, 0xfff5c400, 0xff2bb673, 0xff14b8a6, 0xff3d9bff, 0xff7c5cff, 0xffe040a0, 0xff8e8e93
].map((c) => c | 0)

/** Signed ARGB int -> "#rrggbb" */
export function cssColor(argb: number): string {
  return '#' + ((argb >>> 0) & 0xffffff).toString(16).padStart(6, '0')
}

export function parseHexColor(hex: string): number | null {
  const h = hex.replace(/^#/, '').slice(0, 6)
  if (!/^[0-9a-fA-F]{6}$/.test(h)) return null
  return (0xff000000 | parseInt(h, 16)) | 0
}
