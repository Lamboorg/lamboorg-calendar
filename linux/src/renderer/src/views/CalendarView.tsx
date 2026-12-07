import { useEffect, useMemo, useState } from 'react'
import { DateTime } from 'luxon'
import { Bell, CalendarDays, Check, ChevronLeft, ChevronRight, Lock, MapPin, Plus, Repeat, Siren, Trash2 } from 'lucide-react'
import type { CalEvent, EventInstance, Task } from '@shared/types'
import { cssColor } from '@shared/types'
import { describeRule, parseRule } from '@shared/recurrence'
import { call } from '../lib/api'
import { useCalendarVersion, useSettings, useSnapshot } from '../lib/state'
import { clock, dayLabel } from '../lib/format'
import { EVENT_REMINDER_OPTIONS } from '../lib/tasks'
import { confirm, Modal, toast, toastError } from '../components/ui'

type Mode = 'month' | 'agenda'

export function CalendarView({ initialDate, onOpenTask }: { initialDate: string | null; onOpenTask: (id: string) => void }) {
  const snap = useSnapshot()
  const settings = useSettings()
  const version = useCalendarVersion()
  const [mode, setMode] = useState<Mode>('month')
  const [cursor, setCursor] = useState(() => (initialDate ? DateTime.fromISO(initialDate) : DateTime.local()).startOf('month'))
  const [selected, setSelected] = useState(() => (initialDate ? DateTime.fromISO(initialDate) : DateTime.local()).startOf('day'))
  const [instances, setInstances] = useState<EventInstance[]>([])
  const [editing, setEditing] = useState<{ event: CalEvent | null; instance?: EventInstance; day?: DateTime } | null>(null)

  useEffect(() => {
    if (!initialDate) return
    const d = DateTime.fromISO(initialDate)
    setCursor(d.startOf('month'))
    setSelected(d.startOf('day'))
  }, [initialDate])

  const weekStart = settings.weekStart
  const gridStart = cursor.minus({ days: (cursor.weekday - weekStart + 7) % 7 })
  const rangeFrom = mode === 'month' ? gridStart : DateTime.local().startOf('day')
  const rangeTo = mode === 'month' ? gridStart.plus({ days: 42 }) : rangeFrom.plus({ days: 60 })

  useEffect(() => {
    let alive = true
    void call('cal:range', rangeFrom.toMillis(), rangeTo.toMillis()).then((list) => alive && setInstances(list))
    return () => {
      alive = false
    }
  }, [rangeFrom.toMillis(), rangeTo.toMillis(), version]) // eslint-disable-line react-hooks/exhaustive-deps

  const meta = useMemo(() => new Map(snap.eventMeta.map((m) => [m.key, m])), [snap.eventMeta])
  const byDay = useMemo(() => {
    const m = new Map<string, { events: EventInstance[]; tasks: Task[] }>()
    const get = (k: string) => m.get(k) ?? (m.set(k, { events: [], tasks: [] }), m.get(k)!)
    for (const i of instances) {
      // All-day events are stored at UTC midnight; timed ones span local days.
      let d = i.allDay ? DateTime.fromMillis(i.start, { zone: 'utc' }).setZone('local', { keepLocalTime: true }) : DateTime.fromMillis(i.start).startOf('day')
      const end = i.allDay ? DateTime.fromMillis(i.end, { zone: 'utc' }).setZone('local', { keepLocalTime: true }) : DateTime.fromMillis(Math.max(i.start, i.end - 1))
      for (let n = 0; n < 62 && (d < end || n === 0); n++) {
        get(d.toISODate()!).events.push(i)
        d = d.plus({ days: 1 }).startOf('day')
        if (!i.allDay && d > end) break
      }
    }
    for (const t of snap.tasks) if (t.dueUtc != null) get(DateTime.fromMillis(t.dueUtc).toISODate()!).tasks.push(t)
    for (const v of m.values()) v.events.sort((a, b) => Number(b.allDay) - Number(a.allDay) || a.start - b.start)
    return m
  }, [instances, snap.tasks])

  const today = DateTime.local().startOf('day')
  const writable = snap.calendars.filter((c) => c.writable)
  const dow = Array.from({ length: 7 }, (_, i) => gridStart.plus({ days: i }).toFormat('ccc'))
  const sel = byDay.get(selected.toISODate()!) ?? { events: [], tasks: [] }

  const newEvent = (day: DateTime) => setEditing({ event: null, day })

  return (
    <div className="cal">
      <div className="cal__main">
        <div className="cal__bar">
          <button className="icon-btn" onClick={() => setCursor((c) => c.minus({ months: 1 }))} aria-label="Previous">
            <ChevronLeft size={18} />
          </button>
          <button className="icon-btn" onClick={() => setCursor((c) => c.plus({ months: 1 }))} aria-label="Next">
            <ChevronRight size={18} />
          </button>
          <div className="cal__month">{mode === 'month' ? cursor.toFormat('LLLL yyyy') : 'Next 60 days'}</div>
          <button
            className="btn btn--small"
            onClick={() => {
              setCursor(DateTime.local().startOf('month'))
              setSelected(today)
            }}
          >
            Today
          </button>
          <span className="spacer" />
          <div className="segmented">
            <button className={mode === 'month' ? 'is-on' : ''} onClick={() => setMode('month')}>
              Month
            </button>
            <button className={mode === 'agenda' ? 'is-on' : ''} onClick={() => setMode('agenda')}>
              Agenda
            </button>
          </div>
          <button className="btn btn--primary btn--small" onClick={() => newEvent(selected)}>
            <Plus size={14} /> Event
          </button>
        </div>

        {mode === 'month' ? (
          <div className="month">
            <div className="month__dow">
              {dow.map((d) => (
                <div key={d}>{d}</div>
              ))}
            </div>
            <div className="month__grid">
              {Array.from({ length: 42 }, (_, i) => {
                const d = gridStart.plus({ days: i })
                const k = d.toISODate()!
                const items = byDay.get(k)
                const all = [...(items?.events ?? []).map((e) => ({ kind: 'e' as const, e })), ...(items?.tasks ?? []).filter((t) => !t.done || settings.showDone).map((t) => ({ kind: 't' as const, t }))]
                const shown = all.slice(0, 4)
                return (
                  <div
                    key={k}
                    className={`day${d.month !== cursor.month ? ' is-other' : ''}${d.hasSame(today, 'day') ? ' is-today' : ''}${d.hasSame(selected, 'day') ? ' is-selected' : ''}`}
                    onClick={() => setSelected(d)}
                    onDoubleClick={() => newEvent(d)}
                  >
                    <span className="day__num">{d.day}</span>
                    {shown.map((x) =>
                      x.kind === 'e' ? (
                        <div
                          key={x.e.key + k}
                          className={`ev${x.e.allDay ? ' ev--allday' : ''}`}
                          style={{ '--ec': cssColor(x.e.color) } as React.CSSProperties}
                          onDoubleClick={(ev) => {
                            ev.stopPropagation()
                            void openEvent(x.e, setEditing)
                          }}
                        >
                          {meta.get(x.e.uid)?.urgent && <Siren size={10} />}
                          {!x.e.allDay && <span className="ev__time">{clock(x.e.start, settings.clock24)}</span>}
                          <span className="ev__title">{x.e.title || '(no title)'}</span>
                        </div>
                      ) : (
                        <div key={x.t.uuid} className={`ev ev--task${x.t.done ? ' is-done' : ''}`} style={{ '--ec': 'transparent' } as React.CSSProperties}>
                          <Check size={10} />
                          <span className="ev__title">{x.t.title}</span>
                        </div>
                      )
                    )}
                    {all.length > shown.length && <span className="day__more">+{all.length - shown.length} more</span>}
                  </div>
                )
              })}
            </div>
          </div>
        ) : (
          <div className="agenda">
            {Array.from({ length: 60 }, (_, i) => today.plus({ days: i }))
              .filter((d) => {
                const it = byDay.get(d.toISODate()!)
                return it && (it.events.length || it.tasks.some((t) => !t.done))
              })
              .map((d) => {
                const it = byDay.get(d.toISODate()!)!
                return (
                  <div key={d.toISODate()} className="agenda__day">
                    <div className="agenda__date">
                      {dayLabel(d)}
                      <small>{d.toFormat('d LLL yyyy')}</small>
                    </div>
                    <div>
                      {it.events.map((e) => (
                        <EventItem key={e.key} i={e} urgent={!!meta.get(e.uid)?.urgent} onOpen={() => void openEvent(e, setEditing)} />
                      ))}
                      {it.tasks
                        .filter((t) => !t.done)
                        .map((t) => (
                          <TaskItem key={t.uuid} t={t} onOpen={() => onOpenTask(t.uuid)} />
                        ))}
                    </div>
                  </div>
                )
              })}
            {instances.length === 0 && (
              <div className="empty">
                <CalendarDays size={34} />
                Nothing coming up.
              </div>
            )}
          </div>
        )}
      </div>

      <aside className="side">
        <div className="side__head">
          <div className="side__date">{dayLabel(selected)}</div>
          <div className="muted">{selected.toFormat('cccc, d LLLL yyyy')}</div>
        </div>
        <div className="side__body">
          {sel.events.length === 0 && sel.tasks.length === 0 && <div className="muted" style={{ padding: '8px' }}>Nothing on this day.</div>}
          {sel.events.map((e) => (
            <EventItem key={e.key} i={e} urgent={!!meta.get(e.uid)?.urgent} onOpen={() => void openEvent(e, setEditing)} />
          ))}
          {sel.tasks.map((t) => (
            <TaskItem key={t.uuid} t={t} onOpen={() => onOpenTask(t.uuid)} />
          ))}
          <button className="btn btn--small" style={{ marginTop: 10 }} onClick={() => newEvent(selected)}>
            <Plus size={13} /> New event
          </button>
        </div>
        <div className="callist">
          <div className="muted" style={{ fontSize: 11.5, fontWeight: 650, margin: '0 6px 6px' }}>
            CALENDARS
          </div>
          {snap.calendars.length === 0 && <div className="muted" style={{ fontSize: 12, padding: '0 6px' }}>Sign in to Proton or add a calendar link in Settings.</div>}
          {snap.calendars.map((c) => (
            <button key={c.id} className={`callist__row${c.visible ? ' is-on' : ''}`} style={{ '--ec': cssColor(c.color) } as React.CSSProperties} onClick={() => void call('cal:setVisible', c.id, !c.visible)}>
              <span className="callist__box" />
              <span className="grow" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                {c.name}
              </span>
              {!c.writable && <Lock size={11} className="muted" />}
            </button>
          ))}
        </div>
      </aside>

      {editing && (
        <EventEditor
          event={editing.event}
          instance={editing.instance}
          day={editing.day}
          writable={writable}
          onClose={() => setEditing(null)}
        />
      )}
    </div>
  )
}

