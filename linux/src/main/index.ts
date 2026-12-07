import { app, BrowserWindow, dialog, ipcMain, powerMonitor, session, shell } from 'electron'
import type { Api, Channel, Events } from '@shared/bridge'
import type { Settings, SignInStep, Snapshot } from '@shared/types'
import { expandRange } from '@shared/instances'
import { Secrets, Store } from './store'
import { ProtonApi, type ProtonSession, type SessionStore } from './proton/api'
import { Keyring } from './proton/keyring'
import { ProtonLogin, type Step } from './proton/login'
import { ProtonCalendarService } from './proton/calendar'
import { ProtonCalendarSync } from './calendar/protonSync'
import { IcsCalendars } from './calendar/ics'
import { TaskSync } from './sync/taskSync'
import { Reminders } from './reminders'
import { Updater } from './updater'
import { Repo } from './repo'
import { Alarms } from './alarm'
import { loadModel } from './voice'
import { appIcon, AppTray, createMainWindow, openVerificationWindow, setAutostart } from './window'

if (!app.requestSingleInstanceLock()) {
  app.quit()
  process.exit(0)
}

let win: BrowserWindow | null = null
let tray: AppTray | null = null
let quitting = false
let makeWindow: ((startHidden: boolean) => BrowserWindow) | null = null
const hidden = process.argv.includes('--hidden')

function send<K extends keyof Events>(event: K, payload: Events[K]): void {
  if (win && !win.isDestroyed()) win.webContents.send(event, payload)
}

function showWindow(): void {
  if ((!win || win.isDestroyed()) && makeWindow) win = makeWindow(false)
  if (!win) return
  if (win.isMinimized()) win.restore()
  win.show()
  win.focus()
}

function quit(): void {
  quitting = true
  app.quit()
}

app.on('second-instance', (_e, argv) => {
  showWindow()
  if (argv.includes('--new-task')) send('open', { kind: 'quickAdd' })
})

