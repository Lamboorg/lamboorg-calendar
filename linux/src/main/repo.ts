import { randomUUID } from 'node:crypto'
import type { Store } from './store'
import type { CalEvent, Calendar, EventMeta, Project, SyncedSettings, Task, TimeEntry } from '@shared/types'
import { Pending, PROJECT_COLORS } from '@shared/types'
import { newUid } from './proton/calendar'
import type { TaskInput } from '@shared/inputs'

/** Timestamp for an edit: now, but always later than the previous one, so a newer change wins even when another device's clock runs ahead. */
const after = (previous: number): number => Math.max(Date.now(), previous + 1)

/** Task, project and event edits. Every change bumps the timestamps the merge relies on. */

export class Repo {
  constructor(
    private store: Store,
    private onTasksChanged: () => void,
    private onCalendarChanged: (pushToServer: boolean) => void
  ) {}

  private tasksChanged(): void {
    this.store.changed({ tasks: true })
    this.onTasksChanged()
  }

  // ---- tasks ------------------------------------------------------------------

  /** Reminder time for a due date from the synced default ("at due time", "15 min before", none). */
  defaultRemind(dueUtc: number | null): number | null {
    const m = this.store.synced.defaultTaskReminder
    if (dueUtc == null || m == null) return null
    const at = dueUtc - m * 60_000
    return at > Date.now() ? at : null
  }

  addTask(input: TaskInput): Task {
    const now = Date.now()
    const due = input.dueUtc ?? null
    const t: Task = {
      uuid: randomUUID(),
      title: input.title.trim(),
      notes: input.notes ?? '',
      dueUtc: due,
      dueHasTime: input.dueHasTime ?? false,
      remindAtUtc: input.remindAtUtc !== undefined ? input.remindAtUtc : this.defaultRemind(due),
      done: false,
      doneAt: null,
      createdAt: now,
      updatedAt: now,
      doneChangedAt: now,
      deleted: false,
      deletedAt: null,
      projectId: input.projectId && this.store.projects.some((p) => p.uuid === input.projectId && !p.deleted) ? input.projectId : null,
      urgent: input.urgent ?? false
    }
    this.store.tasks.push(t)
    this.tasksChanged()
    return t
  }

  updateTask(uuid: string, patch: Partial<TaskInput>): void {
    const t = this.store.tasks.find((x) => x.uuid === uuid)
    if (!t) return
    if (patch.title !== undefined) t.title = patch.title.trim() || t.title
    if (patch.notes !== undefined) t.notes = patch.notes
    if (patch.dueUtc !== undefined) t.dueUtc = patch.dueUtc
    if (patch.dueHasTime !== undefined) t.dueHasTime = patch.dueHasTime
    if (patch.remindAtUtc !== undefined) t.remindAtUtc = patch.remindAtUtc
    if (patch.projectId !== undefined) t.projectId = patch.projectId
    if (patch.urgent !== undefined) t.urgent = patch.urgent
    t.updatedAt = after(t.updatedAt)
    this.tasksChanged()
  }

  setDone(uuid: string, done: boolean): void {
    const t = this.store.tasks.find((x) => x.uuid === uuid)
    if (!t || t.done === done) return
    const now = Date.now()
    t.done = done
    t.doneAt = done ? now : null
    t.doneChangedAt = after(t.doneChangedAt)
    if (done) this.stopTimer(uuid, false)
    this.tasksChanged()
  }

  deleteTask(uuid: string): void {
    const t = this.store.tasks.find((x) => x.uuid === uuid)
    if (!t) return
    const now = Date.now()
    t.deleted = true
    t.deletedAt = now
    t.updatedAt = after(t.updatedAt)
    this.stopTimer(uuid, false)
    this.tasksChanged()
  }

  restoreTask(uuid: string): void {
    const t = this.store.tasks.find((x) => x.uuid === uuid)
    if (!t) return
    t.deleted = false
    t.deletedAt = null
    t.updatedAt = after(t.updatedAt)
    this.tasksChanged()
  }

  /** Removes finished tasks of a scope (null = all, '' = Inbox). */
  clearDone(projectId: string | null | ''): number {
    const now = Date.now()
    let n = 0
    for (const t of this.store.tasks) {
      if (t.deleted || !t.done) continue
      if (projectId === '' ? t.projectId != null : projectId != null && t.projectId !== projectId) continue
      t.deleted = true
      t.deletedAt = now
      t.updatedAt = now
      n++
    }
    if (n) this.tasksChanged()
    return n
  }

  // ---- timer -------------------------------------------------------------------

