import { DateTime, IANAZone } from 'luxon'

/** iCalendar parsing/serializing, ported from the Android app (ICal.kt). */

export interface Prop {
  name: string
  params: Record<string, string>
  value: string
}

export class Component {
  constructor(
    public name: string,
    public props: Prop[] = [],
    public children: Component[] = []
  ) {}
  first(key: string): Prop | undefined {
    return this.props.find((p) => p.name === key)
  }
  all(key: string): Prop[] {
    return this.props.filter((p) => p.name === key)
  }
  text(key: string): string | null {
    const p = this.first(key)
    return p ? unescape(p.value) : null
  }
  child(key: string): Component | undefined {
    return this.children.find((c) => c.name === key)
  }
}

/** Start/end as written in DTSTART / DTEND / RECURRENCE-ID. */
export interface ICalTime {
  allDay: boolean
  ms: number
  zone: string
  floating?: boolean
}

export function unfold(text: string): string[] {
  const out: string[] = []
  for (const raw of text.split(/\r\n|\n|\r/)) {
    if ((raw.startsWith(' ') || raw.startsWith('\t')) && out.length) out[out.length - 1] += raw.slice(1)
    else if (raw) out.push(raw)
  }
  return out
}

export function parseLine(line: string): Prop | null {
  let i = 0
  const n = line.length
  while (i < n && line[i] !== ';' && line[i] !== ':') i++
  if (i === 0 || i >= n) return null
  const name = line.slice(0, i).toUpperCase()
  const params: Record<string, string> = {}
  while (i < n && line[i] === ';') {
    i++
    const ks = i
    while (i < n && line[i] !== '=' && line[i] !== ':' && line[i] !== ';') i++
    const key = line.slice(ks, i).toUpperCase()
    let value = ''
    if (i < n && line[i] === '=') {
      i++
      while (i < n && line[i] !== ';' && line[i] !== ':') {
        if (line[i] === '"') {
          i++
          while (i < n && line[i] !== '"') value += line[i++]
          if (i < n) i++
        } else value += line[i++]
      }
    }
    if (key) params[key] = value
  }
  if (i >= n || line[i] !== ':') return null
  return { name, params, value: line.slice(i + 1) }
}

export function parse(text: string): Component[] {
  const roots: Component[] = []
  const stack: Component[] = []
  for (const line of unfold(text)) {
    const prop = parseLine(line)
    if (!prop) continue
    if (prop.name === 'BEGIN') {
      const c = new Component(prop.value.trim().toUpperCase())
      if (stack.length) stack[stack.length - 1].children.push(c)
      else roots.push(c)
      stack.push(c)
    } else if (prop.name === 'END') stack.pop()
    else if (stack.length) stack[stack.length - 1].props.push(prop)
  }
  return roots
}

export function firstEvent(text: string): Component | null {
  for (const root of parse(text)) {
    if (root.name === 'VEVENT') return root
    const e = root.child('VEVENT')
    if (e) return e
  }
  return null
}

export function serialize(c: Component): string {
  let out = fold(`BEGIN:${c.name}`) + '\r\n'
  for (const p of c.props) out += fold(formatProp(p)) + '\r\n'
  for (const child of c.children) out += serialize(child)
  return out + fold(`END:${c.name}`) + '\r\n'
}

/** VCALENDAR wrapper exactly as Proton parts expect, without a trailing newline. */
export function wrapCalendar(event: Component, prodId: string): string {
  const body = serialize(event).replace(/[\r\n]+$/, '')
  return `BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:${prodId}\r\n${body}\r\nEND:VCALENDAR`
}

export function formatProp(p: Prop): string {
  let s = p.name
  for (const [k, v] of Object.entries(p.params)) s += `;${k}=` + (/[:;,]/.test(v) ? `"${v}"` : v)
  return `${s}:${p.value}`
}

const utf8 = new TextEncoder()

/** RFC 5545 folding at 75 octets, never splitting a UTF-8 character. */
export function fold(line: string): string {
  if (utf8.encode(line).length <= 75) return line
  let out = ''
  let bytes = 0
  for (const ch of line) {
    const len = utf8.encode(ch).length
    if (bytes + len > 75) {
      out += '\r\n '
      bytes = 1
    }
    out += ch
    bytes += len
  }
  return out
}

