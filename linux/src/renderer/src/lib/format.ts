import { DateTime } from 'luxon'
import type { Task } from '@shared/types'

export const startOfToday = () => DateTime.local().startOf('day')

export function clock(ms: number, h24: boolean): string {
  return DateTime.fromMillis(ms).toFormat(h24 ? 'HH:mm' : 'h:mm a')
}

/** "Today", "Tomorrow", "Mon", "Dec 12", "Dec 12, 2027" */
export function dayLabel(d: DateTime): string {
  const today = startOfToday()
  const diff = Math.round(d.startOf('day').diff(today, 'days').days)
  if (diff === 0) return 'Today'
  if (diff === 1) return 'Tomorrow'
  if (diff === -1) return 'Yesterday'
  if (diff > 1 && diff < 7) return d.toFormat('cccc')
  return d.year === today.year ? d.toFormat('ccc d LLL') : d.toFormat('d LLL yyyy')
}

export function dueLabel(t: Task, h24: boolean): string {
  if (t.dueUtc == null) return ''
  const d = DateTime.fromMillis(t.dueUtc)
  return t.dueHasTime ? `${dayLabel(d)} ${clock(t.dueUtc, h24)}` : dayLabel(d)
}

export function isOverdue(t: Task, now = Date.now()): boolean {
  if (t.done || t.dueUtc == null) return false
  if (t.dueHasTime) return t.dueUtc < now
  return DateTime.fromMillis(t.dueUtc).startOf('day') < startOfToday()
}

export function isDueToday(t: Task): boolean {
  if (t.dueUtc == null) return false
  return DateTime.fromMillis(t.dueUtc).hasSame(DateTime.local(), 'day')
}

export function relativeTime(ms: number): string {
  if (!ms) return 'never'
  const s = Math.round((Date.now() - ms) / 1000)
  if (s < 45) return 'just now'
  if (s < 3600) return `${Math.round(s / 60)} min ago`
  if (s < 86400) return `${Math.round(s / 3600)} h ago`
  return DateTime.fromMillis(ms).toFormat('d LLL HH:mm')
}

export function pct(done: number, total: number): number {
  return total === 0 ? 0 : Math.round((done / total) * 100)
}
