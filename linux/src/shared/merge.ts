import type { EventMeta, Project, SyncedSettings, Task, TimeEntry } from './types'
import { DEFAULT_SYNCED } from './types'

/**
 * Same merge as the Android app (TaskDoc.kt): matched by UUID; title/notes/due/reminder/
 * project/deletion take the most recent edit, the done checkbox takes its own most recent
 * change. Ties are broken the same way on every device.
 */
export const TOMBSTONE_TTL_MS = 90 * 86_400_000

export interface TaskDto extends Task {}
export interface ProjectDto extends Project {}

export interface TaskDoc {
  format: string
  version: number
  writtenBy: string
  writtenAt: number
  tasks: TaskDto[]
  projects: ProjectDto[]
  timeEntries: TimeEntry[]
  eventMeta: EventMeta[]
  settings: SyncedSettings | null
}

/** Everything the sync file carries. */
export interface SyncData {
  tasks: Task[]
  projects: Project[]
  timeEntries: TimeEntry[]
  eventMeta: EventMeta[]
  synced: SyncedSettings
}

/** Kotlin's joinToString of the same values (null -> "null", booleans -> true/false). */
const k = (v: unknown) => (v === null || v === undefined ? 'null' : String(v))
const taskTie = (t: Task) => [t.deleted, t.title, t.notes, t.dueUtc, t.dueHasTime, t.remindAtUtc, t.projectId, t.urgent].map(k).join('\u0000')
const projectTie = (p: Project) => [p.deleted, p.name, p.color, p.archived, p.sortOrder].map(k).join('\u0000')

function sameTask(a: Task, b: Task): boolean {
  return (
    a.uuid === b.uuid && a.title === b.title && a.notes === b.notes && a.dueUtc === b.dueUtc && a.dueHasTime === b.dueHasTime &&
    a.remindAtUtc === b.remindAtUtc && a.done === b.done && a.doneAt === b.doneAt && a.createdAt === b.createdAt &&
    a.updatedAt === b.updatedAt && a.doneChangedAt === b.doneChangedAt && a.deleted === b.deleted && a.deletedAt === b.deletedAt &&
    a.projectId === b.projectId && a.urgent === b.urgent
  )
}

function sameProject(a: Project, b: Project): boolean {
  return (
    a.uuid === b.uuid && a.name === b.name && a.color === b.color && a.createdAt === b.createdAt && a.updatedAt === b.updatedAt &&
    a.sortOrder === b.sortOrder && a.archived === b.archived && a.deleted === b.deleted && a.deletedAt === b.deletedAt
  )
}

export function mergeOne(a: Task, b: Task): Task {
  const content = a.updatedAt !== b.updatedAt ? (a.updatedAt > b.updatedAt ? a : b) : taskTie(a) >= taskTie(b) ? a : b
  const doneSource = a.doneChangedAt !== b.doneChangedAt ? (a.doneChangedAt > b.doneChangedAt ? a : b) : content
  return {
    ...content,
    done: doneSource.done,
    doneAt: doneSource.doneAt,
    doneChangedAt: Math.max(a.doneChangedAt, b.doneChangedAt),
    createdAt: Math.min(a.createdAt, b.createdAt)
  }
}

export interface MergeResult<T> {
  merged: T[]
  localChanges: T[]
  remoteNeedsUpdate: boolean
}

export function mergeTasks(local: Task[], remote: Task[], now = Date.now()): MergeResult<Task> {
  const l = new Map(local.map((t) => [t.uuid, t]))
  const r = new Map(remote.map((t) => [t.uuid, t]))
  const merged: Task[] = []
  const localChanges: Task[] = []
  let remoteNeedsUpdate = false
  for (const uuid of new Set([...l.keys(), ...r.keys()])) {
    const a = l.get(uuid)
    const b = r.get(uuid)
    const m = a && b ? mergeOne(a, b) : (a ?? b)!
    if (m.deleted && (m.deletedAt ?? m.updatedAt) < now - TOMBSTONE_TTL_MS) {
      if (b) remoteNeedsUpdate = true
      continue
    }
    merged.push(m)
    if (!a || !sameTask(a, m)) localChanges.push(m)
    if (!b || !sameTask(b, m)) remoteNeedsUpdate = true
  }
  return { merged, localChanges, remoteNeedsUpdate }
}

