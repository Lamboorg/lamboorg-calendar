import { useSyncExternalStore } from 'react'
import type { Settings, Snapshot } from '@shared/types'
import { DEFAULT_SETTINGS, DEFAULT_SYNCED } from '@shared/types'
import { bridge, call } from './api'

/** A tiny observable value shared by components. */
export class Observable<T> {
  private listeners = new Set<() => void>()
  constructor(private value: T) {}
  get = () => this.value
  set(v: T) {
    this.value = v
    for (const l of this.listeners) l()
  }
  subscribe = (l: () => void) => {
    this.listeners.add(l)
    return () => {
      this.listeners.delete(l)
    }
  }
}

const EMPTY: Snapshot = {
  tasks: [],
  projects: [],
  timeEntries: [],
  eventMeta: [],
  synced: DEFAULT_SYNCED,
  calendars: [],
  account: null,
  calendarSync: { running: false, lastSync: 0, error: null },
  taskSync: { running: false, lastSync: 0, error: null, hasPassphrase: false, hasSecret: false, peers: [] },
  signIn: { kind: 'idle' },
  icsLinks: [],
  version: ''
}

export const snapshot = new Observable<Snapshot>(EMPTY)
export const settings = new Observable<Settings>(DEFAULT_SETTINGS)
export const calendarVersion = new Observable(0)

bridge.on('snapshot', (s) => snapshot.set(s))
bridge.on('settings', (s) => settings.set(s))
bridge.on('calendarChanged', () => calendarVersion.set(calendarVersion.get() + 1))
void call('app:snapshot').then((s) => snapshot.set(s))
void call('app:settings').then((s) => settings.set(s))

export const useSnapshot = () => useSyncExternalStore(snapshot.subscribe, snapshot.get)
export const useSettings = () => useSyncExternalStore(settings.subscribe, settings.get)
export const useCalendarVersion = () => useSyncExternalStore(calendarVersion.subscribe, calendarVersion.get)

export async function updateSettings(patch: Partial<Settings>): Promise<void> {
  settings.set({ ...settings.get(), ...patch, taskSync: { ...settings.get().taskSync, ...(patch.taskSync ?? {}) } })
  settings.set(await call('app:setSettings', patch))
}
