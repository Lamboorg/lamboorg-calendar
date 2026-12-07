import { useEffect, useState } from 'react'
import { CalendarDays, LayoutDashboard, ListChecks, Moon, RefreshCw, Settings as SettingsIcon, Sun } from 'lucide-react'
import { bridge, call } from './lib/api'
import { updateSettings, useSettings, useSnapshot } from './lib/state'
import { Tooltip } from './components/Tooltip'
import { LogoMark } from './components/Logo'
import { WindowControls } from './components/WindowControls'
import { Overlays, toast } from './components/ui'
import { ProjectsView } from './views/ProjectsView'
import { TasksView, type Scope } from './views/TasksView'
import { CalendarView } from './views/CalendarView'
import { SettingsView } from './views/SettingsView'

type Section = 'projects' | 'tasks' | 'calendar' | 'settings'

const NAV: { id: Section; label: string; icon: typeof LayoutDashboard; hint: string }[] = [
  { id: 'projects', label: 'Projects', icon: LayoutDashboard, hint: 'Alt+1' },
  { id: 'tasks', label: 'All tasks', icon: ListChecks, hint: 'Alt+2' },
  { id: 'calendar', label: 'Calendar', icon: CalendarDays, hint: 'Alt+3' }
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
      if (e.altKey && !e.ctrlKey && /^[1-4]$/.test(e.key)) {
        e.preventDefault()
        const target = (['projects', 'tasks', 'calendar', 'settings'] as Section[])[Number(e.key) - 1]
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
          {section === 'settings' && <SettingsView />}
        </main>
      </div>
      <Overlays />
    </div>
  )
}
