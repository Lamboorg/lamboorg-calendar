import { randomBytes } from 'node:crypto'
import { ProtonApi, ProtonError, type Json } from './api'
import { Keyring } from './keyring'
import { b64, bytes, decryptArmoredText, decryptSplit, e64, encryptData, encryptSessionKey, newSessionKey, sessionKeyOf, signDetached, text, unlock, type Key, type SessionKey } from './pgp'
import { Component, escape, firstEvent, formatUtc, parseDuration, parseTime, parseTimeList, timeProp, wrapCalendar, type ICalTime, type Prop } from '@shared/ical'

/** Proton Calendar reading and writing, ported from the Android ProtonCalendar.kt. */

export interface RemoteCalendar {
  id: string
  name: string
  color: string
  memberId: string
  addressId: string
  writable: boolean
  visible: boolean
}

export interface CalendarContext {
  calendar: RemoteCalendar
  keys: Key[]
  primaryKey: Key
  addressKey: Key
  defaultPartDay: number[]
  defaultFullDay: number[]
}

export interface DecodedEvent {
  remoteId: string
  uid: string
  title: string
  location: string
  description: string
  start: ICalTime
  end: ICalTime
  rrule: string | null
  exdates: number[]
  recurrenceId: number | null
  reminders: number[] | null
  status: string
  sequence: number
  created: number
  modifyTime: number
  color: number | null
  sharedKeyPacket: string | null
  calendarKeyPacket: string | null
  rawSharedSigned: string | null
  rawSharedEncrypted: string | null
  rawCalendarSigned: string | null
  rawCalendarEncrypted: string | null
  editable: boolean
}

export interface EventDraft {
  uid: string
  title: string
  location: string
  description: string
  start: ICalTime
  end: ICalTime
  rrule: string | null
  exdates: ICalTime[]
  recurrenceId: ICalTime | null
  reminders: number[] | null
  status: string
  sequence: number
  created: number
  rawSharedSigned?: string | null
  rawSharedEncrypted?: string | null
  rawCalendarSigned?: string | null
  rawCalendarEncrypted?: string | null
}

const SHARED_SIGNED = new Set(['UID', 'DTSTAMP', 'DTSTART', 'DTEND', 'RECURRENCE-ID', 'RRULE', 'EXDATE', 'ORGANIZER', 'SEQUENCE', 'X-PM-CONFERENCE-ID'])
const SHARED_ENCRYPTED = new Set(['UID', 'DTSTAMP', 'CREATED', 'DESCRIPTION', 'SUMMARY', 'LOCATION', 'X-PM-CONFERENCE-URL'])
const CALENDAR_SIGNED = new Set(['UID', 'DTSTAMP', 'EXDATE', 'STATUS', 'TRANSP'])
const CALENDAR_ENCRYPTED = new Set(['UID', 'DTSTAMP', 'COMMENT'])
const MODELED = new Set(['UID', 'DTSTAMP', 'DTSTART', 'DTEND', 'DURATION', 'RECURRENCE-ID', 'RRULE', 'EXDATE', 'SEQUENCE', 'CREATED', 'SUMMARY', 'DESCRIPTION', 'LOCATION', 'STATUS'])

