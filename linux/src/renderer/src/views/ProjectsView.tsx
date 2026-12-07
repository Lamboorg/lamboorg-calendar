import { useMemo, useState } from 'react'
import { Archive, ArchiveRestore, Folder, Inbox, ListChecks, MoreHorizontal, Palette, Pencil, Plus, Trash2 } from 'lucide-react'
import { DateTime } from 'luxon'
import type { Project, Task } from '@shared/types'
import { cssColor, PROJECT_COLORS } from '@shared/types'
import { call } from '../lib/api'
import { useSnapshot } from '../lib/state'
import { pct } from '../lib/format'
import { humanDuration, overlap, progressOf, sortedProjects, type Progress, type Scope } from '../lib/tasks'
import { confirm, Modal, openMenu, openMenuAt, prompt, toast, toastError } from '../components/ui'

/** Home screen on every client: projects with progress bars. */
export function ProjectsView({ onOpen }: { onOpen: (s: Scope) => void }) {
  const snap = useSnapshot()
  const [editing, setEditing] = useState<Project | 'new' | null>(null)
  const [showArchived, setShowArchived] = useState(false)
  const [dragId, setDragId] = useState<string | null>(null)
  const [dropId, setDropId] = useState<string | null>(null)

  const projects = sortedProjects(snap.projects)
  const active = projects.filter((p) => !p.archived)
  const archived = projects.filter((p) => p.archived)
  const byProject = useMemo(() => {
    const m = new Map<string | null, Task[]>()
    for (const t of snap.tasks) {
      const k = t.projectId && snap.projects.some((p) => p.uuid === t.projectId) ? t.projectId : null
      m.set(k, [...(m.get(k) ?? []), t])
    }
    return m
  }, [snap.tasks, snap.projects])

  const all = progressOf(snap.tasks)
  const today = DateTime.local().startOf('day').toMillis()
  const doneToday = snap.tasks.filter((t) => t.done && (t.doneAt ?? 0) >= today).length
  const focusToday = snap.timeEntries.reduce((s, e) => s + overlap(e, today, today + 86_400_000), 0)

  const greeting = (() => {
    const h = DateTime.local().hour
    return h < 5 ? 'Late night' : h < 12 ? 'Good morning' : h < 18 ? 'Good afternoon' : 'Good evening'
  })()

  const projectMenu = (p: Project) => [
    { label: 'Open', icon: <ListChecks size={15} />, onSelect: () => onOpen({ kind: 'project', id: p.uuid }) },
    { label: 'Edit…', icon: <Pencil size={15} />, onSelect: () => setEditing(p) },
    p.archived
      ? { label: 'Unarchive', icon: <ArchiveRestore size={15} />, onSelect: () => void call('project:update', p.uuid, { archived: false }) }
      : { label: 'Archive', icon: <Archive size={15} />, onSelect: () => void call('project:update', p.uuid, { archived: true }) },
    { separator: true as const },
    {
      label: 'Delete…',
      icon: <Trash2 size={15} />,
      danger: true,
      onSelect: async () => {
        const n = (byProject.get(p.uuid) ?? []).length
        const ok = await confirm({
          title: `Delete “${p.name}”?`,
          message: n ? `Its ${n} task${n === 1 ? '' : 's'} move to the Inbox.` : undefined,
          confirmLabel: 'Delete',
          danger: true
        })
        if (ok) {
          await call('project:delete', p.uuid, false)
          toast('Project deleted')
        }
      }
    }
  ]

  const drop = (targetId: string) => {
    if (!dragId || dragId === targetId) return
    const order = active.map((p) => p.uuid).filter((id) => id !== dragId)
    order.splice(order.indexOf(targetId), 0, dragId)
    void call('project:reorder', [...order, ...archived.map((p) => p.uuid)])
  }

  return (
    <div className="scroll">
      <div className="home">
        <div className="home__head">
          <div>
            <div className="home__title">{greeting}</div>
            <div className="home__sub">
              {all.open === 0 ? 'Nothing open. Nice.' : `${all.open} open task${all.open === 1 ? '' : 's'} across ${active.length + 1} lists`}
            </div>
          </div>
          <button className="btn btn--primary" onClick={() => setEditing('new')}>
            <Plus size={15} /> New project
          </button>
        </div>

        <div className="stats-strip">
          <div className={`stat${all.overdue ? ' stat--alert' : ''}`}>
            <div className="stat__value">{all.overdue}</div>
            <div className="stat__label">Overdue</div>
          </div>
          <div className="stat">
            <div className="stat__value">{all.today}</div>
            <div className="stat__label">Due today</div>
          </div>
          <div className="stat">
            <div className="stat__value">{doneToday}</div>
            <div className="stat__label">Done today</div>
          </div>
          <div className="stat">
            <div className="stat__value">{humanDuration(focusToday).replace('< 1 min', '0 min')}</div>
            <div className="stat__label">Focused today</div>
          </div>
        </div>

        <div className="home__section">LISTS</div>
        <div className="cards">
          <Card title="All tasks" icon={<ListChecks size={17} />} progress={all} onClick={() => onOpen({ kind: 'all' })} />
          <Card title="Inbox" icon={<Inbox size={17} />} progress={progressOf(byProject.get(null) ?? [])} onClick={() => onOpen({ kind: 'inbox' })} />
        </div>

        <div className="home__section">PROJECTS</div>
        <div className="cards">
          {active.map((p) => (
            <Card
              key={p.uuid}
              title={p.name}
              color={cssColor(p.color)}
              icon={<Folder size={17} />}
              progress={progressOf(byProject.get(p.uuid) ?? [])}
              onClick={() => onOpen({ kind: 'project', id: p.uuid })}
              onMenu={(e) => openMenu(e, projectMenu(p))}
              onMore={(el) => openMenuAt(el, projectMenu(p))}
              draggable
              isDrop={dropId === p.uuid}
              onDragStart={() => setDragId(p.uuid)}
              onDragOver={() => setDropId(p.uuid)}
              onDragLeave={() => setDropId((d) => (d === p.uuid ? null : d))}
              onDrop={() => {
                drop(p.uuid)
                setDropId(null)
                setDragId(null)
              }}
            />
          ))}
          <button className="pcard pcard--new" onClick={() => setEditing('new')}>
            <Plus size={20} />
            New project
          </button>
        </div>

        {archived.length > 0 && (
          <>
            <div className="home__section">
              ARCHIVED
              <button className="link-btn" onClick={() => setShowArchived((v) => !v)}>
                {showArchived ? 'Hide' : `Show ${archived.length}`}
              </button>
            </div>
            {showArchived && (
              <div className="cards">
                {archived.map((p) => (
                  <Card
                    key={p.uuid}
                    title={p.name}
                    color={cssColor(p.color)}
                    icon={<Archive size={17} />}
                    progress={progressOf(byProject.get(p.uuid) ?? [])}
                    onClick={() => onOpen({ kind: 'project', id: p.uuid })}
                    onMenu={(e) => openMenu(e, projectMenu(p))}
                    onMore={(el) => openMenuAt(el, projectMenu(p))}
                  />
                ))}
              </div>
            )}
          </>
        )}
      </div>
      {editing && <ProjectDialog project={editing === 'new' ? null : editing} onClose={() => setEditing(null)} onCreated={(id) => onOpen({ kind: 'project', id })} />}
    </div>
  )
}

