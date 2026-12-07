import type { Api, Channel } from '@shared/bridge'

export const bridge = window.lamboorg

/** Typed call into the main process; rejects with the main process' error message. */
export function call<K extends Channel>(channel: K, ...args: Parameters<Api[K]>): Promise<ReturnType<Api[K]>> {
  return bridge.invoke(channel, ...args)
}
