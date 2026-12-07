import { randomUUID } from 'node:crypto'
import type { CalEvent, Calendar } from '@shared/types'
import { Pending } from '@shared/types'
import { zoneOf, type ICalTime } from '@shared/ical'
import type { Store } from '../store'
import { AuthRequiredError, ProtonError, type Json, type SessionStore } from '../proton/api'
import { parseColor, ProtonCalendarService, type CalendarContext, type DecodedEvent, type EventDraft } from '../proton/calendar'
import type { Key } from '../proton/pgp'

/**
 * Two-way sync with Proton Calendar (same rules as Android ProtonSync.kt): local changes are
 * pushed first, then the server state is pulled; the newer change wins; nothing is deleted
 * locally unless the server shows it gone twice in a row when it suddenly looks empty.
 */
export class ProtonCalendarSync {
  running = false
  private queue: Promise<void> = Promise.resolve()

  constructor(
    private store: Store,
    private sessions: SessionStore,
    private proton: ProtonCalendarService,
    private onState: () => void
  ) {}

  syncNow(): Promise<void> {
    this.queue = this.queue.then(() => this.run()).catch(() => undefined)
    return this.queue
  }

  private async run(): Promise<void> {
    if (!this.sessions.get()) return
    this.running = true
    this.onState()
    let err: string | null = null
    try {
      await this.syncAll()
      this.store.meta.calendarLastSync = Date.now()
    } catch (e) {
      err = e instanceof AuthRequiredError ? 'Signed out of Proton. Sign in again in Settings.' : (e as Error).message
      if (e instanceof AuthRequiredError) this.proton.clear()
    }
    this.store.meta.calendarError = err
    this.running = false
    this.store.changed({ calendar: true })
    this.onState()
  }

  private async syncAll(): Promise<void> {
    const s = this.store
    const remote = await this.proton.listCalendars()
    const existing = new Map(s.calendars.filter((c) => c.source === 'proton').map((c) => [c.id, c]))
    const seen = new Set<string>()
    const contexts: CalendarContext[] = []
    for (const [index, rc] of remote.entries()) {
      const id = `proton:${rc.id}`
      seen.add(id)
      const old = existing.get(id)
      const ctx = await this.proton.context(rc)
      contexts.push(ctx)
      const cal: Calendar = {
        id,
        source: 'proton',
        remoteId: rc.id,
        name: rc.name,
        color: parseColor(rc.color) ?? (0xff8080ff | 0),
        visible: old?.visible ?? rc.visible,
        writable: rc.writable,
        memberId: rc.memberId,
        addressId: rc.addressId,
        defaultPartDay: ctx.defaultPartDay,
        defaultFullDay: ctx.defaultFullDay,
        sortOrder: index
      }
      s.calendars = [...s.calendars.filter((c) => c.id !== id), cal]
    }
    for (const gone of existing.keys()) {
      if (seen.has(gone)) continue
      s.events = s.events.filter((e) => e.calendarId !== gone)
      s.calendars = s.calendars.filter((c) => c.id !== gone)
    }
    s.changed({ calendar: true })
    const addressKeys = await this.proton.keyring.allAddressKeys().catch(() => [] as Key[])
    for (const ctx of contexts) {
      const calId = `proton:${ctx.calendar.id}`
      if (ctx.calendar.writable) await this.push(ctx, calId)
      await this.pull(ctx, calId, addressKeys)
      s.changed({ calendar: true })
    }
  }

  private upsert(e: CalEvent): void {
    const i = this.store.events.findIndex((x) => x.id === e.id)
    if (i >= 0) this.store.events[i] = e
    else this.store.events.push(e)
  }

  private remove(ids: Set<string>): void {
    this.store.events = this.store.events.filter((e) => !ids.has(e.id))
  }

  private async push(ctx: CalendarContext, calId: string): Promise<void> {
    const pending = this.store.events.filter((e) => e.calendarId === calId && e.pending !== Pending.NONE)
    for (let i = 0; i < pending.length; i += 25) {
      const batch = pending.slice(i, i + 25)
      const ops: Json[] = []
      const owners: CalEvent[] = []
      for (const e of batch) {
        let op: Json | null = null
        try {
          if (e.pending === Pending.CREATE || (e.pending === Pending.UPDATE && !e.remoteId)) op = this.proton.createOp(await this.proton.eventBody(ctx, toDraft(e), null))
          else if (e.pending === Pending.UPDATE && e.remoteId)
            op = this.proton.updateOp(e.remoteId, await this.proton.eventBody(ctx, toDraft(e), { shared: e.sharedKeyPacket, calendar: e.calendarKeyPacket }))
          else if (e.pending === Pending.DELETE && e.remoteId) op = this.proton.deleteOp(e.remoteId)
        } catch {
          op = null
        }
        if (!op) {
          if (e.pending === Pending.DELETE && !e.remoteId) this.remove(new Set([e.id]))
          continue
        }
        ops.push(op)
        owners.push(e)
      }
      const results = await this.proton.sync(ctx, ops)
      for (const [j, r] of results.entries()) {
        const e = owners[j]
        if (r.ok) {
          if (e.pending === Pending.DELETE) {
            this.remove(new Set([e.id]))
            continue
          }
          const d = await this.proton.decode(ctx, r.event, [])
          this.upsert(
            d
              ? {
                  ...e,
                  remoteId: d.remoteId,
                  pending: Pending.NONE,
                  remoteModifyTime: d.modifyTime,
                  sharedKeyPacket: d.sharedKeyPacket,
                  calendarKeyPacket: d.calendarKeyPacket ?? e.calendarKeyPacket,
                  rawSharedSigned: d.rawSharedSigned,
                  rawSharedEncrypted: d.rawSharedEncrypted,
                  rawCalendarSigned: d.rawCalendarSigned,
                  rawCalendarEncrypted: d.rawCalendarEncrypted,
                  editable: true
                }
              : { ...e, pending: Pending.NONE }
          )
        } else {
          const err = r.error
          const notFound = err.code === 2501 || err.code === 2061 || err.httpStatus === 404
          if (e.pending === Pending.DELETE && notFound) this.remove(new Set([e.id]))
          else if (e.pending === Pending.UPDATE && notFound) this.upsert({ ...e, remoteId: null, sharedKeyPacket: null, calendarKeyPacket: null, pending: Pending.CREATE })
          else throw new ProtonError(err.code, err.httpStatus, `${err.message} (${e.title || 'event'})`)
        }
      }
    }
  }

