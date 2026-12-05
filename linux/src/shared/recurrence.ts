import { DateTime } from 'luxon'

/** RRULE parsing and expansion, ported from the Android app (Recurrence.kt). */

export type Freq = 'DAILY' | 'WEEKLY' | 'MONTHLY' | 'YEARLY'
/** Luxon weekday: 1 = Monday … 7 = Sunday; ordinal 0 = every. */
export interface WeekdayNum {
  ordinal: number
  day: number
}

export interface RRule {
  freq: Freq
  interval: number
  count: number | null
  /** yyyy-MM-dd (date UNTIL) */
  untilDate: string | null
  untilMs: number | null
  byDay: WeekdayNum[]
  byMonthDay: number[]
  byMonth: number[]
  bySetPos: number[]
  wkst: number
}

const DAYS: Record<string, number> = { MO: 1, TU: 2, WE: 3, TH: 4, FR: 5, SA: 6, SU: 7 }
const CODES = Object.fromEntries(Object.entries(DAYS).map(([k, v]) => [v, k])) as Record<number, string>

export function parseRule(text: string | null | undefined): RRule | null {
  if (!text || !text.trim()) return null
  const parts: Record<string, string> = {}
  for (const kv of text.replace(/^RRULE:/, '').split(';')) {
    const i = kv.indexOf('=')
    if (i > 0) parts[kv.slice(0, i).trim().toUpperCase()] = kv.slice(i + 1).trim()
  }
  const freq = parts.FREQ?.toUpperCase()
  if (freq !== 'DAILY' && freq !== 'WEEKLY' && freq !== 'MONTHLY' && freq !== 'YEARLY') return null
  let untilDate: string | null = null
  let untilMs: number | null = null
  const u = parts.UNTIL
  if (u) {
    if (u.length === 8) untilDate = `${u.slice(0, 4)}-${u.slice(4, 6)}-${u.slice(6, 8)}`
    else {
      const d = DateTime.fromFormat(u.slice(0, 15), "yyyyMMdd'T'HHmmss", { zone: 'utc' })
      if (d.isValid) untilMs = d.toMillis()
    }
  }
  const ints = (s?: string) => (s ? s.split(',').map((x) => parseInt(x.trim(), 10)).filter((x) => !isNaN(x)) : [])
  return {
    freq,
    interval: Math.max(1, parseInt(parts.INTERVAL ?? '1', 10) || 1),
    count: parts.COUNT ? parseInt(parts.COUNT, 10) || null : null,
    untilDate,
    untilMs,
    byDay: (parts.BYDAY ?? '').split(',').map((s) => parseWeekdayNum(s.trim().toUpperCase())).filter((x): x is WeekdayNum => !!x),
    byMonthDay: ints(parts.BYMONTHDAY),
    byMonth: ints(parts.BYMONTH),
    bySetPos: ints(parts.BYSETPOS),
    wkst: DAYS[parts.WKST?.toUpperCase() ?? ''] ?? 1
  }
}

function parseWeekdayNum(s: string): WeekdayNum | null {
  if (s.length < 2) return null
  const day = DAYS[s.slice(-2)]
  if (!day) return null
  const num = s.slice(0, -2)
  if (num === '' || num === '+') return { ordinal: 0, day }
  const n = parseInt(num.replace(/^\+/, ''), 10)
  return isNaN(n) ? null : { ordinal: n, day }
}

export function formatRule(r: RRule): string {
  const out = [`FREQ=${r.freq}`]
  if (r.interval > 1) out.push(`INTERVAL=${r.interval}`)
  if (r.count != null) out.push(`COUNT=${r.count}`)
  if (r.untilDate) out.push(`UNTIL=${r.untilDate.replaceAll('-', '')}`)
  if (r.untilMs != null) out.push(`UNTIL=${DateTime.fromMillis(r.untilMs, { zone: 'utc' }).toFormat("yyyyMMdd'T'HHmmss")}Z`)
  if (r.byDay.length) out.push('BYDAY=' + r.byDay.map((d) => (d.ordinal ? String(d.ordinal) : '') + CODES[d.day]).join(','))
  if (r.byMonthDay.length) out.push('BYMONTHDAY=' + r.byMonthDay.join(','))
  if (r.byMonth.length) out.push('BYMONTH=' + r.byMonth.join(','))
  if (r.bySetPos.length) out.push('BYSETPOS=' + r.bySetPos.join(','))
  if (r.wkst !== 1) out.push(`WKST=${CODES[r.wkst]}`)
  return out.join(';')
}