void app.whenReady().then(() => {
  // Microphone only for our own window (hold-to-talk); nothing else is granted.
  session.defaultSession.setPermissionRequestHandler((wc, permission, cb) => cb(permission === 'media' && !!win && wc === win.webContents))
  session.defaultSession.setPermissionCheckHandler((wc, permission) => permission === 'media' && !!win && wc === win.webContents)

  const store = new Store()
  const secrets = new Secrets()

  const sessions: SessionStore = {
    get(): ProtonSession | null {
      const raw = secrets.get('proton_session')
      if (!raw) return null
      try {
        return JSON.parse(raw) as ProtonSession
      } catch {
        return null
      }
    },
    set(s: ProtonSession | null) {
      secrets.set('proton_session', s ? JSON.stringify(s) : null)
    }
  }

  const api = new ProtonApi(sessions)
  const keyring = new Keyring(api, sessions)
  const login = new ProtonLogin(api, sessions)
  const proton = new ProtonCalendarService(api, keyring, `-//Lamboorg//Lamboorg Calendar Linux ${app.getVersion()}//EN`)
  const ics = new IcsCalendars(store, secrets)

  let snapshotTimer: NodeJS.Timeout | null = null
  const pushSnapshot = () => {
    if (snapshotTimer) return
    snapshotTimer = setTimeout(() => {
      snapshotTimer = null
      send('snapshot', snapshot())
    }, 30)
  }

  const calSync = new ProtonCalendarSync(store, sessions, proton, pushSnapshot)
  const taskSync = new TaskSync(store, secrets, api, keyring, pushSnapshot)
  let repoRef: Repo | null = null
  const alarms = new Alarms(appIcon, (info, action, minutes) => {
    if (action === 'snooze') reminders.snooze(info, true, minutes)
    else if (action === 'done' && info.taskId) repoRef?.setDone(info.taskId, true)
  })
  const reminders = new Reminders(store, appIcon, alarms, (target) => {
    showWindow()
    send('open', target)
  })
  const updater = new Updater((s) => send('update', s))

  let calTimer: NodeJS.Timeout | null = null
  const requestCalendarSync = (delay = 2000) => {
    if (calTimer) clearTimeout(calTimer)
    calTimer = setTimeout(() => void calSync.syncNow(), delay)
  }

  const repo = new Repo(
    store,
    () => taskSync.requestSync(),
    (push) => push && requestCalendarSync()
  )
  repoRef = repo

  // ---- sign-in ----------------------------------------------------------------

  let signIn: SignInStep = { kind: 'idle' }
  let credentials: { email: string; password: string } | null = null
  let verifyUrl: string | null = null
  let verifyWin: BrowserWindow | null = null

  const setSignIn = (s: SignInStep) => {
    signIn = s
    pushSnapshot()
  }

  const afterSignIn = () => {
    credentials = null
    verifyUrl = null
    proton.clear()
    setSignIn({ kind: 'idle' })
    void calSync.syncNow()
    if (store.settings.taskSync.method === 'proton_drive') taskSync.requestSync(500)
  }

  const openVerification = () => {
    if (!verifyUrl) return
    if (verifyWin && !verifyWin.isDestroyed()) {
      verifyWin.focus()
      return
    }
    verifyWin = openVerificationWindow(win, verifyUrl)
    verifyWin.on('closed', () => {
      verifyWin = null
    })
  }

  const handleStep = (step: Step) => {
    switch (step.kind) {
      case 'done':
        return afterSignIn()
      case 'verification':
        verifyUrl = step.url
        setSignIn({ kind: 'verification', url: step.url })
        return openVerification()
      case 'twoFactor':
        return setSignIn({ kind: 'twoFactor' })
      case 'mailboxPassword':
        return setSignIn({ kind: 'mailboxPassword' })
    }
  }

  const runStep = async (f: () => Promise<Step>) => {
    setSignIn({ kind: 'working' })
    try {
      handleStep(await f())
    } catch (e) {
      setSignIn({ kind: 'failed', message: (e as Error).message })
    }
  }

  ipcMain.on('hv:token', (e, token: string, type: string) => {
    if (!verifyWin || e.sender !== verifyWin.webContents || !credentials) return
    verifyWin.close()
    const c = credentials
    void runStep(() => login.withVerification(token, type, c.email, c.password))
  })

  // ---- snapshot ---------------------------------------------------------------

  function snapshot(): Snapshot {
    const s = sessions.get()
    return {
      tasks: store.tasks.filter((t) => !t.deleted),
      projects: store.projects.filter((p) => !p.deleted),
      timeEntries: store.timeEntries.filter((e) => !e.deleted),
      eventMeta: store.eventMeta,
      synced: store.synced,
      calendars: [...store.calendars].sort((a, b) => a.sortOrder - b.sortOrder),
      account: s ? { email: s.email ?? '' } : null,
      calendarSync: { running: calSync.running, lastSync: store.meta.calendarLastSync, error: store.meta.calendarError },
      taskSync: taskSync.status(),
      signIn,
      icsLinks: ics.links(),
      version: app.getVersion()
    }
  }

  store.onChange((what) => {
    pushSnapshot()
    if (what.calendar) send('calendarChanged', null)
    if (what.tasks || what.calendar || what.settings) reminders.reschedule()
    if (what.settings) send('settings', store.settings)
  })

  // ---- IPC ----------------------------------------------------------------------

  const handlers: { [K in Channel]: (...args: Parameters<Api[K]>) => ReturnType<Api[K]> | Promise<ReturnType<Api[K]>> } = {
    'app:snapshot': () => snapshot(),
    'app:settings': () => store.settings,
    'app:setSettings': (patch) => {
      const before = store.settings
      const next = store.updateSettings(patch)
      if (patch.autostart !== undefined) void setAutostart(next.autostart)
      if (patch.autoUpdate !== undefined) updater.startAuto(next.autoUpdate)
      if (patch.taskSync) {
        if (before.taskSync.lan !== next.taskSync.lan) taskSync.restartLan()
        if (before.taskSync.method !== next.taskSync.method || before.taskSync.url !== next.taskSync.url) taskSync.requestSync(800)
      }
      pushSnapshot()
      return next
    },
    'app:openExternal': (url) => {
      if (/^https:\/\//.test(url)) void shell.openExternal(url)
    },
    'app:pickFile': async (save) => {
      const opts = { title: 'Sync file', defaultPath: 'lamboorg-tasks.lmb', filters: [{ name: 'Lamboorg sync file', extensions: ['lmb'] }] }
      if (save) {
        const r = win ? await dialog.showSaveDialog(win, opts) : await dialog.showSaveDialog(opts)
        return r.canceled ? null : (r.filePath ?? null)
      }
      const r = win ? await dialog.showOpenDialog(win, { ...opts, properties: ['openFile'] }) : await dialog.showOpenDialog({ ...opts, properties: ['openFile'] })
      return r.canceled ? null : (r.filePaths[0] ?? null)
    },

    'task:add': (input) => repo.addTask(input).uuid,
    'task:update': (uuid, patch) => repo.updateTask(uuid, patch),
    'task:setDone': (uuid, done) => repo.setDone(uuid, done),
    'task:delete': (uuid) => repo.deleteTask(uuid),
    'task:restore': (uuid) => repo.restoreTask(uuid),
    'task:clearDone': (projectId) => repo.clearDone(projectId),
    'timer:start': (uuid) => repo.startTimer(uuid),
    'timer:stop': () => repo.stopTimer(),
    'timer:deleteEntry': (uuid) => repo.deleteEntry(uuid),
    'synced:update': (patch) => repo.updateSynced(patch),
    'cal:setMeta': (uid, patch) => repo.setEventMeta(uid, patch),
    'voice:model': (lang) => loadModel(lang, (text) => send('voiceProgress', text)),
    'alarm:test': () =>
      alarms.show({
        key: 'test:' + Date.now(),
        title: 'Urgent reminder test',
        body: 'Swipe right to turn it off, left to snooze',
        at: Date.now(),
        kind: 'task',
        taskId: null,
        open: { kind: 'quickAdd' } as never,
        snoozeMinutes: store.synced.snoozeMinutes,
        color: '#e11d2e'
      }),

    'project:add': (name, color) => repo.addProject(name, color).uuid,
    'project:update': (uuid, patch) => repo.updateProject(uuid, patch),
    'project:delete': (uuid, deleteTasks) => repo.deleteProject(uuid, deleteTasks),
    'project:reorder': (order) => repo.reorderProjects(order),

    'cal:range': (from, to) => expandRange(store.events.filter((e) => e.pending !== 3), new Map(store.calendars.map((c) => [c.id, c])), from, to, from - 86_400_000, to + 86_400_000),
    'cal:event': (id) => store.events.find((e) => e.id === id) ?? null,
    'cal:save': (e) => {
      const cal = store.calendars.find((c) => c.id === e.calendarId) ?? (e.calendarId === 'local' ? repo.localCalendar() : null)
      if (!cal) throw new Error('Pick a calendar')
      return repo.saveEvent({ ...e, calendarId: cal.id }).id
    },
    'cal:delete': (id) => repo.deleteEvent(id),
    'cal:deleteOccurrence': (id, start) => repo.deleteOccurrence(id, start),
    'cal:setVisible': (id, visible) => repo.setCalendarVisible(id, visible),
    'cal:sync': () => {
      void calSync.syncNow()
      void ics.refreshAll().catch(() => undefined)
      void taskSync.syncNow().catch(() => undefined)
    },
    'cal:addLink': (name, url) => ics.add(name, url),
    'cal:removeLink': (id) => ics.remove(id),

    'auth:signIn': (email, password) => {
      login.reset()
      credentials = { email: email.trim(), password }
      void runStep(() => login.start(email, password))
    },
    'auth:twoFactor': (code) => void runStep(() => login.submitTwoFactor(code)),
    'auth:mailboxPassword': (pw) => void runStep(() => login.submitMailboxPassword(pw)),
    'auth:openVerification': () => openVerification(),
    'auth:cancel': () => {
      login.reset()
      credentials = null
      verifyUrl = null
      verifyWin?.close()
      setSignIn({ kind: 'idle' })
    },
    'auth:signOut': async () => {
      await api.signOut()
      proton.clear()
      store.events = store.events.filter((e) => !e.calendarId.startsWith('proton:'))
      store.calendars = store.calendars.filter((c) => c.source !== 'proton')
      store.meta.calendarError = null
      store.changed({ calendar: true })
    },

    'tasksync:setPassphrase': (p) => {
      if (p.trim().length < 8) throw new Error('Use at least 8 characters')
      taskSync.setPassphrase(p.trim())
      pushSnapshot()
      taskSync.requestSync(300)
    },
    'tasksync:setSecret': (s) => {
      taskSync.setSecret(s)
      pushSnapshot()
    },
    'tasksync:now': () => void taskSync.syncNow().catch(() => undefined),

    'update:status': () => updater.status,
    'update:check': () => void updater.check(false),
    'update:download': () => void updater.download(),
    'update:restart': () => {
      quitting = true
      updater.restart()
    },

    'win:minimize': () => win?.minimize(),
    'win:toggleMaximize': () => {
      if (!win) return
      if (win.isMaximized()) win.unmaximize()
      else win.maximize()
    },
    'win:close': () => win?.close(),
    'win:isMaximized': () => !!win?.isMaximized()
  }

  ipcMain.handle('api', async (e, channel: Channel, ...args: unknown[]) => {
    if (!win || e.sender !== win.webContents) return { ok: false, error: 'Not allowed' }
    const h = handlers[channel] as ((...a: unknown[]) => unknown) | undefined
    if (!h) return { ok: false, error: `Unknown call ${channel}` }
    try {
      return { ok: true, value: await h(...args) }
    } catch (err) {
      return { ok: false, error: (err as Error).message || String(err) }
    }
  })

  // ---- window, tray, timers -----------------------------------------------------

  function createWindow(startHidden: boolean): BrowserWindow {
    const w = createMainWindow(store.settings.theme, startHidden, quit)
    w.on('close', (e) => {
      if (!quitting && store.settings.closeToTray && tray) {
        e.preventDefault()
        w.hide()
      }
    })
    w.on('focus', () => {
      if (Date.now() - store.meta.calendarLastSync > 5 * 60_000) requestCalendarSync(500)
      taskSync.requestSync(1500)
    })
    return w
  }

  try {
    tray = new AppTray({
      show: showWindow,
      quickAdd: () => {
        showWindow()
        send('open', { kind: 'quickAdd' })
      },
      syncNow: () => handlers['cal:sync'](),
      quit
    })
  } catch {
    tray = null
  }

  makeWindow = createWindow
  win = createWindow(hidden && !!tray)

  reminders.reschedule()
  taskSync.restartLan()
  updater.startAuto(store.settings.autoUpdate)
  if (store.settings.autostart) void setAutostart(true)

  const periodic = () => {
    void calSync.syncNow()
    void ics.refreshAll().catch(() => undefined)
    void taskSync.syncNow().catch(() => undefined)
  }
  setTimeout(periodic, 1500)
  setInterval(() => void calSync.syncNow(), 10 * 60_000)
  setInterval(() => void ics.refreshAll().catch(() => undefined), 30 * 60_000)
  setInterval(() => void taskSync.syncNow().catch(() => undefined), 5 * 60_000)
  powerMonitor.on('resume', () => {
    reminders.reschedule()
    setTimeout(periodic, 5000)
  })

  app.on('before-quit', () => {
    quitting = true
    store.flush()
    taskSync.lan.stop()
    reminders.stop()
  })
  app.on('window-all-closed', () => {
    if (!tray) quit()
  })
})

export type { Settings }
