import { DateTime } from 'luxon'
import type { CalEvent, Calendar, EventInstance } from './types'
import { expand, parseRule } from './recurrence'
import { zoneOf } from './ical'

/** Expands stored events into occurrences, like the Android Instances.kt. */
export function expandRange(
  events: CalEvent[],
  calendars: Map<string, Calendar>,
  timedStart: number,
  timedEnd: number,
  dayStart = timedStart,
  dayEnd = timedEnd,
  includeHidden = false
): EventInstance[] {
  const overrides = new Map<string, Set<number>>()
  for (const e of events) {
    if (e.recurrenceId == null) continue
    const key = e.calendarId + '|' + e.uid
    if (!overrides.has(key)) overrides.set(key, new Set())
    overrides.get(key)!.add(e.recurrenceId)
  }
  const out: EventInstance[] = []
  for (const e of events) {
    if (e.pending === 3) continue
    const cal = calendars.get(e.calendarId)
    if (!cal || (!includeHidden && !cal.visible)) continue
    const color = e.color ?? cal.color
    const rs = e.allDay ? dayStart : timedStart
    const re = e.allDay ? dayEnd : timedEnd
    const duration = Math.max(0, e.endUtc - e.startUtc)
    const rule = e.recurrenceId == null ? parseRule(e.rrule) : null
    const make = (s: number): EventInstance => ({
      key: `${e.id}@${s}`,
      uid: e.uid,
      eventId: e.id,
      calendarId: e.calendarId,
      title: e.title,
      location: e.location,
      allDay: e.allDay,
      start: s,
      end: s + duration,
      color,
      calendarName: cal.name,
      recurring: rule != null || e.recurrenceId != null,
      editable: e.editable && cal.writable
    })
    if (rule) {
      const zone = e.allDay ? 'UTC' : zoneOf(e.timeZone, 'UTC')
      const ex = new Set(e.exdates)
      for (const x of overrides.get(e.calendarId + '|' + e.uid) ?? []) ex.add(x)
      for (const s of expand(e.startUtc, zone, rule, duration, rs, re, ex)) out.push(make(s))
    } else {
      const end = Math.max(e.endUtc, e.startUtc)
      const overlaps = end > rs && e.startUtc < re
      const instant = e.startUtc === end && e.startUtc >= rs && e.startUtc < re
      if (overlaps || instant) out.push(make(e.startUtc))
    }
  }
  return out.sort((a, b) => a.start - b.start || Number(b.allDay) - Number(a.allDay))
}

/** Occurrences touching local dates [from, to] (inclusive, yyyy-MM-dd). */
export function expandDays(events: CalEvent[], calendars: Map<string, Calendar>, from: string, to: string): EventInstance[] {
  const f = DateTime.fromISO(from)
  const t = DateTime.fromISO(to).plus({ days: 1 })
  const fu = DateTime.fromISO(from, { zone: 'utc' })
  const tu = DateTime.fromISO(to, { zone: 'utc' }).plus({ days: 1 })
  return expandRange(events, calendars, f.toMillis(), t.toMillis(), fu.toMillis(), tu.toMillis())
}

/** Local dates (yyyy-MM-dd) an instance covers; all-day events live in UTC dates. */
export function instanceDays(i: { start: number; end: number; allDay: boolean }): [string, string] {
  const zone = i.allDay ? 'utc' : 'local'
  const s = DateTime.fromMillis(i.start, { zone })
  const endEx = DateTime.fromMillis(Math.max(i.end, i.start), { zone })
  let last = i.end > i.start && endEx.hour === 0 && endEx.minute === 0 && endEx.second === 0 ? endEx.minus({ days: 1 }) : endEx
  if (last < s.startOf('day')) last = s
  return [s.toISODate()!, last.toISODate()!]
}

/** Real start moment: all-day events start at local midnight (for reminders). */
export function startMoment(i: { start: number; allDay: boolean }): number {
  if (!i.allDay) return i.start
  const d = DateTime.fromMillis(i.start, { zone: 'utc' })
  return DateTime.local(d.year, d.month, d.day).toMillis()
}
