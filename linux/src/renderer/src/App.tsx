import { useEffect, useState } from 'react'
import { BarChart3, CalendarDays, LayoutDashboard, ListChecks, Moon, Pause, RefreshCw, Settings as SettingsIcon, Sun } from 'lucide-react'
import { bridge, call } from './lib/api'
import { updateSettings, useSettings, useSnapshot } from './lib/state'
import { Tooltip } from './components/Tooltip'
import { LogoMark } from './components/Logo'
import { WindowControls } from './components/WindowControls'
import { Overlays, toast } from './components/ui'
import { ProjectsView } from './views/ProjectsView'
import { TasksView } from './views/TasksView'
import type { Scope } from './lib/tasks'
import { CalendarView } from './views/CalendarView'
import { SettingsView } from './views/SettingsView'
import { StatsView } from './views/StatsView'
import { clockDuration, runningEntry } from './lib/tasks'
import { useNow } from './lib/hooks'

type Section = 'projects' | 'tasks' | 'calendar' | 'stats' | 'settings'

const NAV: { id: Section; label: string; icon: typeof LayoutDashboard; hint: string }[] = [
  { id: 'projects', label: 'Projects', icon: LayoutDashboard, hint: 'Alt+1' },
  { id: 'tasks', label: 'All tasks', icon: ListChecks, hint: 'Alt+2' },
  { id: 'calendar', label: 'Calendar', icon: CalendarDays, hint: 'Alt+3' },
  { id: 'stats', label: 'Stats', icon: BarChart3, hint: 'Alt+4' }
]

export function App() {
  const settings = useSettings()
  const snap = useSnapshot()
  // Projects is the home screen on every client.
  const [section, setSection] = useState<Section>('projects')
  const [scope, setScope] = useState<Scope | null>(null)
  const [focusTask, setFocusTask] = useState<string | null>(null)
  const [calendarDate, setCalendarDate] = useState<string | null>(null)
  const [quickAddTick, setQuickAddTick] = useState(0)

  useEffect(() => {
    document.documentElement.dataset.theme = settings.theme
  }, [settings.theme])

  useEffect(
    () =>
      bridge.on('open', (target) => {
        if (target.kind === 'task') {
          setSection('tasks')
          setScope({ kind: 'all' })
          setFocusTask(target.id)
        } else if (target.kind === 'event') {
          setSection('calendar')
          setCalendarDate(target.date)
        } else {
          setSection('tasks')
          setScope((s) => s ?? { kind: 'all' })
          setQuickAddTick((n) => n + 1)
        }
      }),
    []
  )

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.altKey && !e.ctrlKey && /^[1-5]$/.test(e.key)) {
        e.preventDefault()
        const target = (['projects', 'tasks', 'calendar', 'stats', 'settings'] as Section[])[Number(e.key) - 1]
        go(target)
      }
      if (e.ctrlKey && e.key === ',') {
        e.preventDefault()
        setSection('settings')
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  const go = (s: Section) => {
    setSection(s)
    if (s === 'tasks') setScope({ kind: 'all' })
    if (s === 'projects') setScope(null)
  }

  const openScope = (sc: Scope) => {
    setScope(sc)
    setSection('tasks')
  }

  const syncing = snap.calendarSync.running || snap.taskSync.running
  const syncError = snap.calendarSync.error || snap.taskSync.error
  const nextTheme = settings.theme === 'dark' ? 'light' : 'dark'
  const activeNav = section === 'tasks' && scope?.kind !== 'all' ? 'projects' : section
  const activeIndex = NAV.findIndex((n) => n.id === activeNav)

  return (
    <div className="app">
      <header className="titlebar">
        <div className="titlebar__brand">
          <LogoMark size={20} className="titlebar__logo" />
        </div>
        <div className="titlebar__title">Lamboorg Calendar</div>
        <div className="titlebar__drag" />
        <RunningTimer
          onOpen={(id) => {
            setFocusTask(id)
            setScope({ kind: 'all' })
            setSection('tasks')
          }}
        />
        <Tooltip label={syncError ? 'Sync problem — see Settings' : syncing ? 'Syncing…' : 'Sync now'} side="bottom">
          <button
            className={`icon-btn titlebar__sync${syncing ? ' is-spinning' : ''}${syncError ? ' is-error' : ''}`}
            onClick={() => {
              void call('cal:sync')
              if (!snap.account && !snap.taskSync.hasPassphrase) toast('Nothing to sync yet. Set it up in Settings.')
            }}
          >
            <RefreshCw size={15} />
          </button>
        </Tooltip>
        <WindowControls />
      </header>
      <div className="body">
        <nav className="sidebar" aria-label="Sections">
          <div className="sidebar__nav" style={{ '--active': activeIndex } as React.CSSProperties}>
            {activeIndex >= 0 && <span className="sidebar__indicator" key={activeIndex} />}
            {NAV.map(({ id, label, icon: Icon, hint }) => (
              <Tooltip key={id} label={label} hint={hint}>
                <button className={`navbtn${activeNav === id ? ' is-active' : ''}`} onClick={() => go(id)}>
                  <Icon size={19} strokeWidth={1.8} />
                </button>
              </Tooltip>
            ))}
          </div>
          <div className="sidebar__bottom">
            <Tooltip label={`Switch to ${nextTheme}`}>
              <button className="navbtn navbtn--quiet" onClick={() => void updateSettings({ theme: nextTheme })}>
                {settings.theme === 'dark' ? <Sun size={18} strokeWidth={1.8} /> : <Moon size={18} strokeWidth={1.8} />}
              </button>
            </Tooltip>
            <Tooltip label="Settings" hint="Ctrl+,">
              <button className={`navbtn${section === 'settings' ? ' is-active' : ''}`} onClick={() => go('settings')}>
                <SettingsIcon size={19} strokeWidth={1.8} />
              </button>
            </Tooltip>
          </div>
        </nav>
        <main className="page">
          {section === 'projects' && <ProjectsView onOpen={openScope} />}
          {section === 'tasks' && (
            <TasksView
              scope={scope ?? { kind: 'all' }}
              onBack={scope && scope.kind !== 'all' ? () => go('projects') : undefined}
              focusTask={focusTask}
              onFocused={() => setFocusTask(null)}
              quickAddTick={quickAddTick}
            />
          )}
          {section === 'calendar' && <CalendarView initialDate={calendarDate} onOpenTask={(id) => { setFocusTask(id); setScope({ kind: 'all' }); setSection('tasks') }} />}
          {section === 'stats' && <StatsView />}
          {section === 'settings' && <SettingsView />}
        </main>
      </div>
      <Overlays />
    </div>
  )
}

/** The task you're working on, always visible in the title bar. */
function RunningTimer({ onOpen }: { onOpen: (taskId: string) => void }) {
  const snap = useSnapshot()
  const now = useNow(1000)
  const e = runningEntry(snap.timeEntries)
  if (!e) return null
  const task = snap.tasks.find((t) => t.uuid === e.taskUuid)
  return (
    <div className="titlebar__timer row">
      <span className="timer-pill" onClick={() => onOpen(e.taskUuid)} title="Working on">
        <span className="live" />
        <span className="t">{task?.title ?? 'Task'}</span>
        {clockDuration(now - e.startUtc)}
      </span>
      <Tooltip label="Stop timer" side="bottom">
        <button className="icon-btn" onClick={() => void call('timer:stop')}>
          <Pause size={14} />
        </button>
      </Tooltip>
    </div>
  )
}
