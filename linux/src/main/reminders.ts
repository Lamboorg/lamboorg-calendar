import { Notification } from 'electron'
import { DateTime } from 'luxon'
import type { Snooze, Store } from './store'
import type { Alarms } from './alarm'
import { expandRange, startMoment } from '@shared/instances'
import type { Calendar } from '@shared/types'
import { cssColor } from '@shared/types'

interface Due {
  key: string
  at: number
  title: string
  body: string
  urgent: boolean
  /** Event start / task due, for the alarm screen. */
  when: number
  color: string
  taskId: string | null
  open: Snooze['open']
}

/**
 * Desktop notifications for task reminders and event alerts. Urgent ones open the
 * full-screen alarm instead. Event reminders use our own per-event settings first
 * (they work for read-only calendars and sync between devices), then the event's, then
 * the calendar's defaults.
 */
export class Reminders {
  private timer: NodeJS.Timeout | null = null
  /** Keeps shown notifications alive so their click handler still works later. */
  private shown = new Set<Notification>()

  constructor(
    private store: Store,
    private icon: string,
    private alarms: Alarms,
    private onClick: (target: Due['open']) => void
  ) {}

  private upcoming(now: number): Due[] {
    const s = this.store
    const out: Due[] = []
    const fmt = (ms: number) => DateTime.fromMillis(ms).toFormat(s.settings.clock24 ? 'HH:mm' : 'h:mm a')
    for (const t of s.tasks) {
      if (t.done || t.deleted || t.remindAtUtc == null) continue
      const project = t.projectId ? s.projects.find((p) => p.uuid === t.projectId && !p.deleted) : null
      const due = t.dueUtc != null ? (t.dueHasTime ? `Due ${fmt(t.dueUtc)}` : 'Due today') : ''
      out.push({
        key: `task:${t.uuid}:${t.remindAtUtc}`,
        at: t.remindAtUtc,
        title: t.title,
        body: [due, project?.name].filter(Boolean).join(' · ') || 'To-do',
        urgent: t.urgent,
        when: t.dueUtc ?? t.remindAtUtc,
        color: project ? cssColor(project.color) : '#e11d2e',
        taskId: t.uuid,
        open: { kind: 'task', id: t.uuid }
      })
    }
    const cals = new Map<string, Calendar>(s.calendars.map((c) => [c.id, c]))
    const events = new Map(s.events.map((e) => [e.id, e]))
    const meta = new Map(s.eventMeta.map((m) => [m.key, m]))
    for (const i of expandRange(s.events, cals, now - 3_600_000, now + 8 * 86_400_000, now - 3_600_000 - 86_400_000, now + 9 * 86_400_000)) {
      const e = events.get(i.eventId)
      const cal = cals.get(i.calendarId)
      if (!e || !cal || e.status === 'CANCELLED') continue
      const m = meta.get(e.uid)
      const mins = m?.reminders ?? e.reminders ?? (e.allDay ? cal.defaultFullDay : cal.defaultPartDay)
      const start = startMoment(i)
      for (const min of new Set(mins)) {
        const label = i.allDay ? 'All day' : `${fmt(i.start)}–${fmt(i.end)}`
        out.push({
          key: `event:${i.key}:${min}`,
          at: start - min * 60_000,
          title: i.title || '(no title)',
          body: [label, i.location, cal.name].filter(Boolean).join(' · '),
          urgent: m?.urgent ?? false,
          when: start,
          color: cssColor(i.color),
          taskId: null,
          open: { kind: 'event', date: DateTime.fromMillis(i.allDay ? start : i.start).toISODate()! }
        })
      }
    }
    for (const z of s.meta.snoozes) out.push({ key: z.key, at: z.at, title: z.title, body: z.body, urgent: z.urgent, when: z.at, color: '#e11d2e', taskId: z.taskId, open: z.open })
    return out
  }

  reschedule(): void {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    if (!this.store.settings.notifications) return
    const now = Date.now()
    const fired = this.store.meta.fired
    const list = this.upcoming(now).filter((d) => !fired[d.key])
    let any = false
    for (const d of list) {
      // Show what's due (missed by under an hour, e.g. after the laptop slept).
      if (d.at <= now + 500 && d.at > now - 3_600_000) {
        this.show(d)
        fired[d.key] = now
        any = true
      } else if (d.at <= now - 3_600_000) fired[d.key] = now
    }
    const before = this.store.meta.snoozes.length
    this.store.meta.snoozes = this.store.meta.snoozes.filter((z) => !fired[z.key])
    if (any || before !== this.store.meta.snoozes.length) this.store.save()
    const next = list.filter((d) => d.at > now + 500).reduce((m, d) => Math.min(m, d.at), Infinity)
    const wait = Math.min(next === Infinity ? 3_600_000 : next - now, 3_600_000)
    this.timer = setTimeout(() => this.reschedule(), Math.max(1000, wait))
  }

  snooze(d: { key: string; title: string; body: string; taskId: string | null; open: Snooze['open'] }, urgent: boolean, minutes: number): void {
    const at = Date.now() + minutes * 60_000
    this.store.meta.snoozes.push({ key: `snooze:${d.key}:${at}`, at, title: d.title, body: d.body, urgent, open: d.open, taskId: d.taskId })
    this.store.save()
    this.reschedule()
  }

  private show(d: Due): void {
    if (d.urgent) {
      this.alarms.show({
        key: d.key,
        title: d.title,
        body: d.body,
        at: d.when,
        kind: d.taskId ? 'task' : 'event',
        taskId: d.taskId,
        open: d.open,
        snoozeMinutes: this.store.synced.snoozeMinutes,
        color: d.color
      })
      return
    }
    if (!Notification.isSupported()) return
    const n = new Notification({ title: d.title, body: d.body, icon: this.icon, urgency: 'normal', timeoutType: 'default' })
    this.shown.add(n)
    n.on('click', () => {
      this.shown.delete(n)
      this.onClick(d.open)
    })
    n.on('close', () => this.shown.delete(n))
    n.show()
  }

  stop(): void {
    if (this.timer) clearTimeout(this.timer)
  }
}