export function parseColor(hex: string | null | undefined): number | null {
  if (!hex) return null
  const h = hex.replace(/^#/, '').slice(0, 6)
  return /^[0-9a-fA-F]{6}$/.test(h) ? (0xff000000 | parseInt(h, 16)) | 0 : null
}

/** "-PT15M" -> 15, "-P1D" -> 1440, "PT9H" -> -540 (all-day: 09:00 on the day). */
export function parseTrigger(t: string): number | null {
  let s = t.trim()
  let sign = 1
  if (s.startsWith('-')) {
    sign = -1
    s = s.slice(1)
  } else if (s.startsWith('+')) s = s.slice(1)
  if (!s.startsWith('P')) return null
  let seconds = 0
  let num = ''
  let inTime = false
  for (const ch of s.slice(1)) {
    if (/\d/.test(ch)) num += ch
    else if (ch === 'T') inTime = true
    else {
      const n = parseInt(num || '0', 10)
      num = ''
      seconds += ch === 'W' ? n * 7 * 86400 : ch === 'D' ? n * 86400 : ch === 'H' && inTime ? n * 3600 : ch === 'M' && inTime ? n * 60 : ch === 'S' && inTime ? n : 0
    }
  }
  return Math.trunc((-sign * seconds) / 60)
}

export function formatTrigger(minutesBefore: number): string {
  if (minutesBefore === 0) return 'PT0S'
  const m = Math.abs(minutesBefore)
  const sign = minutesBefore > 0 ? '-' : ''
  if (m % 10080 === 0) return `${sign}P${m / 10080}W`
  if (m % 1440 === 0) return `${sign}P${m / 1440}D`
  if (m % 60 === 0) return `${sign}PT${m / 60}H`
  return `${sign}PT${m}M`
}

export function parseNotifications(arr: unknown): number[] | null {
  if (!Array.isArray(arr)) return null
  return arr.map((n: Json) => (typeof n?.Trigger === 'string' ? parseTrigger(n.Trigger) : null)).filter((x): x is number => x != null)
}

export function newUid(): string {
  return randomBytes(21).toString('base64url') + '@proton.me'
}

export class ProtonCalendarService {
  private contexts = new Map<string, CalendarContext>()

  constructor(
    private api: ProtonApi,
    readonly keyring: Keyring,
    readonly prodId: string
  ) {}

  clear(): void {
    this.contexts.clear()
    this.keyring.clear()
  }

  async listCalendars(): Promise<RemoteCalendar[]> {
    const mine = await this.keyring.addressIds()
    const res = await this.api.get('/calendar/v1', { ReturnFlags: 1 })
    const out: RemoteCalendar[] = []
    for (const c of (res.Calendars ?? []) as Json[]) {
      if (!c.ID) continue
      const members: Json[] = c.Members ?? []
      const me = members.find((m) => mine.has(m.AddressID)) ?? members[0]
      if (!me?.ID || !me.AddressID) continue
      const flags = c.Flags ?? me.Flags ?? 1
      if ((flags & 1) === 0 && c.Flags != null) continue
      const perms = me.Permissions ?? c.Permissions ?? 0
      out.push({
        id: c.ID,
        name: me.Name ?? c.Name ?? 'Proton',
        color: me.Color ?? c.Color ?? '#8080FF',
        memberId: me.ID,
        addressId: me.AddressID,
        writable: (c.Type ?? 0) === 0 && (perms & 16) !== 0,
        visible: (me.Display ?? 1) === 1
      })
    }
    return out
  }

  async context(cal: RemoteCalendar): Promise<CalendarContext> {
    const cached = this.contexts.get(cal.id)
    if (cached) return cached
    let boot: Json
    try {
      boot = await this.api.get(`/calendar/v2/${cal.id}/bootstrap`)
    } catch {
      boot = await this.api.get(`/calendar/v1/${cal.id}/bootstrap`)
    }
    const addressKeys = await this.keyring.addressKeys(cal.addressId)
    const memberPass = ((boot.Passphrase?.MemberPassphrases ?? []) as Json[]).find((m) => m.MemberID === cal.memberId)?.Passphrase
    if (!memberPass) throw new ProtonError(0, 0, `No passphrase for calendar ${cal.name}`)
    const passphrase = await decryptArmoredText(memberPass, addressKeys)
    const keyObjs = ((boot.Keys ?? []) as Json[]).filter((k) => ((k.Flags ?? 1) & 1) === 1)
    const keys: (Key | null)[] = []
    for (const k of keyObjs) keys.push(k.PrivateKey ? await unlock(k.PrivateKey, passphrase).catch(() => null) : null)
    const usable = keys.filter((k): k is Key => !!k)
    if (!usable.length) throw new ProtonError(0, 0, `Could not unlock calendar ${cal.name}`)
    const primaryIndex = Math.max(0, keyObjs.findIndex((k) => ((k.Flags ?? 0) & 2) === 2))
    const settings = boot.CalendarSettings
    const ctx: CalendarContext = {
      calendar: cal,
      keys: usable,
      primaryKey: keys[primaryIndex] ?? usable[0],
      addressKey: addressKeys[0],
      defaultPartDay: parseNotifications(settings?.DefaultPartDayNotifications) ?? [15],
      defaultFullDay: parseNotifications(settings?.DefaultFullDayNotifications) ?? []
    }
    this.contexts.set(cal.id, ctx)
    return ctx
  }

  async fetchAll(cal: RemoteCalendar): Promise<Json[]> {
    const out = new Map<string, Json>()
    for (let page = 0; page < 500; page++) {
      const events: Json[] = (await this.api.get(`/calendar/v1/${cal.id}/events`, { Page: page, PageSize: 100 })).Events ?? []
      for (const e of events) if (e.ID) out.set(e.ID, e)
      if (events.length < 100) break
    }
    return [...out.values()]
  }

  async decode(ctx: CalendarContext, e: Json, addressKeys: Key[]): Promise<DecodedEvent | null> {
    const id: string | undefined = e.ID
    if (!id) return null
    const sharedKP: string | null = e.SharedKeyPacket ?? null
    const addressKP: string | null = e.AddressKeyPacket ?? null
    const calendarKP: string | null = e.CalendarKeyPacket ?? null
    let sharedSigned: string | null = null
    let sharedEncrypted: string | null = null
    let calendarSigned: string | null = null
    let calendarEncrypted: string | null = null
    const decryptPart = async (data: string, keyPacket: string | null, keys: Key[]) => {
      if (!keyPacket) return null
      try {
        return text(await decryptSplit(b64(keyPacket), b64(data), keys))
      } catch {
        return null
      }
    }
    for (const p of (e.SharedEvents ?? []) as Json[]) {
      if (!p.Data) continue
      if (p.Type === 0 || p.Type === 2) sharedSigned = p.Data
      else if (p.Type === 1 || p.Type === 3) sharedEncrypted = sharedKP ? await decryptPart(p.Data, sharedKP, ctx.keys) : await decryptPart(p.Data, addressKP, addressKeys)
    }
    for (const p of (e.CalendarEvents ?? []) as Json[]) {
      if (!p.Data) continue
      if (p.Type === 0 || p.Type === 2) calendarSigned = p.Data
      else if (p.Type === 1 || p.Type === 3) calendarEncrypted = await decryptPart(p.Data, calendarKP, ctx.keys)
    }
    const merged = new Component('VEVENT')
    for (const t of [sharedSigned, sharedEncrypted, calendarSigned, calendarEncrypted]) {
      if (!t) continue
      for (const p of firstEvent(t)?.props ?? []) if (!merged.first(p.name) || p.name === 'EXDATE') merged.props.push(p)
    }
    const fallbackZone = e.StartTimezone || 'UTC'
    const start =
      parseTime(merged.first('DTSTART'), fallbackZone) ??
      (e.StartTime != null ? { allDay: e.FullDay === 1, ms: e.StartTime * 1000, zone: e.FullDay === 1 ? 'UTC' : fallbackZone } : null)
    if (!start) return null
    const dur = merged.text('DURATION')
    const durMs = dur ? parseDuration(dur) : null
    const end =
      parseTime(merged.first('DTEND'), start.zone) ??
      (durMs != null ? { ...start, ms: start.ms + durMs } : null) ??
      (e.EndTime != null ? { ...start, ms: e.EndTime * 1000 } : null) ?? { ...start, ms: start.ms + (start.allDay ? 86_400_000 : 3_600_000) }
    const exdates = [...new Set(parseTimeList(merged.all('EXDATE'), start.zone).map((t) => t.ms))]
    const attendees = (e.AttendeesEvents ?? []).length > 0 || !!merged.first('ATTENDEE')
    const isOrganizer = (e.IsOrganizer ?? 1) === 1
    return {
      remoteId: id,
      uid: merged.text('UID') ?? e.UID ?? id,
      title: merged.text('SUMMARY') ?? (sharedEncrypted == null && (sharedKP || addressKP) ? '(could not decrypt)' : ''),
      location: merged.text('LOCATION') ?? '',
      description: merged.text('DESCRIPTION') ?? '',
      start,
      end,
      rrule: merged.first('RRULE')?.value ?? null,
      exdates,
      recurrenceId: parseTime(merged.first('RECURRENCE-ID'), start.zone)?.ms ?? null,
      reminders: parseNotifications(e.Notifications),
      status: merged.first('STATUS')?.value ?? 'CONFIRMED',
      sequence: parseInt(merged.first('SEQUENCE')?.value?.trim() ?? '0', 10) || 0,
      created: (e.CreateTime ?? 0) * 1000,
      modifyTime: e.ModifyTime ?? 0,
      color: parseColor(e.Color),
      sharedKeyPacket: sharedKP,
      calendarKeyPacket: calendarKP,
      rawSharedSigned: sharedSigned,
      rawSharedEncrypted: sharedEncrypted,
      rawCalendarSigned: calendarSigned,
      rawCalendarEncrypted: calendarEncrypted,
      editable: ctx.calendar.writable && isOrganizer && !attendees && !!sharedKP && sharedEncrypted != null
    }
  }

  private buildParts(d: EventDraft) {
    const all = new Component('VEVENT')
    const add = (p: Prop) => all.props.push(p)
    add({ name: 'UID', params: {}, value: d.uid })
    add({ name: 'DTSTAMP', params: {}, value: formatUtc(Date.now()) })
    add(timeProp('DTSTART', d.start))
    add(timeProp('DTEND', d.end))
    if (d.recurrenceId) add(timeProp('RECURRENCE-ID', d.recurrenceId))
    if (d.rrule?.trim()) add({ name: 'RRULE', params: {}, value: d.rrule.replace(/^RRULE:/, '') })
    for (const x of d.exdates) add(timeProp('EXDATE', x))
    add({ name: 'SEQUENCE', params: {}, value: String(d.sequence) })
    add({ name: 'CREATED', params: {}, value: formatUtc(d.created) })
    add({ name: 'SUMMARY', params: {}, value: escape(d.title) })
    if (d.description.trim()) add({ name: 'DESCRIPTION', params: {}, value: escape(d.description) })
    if (d.location.trim()) add({ name: 'LOCATION', params: {}, value: escape(d.location) })
    add({ name: 'STATUS', params: {}, value: d.status })
    for (const raw of [d.rawSharedSigned, d.rawSharedEncrypted, d.rawCalendarSigned, d.rawCalendarEncrypted]) {
      if (!raw) continue
      for (const p of firstEvent(raw)?.props ?? []) if (!MODELED.has(p.name) && !all.first(p.name)) all.props.push(p)
    }
    const pick = (names: Set<string>) => new Component('VEVENT', all.props.filter((p) => names.has(p.name)))
    const sharedEncrypted = new Component(
      'VEVENT',
      all.props.filter((p) => SHARED_ENCRYPTED.has(p.name) || (!SHARED_SIGNED.has(p.name) && !CALENDAR_SIGNED.has(p.name) && !CALENDAR_ENCRYPTED.has(p.name)))
    )
    const optimized = (c: Component) => (c.props.some((p) => p.name !== 'UID' && p.name !== 'DTSTAMP') ? c : null)
    const cs = optimized(pick(CALENDAR_SIGNED))
    const ce = optimized(pick(CALENDAR_ENCRYPTED))
    return {
      sharedSigned: wrapCalendar(pick(SHARED_SIGNED), this.prodId),
      sharedEncrypted: wrapCalendar(sharedEncrypted, this.prodId),
      calendarSigned: cs ? wrapCalendar(cs, this.prodId) : null,
      calendarEncrypted: ce ? wrapCalendar(ce, this.prodId) : null
    }
  }

  /** Event body for /events/sync. New events get fresh session keys; edits reuse the stored ones. */
  async eventBody(ctx: CalendarContext, d: EventDraft, existing: { shared: string | null; calendar: string | null } | null): Promise<Json> {
    const parts = this.buildParts(d)
    const signer = ctx.addressKey
    const calendarPub = ctx.primaryKey.toPublic()
    const isNew = existing == null
    const sharedKey: SessionKey = existing?.shared ? await sessionKeyOf(b64(existing.shared), ctx.keys) : newSessionKey()
    const calendarKP = existing?.calendar ?? null
    const calendarKey: SessionKey = calendarKP ? await sessionKeyOf(b64(calendarKP), ctx.keys) : newSessionKey()
    const needsCalendarKeyPacket = parts.calendarEncrypted != null && calendarKP == null
    const signed = async (t: string) => ({ Type: 2, Data: t, Signature: await signDetached(signer, bytes(t)) })
    const encrypted = async (t: string, key: SessionKey) => {
      const b = bytes(t)
      return { Type: 3, Data: e64(await encryptData(key, b)), Signature: await signDetached(signer, b) }
    }
    const body: Json = { Permissions: 1, IsOrganizer: 1 }
    if (isNew) body.SharedKeyPacket = e64(await encryptSessionKey(sharedKey, calendarPub))
    if (needsCalendarKeyPacket) body.CalendarKeyPacket = e64(await encryptSessionKey(calendarKey, calendarPub))
    body.SharedEventContent = [await signed(parts.sharedSigned), await encrypted(parts.sharedEncrypted, sharedKey)]
    if (parts.calendarSigned || parts.calendarEncrypted) {
      const c: Json[] = []
      if (parts.calendarSigned) c.push(await signed(parts.calendarSigned))
      if (parts.calendarEncrypted) c.push(await encrypted(parts.calendarEncrypted, calendarKey))
      body.CalendarEventContent = c
    }
    body.Notifications = d.reminders == null ? null : d.reminders.map((m) => ({ Type: 1, Trigger: formatTrigger(m) }))
    body.Color = null
    return body
  }

  /** Runs create/update/delete operations; returns the server's answer for each, in order. */
  async sync(ctx: CalendarContext, ops: Json[]): Promise<({ ok: true; event: Json } | { ok: false; error: ProtonError })[]> {
    if (!ops.length) return []
    const res = await this.api.put(`/calendar/v1/${ctx.calendar.id}/events/sync`, { MemberID: ctx.calendar.memberId, Events: ops })
    const byIndex = new Map<number, Json>(((res.Responses ?? []) as Json[]).map((r) => [r.Index ?? -1, r]))
    return ops.map((_, i) => {
      const r = byIndex.get(i)?.Response
      if (!r) return { ok: false as const, error: new ProtonError(0, 0, `No response for operation ${i}`) }
      if ((r.Code ?? 0) === 1000) return { ok: true as const, event: r.Event ?? {} }
      return { ok: false as const, error: new ProtonError(r.Code ?? 0, 0, r.Error ?? 'Proton rejected the change') }
    })
  }

  createOp = (body: Json) => ({ Overwrite: 0, Event: body })
  updateOp = (remoteId: string, body: Json) => ({ ID: remoteId, Event: body })
  deleteOp = (remoteId: string) => ({ ID: remoteId })
}