const iso = (d: DateTime) => d.toFormat('yyyy-MM-dd')

/**
 * Occurrence starts (epoch ms) of a recurring event that overlap [rangeStart, rangeEnd).
 * startMs/zone are DTSTART and the event's own zone (UTC for all-day), so wall-clock time
 * is kept across DST changes.
 */
export function expand(
  startMs: number,
  zone: string,
  rule: RRule,
  durationMs: number,
  rangeStart: number,
  rangeEnd: number,
  exdates: Set<number> = new Set(),
  limit = 2000
): number[] {
  const out: number[] = []
  const start = DateTime.fromMillis(startMs, { zone })
  const time = { hour: start.hour, minute: start.minute, second: start.second }
  const startDate = start.startOf('day')
  const firstPeriod = periodStart(startDate, rule)
  const rsWithDuration = rangeStart - Math.max(0, durationMs)
  let produced = 0
  for (let period = 0; period < 100_000; period++) {
    const ps = advance(firstPeriod, rule, period * rule.interval)
    if (ps.toMillis() > rangeEnd + 86_400_000) break
    for (const d of candidates(ps, rule, startDate)) {
      if (d < startDate) continue
      const occ = DateTime.fromObject({ year: d.year, month: d.month, day: d.day, ...time }, { zone }).toMillis()
      if (rule.untilDate && iso(d) > rule.untilDate) return out
      if (rule.untilMs != null && occ > rule.untilMs) return out
      produced++
      if (rule.count != null && produced > rule.count) return out
      if (occ >= rangeEnd) return out
      if (occ >= rsWithDuration) {
        const overlaps = occ + durationMs > rangeStart || (durationMs === 0 && occ >= rangeStart)
        if (overlaps && !exdates.has(occ)) {
          out.push(occ)
          if (out.length >= limit) return out
        }
      }
    }
  }
  return out
}

function periodStart(d: DateTime, r: RRule): DateTime {
  switch (r.freq) {
    case 'DAILY':
      return d
    case 'WEEKLY':
      return d.minus({ days: (d.weekday - r.wkst + 7) % 7 })
    case 'MONTHLY':
      return d.startOf('month')
    case 'YEARLY':
      return d.startOf('year')
  }
}

function advance(first: DateTime, r: RRule, steps: number): DateTime {
  switch (r.freq) {
    case 'DAILY':
      return first.plus({ days: steps })
    case 'WEEKLY':
      return first.plus({ weeks: steps })
    case 'MONTHLY':
      return first.plus({ months: steps })
    case 'YEARLY':
      return first.plus({ years: steps })
  }
}

function dayOf(zoneLike: DateTime, y: number, m: number, d: number): DateTime | null {
  const x = DateTime.fromObject({ year: y, month: m, day: d }, { zone: zoneLike.zone })
  return x.isValid && x.month === m && x.day === d ? x : null
}

function candidates(ps: DateTime, r: RRule, dtstart: DateTime): DateTime[] {
  let days: DateTime[]
  switch (r.freq) {
    case 'DAILY':
      days = [ps]
      break
    case 'WEEKLY': {
      const wanted = new Set(r.byDay.length ? r.byDay.map((d) => d.day) : [dtstart.weekday])
      days = Array.from({ length: 7 }, (_, i) => ps.plus({ days: i })).filter((d) => wanted.has(d.weekday))
      break
    }
    case 'MONTHLY':
      days = monthDays(ps, r, dtstart)
      break
    case 'YEARLY':
      if (r.byMonth.length) days = [...r.byMonth].sort((a, b) => a - b).flatMap((m) => monthDays(ps.set({ month: m, day: 1 }), r, dtstart))
      else if (r.byDay.length && !r.byMonthDay.length) days = yearWeekdays(ps, r)
      else if (r.byMonthDay.length) days = monthDays(ps.set({ month: dtstart.month, day: 1 }), r, dtstart)
      else days = [dayOf(ps, ps.year, dtstart.month, dtstart.day)].filter((x): x is DateTime => !!x)
      break
  }
  if (r.freq === 'DAILY' || r.freq === 'WEEKLY') {
    if (r.byMonth.length) days = days.filter((d) => r.byMonth.includes(d.month))
    if (r.freq === 'DAILY' && r.byDay.length) days = days.filter((d) => r.byDay.some((w) => w.day === d.weekday))
    if (r.byMonthDay.length) days = days.filter((d) => r.byMonthDay.some((md) => matchesMonthDay(d, md)))
  }
  days = uniqSorted(days)
  if (r.bySetPos.length && days.length) {
    days = uniqSorted(r.bySetPos.map((p) => days[p > 0 ? p - 1 : days.length + p]).filter((x): x is DateTime => !!x))
  }
  return days
}