async function openEvent(i: EventInstance, setEditing: (v: { event: CalEvent | null; instance?: EventInstance }) => void) {
  const e = await call('cal:event', i.eventId)
  if (e) setEditing({ event: e, instance: i })
}

function EventItem({ i, urgent, onOpen }: { i: EventInstance; urgent: boolean; onOpen: () => void }) {
  const settings = useSettings()
  return (
    <button className="item" style={{ '--ec': cssColor(i.color) } as React.CSSProperties} onClick={onOpen}>
      <span className="item__bar" />
      <div className="grow">
        <div className="item__title">
          {urgent && <Siren size={12} color="var(--danger)" />}
          {i.title || '(no title)'}
          {i.recurring && <Repeat size={11} className="muted" />}
        </div>
        <div className="item__meta">
          {i.allDay ? 'All day' : `${clock(i.start, settings.clock24)} – ${clock(i.end, settings.clock24)}`} · {i.calendarName}
          {i.location ? ` · ${i.location}` : ''}
        </div>
      </div>
    </button>
  )
}

function TaskItem({ t, onOpen }: { t: Task; onOpen: () => void }) {
  const settings = useSettings()
  return (
    <button className="item" style={{ '--ec': 'var(--border-strong)' } as React.CSSProperties} onClick={onOpen}>
      <span className="item__bar" />
      <div className="grow">
        <div className="item__title" style={t.done ? { textDecoration: 'line-through', color: 'var(--text-3)' } : undefined}>
          {t.urgent && !t.done && <Siren size={12} color="var(--danger)" />}
          <Check size={12} /> {t.title}
        </div>
        <div className="item__meta">To-do{t.dueHasTime && t.dueUtc ? ` · ${clock(t.dueUtc, settings.clock24)}` : ''}</div>
      </div>
    </button>
  )
}