  private async pull(ctx: CalendarContext, calId: string, addressKeys: Key[]): Promise<void> {
    const s = this.store
    const remote = await this.proton.fetchAll(ctx.calendar)
    const local = s.events.filter((e) => e.calendarId === calId)
    const byRemote = new Map(local.filter((e) => e.remoteId).map((e) => [e.remoteId!, e]))
    const remoteIds = new Set<string>()
    for (const json of remote) {
      const rid: string | undefined = json.ID
      if (!rid) continue
      remoteIds.add(rid)
      const mod = Number(json.ModifyTime ?? 0)
      const old = byRemote.get(rid)
      if (old) {
        if (old.pending === Pending.DELETE) continue
        if (old.pending === Pending.UPDATE && old.updatedAt >= mod * 1000) continue
        if (old.pending === Pending.NONE && old.remoteModifyTime === mod && mod !== 0) continue
      }
      const d = await this.proton.decode(ctx, json, addressKeys).catch(() => null)
      if (d) this.upsert(toEvent(d, old?.id ?? randomUUID(), calId, old))
    }
    const missing = local.filter((e) => e.remoteId && !remoteIds.has(e.remoteId))
    const synced = local.filter((e) => e.remoteId).length
    const key = `emptyStreak:${calId}`
    if (remote.length === 0 && synced > 25) {
      const streak = (s.meta.emptyStreaks[key] ?? 0) + 1
      s.meta.emptyStreaks[key] = streak
      if (streak < 2) return
    }
    s.meta.emptyStreaks[key] = 0
    const deletes = new Set<string>()
    for (const e of missing) {
      if (e.pending === Pending.NONE || e.pending === Pending.DELETE) deletes.add(e.id)
      else this.upsert({ ...e, remoteId: null, sharedKeyPacket: null, calendarKeyPacket: null, pending: Pending.CREATE })
    }
    if (deletes.size) this.remove(deletes)
  }
}

function toEvent(d: DecodedEvent, id: string, calId: string, old: CalEvent | undefined): CalEvent {
  return {
    id,
    calendarId: calId,
    remoteId: d.remoteId,
    uid: d.uid,
    title: d.title,
    location: d.location,
    description: d.description,
    allDay: d.start.allDay,
    startUtc: d.start.ms,
    endUtc: d.end.ms,
    timeZone: d.start.allDay ? 'UTC' : d.start.zone,
    rrule: d.rrule,
    exdates: d.exdates,
    recurrenceId: d.recurrenceId,
    reminders: d.reminders,
    status: d.status,
    sequence: d.sequence,
    createdUtc: d.created > 0 ? d.created : (old?.createdUtc ?? Date.now()),
    color: d.color,
    pending: Pending.NONE,
    updatedAt: d.modifyTime * 1000,
    remoteModifyTime: d.modifyTime,
    sharedKeyPacket: d.sharedKeyPacket,
    calendarKeyPacket: d.calendarKeyPacket,
    rawSharedSigned: d.rawSharedSigned,
    rawSharedEncrypted: d.rawSharedEncrypted,
    rawCalendarSigned: d.rawCalendarSigned,
    rawCalendarEncrypted: d.rawCalendarEncrypted,
    editable: d.editable
  }
}

export function toDraft(e: CalEvent): EventDraft {
  const zone = e.allDay ? 'UTC' : zoneOf(e.timeZone, 'UTC')
  const t = (ms: number): ICalTime => ({ allDay: e.allDay, ms, zone })
  return {
    uid: e.uid,
    title: e.title,
    location: e.location,
    description: e.description,
    start: t(e.startUtc),
    end: t(Math.max(e.endUtc, e.startUtc + (e.allDay ? 86_400_000 : 0))),
    rrule: e.rrule,
    exdates: e.exdates.map(t),
    recurrenceId: e.recurrenceId != null ? t(e.recurrenceId) : null,
    reminders: e.reminders,
    status: e.status,
    sequence: e.sequence,
    created: e.createdUtc,
    rawSharedSigned: e.rawSharedSigned,
    rawSharedEncrypted: e.rawSharedEncrypted,
    rawCalendarSigned: e.rawCalendarSigned,
    rawCalendarEncrypted: e.rawCalendarEncrypted
  }
}
