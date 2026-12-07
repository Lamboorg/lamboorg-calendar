import { useEffect, useMemo, useRef, useState } from 'react'
import { DateTime } from 'luxon'
import {
  AlarmClock,
  ArrowLeft,
  Bell,
  CalendarClock,
  Check,
  CheckCheck,
  Folder,
  Inbox,
  ListChecks,
  Mic,
  MoreHorizontal,
  NotebookText,
  Pause,
  Play,
  Siren,
  Timer,
  Trash2,
  X
} from 'lucide-react'
import type { Task } from '@shared/types'
import type { TaskInput } from '@shared/inputs'
import { cssColor } from '@shared/types'
import { parseTask, schedule } from '@shared/parser'
import { call } from '../lib/api'
import { useSettings, useSnapshot } from '../lib/state'
import { clock, dayLabel, dueLabel, isOverdue, pct } from '../lib/format'
import {
  clockDuration,
  extractProject,
  humanDuration,
  inScope,
  progressOf,
  projectMap,
  REMINDER_OPTIONS,
  runningEntry,
  sections,
  sortedProjects,
  timeOnTask,
  type Scope
} from '../lib/tasks'
import { useNow } from '../lib/hooks'
import { useVoice } from '../lib/voice'
import { confirm, openMenuAt, toast, toastError } from '../components/ui'
import { Tooltip } from '../components/Tooltip'

interface Props {
  scope: Scope
  onBack?: () => void
  focusTask: string | null
  onFocused: () => void
  quickAddTick: number
}

export function TasksView({ scope, onBack, focusTask, onFocused, quickAddTick }: Props) {
  const snap = useSnapshot()
  const settings = useSettings()
  const [selected, setSelected] = useState<string | null>(null)
  const [collapsed, setCollapsed] = useState<Record<string, boolean>>({ done: true })
  const projects = projectMap(snap.projects)
  const project = scope.kind === 'project' ? projects.get(scope.id) : undefined
  const tasks = useMemo(() => snap.tasks.filter((t) => inScope(t, scope)), [snap.tasks, scope])
  const prog = progressOf(tasks)
  const percent = pct(prog.done, prog.total)
  const color = project ? cssColor(project.color) : undefined
  const running = runningEntry(snap.timeEntries)

  useEffect(() => {
    if (!focusTask) return
    setSelected(focusTask)
    onFocused()
  }, [focusTask, onFocused])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const typing = (e.target as HTMLElement).closest('input, textarea, select')
      if (e.key === 'Escape' && selected) setSelected(null)
      if (typing) return
      if (e.key === 'Delete' && selected) {
        void removeTask(selected)
        setSelected(null)
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [selected])

  const title = scope.kind === 'all' ? 'All tasks' : scope.kind === 'inbox' ? 'Inbox' : (project?.name ?? 'Project')
  const icon = scope.kind === 'all' ? <ListChecks size={20} /> : scope.kind === 'inbox' ? <Inbox size={20} /> : <Folder size={20} color={color} />
  const selTask = selected ? snap.tasks.find((t) => t.uuid === selected) : undefined

  return (
    <div className="tasks">
      <div className="tasks__main">
        <div className="tasks__head">
          <div className="tasks__title">
            {onBack && (
              <Tooltip label="Back to projects" side="bottom">
                <button className="icon-btn" onClick={onBack} aria-label="Back">
                  <ArrowLeft size={18} />
                </button>
              </Tooltip>
            )}
            {icon}
            <span className="grow" style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {title}
            </span>
            <button
              className="icon-btn"
              aria-label="More"
              onClick={(e) =>
                openMenuAt(e.currentTarget, [
                  {
                    label: settings.showDone ? 'Hide finished' : 'Show finished',
                    icon: <CheckCheck size={15} />,
                    onSelect: () => void call('app:setSettings', { showDone: !settings.showDone })
                  },
                  {
                    label: 'Clear finished',
                    icon: <Trash2 size={15} />,
                    disabled: prog.done === 0,
                    onSelect: async () => {
                      const n = await call('task:clearDone', scope.kind === 'all' ? null : scope.kind === 'inbox' ? '' : scope.id)
                      toast(`${n} cleared`)
                    }
                  }
                ])
              }
            >
              <MoreHorizontal size={17} />
            </button>
          </div>
          <div className="tasks__progress">
            <div className="progress progress--lg">
              <div className="progress__fill" style={{ width: `${percent}%`, '--fill': color } as React.CSSProperties} />
            </div>
            <span>
              {prog.done}/{prog.total} done · {percent}%
            </span>
            {prog.overdue > 0 && <span className="chip chip--danger">{prog.overdue} overdue</span>}
          </div>
          <QuickAdd scope={scope} focusTick={quickAddTick} />
        </div>
        <div className="scroll">
          <div className="tlist">
            {tasks.length === 0 && (
              <div className="empty">
                <ListChecks size={34} />
                <div>No tasks here yet.</div>
                <div className="muted">Type above, e.g. “dentist friday 3pm”, or hold the red button and talk.</div>
              </div>
            )}
            {sections(tasks, settings.showDone).map((s) => (
              <div key={s.id} className={`tsection tsection--${s.id}`}>
                <button className="tsection__head" onClick={() => setCollapsed((c) => ({ ...c, [s.id]: !c[s.id] }))}>
                  {s.title} <span className="count">{s.tasks.length}</span>
                  {collapsed[s.id] && <span className="muted">· show</span>}
                </button>
                {!collapsed[s.id] &&
                  s.tasks.map((t) => (
                    <TaskRow
                      key={t.uuid}
                      task={t}
                      showProject={scope.kind === 'all'}
                      selected={selected === t.uuid}
                      timing={running?.taskUuid === t.uuid}
                      onSelect={() => setSelected(selected === t.uuid ? null : t.uuid)}
                    />
                  ))}
              </div>
            ))}
          </div>
        </div>
      </div>
      {selTask && <TaskEditor key={selTask.uuid} task={selTask} onClose={() => setSelected(null)} />}
    </div>
  )
}