export function escape(s: string): string {
  let out = ''
  for (const ch of s) {
    if (ch === '\\') out += '\\\\'
    else if (ch === ';') out += '\\;'
    else if (ch === ',') out += '\\,'
    else if (ch === '\n') out += '\\n'
    else if (ch !== '\r') out += ch
  }
  return out
}

export function unescape(s: string): string {
  let out = ''
  for (let i = 0; i < s.length; i++) {
    const ch = s[i]
    if (ch === '\\' && i + 1 < s.length) {
      const nx = s[++i]
      out += nx === 'n' || nx === 'N' ? '\n' : nx
    } else out += ch
  }
  return out
}

// ---- dates ------------------------------------------------------------------------------

export function zoneOf(tzid: string | null | undefined, fallback: string): string {
  if (!tzid || !tzid.trim()) return fallback
  const z = tzid.trim().replace(/^\//, '')
  return IANAZone.isValidZone(z) ? z : fallback
}

export function parseTimeValue(value: string, params: Record<string, string>, fallback: string): ICalTime | null {
  const v = value.trim()
  const ymd = (s: string) => ({ year: +s.slice(0, 4), month: +s.slice(4, 6), day: +s.slice(6, 8) })
  const hms = (s: string) => ({ hour: +s.slice(9, 11), minute: +s.slice(11, 13), second: +s.slice(13, 15) })
  try {
    if (params.VALUE === 'DATE' || /^\d{8}$/.test(v)) {
      const d = DateTime.fromObject(ymd(v), { zone: 'utc' })
      return d.isValid ? { allDay: true, ms: d.toMillis(), zone: 'UTC' } : null
    }
    if (!/^\d{8}T\d{6}/.test(v)) return null
    if (v.endsWith('Z')) {
      const d = DateTime.fromObject({ ...ymd(v), ...hms(v) }, { zone: 'utc' })
      return d.isValid ? { allDay: false, ms: d.toMillis(), zone: params.TZID ? zoneOf(params.TZID, fallback) : 'UTC' } : null
    }
    const zone = zoneOf(params.TZID, fallback)
    const d = DateTime.fromObject({ ...ymd(v), ...hms(v) }, { zone })
    return d.isValid ? { allDay: false, ms: d.toMillis(), zone, floating: !params.TZID } : null
  } catch {
    return null
  }
}

export const parseTime = (p: Prop | undefined, fallback: string) => (p ? parseTimeValue(p.value, p.params, fallback) : null)

export function parseTimeList(props: Prop[], fallback: string): ICalTime[] {
  return props.flatMap((p) => p.value.split(',').map((v) => parseTimeValue(v, p.params, fallback)).filter((x): x is ICalTime => !!x))
}

export const formatDate = (ms: number) => DateTime.fromMillis(ms, { zone: 'utc' }).toFormat('yyyyMMdd')
export const formatUtc = (ms: number) => DateTime.fromMillis(ms, { zone: 'utc' }).toFormat("yyyyMMdd'T'HHmmss") + 'Z'
export const formatLocal = (ms: number, zone: string) => DateTime.fromMillis(ms, { zone }).toFormat("yyyyMMdd'T'HHmmss")

export function timeProp(name: string, t: ICalTime): Prop {
  if (t.allDay) return { name, params: { VALUE: 'DATE' }, value: formatDate(t.ms) }
  if (t.zone === 'UTC' || t.zone === 'Z' || t.zone === 'utc') return { name, params: {}, value: formatUtc(t.ms) }
  return { name, params: { TZID: t.zone }, value: formatLocal(t.ms, t.zone) }
}

/** ISO 8601 duration ("PT1H30M", "P1D") -> ms. */
export function parseDuration(d: string): number | null {
  const m = /^([+-])?P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$/.exec(d.trim())
  if (!m) return null
  const sign = m[1] === '-' ? -1 : 1
  const [w, dd, h, mi, s] = [m[2], m[3], m[4], m[5], m[6]].map((x) => +(x ?? 0))
  return sign * ((((w * 7 + dd) * 24 + h) * 60 + mi) * 60 + s) * 1000
}