export function mergeProjects(local: Project[], remote: Project[], now = Date.now()): MergeResult<Project> {
  const l = new Map(local.map((p) => [p.uuid, p]))
  const r = new Map(remote.map((p) => [p.uuid, p]))
  const merged: Project[] = []
  const localChanges: Project[] = []
  let remoteNeedsUpdate = false
  for (const uuid of new Set([...l.keys(), ...r.keys()])) {
    const a = l.get(uuid)
    const b = r.get(uuid)
    let m: Project
    if (a && b) {
      const pick = a.updatedAt !== b.updatedAt ? (a.updatedAt > b.updatedAt ? a : b) : projectTie(a) >= projectTie(b) ? a : b
      m = { ...pick, createdAt: Math.min(a.createdAt, b.createdAt) }
    } else m = (a ?? b)!
    if (m.deleted && (m.deletedAt ?? m.updatedAt) < now - TOMBSTONE_TTL_MS) {
      if (b) remoteNeedsUpdate = true
      continue
    }
    merged.push(m)
    if (!a || !sameProject(a, m)) localChanges.push(m)
    if (!b || !sameProject(b, m)) remoteNeedsUpdate = true
  }
  return { merged, localChanges, remoteNeedsUpdate }
}

const entryTie = (e: TimeEntry) => [e.deleted, e.taskUuid, e.startUtc, e.endUtc].map(k).join('\u0000')
const metaTie = (m: EventMeta) => [m.urgent, m.reminders == null ? null : m.reminders.join(',')].map(k).join('\u0000')
const sameEntry = (a: TimeEntry, b: TimeEntry) =>
  a.uuid === b.uuid && a.taskUuid === b.taskUuid && a.startUtc === b.startUtc && a.endUtc === b.endUtc && a.updatedAt === b.updatedAt && a.deleted === b.deleted && a.deletedAt === b.deletedAt
const sameMeta = (a: EventMeta, b: EventMeta) =>
  a.key === b.key && a.urgent === b.urgent && a.updatedAt === b.updatedAt && (a.reminders?.join(',') ?? null) === (b.reminders?.join(',') ?? null)

/** Time entries: most recent edit wins per entry; old deleted ones are dropped. */
export function mergeTimeEntries(local: TimeEntry[], remote: TimeEntry[], now = Date.now()): MergeResult<TimeEntry> {
  return lww(local, remote, (e) => e.uuid, entryTie, sameEntry, (e) => e.deleted && (e.deletedAt ?? e.updatedAt) < now - TOMBSTONE_TTL_MS)
}

/** Event reminder settings: most recent edit wins per event. */
export function mergeEventMeta(local: EventMeta[], remote: EventMeta[]): MergeResult<EventMeta> {
  return lww(local, remote, (m) => m.key, metaTie, sameMeta, () => false)
}

function lww<T extends { updatedAt: number }>(
  local: T[],
  remote: T[],
  id: (x: T) => string,
  tie: (x: T) => string,
  same: (a: T, b: T) => boolean,
  expired: (x: T) => boolean
): MergeResult<T> {
  const l = new Map(local.map((x) => [id(x), x]))
  const r = new Map(remote.map((x) => [id(x), x]))
  const merged: T[] = []
  const localChanges: T[] = []
  let remoteNeedsUpdate = false
  for (const key of new Set([...l.keys(), ...r.keys()])) {
    const a = l.get(key)
    const b = r.get(key)
    const m = a && b ? (a.updatedAt !== b.updatedAt ? (a.updatedAt > b.updatedAt ? a : b) : tie(a) >= tie(b) ? a : b) : (a ?? b)!
    if (expired(m)) {
      if (b) remoteNeedsUpdate = true
      continue
    }
    merged.push(m)
    if (!a || !same(a, m)) localChanges.push(m)
    if (!b || !same(b, m)) remoteNeedsUpdate = true
  }
  return { merged, localChanges, remoteNeedsUpdate }
}

const settingsKey = (x: SyncedSettings) => JSON.stringify([x.defaultTaskReminder, x.defaultEventReminder, x.snoozeMinutes])