  running(): TimeEntry | undefined {
    return this.store.timeEntries.find((e) => e.endUtc == null && !e.deleted)
  }

  /** Starts working on a task; any other running timer stops (one at a time). */
  startTimer(taskUuid: string): void {
    const now = Date.now()
    const cur = this.running()
    if (cur?.taskUuid === taskUuid) return
    if (cur) {
      cur.endUtc = now
      cur.updatedAt = now
    }
    this.store.timeEntries.push({ uuid: randomUUID(), taskUuid, startUtc: now, endUtc: null, updatedAt: now, deleted: false, deletedAt: null })
    this.tasksChanged()
  }

  stopTimer(taskUuid?: string, notify = true): void {
    const cur = this.running()
    if (!cur || (taskUuid && cur.taskUuid !== taskUuid)) return
    const now = Date.now()
    cur.endUtc = now
    cur.updatedAt = now
    // Under 20 seconds is a misclick, not work.
    if (now - cur.startUtc < 20_000) {
      cur.deleted = true
      cur.deletedAt = now
    }
    if (notify) this.tasksChanged()
  }

  deleteEntry(uuid: string): void {
    const e = this.store.timeEntries.find((x) => x.uuid === uuid)
    if (!e) return
    const now = Date.now()
    e.deleted = true
    e.deletedAt = now
    e.updatedAt = now
    this.tasksChanged()
  }

  // ---- synced settings + event reminders ----------------------------------------

  updateSynced(patch: Partial<Omit<SyncedSettings, 'updatedAt'>>): SyncedSettings {
    this.store.synced = { ...this.store.synced, ...patch, updatedAt: Date.now() }
    this.tasksChanged()
    return this.store.synced
  }

  /** Our own reminder/urgent settings for an event (any calendar, read-only included). */
  setEventMeta(uid: string, patch: { reminders?: number[] | null; urgent?: boolean }): void {
    let m: EventMeta | undefined = this.store.metaFor(uid)
    if (!m) {
      m = { key: uid, reminders: null, urgent: false, updatedAt: 0 }
      this.store.eventMeta.push(m)
    }
    if (patch.reminders !== undefined) m.reminders = patch.reminders ? [...new Set(patch.reminders)].sort((a, b) => a - b) : null
    if (patch.urgent !== undefined) m.urgent = patch.urgent
    m.updatedAt = Date.now()
    this.store.changed({ calendar: true })
    this.onTasksChanged()
  }

  // ---- projects ---------------------------------------------------------------

  addProject(name: string, color?: number): Project {
    const now = Date.now()
    const used = new Set(this.store.projects.filter((p) => !p.deleted).map((p) => p.color))
    const p: Project = {
      uuid: randomUUID(),
      name: name.trim() || 'Project',
      color: color ?? PROJECT_COLORS.find((c) => !used.has(c)) ?? PROJECT_COLORS[this.store.projects.length % PROJECT_COLORS.length],
      createdAt: now,
      updatedAt: now,
      sortOrder: now,
      archived: false,
      deleted: false,
      deletedAt: null
    }
    this.store.projects.push(p)
    this.tasksChanged()
    return p
  }

  updateProject(uuid: string, patch: { name?: string; color?: number; archived?: boolean; sortOrder?: number }): void {
    const p = this.store.projects.find((x) => x.uuid === uuid)
    if (!p) return
    if (patch.name !== undefined) p.name = patch.name.trim() || p.name
    if (patch.color !== undefined) p.color = patch.color | 0
    if (patch.archived !== undefined) p.archived = patch.archived
    if (patch.sortOrder !== undefined) p.sortOrder = patch.sortOrder
    p.updatedAt = Date.now()
    this.tasksChanged()
  }

  /** Projects are ordered by sortOrder; this rewrites it for the given order. */
  reorderProjects(order: string[]): void {
    const now = Date.now()
    order.forEach((uuid, i) => {
      const p = this.store.projects.find((x) => x.uuid === uuid)
      if (p && p.sortOrder !== i) {
        p.sortOrder = i
        p.updatedAt = now
      }
    })
    this.tasksChanged()
  }

  /** Deletes the project; its tasks move to the Inbox (same as Android). */
  deleteProject(uuid: string, deleteTasks = false): void {
    const p = this.store.projects.find((x) => x.uuid === uuid)
    if (!p) return
    const now = Date.now()
    p.deleted = true
    p.deletedAt = now
    p.updatedAt = now
    for (const t of this.store.tasks) {
      if (t.projectId !== uuid || t.deleted) continue
      if (deleteTasks) {
        t.deleted = true
        t.deletedAt = now
      } else t.projectId = null
      t.updatedAt = now
    }
    this.tasksChanged()
  }