interface CardProps {
  title: string
  icon: React.ReactNode
  progress: Progress
  color?: string
  onClick: () => void
  onMenu?: (e: React.MouseEvent) => void
  onMore?: (el: HTMLElement) => void
  draggable?: boolean
  isDrop?: boolean
  onDragStart?: () => void
  onDragOver?: () => void
  onDragLeave?: () => void
  onDrop?: () => void
}

function Card(p: CardProps) {
  const percent = pct(p.progress.done, p.progress.total)
  return (
    <div
      role="button"
      tabIndex={0}
      className={`pcard${p.isDrop ? ' is-drop' : ''}`}
      style={{ '--pc': p.color } as React.CSSProperties}
      onClick={p.onClick}
      onKeyDown={(e) => e.key === 'Enter' && p.onClick()}
      onContextMenu={p.onMenu}
      draggable={p.draggable}
      onDragStart={(e) => {
        e.dataTransfer.effectAllowed = 'move'
        p.onDragStart?.()
      }}
      onDragOver={(e) => {
        if (!p.onDrop) return
        e.preventDefault()
        p.onDragOver?.()
      }}
      onDragLeave={p.onDragLeave}
      onDrop={(e) => {
        e.preventDefault()
        p.onDrop?.()
      }}
    >
      <div className="pcard__top">
        <span className="pcard__icon">{p.icon}</span>
        <div className="grow">
          <div className="pcard__name">{p.title}</div>
          <div className="pcard__meta">
            {p.progress.total === 0 ? 'No tasks yet' : `${p.progress.done} of ${p.progress.total} done`}
          </div>
        </div>
      </div>
      <div className="pcard__badges">
        {p.progress.overdue > 0 && <span className="chip chip--danger">{p.progress.overdue} overdue</span>}
        {p.progress.today > 0 && <span className="chip">{p.progress.today} today</span>}
        {p.progress.urgent > 0 && <span className="chip chip--urgent">{p.progress.urgent} urgent</span>}
      </div>
      <div className="pcard__foot">
        <div className="pcard__pct">
          <span>{p.progress.open} open</span>
          <span>{percent}%</span>
        </div>
        <div className="progress">
          <div className="progress__fill" style={{ width: `${percent}%`, '--fill': p.color } as React.CSSProperties} />
        </div>
      </div>
      {p.onMore && (
        <button
          className="icon-btn pcard__more"
          aria-label="More"
          onClick={(e) => {
            e.stopPropagation()
            p.onMore!(e.currentTarget)
          }}
        >
          <MoreHorizontal size={16} />
        </button>
      )}
    </div>
  )
}