/** Synced settings: the most recent change wins. Returns the winner and whether each side must update. */
export function mergeSettings(local: SyncedSettings, remote: SyncedSettings | null): { merged: SyncedSettings; localChanged: boolean; remoteNeedsUpdate: boolean } {
  if (!remote) return { merged: local, localChanged: false, remoteNeedsUpdate: local.updatedAt > 0 }
  const pick = local.updatedAt !== remote.updatedAt ? (local.updatedAt > remote.updatedAt ? local : remote) : settingsKey(local) >= settingsKey(remote) ? local : remote
  const differs = (a: SyncedSettings, b: SyncedSettings) => a.updatedAt !== b.updatedAt || settingsKey(a) !== settingsKey(b)
  return { merged: pick, localChanged: differs(pick, local), remoteNeedsUpdate: differs(pick, remote) }
}

/** Reads a TaskDoc leniently (unknown fields ignored, defaults like kotlinx.serialization). */
export function decodeDoc(json: string): TaskDoc {
  const raw = JSON.parse(json) as Partial<TaskDoc>
  const tasks = (raw.tasks ?? []).map((t: Partial<Task>): Task => ({
    uuid: String(t.uuid),
    title: String(t.title ?? ''),
    notes: t.notes ?? '',
    dueUtc: t.dueUtc ?? null,
    dueHasTime: t.dueHasTime ?? false,
    remindAtUtc: t.remindAtUtc ?? null,
    done: t.done ?? false,
    doneAt: t.doneAt ?? null,
    createdAt: Number(t.createdAt),
    updatedAt: Number(t.updatedAt),
    doneChangedAt: Number(t.doneChangedAt ?? t.createdAt),
    deleted: t.deleted ?? false,
    deletedAt: t.deletedAt ?? null,
    projectId: t.projectId ?? null,
    urgent: t.urgent ?? false
  }))
  const projects = (raw.projects ?? []).map((p: Partial<Project>): Project => ({
    uuid: String(p.uuid),
    name: String(p.name ?? ''),
    color: Number(p.color ?? 0) | 0,
    createdAt: Number(p.createdAt),
    updatedAt: Number(p.updatedAt),
    sortOrder: Number(p.sortOrder ?? p.createdAt),
    archived: p.archived ?? false,
    deleted: p.deleted ?? false,
    deletedAt: p.deletedAt ?? null
  }))
  const timeEntries = (raw.timeEntries ?? []).map((e: Partial<TimeEntry>): TimeEntry => ({
    uuid: String(e.uuid),
    taskUuid: String(e.taskUuid),
    startUtc: Number(e.startUtc),
    endUtc: e.endUtc ?? null,
    updatedAt: Number(e.updatedAt ?? 0),
    deleted: e.deleted ?? false,
    deletedAt: e.deletedAt ?? null
  }))
  const eventMeta = (raw.eventMeta ?? []).map((m: Partial<EventMeta>): EventMeta => ({
    key: String(m.key),
    reminders: m.reminders ?? null,
    urgent: m.urgent ?? false,
    updatedAt: Number(m.updatedAt ?? 0)
  }))
  const st = raw.settings as Partial<SyncedSettings> | null | undefined
  const settings: SyncedSettings | null = st
    ? {
        defaultTaskReminder: st.defaultTaskReminder === undefined ? DEFAULT_SYNCED.defaultTaskReminder : st.defaultTaskReminder,
        defaultEventReminder: st.defaultEventReminder ?? null,
        snoozeMinutes: st.snoozeMinutes ?? DEFAULT_SYNCED.snoozeMinutes,
        updatedAt: Number(st.updatedAt ?? 0)
      }
    : null
  return { format: raw.format ?? 'lamboorg-tasks', version: raw.version ?? 1, writtenBy: raw.writtenBy ?? '', writtenAt: raw.writtenAt ?? 0, tasks, projects, timeEntries, eventMeta, settings }
}

export function encodeDoc(d: SyncData, deviceId: string): string {
  const doc: TaskDoc = {
    format: 'lamboorg-tasks',
    version: 2,
    writtenBy: deviceId,
    writtenAt: Date.now(),
    tasks: d.tasks.map((t) => ({ ...t })),
    projects: d.projects.map((p) => ({ ...p })),
    timeEntries: d.timeEntries.map((e) => ({ ...e })),
    eventMeta: d.eventMeta.map((m) => ({ ...m })),
    settings: { ...d.synced }
  }
  return JSON.stringify(doc)
}