const toInput = (ms: number, allDay: boolean, zone = 'local') =>
  allDay ? DateTime.fromMillis(ms, { zone: 'utc' }).toFormat('yyyy-MM-dd') : DateTime.fromMillis(ms, { zone }).setZone('local').toFormat("yyyy-MM-dd'T'HH:mm")

function EventEditor({ event, instance, day, writable, onClose }: { event: CalEvent | null; instance?: EventInstance; day?: DateTime; writable: { id: string; name: string; color: number }[]; onClose: () => void }) {
  const snap = useSnapshot()
  const cal = event ? snap.calendars.find((c) => c.id === event.calendarId) : undefined
  const readOnly = !!event && (!cal?.writable || !event.editable)
  const meta = event ? snap.eventMeta.find((m) => m.key === event.uid) : undefined
  const defaultStart = (day ?? DateTime.local()).set({ hour: DateTime.local().hour + 1, minute: 0, second: 0, millisecond: 0 })

  const [title, setTitle] = useState(event?.title ?? '')
  const [calendarId, setCalendarId] = useState(event?.calendarId ?? writable[0]?.id ?? 'local')
  const [allDay, setAllDay] = useState(event?.allDay ?? false)
  const [start, setStart] = useState(event ? toInput(event.startUtc, event.allDay) : defaultStart.toFormat("yyyy-MM-dd'T'HH:mm"))
  const [end, setEnd] = useState(event ? toInput(event.allDay ? event.endUtc - 86_400_000 : event.endUtc, event.allDay) : defaultStart.plus({ hours: 1 }).toFormat("yyyy-MM-dd'T'HH:mm"))
  const [location, setLocation] = useState(event?.location ?? '')
  const [description, setDescription] = useState(event?.description ?? '')
  const [repeat, setRepeat] = useState(event?.rrule ? (parseRule(event.rrule)?.freq ?? 'custom') : 'none')
  // Reminders: our own setting first (works on read-only too), then the event's, then defaults.
  const initialRem = meta?.reminders ?? event?.reminders ?? (event ? null : snap.synced.defaultEventReminder)
  const [reminders, setReminders] = useState<number[] | null>(initialRem)
  const [urgent, setUrgent] = useState(meta?.urgent ?? false)

  const calDefaults = (() => {
    const c = snap.calendars.find((x) => x.id === calendarId)
    return c ? (allDay ? c.defaultFullDay : c.defaultPartDay) : []
  })()
  const effective = reminders ?? calDefaults

  const toggleReminder = (m: number) => {
    const cur = new Set(effective)
    if (cur.has(m)) cur.delete(m)
    else cur.add(m)
    setReminders([...cur].sort((a, b) => a - b))
  }

  const save = async () => {
    try {
      let uid = event?.uid
      if (!readOnly) {
        if (!title.trim()) return
        const s = allDay ? DateTime.fromISO(start, { zone: 'utc' }).startOf('day') : DateTime.fromISO(start)
        let e = allDay ? DateTime.fromISO(end || start, { zone: 'utc' }).startOf('day').plus({ days: 1 }) : DateTime.fromISO(end || start)
        if (!s.isValid) return toastError(new Error('Check the start time'))
        if (!e.isValid || e <= s) e = allDay ? s.plus({ days: 1 }) : s.plus({ hours: 1 })
        const keepRule = event?.rrule && repeat === parseRule(event.rrule)?.freq
        const id = await call('cal:save', {
          id: event?.id,
          calendarId,
          title: title.trim(),
          startUtc: s.toMillis(),
          endUtc: e.toMillis(),
          allDay,
          location,
          description,
          timeZone: allDay ? 'UTC' : Intl.DateTimeFormat().resolvedOptions().timeZone,
          rrule: repeat === 'none' ? null : keepRule ? event!.rrule : repeat === 'custom' ? (event?.rrule ?? null) : `FREQ=${repeat}`,
          reminders: reminders
        })
        uid = (await call('cal:event', id))?.uid ?? uid
      }
      // Urgent (and reminders on read-only events) live in our own synced settings.
      if (uid && (readOnly || urgent !== (meta?.urgent ?? false) || meta?.reminders != null)) {
        await call('cal:setMeta', uid, { urgent, reminders: readOnly || meta?.reminders != null ? reminders : undefined })
      }
      toast(event ? 'Saved' : 'Event added', 'success')
      onClose()
    } catch (e) {
      toastError(e)
    }
  }

  const remove = async () => {
    if (!event) return
    if (instance?.recurring && event.rrule) {
      const only = await confirm({ title: 'Delete only this one?', message: 'Choose OK to skip just this occurrence. Cancel keeps the series.', confirmLabel: 'This one' })
      if (only) {
        await call('cal:deleteOccurrence', event.id, instance.start)
        toast('Deleted')
        onClose()
        return
      }
      if (!(await confirm({ title: 'Delete the whole series?', confirmLabel: 'Delete all', danger: true }))) return
    } else if (!(await confirm({ title: 'Delete this event?', confirmLabel: 'Delete', danger: true }))) return
    await call('cal:delete', event.id).catch(toastError)
    toast('Deleted')
    onClose()
  }

  const rule = event?.rrule ? parseRule(event.rrule) : null

  return (
    <Modal onClose={onClose} wide>
      <h2 className="modal__title">{event ? (readOnly ? 'Event' : 'Edit event') : 'New event'}</h2>
      {readOnly && (
        <p className="modal__message">
          <Lock size={12} /> {cal?.name ?? 'This calendar'} is read-only. You can still set your own reminders and mark it urgent; they sync to your other devices.
        </p>
      )}
      <div className="field">
        <label>TITLE</label>
        <input autoFocus={!readOnly} className="input" value={title} disabled={readOnly} onChange={(e) => setTitle(e.target.value)} placeholder="What's happening?" />
      </div>
      {!readOnly && (
        <div className="grid2">
          <div className="field">
            <label>CALENDAR</label>
            <select className="select" value={calendarId} onChange={(e) => setCalendarId(e.target.value)}>
              {writable.map((c) => (
                <option key={c.id} value={c.id}>
                  {c.name}
                </option>
              ))}
              {!writable.some((c) => c.id.startsWith('local:')) && <option value="local">On this computer</option>}
            </select>
          </div>
          <div className="field">
            <label>REPEAT</label>
            <select className="select" value={repeat} onChange={(e) => setRepeat(e.target.value)}>
              <option value="none">Doesn't repeat</option>
              <option value="DAILY">Daily</option>
              <option value="WEEKLY">Weekly</option>
              <option value="MONTHLY">Monthly</option>
              <option value="YEARLY">Yearly</option>
              {repeat === 'custom' && rule && <option value="custom">{describeRule(rule)}</option>}
            </select>
          </div>
        </div>
      )}
      <div className="row" style={{ marginTop: 14 }}>
        <button className={`chip${allDay ? ' is-on' : ''}`} disabled={readOnly} onClick={() => setAllDay((v) => !v)}>
          All day
        </button>
        {readOnly && rule && (
          <span className="chip">
            <Repeat size={11} /> {describeRule(rule)}
          </span>
        )}
      </div>
      <div className="grid2">
        <div className="field">
          <label>STARTS</label>
          <input type={allDay ? 'date' : 'datetime-local'} className="input" value={allDay ? start.slice(0, 10) : start} disabled={readOnly} onChange={(e) => setStart(e.target.value)} />
        </div>
        <div className="field">
          <label>ENDS</label>
          <input type={allDay ? 'date' : 'datetime-local'} className="input" value={allDay ? end.slice(0, 10) : end} disabled={readOnly} onChange={(e) => setEnd(e.target.value)} />
        </div>
      </div>
      {(!readOnly || location) && (
        <div className="field">
          <label>
            <MapPin size={11} /> LOCATION
          </label>
          <input className="input" value={location} disabled={readOnly} onChange={(e) => setLocation(e.target.value)} />
        </div>
      )}
      <div className="field">
        <label>
          <Bell size={11} /> REMINDERS {reminders == null && calDefaults.length > 0 ? '· calendar default' : ''}
        </label>
        <div className="reminder-chips">
          {EVENT_REMINDER_OPTIONS.map((o) => (
            <button key={o.value} className={`chip${effective.includes(o.value) ? ' is-on' : ''}`} onClick={() => toggleReminder(o.value)}>
              {o.label}
            </button>
          ))}
          <button className={`chip${reminders != null && reminders.length === 0 ? ' is-on' : ''}`} onClick={() => setReminders([])}>
            None
          </button>
        </div>
      </div>
      <button className={`urgent-toggle${urgent ? ' is-on' : ''}`} onClick={() => setUrgent((v) => !v)}>
        <Siren size={20} className="urgent-toggle__icon" />
        <div className="grow">
          <div className="urgent-toggle__label">Urgent</div>
          <div className="urgent-toggle__desc">Reminders ring as a full-screen alarm on this PC and your phone.</div>
        </div>
        <span className={`toggle${urgent ? ' is-on' : ''}`}>
          <span className="toggle__knob" />
        </span>
      </button>
      {(!readOnly || description) && (
        <div className="field">
          <label>NOTES</label>
          <textarea className="input" value={description} disabled={readOnly} onChange={(e) => setDescription(e.target.value)} />
        </div>
      )}
      <div className="modal__actions">
        {event && !readOnly && (
          <button className="btn btn--danger-ghost" onClick={remove} style={{ marginRight: 'auto' }}>
            <Trash2 size={14} /> Delete
          </button>
        )}
        <button className="btn" onClick={onClose}>
          Cancel
        </button>
        <button className="btn btn--primary" onClick={save}>
          {event ? 'Save' : 'Add event'}
        </button>
      </div>
    </Modal>
  )
}