async function removeTask(uuid: string) {
  try {
    await call('task:delete', uuid)
    toast('Task deleted', 'info', { label: 'Undo', run: () => void call('task:restore', uuid) })
  } catch (e) {
    toastError(e)
  }
}

function QuickAdd({ scope, focusTick }: { scope: Scope; focusTick: number }) {
  const snap = useSnapshot()
  const settings = useSettings()
  const [text, setText] = useState('')
  const ref = useRef<HTMLInputElement>(null)
  const voice = useVoice()
  const projects = sortedProjects(snap.projects)

  useEffect(() => {
    if (focusTick) ref.current?.focus()
  }, [focusTick])

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.target as HTMLElement).closest('input, textarea, select')) return
      if (e.key === 'n' || e.key === '/') {
        e.preventDefault()
        ref.current?.focus()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  const { text: rest, projectId: tagged } = extractProject(text, projects)
  const parsed = rest.trim() ? parseTask(rest) : null
  const targetProject = tagged !== undefined ? tagged : scope.kind === 'project' ? scope.id : null
  const target = targetProject ? snap.projects.find((p) => p.uuid === targetProject) : null

  const add = async (raw: string) => {
    const { text: r, projectId } = extractProject(raw, projects)
    const p = parseTask(r)
    if (!p.title) return
    const s = schedule(p, false)
    try {
      await call('task:add', {
        title: p.title,
        dueUtc: s.dueUtc,
        dueHasTime: s.dueHasTime,
        projectId: projectId !== undefined ? projectId : scope.kind === 'project' ? scope.id : null
      })
      toast(`Added “${p.title}”`, 'success')
    } catch (e) {
      toastError(e)
    }
  }

  const talk = async (down: boolean) => {
    if (down) {
      try {
        await voice.start(/[぀-ヿ一-鿿]/.test(text) ? 'ja' : settings.voiceLang)
      } catch (e) {
        toastError(e)
      }
    } else {
      const said = await voice.stop()
      if (said.trim()) await add(said)
    }
  }

  return (
    <div>
      <div className="quickadd">
        <input
          ref={ref}
          value={text}
          placeholder={`Add a task to ${target?.name ?? (scope.kind === 'project' ? 'this project' : 'Inbox')} — “call mom tomorrow 5pm #uni”`}
          onChange={(e) => setText(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && text.trim()) {
              void add(text)
              setText('')
            }
            if (e.key === 'Escape') {
              setText('')
              ref.current?.blur()
            }
          }}
        />
        <Tooltip label="Hold to talk (English or 日本語)" side="bottom">
          <button
            className={`mic${voice.state === 'listening' ? ' is-live' : ''}`}
            aria-label="Hold to talk"
            onPointerDown={(e) => {
              e.currentTarget.setPointerCapture(e.pointerId)
              void talk(true)
            }}
            onPointerUp={() => void talk(false)}
            onPointerCancel={() => void voice.cancel()}
          >
            <Mic size={18} />
          </button>
        </Tooltip>
      </div>
      {(voice.state !== 'idle' || (parsed && (parsed.date || tagged !== undefined))) && (
        <div className="quickadd__preview" style={{ marginTop: 8 }}>
          {voice.state === 'loading' && <span className="voice-hint">{voice.message || 'Getting speech ready…'}</span>}
          {voice.state === 'listening' && <span className="voice-hint">🎙 {voice.partial || 'Listening… let go to add'}</span>}
          {voice.state === 'idle' && parsed && (
            <>
              {parsed.title && <span className="chip">{parsed.title}</span>}
              {parsed.date && (
                <span className="chip">
                  <CalendarClock size={12} /> {dayLabel(DateTime.fromISO(parsed.date))}
                  {parsed.time ? ` ${parsed.time}` : ''}
                </span>
              )}
              {target && (
                <span className="chip">
                  <span className="dot" style={{ background: cssColor(target.color) }} /> {target.name}
                </span>
              )}
            </>
          )}
        </div>
      )}
    </div>
  )
}

