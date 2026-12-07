/// <reference lib="dom" />
import { ipcRenderer } from 'electron'

/**
 * Runs inside Proton's verification page: forwards the result token (only from Proton
 * origins) to the sign-in. Same handling as the Android app.
 */
let pending: string | null = null
let timer: ReturnType<typeof setTimeout> | null = null
const send = (token: string, type: string) => {
  pending = null
  if (timer) clearTimeout(timer)
  ipcRenderer.send('hv:token', String(token), String(type || 'captcha'))
}

window.addEventListener('message', (e: MessageEvent) => {
  if (!/^https:\/\/([a-z0-9-]+\.)*(proton\.me|protonmail\.com)$/.test(e.origin)) return
  let d: any = e.data
  if (typeof d === 'string') {
    try {
      d = JSON.parse(d)
    } catch {
      return
    }
  }
  if (!d) return
  if (d.type === 'HUMAN_VERIFICATION_SUCCESS' && d.payload?.token) send(d.payload.token, d.payload.type)
  else if (d.type === 'pm_captcha' && d.token) {
    pending = d.token
    if (timer) clearTimeout(timer)
    timer = setTimeout(() => pending && send(pending, 'captcha'), 1500)
  }
})
