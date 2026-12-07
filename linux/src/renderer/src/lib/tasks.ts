import { DateTime } from 'luxon'
import type { Project, Task, TimeEntry } from '@shared/types'
import { isOverdue } from './format'
import { call } from './api'
import { settings } from './state'
import dingUrl from '../assets/ding.wav?url'

let ding: HTMLAudioElement | null = null

/** Ticks a task off (with the little ding) or back on. */
export function setDone(uuid: string, done: boolean): Promise<void> {
  if (done && settings.get().completionSound) {
    try {
      ding ??= new Audio(dingUrl)
      ding.currentTime = 0
      ding.volume = 0.8
      void ding.play().catch(() => undefined)
    } catch {
      /* no audio */
    }
  }
  return call('task:setDone', uuid, done)
}

export type Scope = { kind: 'all' } | { kind: 'inbox' } | { kind: 'project'; id: string }

export function inScope(t: Task, scope: Scope): boolean {
  if (scope.kind === 'all') return true
  if (scope.kind === 'inbox') return t.projectId == null
  return t.projectId === scope.id
}

export interface Progress {
  total: number
  done: number
  open: number
  overdue: number
  today: number
  urgent: number
}

export function progressOf(tasks: Task[], now = Date.now()): Progress {
  const today = DateTime.local()
  let done = 0
  let overdue = 0
  let dueToday = 0
  let urgent = 0
  for (const t of tasks) {
    if (t.done) done++
    else {
      if (isOverdue(t, now)) overdue++
      else if (t.dueUtc != null && DateTime.fromMillis(t.dueUtc).hasSame(today, 'day')) dueToday++
      if (t.urgent) urgent++
    }
  }
  return { total: tasks.length, done, open: tasks.length - done, overdue, today: dueToday, urgent }
}

export interface Section {
  id: string
  title: string
  tasks: Task[]
}

/** Overdue · Today · Tomorrow · Next 7 days · Later · No date · Done */
export function sections(tasks: Task[], showDone: boolean): Section[] {
  const now = Date.now()
  const today = DateTime.local().startOf('day')
  const tomorrow = today.plus({ days: 1 })
  const week = today.plus({ days: 8 })
  const buckets: Record<string, Task[]> = { overdue: [], today: [], tomorrow: [], week: [], later: [], nodate: [], done: [] }
  for (const t of tasks) {
    if (t.done) buckets.done.push(t)
    else if (t.dueUtc == null) buckets.nodate.push(t)
    else if (isOverdue(t, now)) buckets.overdue.push(t)
    else {
      const d = DateTime.fromMillis(t.dueUtc)
      if (d < tomorrow) buckets.today.push(t)
      else if (d < tomorrow.plus({ days: 1 })) buckets.tomorrow.push(t)
      else if (d < week) buckets.week.push(t)
      else buckets.later.push(t)
    }
  }
  const byDue = (a: Task, b: Task) => (a.dueUtc ?? 0) - (b.dueUtc ?? 0) || Number(b.urgent) - Number(a.urgent) || a.createdAt - b.createdAt
  for (const k of ['overdue', 'today', 'tomorrow', 'week', 'later']) buckets[k].sort(byDue)
  buckets.nodate.sort((a, b) => Number(b.urgent) - Number(a.urgent) || b.createdAt - a.createdAt)
  buckets.done.sort((a, b) => (b.doneAt ?? 0) - (a.doneAt ?? 0))
  const out: Section[] = [
    { id: 'overdue', title: 'Overdue', tasks: buckets.overdue },
    { id: 'today', title: 'Today', tasks: buckets.today },
    { id: 'tomorrow', title: 'Tomorrow', tasks: buckets.tomorrow },
    { id: 'week', title: 'Next 7 days', tasks: buckets.week },
    { id: 'later', title: 'Later', tasks: buckets.later },
    { id: 'nodate', title: 'No date', tasks: buckets.nodate }
  ]
  if (showDone) out.push({ id: 'done', title: 'Done', tasks: buckets.done.slice(0, 200) })
  return out.filter((s) => s.tasks.length > 0)
}

export const projectMap = (projects: Project[]) => new Map(projects.map((p) => [p.uuid, p]))

export function sortedProjects(projects: Project[]): Project[] {
  return [...projects].filter((p) => !p.deleted).sort((a, b) => a.sortOrder - b.sortOrder || a.createdAt - b.createdAt)
}

// ---- time tracking -------------------------------------------------------------

export const runningEntry = (entries: TimeEntry[]) => entries.find((e) => e.endUtc == null && !e.deleted)

/** Milliseconds of [e] inside [from, to). */
export function overlap(e: TimeEntry, from: number, to: number, now = Date.now()): number {
  const end = e.endUtc ?? now
  return Math.max(0, Math.min(end, to) - Math.max(e.startUtc, from))
}

export function timeOnTask(entries: TimeEntry[], taskUuid: string, now = Date.now()): number {
  let ms = 0
  for (const e of entries) if (e.taskUuid === taskUuid && !e.deleted) ms += (e.endUtc ?? now) - e.startUtc
  return ms
}

/** 1:05:09, 12:04, 0:42 */
export function clockDuration(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000))
  const h = Math.floor(s / 3600)
  const m = Math.floor((s % 3600) / 60)
  const sec = s % 60
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${String(sec).padStart(2, '0')}` : `${m}:${String(sec).padStart(2, '0')}`
}

/** 2 h 05 min, 14 min, < 1 min */
export function humanDuration(ms: number): string {
  const min = Math.round(ms / 60_000)
  if (min < 1) return '< 1 min'
  if (min < 60) return `${min} min`
  const h = Math.floor(min / 60)
  return `${h} h ${String(min % 60).padStart(2, '0')} min`
}

/** "#uni read chapter" -> project "Uni" (by name prefix) and the rest of the text. */
export function extractProject(text: string, projects: Project[]): { text: string; projectId: string | null | undefined } {
  const m = /(^|\s)#([\p{L}\p{N}_-]+)/u.exec(text)
  if (!m) return { text, projectId: undefined }
  const tag = m[2].toLowerCase()
  const p =
    projects.find((x) => x.name.toLowerCase().replace(/\s+/g, '') === tag) ??
    projects.find((x) => x.name.toLowerCase().replace(/\s+/g, '').startsWith(tag))
  if (!p) return { text, projectId: undefined }
  return { text: (text.slice(0, m.index) + text.slice(m.index + m[0].length)).replace(/\s+/g, ' ').trim(), projectId: p.uuid }
}

export const REMINDER_OPTIONS: { value: number | null; label: string }[] = [
  { value: null, label: 'None' },
  { value: 0, label: 'At due time' },
  { value: 5, label: '5 min before' },
  { value: 10, label: '10 min before' },
  { value: 15, label: '15 min before' },
  { value: 30, label: '30 min before' },
  { value: 60, label: '1 hour before' },
  { value: 1440, label: '1 day before' }
]

export const EVENT_REMINDER_OPTIONS: { value: number; label: string }[] = [
  { value: 0, label: 'At start' },
  { value: 5, label: '5 min' },
  { value: 10, label: '10 min' },
  { value: 15, label: '15 min' },
  { value: 30, label: '30 min' },
  { value: 60, label: '1 h' },
  { value: 120, label: '2 h' },
  { value: 1440, label: '1 day' }
]