function TaskRow({ task, showProject, selected, timing, onSelect }: { task: Task; showProject: boolean; selected: boolean; timing: boolean; onSelect: () => void }) {
  const snap = useSnapshot()
  const settings = useSettings()
  const now = useNow(timing ? 1000 : 60_000)
  const project = task.projectId ? snap.projects.find((p) => p.uuid === task.projectId) : undefined
  const color = project ? cssColor(project.color) : undefined
  const late = isOverdue(task, now)
  const spent = timeOnTask(snap.timeEntries, task.uuid, now)
  const running = snap.timeEntries.find((e) => e.taskUuid === task.uuid && e.endUtc == null && !e.deleted)

  return (
    <div className={`trow${selected ? ' is-selected' : ''}${task.done ? ' is-done' : ''}${timing ? ' is-timing' : ''}`} onClick={onSelect}>
      <button
        className={`check${task.done ? ' is-on' : ''}`}
        style={{ '--cc': task.urgent && !task.done ? 'var(--danger)' : color } as React.CSSProperties}
        aria-label={task.done ? 'Mark as not done' : 'Mark as done'}
        onClick={(e) => {
          e.stopPropagation()
          void call('task:setDone', task.uuid, !task.done)
        }}
      >
        <Check size={13} strokeWidth={3} />
      </button>
      <div className="trow__body">
        <div className="trow__title">{task.title}</div>
        {(task.dueUtc != null || (showProject && project) || task.notes || task.urgent || spent > 0 || task.remindAtUtc) && (
          <div className="trow__meta">
            {task.urgent && !task.done && (
              <span style={{ color: 'var(--danger)', fontWeight: 650 }}>
                <Siren size={11} /> Urgent
              </span>
            )}
            {task.dueUtc != null && <span className={late ? 'is-late' : ''}>{dueLabel(task, settings.clock24)}</span>}
            {task.remindAtUtc != null && !task.done && task.remindAtUtc > now && <Bell size={11} />}
            {showProject && project && (
              <span>
                <span className="dot" style={{ background: color, width: 7, height: 7 }} />
                {project.name}
              </span>
            )}
            {task.notes && <NotebookText size={11} />}
            {spent > 0 && !running && (
              <span>
                <Timer size={11} /> {humanDuration(spent)}
              </span>
            )}
          </div>
        )}
      </div>
      {running && (
        <span className="timer-pill" title="Time on this task">
          <span className="live" /> {clockDuration(now - running.startUtc)}
        </span>
      )}
      {!task.done && (
        <div className="trow__actions">
          <Tooltip label={running ? 'Stop timer' : 'Start timer'} side="bottom">
            <button
              className="icon-btn"
              onClick={(e) => {
                e.stopPropagation()
                void call(running ? 'timer:stop' : 'timer:start', ...((running ? [] : [task.uuid]) as [string]))
              }}
            >
              {running ? <Pause size={15} /> : <Play size={15} />}
            </button>
          </Tooltip>
        </div>
      )}
    </div>
  )
}

function toLocalInput(ms: number, withTime: boolean) {
  const d = DateTime.fromMillis(ms)
  return withTime ? d.toFormat("yyyy-MM-dd'T'HH:mm") : d.toFormat('yyyy-MM-dd')
}

