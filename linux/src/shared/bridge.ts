import type { CalEvent, EventInstance, Settings, Snapshot, UpdateStatus } from './types'
import type { TaskInput } from './inputs'

/** Everything the UI can ask the main process for. */
export interface Api {
  'app:snapshot'(): Snapshot
  'app:settings'(): Settings
  'app:setSettings'(patch: Partial<Settings>): Settings
  'app:openExternal'(url: string): void
  'app:pickFile'(save: boolean): string | null

  'task:add'(input: TaskInput): string
  'task:update'(uuid: string, patch: Partial<TaskInput>): void
  'task:setDone'(uuid: string, done: boolean): void
  'task:delete'(uuid: string): void
  'task:restore'(uuid: string): void
  'task:clearDone'(projectId: string | null | ''): number

  'project:add'(name: string, color?: number): string
  'project:update'(uuid: string, patch: { name?: string; color?: number; archived?: boolean }): void
  'project:delete'(uuid: string, deleteTasks: boolean): void
  'project:reorder'(order: string[]): void

  'cal:range'(from: number, to: number): EventInstance[]
  'cal:event'(id: string): CalEvent | null
  'cal:save'(e: Partial<CalEvent> & { calendarId: string; title: string; startUtc: number; endUtc: number; allDay: boolean }): string
  'cal:delete'(id: string): void
  'cal:deleteOccurrence'(id: string, start: number): void
  'cal:setVisible'(id: string, visible: boolean): void
  'cal:sync'(): void
  'cal:addLink'(name: string, url: string): void
  'cal:removeLink'(id: string): void

  'auth:signIn'(email: string, password: string): void
  'auth:twoFactor'(code: string): void
  'auth:mailboxPassword'(pw: string): void
  'auth:openVerification'(): void
  'auth:cancel'(): void
  'auth:signOut'(): void

  'tasksync:setPassphrase'(p: string): void
  'tasksync:setSecret'(s: string): void
  'tasksync:now'(): void

  'update:status'(): UpdateStatus
  'update:check'(): void
  'update:download'(): void
  'update:restart'(): void

  'win:minimize'(): void
  'win:toggleMaximize'(): void
  'win:close'(): void
  'win:isMaximized'(): boolean
}

export type Channel = keyof Api

export type Result<T> = { ok: true; value: T } | { ok: false; error: string }

/** Pushed from main to the UI. */
export interface Events {
  snapshot: Snapshot
  calendarChanged: null
  update: UpdateStatus
  open: { kind: 'task'; id: string } | { kind: 'event'; date: string } | { kind: 'quickAdd' }
  maximized: boolean
  settings: Settings
}

export const EVENT_NAMES: (keyof Events)[] = ['snapshot', 'calendarChanged', 'update', 'open', 'maximized', 'settings']

export interface Bridge {
  invoke<K extends Channel>(channel: K, ...args: Parameters<Api[K]>): Promise<ReturnType<Api[K]>>
  on<K extends keyof Events>(event: K, cb: (payload: Events[K]) => void): () => void
}
