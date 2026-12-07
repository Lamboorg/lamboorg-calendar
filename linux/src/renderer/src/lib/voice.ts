import { useSyncExternalStore } from 'react'
import type { Model } from 'vosk-browser'
import { bridge, call } from './api'
import { Observable } from './state'

/**
 * Hold-to-talk with offline recognition (Vosk, English + Japanese), like the phone's
 * "Offline" mode. Nothing leaves the computer.
 */
type State = 'idle' | 'loading' | 'listening'

interface VoiceState {
  state: State
  partial: string
  message: string
}

const voiceState = new Observable<VoiceState>({ state: 'idle', partial: '', message: '' })
const set = (patch: Partial<VoiceState>) => voiceState.set({ ...voiceState.get(), ...patch })

bridge.on('voiceProgress', (text) => set({ message: text }))

const models = new Map<string, Promise<Model>>()
let session: {
  stream: MediaStream
  ctx: AudioContext
  node: ScriptProcessorNode
  recognizer: InstanceType<Model['KaldiRecognizer']>
  text: string[]
  released: boolean
} | null = null
let starting: Promise<void> | null = null

function model(lang: 'en' | 'ja'): Promise<Model> {
  let m = models.get(lang)
  if (!m) {
    m = (async () => {
      const bytes = await call('voice:model', lang)
      const url = URL.createObjectURL(new Blob([bytes as BlobPart], { type: 'application/gzip' }))
      set({ message: 'Loading speech model…' })
      const { createModel } = await import('vosk-browser')
      return createModel(url)
    })()
    m.catch(() => models.delete(lang))
    models.set(lang, m)
  }
  return m
}

async function start(lang: 'en' | 'ja'): Promise<void> {
  if (session || starting) return
  set({ state: 'loading', partial: '', message: '' })
  starting = (async () => {
    try {
      const m = await model(lang)
      const stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, channelCount: 1 } })
      const ctx = new AudioContext()
      const recognizer = new m.KaldiRecognizer(ctx.sampleRate)
      const text: string[] = []
      recognizer.on('result', (msg) => {
        const t = (msg as { result?: { text?: string } }).result?.text?.trim()
        if (t) text.push(t)
      })
      recognizer.on('partialresult', (msg) => {
        const p = (msg as { result?: { partial?: string } }).result?.partial ?? ''
        set({ partial: [...text, p].join(' ').trim() })
      })
      const node = ctx.createScriptProcessor(4096, 1, 1)
      node.onaudioprocess = (e) => {
        try {
          recognizer.acceptWaveform(e.inputBuffer)
        } catch {
          /* recognizer gone */
        }
      }
      ctx.createMediaStreamSource(stream).connect(node)
      node.connect(ctx.destination)
      session = { stream, ctx, node, recognizer, text, released: false }
      set({ state: 'listening', message: '' })
    } catch (e) {
      set({ state: 'idle', partial: '', message: '' })
      throw e instanceof Error && e.name === 'NotAllowedError' ? new Error('No microphone access') : e
    } finally {
      starting = null
    }
  })()
  return starting
}

/** Stops listening and returns everything recognized. */
async function stop(): Promise<string> {
  if (starting) await starting.catch(() => undefined)
  const s = session
  if (!s) {
    set({ state: 'idle' })
    return ''
  }
  session = null
  // Let the last words through, then ask for the final result.
  await new Promise((r) => setTimeout(r, 350))
  const final = new Promise<void>((resolve) => {
    s.recognizer.on('result', () => resolve())
    setTimeout(resolve, 800)
  })
  s.recognizer.retrieveFinalResult()
  await final
  s.node.disconnect()
  s.stream.getTracks().forEach((t) => t.stop())
  void s.ctx.close()
  s.recognizer.remove()
  set({ state: 'idle', partial: '', message: '' })
  return s.text.join(' ').trim()
}

async function cancel(): Promise<void> {
  const s = session
  session = null
  if (s) {
    s.node.disconnect()
    s.stream.getTracks().forEach((t) => t.stop())
    void s.ctx.close()
    s.recognizer.remove()
  }
  set({ state: 'idle', partial: '', message: '' })
}

export function useVoice() {
  const st = useSyncExternalStore(voiceState.subscribe, voiceState.get)
  return { ...st, start, stop, cancel }
}