  // ---- events -----------------------------------------------------------------

  localCalendar(): Calendar {
    let c = this.store.calendars.find((x) => x.source === 'local')
    if (!c) {
      c = {
        id: 'local:' + randomUUID(),
        source: 'local',
        remoteId: null,
        name: 'On this computer',
        color: 0xff7c5cff | 0,
        visible: true,
        writable: true,
        memberId: null,
        addressId: null,
        defaultPartDay: [15],
        defaultFullDay: [-540],
        sortOrder: 100
      }
      this.store.calendars.push(c)
    }
    return c
  }

  saveEvent(input: Partial<CalEvent> & { calendarId: string; title: string; startUtc: number; endUtc: number; allDay: boolean }): CalEvent {
    const cal = this.store.calendars.find((c) => c.id === input.calendarId)
    if (!cal || !cal.writable) throw new Error('This calendar is read-only')
    const now = Date.now()
    const existing = input.id ? this.store.events.find((e) => e.id === input.id) : undefined
    const remote = cal.source === 'proton'
    let e: CalEvent
    if (existing && existing.calendarId === input.calendarId) {
      e = existing
      Object.assign(e, {
        title: input.title,
        location: input.location ?? e.location,
        description: input.description ?? e.description,
        allDay: input.allDay,
        startUtc: input.startUtc,
        endUtc: input.endUtc,
        timeZone: input.allDay ? 'UTC' : (input.timeZone ?? e.timeZone),
        rrule: input.rrule !== undefined ? input.rrule : e.rrule,
        reminders: input.reminders !== undefined ? input.reminders : e.reminders,
        sequence: e.sequence + 1,
        updatedAt: now,
        pending: remote ? (e.pending === Pending.CREATE ? Pending.CREATE : Pending.UPDATE) : Pending.NONE
      })
    } else {
      if (existing) this.deleteEvent(existing.id) // moved to another calendar
      e = {
        id: randomUUID(),
        calendarId: cal.id,
        remoteId: null,
        uid: newUid(),
        title: input.title,
        location: input.location ?? '',
        description: input.description ?? '',
        allDay: input.allDay,
        startUtc: input.startUtc,
        endUtc: input.endUtc,
        timeZone: input.allDay ? 'UTC' : (input.timeZone ?? Intl.DateTimeFormat().resolvedOptions().timeZone),
        rrule: input.rrule ?? null,
        exdates: [],
        recurrenceId: null,
        reminders: input.reminders !== undefined ? input.reminders : this.store.synced.defaultEventReminder,
        status: 'CONFIRMED',
        sequence: 0,
        createdUtc: now,
        color: null,
        pending: remote ? Pending.CREATE : Pending.NONE,
        updatedAt: now,
        remoteModifyTime: 0,
        sharedKeyPacket: null,
        calendarKeyPacket: null,
        rawSharedSigned: null,
        rawSharedEncrypted: null,
        rawCalendarSigned: null,
        rawCalendarEncrypted: null,
        editable: true
      }
      this.store.events.push(e)
    }
    this.store.changed({ calendar: true })
    this.onCalendarChanged(remote)
    return e
  }

  deleteEvent(id: string): void {
    const i = this.store.events.findIndex((e) => e.id === id)
    if (i < 0) return
    const e = this.store.events[i]
    const cal = this.store.calendars.find((c) => c.id === e.calendarId)
    if (cal && !cal.writable) throw new Error('This calendar is read-only')
    const remote = cal?.source === 'proton' && e.remoteId != null
    if (remote) {
      e.pending = Pending.DELETE
      e.updatedAt = Date.now()
    } else this.store.events.splice(i, 1)
    this.store.changed({ calendar: true })
    this.onCalendarChanged(remote)
  }

  /** Skips one occurrence of a recurring event. */
  deleteOccurrence(id: string, occurrenceStart: number): void {
    const e = this.store.events.find((x) => x.id === id)
    if (!e) return
    if (!e.exdates.includes(occurrenceStart)) e.exdates.push(occurrenceStart)
    e.sequence++
    e.updatedAt = Date.now()
    const cal = this.store.calendars.find((c) => c.id === e.calendarId)
    const remote = cal?.source === 'proton'
    if (remote && e.pending === Pending.NONE) e.pending = Pending.UPDATE
    this.store.changed({ calendar: true })
    this.onCalendarChanged(!!remote)
  }

  setCalendarVisible(id: string, visible: boolean): void {
    const c = this.store.calendars.find((x) => x.id === id)
    if (!c) return
    c.visible = visible
    this.store.changed({ calendar: true })
  }
}
