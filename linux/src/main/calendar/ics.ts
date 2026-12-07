import { randomUUID } from 'node:crypto'
import type { CalEvent, Calendar } from '@shared/types'
import { Pending } from '@shared/types'
import { parse, parseDuration, parseTime, parseTimeList, type Component } from '@shared/ical'
import type { Secrets, Store } from '../store'

const COLORS = [0xff7c5cff, 0xff3d9bff, 0xff2bb673, 0xffff9f1c, 0xffe5484d, 0xffb46cff].map((c) => c | 0)

/**
 * Read-only calendars from an iCalendar link (e.g. Proton's "Share with anyone" link).
 * The link is a secret and is kept in the encrypted store.
 */
export class IcsCalendars {
  private busy: Promise<void> = Promise.resolve()

  constructor(
    private store: Store,
    private secrets: Secrets
  ) {}

  private urlKey = (id: string) => `icsurl:${id}`

  links(): { id: string; name: string }[] {
    return this.store.calendars.filter((c) => c.source === 'ics').map((c) => ({ id: c.id, name: c.name }))
  }

  async add(name: string, url: string): Promise<void> {
    const clean = url.trim().replace(/^webcal:\/\//i, 'https://')
    if (!clean.startsWith('https://')) throw new Error('The link has to start with https://')
    const id = 'ics:' + randomUUID()
    const cal: Calendar = {
      id,
      source: 'ics',
      remoteId: null,
      name: name.trim() || 'Calendar link',
      color: COLORS[this.store.calendars.length % COLORS.length],
      visible: true,
      writable: false,
      memberId: null,
      addressId: null,
      defaultPartDay: [15],
      defaultFullDay: [-540],
      sortOrder: 50
    }
    this.secrets.set(this.urlKey(id), clean)
    try {
      await this.refresh(cal)
    } catch (e) {
      this.secrets.set(this.urlKey(id), null)
      throw e
    }
    this.store.calendars.push(cal)
    this.store.changed({ calendar: true })
  }

  remove(id: string): void {
    this.store.events = this.store.events.filter((e) => e.calendarId !== id)
    this.store.calendars = this.store.calendars.filter((c) => c.id !== id)
    this.secrets.set(this.urlKey(id), null)
    this.store.changed({ calendar: true })
  }

  refreshAll(): Promise<void> {
    this.busy = this.busy.then(async () => {
      const errors: string[] = []
      for (const cal of this.store.calendars.filter((c) => c.source === 'ics')) {
        await this.refresh(cal).catch((e: Error) => errors.push(`${cal.name}: ${e.message}`))
      }
      this.store.changed({ calendar: true })
      if (errors.length) throw new Error(errors.join('\n'))
    })
    return this.busy
  }

  private async refresh(cal: Calendar): Promise<void> {
    const url = this.secrets.get(this.urlKey(cal.id))
    if (!url) throw new Error('Link missing; remove and add the calendar again')
    const r = await fetch(url, { headers: { Accept: 'text/calendar' }, signal: AbortSignal.timeout(60_000) })
    if (!r.ok) throw new Error(r.status === 404 || r.status === 410 ? 'The link no longer works (was it deleted in Proton?)' : `Link answered ${r.status}`)
    const root = parse(await r.text()).find((c) => c.name === 'VCALENDAR')
    if (!root) throw new Error("That link isn't a calendar")
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'
    const now = Date.now()
    const events = root.children.filter((c) => c.name === 'VEVENT').map((v) => toEvent(cal.id, v, zone, now)).filter((e): e is CalEvent => !!e)
    this.store.events = [...this.store.events.filter((e) => e.calendarId !== cal.id), ...events]
  }
}

function toEvent(calId: string, ev: Component, zone: string, now: number): CalEvent | null {
  const uid = ev.text('UID')
  const start = parseTime(ev.first('DTSTART'), zone)
  if (!uid || !start) return null
  const dur = ev.text('DURATION')
  const durMs = dur ? parseDuration(dur) : null
  const end = parseTime(ev.first('DTEND'), start.zone) ?? (durMs != null ? { ...start, ms: start.ms + durMs } : { ...start, ms: start.ms + (start.allDay ? 86_400_000 : 0) })
  const recurrenceId = parseTime(ev.first('RECURRENCE-ID'), start.zone)?.ms ?? null
  return {
    id: `${calId}|${uid}|${recurrenceId ?? ''}`,
    calendarId: calId,
    remoteId: null,
    uid,
    title: ev.text('SUMMARY') ?? '',
    location: ev.text('LOCATION') ?? '',
    description: ev.text('DESCRIPTION') ?? '',
    allDay: start.allDay,
    startUtc: start.ms,
    endUtc: end.ms,
    timeZone: start.allDay ? 'UTC' : start.zone,
    rrule: ev.first('RRULE')?.value ?? null,
    exdates: [...new Set(parseTimeList(ev.all('EXDATE'), start.zone).map((t) => t.ms))],
    recurrenceId,
    reminders: null,
    status: ev.first('STATUS')?.value ?? 'CONFIRMED',
    sequence: 0,
    createdUtc: now,
    color: null,
    pending: Pending.NONE,
    updatedAt: now,
    remoteModifyTime: 0,
    sharedKeyPacket: null,
    calendarKeyPacket: null,
    rawSharedSigned: null,
    rawSharedEncrypted: null,
    rawCalendarSigned: null,
    rawCalendarEncrypted: null,
    editable: false
  }
}
