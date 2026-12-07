import { BrowserWindow, Menu, nativeImage, screen, shell, Tray } from 'electron'
import { mkdir, rm, writeFile } from 'node:fs/promises'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { app } from 'electron'
import { THEMES } from '@shared/themes'
import type { ThemeName } from '@shared/types'
import icon from '../../resources/icon.png?asset'
import trayIcon from '../../resources/tray.png?asset'
import trayIcon2x from '../../resources/tray@2x.png?asset'

export const appIcon = icon

export function createMainWindow(theme: ThemeName, hidden: boolean, onQuit: () => void): BrowserWindow {
  const { width: sw, height: sh } = screen.getPrimaryDisplay().workAreaSize
  const win = new BrowserWindow({
    width: Math.min(1280, Math.round(sw * 0.8)),
    height: Math.min(860, Math.round(sh * 0.86)),
    minWidth: 760,
    minHeight: 520,
    title: 'Lamboorg Calendar',
    icon,
    frame: false,
    show: false,
    backgroundColor: THEMES[theme].windowBackground,
    webPreferences: {
      preload: join(__dirname, '../preload/index.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      spellcheck: true
    }
  })
  win.once('ready-to-show', () => !hidden && win.show())
  const sendMax = () => win.webContents.send('maximized', win.isMaximized())
  for (const ev of ['maximize', 'unmaximize', 'enter-full-screen', 'leave-full-screen'] as const) win.on(ev as 'maximize', sendMax)

  win.webContents.on('before-input-event', (event, input) => {
    if (input.type !== 'keyDown' || !input.control) return
    const key = input.key.toLowerCase()
    if (input.shift && key === 'i') {
      win.webContents.toggleDevTools()
      event.preventDefault()
    } else if (key === 'q') {
      event.preventDefault()
      onQuit()
    }
  })
  // Links open in the real browser, never inside the app.
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//.test(url)) void shell.openExternal(url)
    return { action: 'deny' }
  })
  win.webContents.on('will-navigate', (e, url) => {
    if (url !== win.webContents.getURL()) e.preventDefault()
  })

  if (process.env.ELECTRON_RENDERER_URL) void win.loadURL(process.env.ELECTRON_RENDERER_URL)
  else void win.loadFile(join(__dirname, '../renderer/index.html'))
  return win
}

/**
 * Proton's human verification page in its own window. Keeps the compact "embed" layout
 * (same address as Android). The page's result comes back through preload/verify.
 */
export function openVerificationWindow(parent: BrowserWindow | null, url: string): BrowserWindow {
  const win = new BrowserWindow({
    parent: parent ?? undefined,
    modal: false,
    width: 480,
    height: 760,
    minWidth: 360,
    minHeight: 480,
    title: 'Proton verification',
    icon,
    autoHideMenuBar: true,
    backgroundColor: '#ffffff',
    webPreferences: {
      preload: join(__dirname, '../preload/verify.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      partition: 'persist:proton-verify'
    }
  })
  win.setMenu(null)
  win.webContents.setWindowOpenHandler(({ url: u }) => {
    if (/^https:\/\//.test(u)) void shell.openExternal(u)
    return { action: 'deny' }
  })
  void win.loadURL(url)
  return win
}

export interface TrayActions {
  show: () => void
  quickAdd: () => void
  syncNow: () => void
  quit: () => void
}

/** Tray icon so reminders keep coming with the window closed (GNOME needs the AppIndicator extension). */
export class AppTray {
  private tray: Tray
  constructor(actions: TrayActions) {
    const image = nativeImage.createFromPath(trayIcon)
    image.addRepresentation({ scaleFactor: 2, buffer: nativeImage.createFromPath(trayIcon2x).toPNG() })
    this.tray = new Tray(image)
    this.tray.setToolTip('Lamboorg Calendar')
    this.tray.on('click', () => actions.show())
    this.tray.setContextMenu(
      Menu.buildFromTemplate([
        { label: 'Open Lamboorg Calendar', click: actions.show },
        { label: 'New task…', click: actions.quickAdd },
        { label: 'Sync now', click: actions.syncNow },
        { type: 'separator' },
        { label: 'Quit', click: actions.quit }
      ])
    )
  }
  setStatus(text: string): void {
    this.tray.setToolTip(`Lamboorg Calendar · ${text}`)
  }
  destroy(): void {
    this.tray.destroy()
  }
}

const autostartFile = () => join(process.env.XDG_CONFIG_HOME || join(homedir(), '.config'), 'autostart', 'lamboorg-calendar.desktop')

/** XDG autostart entry: starts hidden in the tray at login (AppImage builds only). */
export async function setAutostart(enabled: boolean): Promise<void> {
  if (!enabled || !app.isPackaged) {
    await rm(autostartFile(), { force: true })
    return
  }
  const exec = process.env.APPIMAGE || process.execPath
  const entry = [
    '[Desktop Entry]',
    'Type=Application',
    'Name=Lamboorg Calendar',
    'Comment=Projects, to-dos and reminders',
    `Exec="${exec.replace(/"/g, '\\"')}" --hidden`,
    'Icon=lamboorg-calendar',
    'Terminal=false',
    'X-GNOME-Autostart-enabled=true',
    ''
  ].join('\n')
  await mkdir(join(autostartFile(), '..'), { recursive: true })
  await writeFile(autostartFile(), entry)
}