function uniqSorted(days: DateTime[]): DateTime[] {
  const m = new Map(days.map((d) => [iso(d), d]))
  return [...m.keys()].sort().map((k) => m.get(k)!)
}

function monthDays(month: DateTime, r: RRule, dtstart: DateTime): DateTime[] {
  const len = month.daysInMonth ?? 31
  const byDay = r.byDay.length ? r.byDay.flatMap((wd) => weekdaysInMonth(month, wd)) : null
  const byMonthDay = r.byMonthDay.length
    ? r.byMonthDay
        .map((md) => (md > 0 ? md : len + md + 1))
        .filter((d) => d >= 1 && d <= len)
        .map((d) => month.set({ day: d }))
    : null
  if (byDay && byMonthDay) {
    const set = new Set(byMonthDay.map(iso))
    return byDay.filter((d) => set.has(iso(d)))
  }
  if (byDay) return byDay
  if (byMonthDay) return byMonthDay
  return dtstart.day <= len ? [month.set({ day: dtstart.day })] : []
}

function weekdaysInMonth(month: DateTime, wd: WeekdayNum): DateTime[] {
  const len = month.daysInMonth ?? 31
  const all: DateTime[] = []
  for (let d = 1; d <= len; d++) {
    const x = month.set({ day: d })
    if (x.weekday === wd.day) all.push(x)
  }
  if (wd.ordinal === 0) return all
  const pick = wd.ordinal > 0 ? all[wd.ordinal - 1] : all[all.length + wd.ordinal]
  return pick ? [pick] : []
}

function yearWeekdays(ps: DateTime, r: RRule): DateTime[] {
  return r.byDay.flatMap((wd) => {
    const jan1 = ps.startOf('year')
    const all: DateTime[] = []
    for (let x = jan1.plus({ days: (wd.day - jan1.weekday + 7) % 7 }); x.year === ps.year; x = x.plus({ weeks: 1 })) all.push(x)
    if (wd.ordinal === 0) return all
    const pick = wd.ordinal > 0 ? all[wd.ordinal - 1] : all[all.length + wd.ordinal]
    return pick ? [pick] : []
  })
}

function matchesMonthDay(d: DateTime, md: number): boolean {
  const len = d.daysInMonth ?? 31
  return md > 0 ? d.day === md : d.day === len + md + 1
}

const DAY_NAMES = ['', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun']

export function describeRule(r: RRule): string {
  const unit = { DAILY: 'day', WEEKLY: 'week', MONTHLY: 'month', YEARLY: 'year' }[r.freq]
  const base = r.interval === 1 ? { DAILY: 'Daily', WEEKLY: 'Weekly', MONTHLY: 'Monthly', YEARLY: 'Yearly' }[r.freq] : `Every ${r.interval} ${unit}s`
  const ord = (o: number) => (o === 0 ? '' : o === -1 ? 'last ' : o === 1 ? '1st ' : o === 2 ? '2nd ' : o === 3 ? '3rd ' : `${o}th `)
  const days = r.byDay.length ? ' on ' + r.byDay.map((d) => ord(d.ordinal) + DAY_NAMES[d.day]).join(', ') : ''
  const end = r.count != null ? `, ${r.count} times` : r.untilDate ? `, until ${r.untilDate}` : r.untilMs != null ? `, until ${DateTime.fromMillis(r.untilMs).toISODate()}` : ''
  return base + days + end
}