export function TaskEditor({ task, onClose }: { task: Task; onClose: () => void }) {
  const snap = useSnapshot()
  const settings = useSettings()
  const now = useNow(1000)
  const [title, setTitle] = useState(task.title)
  const [notes, setNotes] = useState(task.notes)
  const projects = sortedProjects(snap.projects).filter((p) => !p.archived || p.uuid === task.projectId)
  const entries = snap.timeEntries.filter((e) => e.taskUuid === task.uuid).sort((a, b) => b.startUtc - a.startUtc)
  const running = entries.find((e) => e.endUtc == null)
  const spent = timeOnTask(snap.timeEntries, task.uuid, now)

  useEffect(() => {
    setTitle(task.title)
    setNotes(task.notes)
  }, [task.uuid]) // eslint-disable-line react-hooks/exhaustive-deps

  const update = (patch: Partial<TaskInput>) => void call('task:update', task.uuid, patch).catch(toastError)

  // Reminder as "minutes before due" when it lines up with one of the options.
  const reminderValue = (() => {
    if (task.remindAtUtc == null) return 'none'
    if (task.dueUtc != null) {
      const m = Math.round((task.dueUtc - task.remindAtUtc) / 60_000)
      if (REMINDER_OPTIONS.some((o) => o.value === m)) return String(m)
    }
    return 'custom'
  })()

  const setDue = (value: string, withTime: boolean) => {
    if (!value) {
      update({ dueUtc: null, dueHasTime: false, remindAtUtc: null })
      return
    }
    const d = withTime ? DateTime.fromISO(value) : DateTime.fromISO(value).set({ hour: 9, minute: 0 })
    if (!d.isValid) return
    const due = d.toMillis()
    const before = task.dueUtc != null && task.remindAtUtc != null ? task.dueUtc - task.remindAtUtc : snap.synced.defaultTaskReminder != null ? snap.synced.defaultTaskReminder * 60_000 : null
    const remind = before != null && due - before > Date.now() ? due - before : null
    update({ dueUtc: due, dueHasTime: withTime, remindAtUtc: remind })
  }

  const saveText = () => {
    if (title.trim() && title !== task.title) update({ title })
    if (notes !== task.notes) update({ notes })
  }

  return (
    <aside className="drawer" onClick={(e) => e.stopPropagation()}>
      <div className="drawer__head">
        <button
          className={`check${task.done ? ' is-on' : ''}`}
          onClick={() => void call('task:setDone', task.uuid, !task.done)}
          aria-label="Done"
        >
          <Check size={13} strokeWidth={3} />
        </button>
        <span className="muted grow" style={{ fontSize: 12 }}>
          {task.done && task.doneAt ? `Done ${dayLabel(DateTime.fromMillis(task.doneAt))}` : 'Task'}
        </span>
        <button className="icon-btn" onClick={onClose} aria-label="Close">
          <X size={16} />
        </button>
      </div>
      <div className="drawer__body">
        <input className="drawer__title" value={title} onChange={(e) => setTitle(e.target.value)} onBlur={saveText} onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()} />

        <button className={`urgent-toggle${task.urgent ? ' is-on' : ''}`} onClick={() => update({ urgent: !task.urgent })}>
          <Siren size={20} className="urgent-toggle__icon" />
          <div className="grow">
            <div className="urgent-toggle__label">Urgent</div>
            <div className="urgent-toggle__desc">The reminder rings as a full-screen alarm. Swipe right to stop, left to snooze.</div>
          </div>
          <span className={`toggle${task.urgent ? ' is-on' : ''}`}>
            <span className="toggle__knob" />
          </span>
        </button>

        <div className="field">
          <label>DUE</label>
          <div className="row">
            <input
              type={task.dueHasTime ? 'datetime-local' : 'date'}
              className="input grow"
              value={task.dueUtc != null ? toLocalInput(task.dueUtc, task.dueHasTime) : ''}
              onChange={(e) => setDue(e.target.value, task.dueHasTime)}
            />
            <button
              className={`chip${task.dueHasTime ? ' is-on' : ''}`}
              disabled={task.dueUtc == null}
              onClick={() => {
                if (task.dueUtc == null) return
                const d = DateTime.fromMillis(task.dueUtc)
                setDue(task.dueHasTime ? d.toFormat('yyyy-MM-dd') : d.toFormat("yyyy-MM-dd'T'HH:mm"), !task.dueHasTime)
              }}
            >
              <AlarmClock size={12} /> Time
            </button>
          </div>
          <div className="row" style={{ flexWrap: 'wrap' }}>
            {[
              ['Today', 0],
              ['Tomorrow', 1],
              ['Next week', 7]
            ].map(([label, days]) => (
              <button
                key={label}
                className="chip"
                onClick={() => {
                  const base = DateTime.local().startOf('day').plus({ days: Number(days) })
                  const t = task.dueHasTime && task.dueUtc != null ? DateTime.fromMillis(task.dueUtc) : null
                  setDue(t ? base.set({ hour: t.hour, minute: t.minute }).toFormat("yyyy-MM-dd'T'HH:mm") : base.toFormat('yyyy-MM-dd'), !!t)
                }}
              >
                {label}
              </button>
            ))}
            {task.dueUtc != null && (
              <button className="chip" onClick={() => setDue('', false)}>
                No date
              </button>
            )}
          </div>
        </div>

        <div className="field">
          <label>REMINDER</label>
          <select
            className="select"
            value={reminderValue}
            disabled={task.dueUtc == null}
            onChange={(e) => {
              const v = e.target.value
              if (v === 'none') update({ remindAtUtc: null })
              else if (task.dueUtc != null && v !== 'custom') update({ remindAtUtc: task.dueUtc - Number(v) * 60_000 })
            }}
          >
            <option value="none">None</option>
            {REMINDER_OPTIONS.filter((o) => o.value != null).map((o) => (
              <option key={o.value} value={String(o.value)}>
                {task.dueHasTime || o.value !== 0 ? o.label : 'Morning (09:00)'}
              </option>
            ))}
            {reminderValue === 'custom' && task.remindAtUtc && <option value="custom">{`${dayLabel(DateTime.fromMillis(task.remindAtUtc))} ${clock(task.remindAtUtc, settings.clock24)}`}</option>}
          </select>
          {task.dueUtc == null && <span className="muted" style={{ fontSize: 12 }}>Set a due date to get a reminder.</span>}
        </div>

        <div className="field">
          <label>PROJECT</label>
          <select className="select" value={task.projectId ?? ''} onChange={(e) => update({ projectId: e.target.value || null })}>
            <option value="">Inbox</option>
            {projects.map((p) => (
              <option key={p.uuid} value={p.uuid}>
                {p.name}
              </option>
            ))}
          </select>
        </div>

        <div className="field">
          <label>NOTES</label>
          <textarea className="input" value={notes} placeholder="Details, links, sub-steps…" onChange={(e) => setNotes(e.target.value)} onBlur={saveText} />
        </div>

        <div className="field">
          <label>TIME SPENT</label>
          <div className="row">
            <span style={{ fontSize: 20, fontWeight: 700, fontVariantNumeric: 'tabular-nums' }}>{spent > 0 ? clockDuration(spent) : '0:00'}</span>
            <span className="spacer" />
            {!task.done && (
              <button className={`btn btn--small${running ? '' : ' btn--primary'}`} onClick={() => void call(running ? 'timer:stop' : 'timer:start', ...((running ? [] : [task.uuid]) as [string]))}>
                {running ? <Pause size={14} /> : <Play size={14} />}
                {running ? 'Stop' : 'Start working'}
              </button>
            )}
          </div>
          {entries.length > 0 && (
            <div className="entries">
              {entries.slice(0, 12).map((e) => (
                <div className="entry" key={e.uuid}>
                  <span className="grow">
                    {dayLabel(DateTime.fromMillis(e.startUtc))} {clock(e.startUtc, settings.clock24)}
                    {e.endUtc ? `–${clock(e.endUtc, settings.clock24)}` : ' · running'}
                  </span>
                  <span>{humanDuration((e.endUtc ?? now) - e.startUtc)}</span>
                  {e.endUtc && (
                    <button className="icon-btn" aria-label="Remove" onClick={() => void call('timer:deleteEntry', e.uuid)}>
                      <X size={13} />
                    </button>
                  )}
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
      <div className="drawer__foot">
        <button
          className="btn btn--danger-ghost"
          onClick={async () => {
            if (await confirm({ title: 'Delete this task?', confirmLabel: 'Delete', danger: true })) {
              onClose()
              await removeTask(task.uuid)
            }
          }}
        >
          <Trash2 size={14} /> Delete
        </button>
        <span className="spacer" />
        <span className="muted" style={{ fontSize: 11.5, alignSelf: 'center' }}>
          Created {dayLabel(DateTime.fromMillis(task.createdAt))}
        </span>
      </div>
    </aside>
  )
}
