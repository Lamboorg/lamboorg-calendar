/// <reference lib="dom" />
import { contextBridge, ipcRenderer } from 'electron'
import { EVENT_NAMES, type Bridge, type Result } from '@shared/bridge'

/** The only door from the UI to the main process: typed invoke + a fixed set of events. */
const bridge: Bridge = {
  async invoke(channel, ...args) {
    const r = (await ipcRenderer.invoke('api', channel, ...args)) as Result<never>
    if (!r.ok) throw new Error(r.error)
    return r.value
  },
  alarm(action, minutes) {
    ipcRenderer.send('alarm', action, minutes)
  },
  on(event, cb) {
    if (!EVENT_NAMES.includes(event)) return () => {}
    const listener = (_e: Electron.IpcRendererEvent, payload: unknown) => cb(payload as never)
    ipcRenderer.on(event, listener)
    return () => ipcRenderer.removeListener(event, listener)
  }
}

contextBridge.exposeInMainWorld('lamboorg', bridge)
