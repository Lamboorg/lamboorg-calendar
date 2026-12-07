import { Notification } from 'electron'
import { DateTime } from 'luxon'
import type { Store } from './store'
import { expandRange, startMoment } from '@shared/instances'
import type { Calendar } from '@shared/types'

interface Due {
  key: string
  at: number
  title: string
  body: string
  open: { kind: 'task'; id: string } | { kind: 'event'; date: string }
}

/** Desktop notifications for task reminders and event alerts. */
export class Reminders {
  private timer: NodeJS.Timeout | null = null
  /** Keeps shown notifications alive so their click handler still works later. */
  private shown = new Set<Notification>()

  constructor(
    private store: Store,
    private icon: string,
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
      out.push({ key: `task:${t.uuid}:${t.remindAtUtc}`, at: t.remindAtUtc, title: t.title, body: [due, project?.name].filter(Boolean).join(' · ') || 'To-do', open: { kind: 'task', id: t.uuid } })
    }
    const cals = new Map<string, Calendar>(s.calendars.map((c) => [c.id, c]))
    const events = new Map(s.events.map((e) => [e.id, e]))
    for (const i of expandRange(s.events, cals, now - 3_600_000, now + 8 * 86_400_000, now - 3_600_000 - 86_400_000, now + 9 * 86_400_000)) {
      const e = events.get(i.eventId)
      const cal = cals.get(i.calendarId)
      if (!e || !cal) continue
      const mins = e.reminders ?? (e.allDay ? cal.defaultFullDay : cal.defaultPartDay)
      const start = startMoment(i)
      for (const m of new Set(mins)) {
        const when = start - m * 60_000
        const label = i.allDay ? 'All day' : `${fmt(i.start)}–${fmt(i.end)}`
        out.push({
          key: `event:${i.key}:${m}`,
          at: when,
          title: i.title || '(no title)',
          body: [label, i.location].filter(Boolean).join(' · '),
          open: { kind: 'event', date: DateTime.fromMillis(i.allDay ? start : i.start).toISODate()! }
        })
      }
    }
    return out
  }

  reschedule(): void {
    if (this.timer) clearTimeout(this.timer)
    this.timer = null
    if (!this.store.settings.notifications) return
    const now = Date.now()
    const fired = this.store.meta.fired
    const list = this.upcoming(now).filter((d) => !fired[d.key])
    // Show what's due (missed by under an hour, e.g. after the laptop slept).
    let any = false
    for (const d of list) {
      if (d.at <= now + 500 && d.at > now - 3_600_000) {
        this.show(d)
        fired[d.key] = now
        any = true
      } else if (d.at <= now - 3_600_000) fired[d.key] = now
    }
    if (any) this.store.save()
    const next = list.filter((d) => d.at > now + 500).reduce((m, d) => Math.min(m, d.at), Infinity)
    const wait = Math.min(next === Infinity ? 3_600_000 : next - now, 3_600_000)
    this.timer = setTimeout(() => this.reschedule(), Math.max(1000, wait))
  }

  private show(d: Due): void {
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
