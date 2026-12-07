import { BrowserWindow, ipcMain, screen } from 'electron'
import { join } from 'node:path'
import type { AlarmInfo } from '@shared/types'

/**
 * Urgent reminders: a full-screen, always-on-top alarm on the screen you're using, ringing
 * until you swipe it away (right = off, left = snooze). Same as the phone.
 */
export class Alarms {
  private windows = new Map<number, { win: BrowserWindow; info: AlarmInfo }>()

  constructor(
    private icon: string,
    private onAction: (info: AlarmInfo, action: 'dismiss' | 'snooze' | 'done', minutes: number) => void
  ) {
    ipcMain.on('alarm', (e, action: 'dismiss' | 'snooze' | 'done', minutes: number) => {
      const entry = this.windows.get(e.sender.id)
      if (!entry) return
      this.windows.delete(e.sender.id)
      entry.win.destroy()
      this.onAction(entry.info, action, Math.max(1, Math.min(120, Number(minutes) || 10)))
    })
  }

  show(info: AlarmInfo): void {
    for (const { info: open } of this.windows.values()) if (open.key === info.key) return
    const display = screen.getDisplayNearestPoint(screen.getCursorScreenPoint())
    const win = new BrowserWindow({
      ...display.bounds,
      frame: false,
      fullscreen: true,
      alwaysOnTop: true,
      skipTaskbar: false,
      resizable: false,
      movable: false,
      minimizable: false,
      title: `⏰ ${info.title}`,
      icon: this.icon,
      backgroundColor: '#000000',
      show: false,
      webPreferences: {
        preload: join(__dirname, '../preload/index.js'),
        contextIsolation: true,
        nodeIntegration: false,
        sandbox: true,
        autoplayPolicy: 'no-user-gesture-required'
      }
    })
    win.setAlwaysOnTop(true, 'screen-saver')
    win.setVisibleOnAllWorkspaces(true)
    const id = win.webContents.id
    this.windows.set(id, { win, info })
    win.on('closed', () => {
      // Closed some other way (e.g. Alt+F4): treat as snooze so it isn't lost.
      if (this.windows.delete(id)) this.onAction(info, 'snooze', info.snoozeMinutes)
    })
    win.once('ready-to-show', () => {
      win.show()
      win.focus()
    })
    const hash = 'alarm=' + encodeURIComponent(JSON.stringify(info))
    if (process.env.ELECTRON_RENDERER_URL) void win.loadURL(`${process.env.ELECTRON_RENDERER_URL}#${hash}`)
    else void win.loadFile(join(__dirname, '../renderer/index.html'), { hash })
  }
}