export function ProjectDialog({ project, onClose, onCreated }: { project: Project | null; onClose: () => void; onCreated?: (id: string) => void }) {
  const snap = useSnapshot()
  const used = new Set(snap.projects.map((p) => p.color))
  const [name, setName] = useState(project?.name ?? '')
  const [color, setColor] = useState(project?.color ?? PROJECT_COLORS.find((c) => !used.has(c)) ?? PROJECT_COLORS[0])
  const save = async () => {
    const n = name.trim()
    if (!n) return
    try {
      if (project) await call('project:update', project.uuid, { name: n, color })
      else {
        const id = await call('project:add', n, color)
        toast('Project created', 'success')
        onCreated?.(id)
      }
      onClose()
    } catch (e) {
      toastError(e)
    }
  }
  return (
    <Modal onClose={onClose}>
      <h2 className="modal__title">{project ? 'Edit project' : 'New project'}</h2>
      <div className="field">
        <label>NAME</label>
        <input autoFocus className="input" value={name} placeholder="e.g. University" onChange={(e) => setName(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && save()} />
      </div>
      <div className="field">
        <label>
          <Palette size={11} /> COLOR
        </label>
        <div className="row" style={{ flexWrap: 'wrap' }}>
          {PROJECT_COLORS.map((c) => (
            <button
              key={c}
              aria-label="Color"
              onClick={() => setColor(c)}
              style={{
                width: 28,
                height: 28,
                borderRadius: 9,
                background: cssColor(c),
                boxShadow: c === color ? `0 0 0 2px var(--surface-raised), 0 0 0 4px ${cssColor(c)}` : 'none'
              }}
            />
          ))}
        </div>
      </div>
      <div className="modal__actions">
        <button className="btn" onClick={onClose}>
          Cancel
        </button>
        <button className="btn btn--primary" onClick={save} disabled={!name.trim()}>
          {project ? 'Save' : 'Create'}
        </button>
      </div>
    </Modal>
  )
}

export async function renameProject(p: Project) {
  const n = await prompt({ title: 'Rename project', initial: p.name })
  if (n) await call('project:update', p.uuid, { name: n })
}
