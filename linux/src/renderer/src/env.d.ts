/// <reference types="vite/client" />
import type { Bridge } from '@shared/bridge'

declare global {
  const __APP_VERSION__: string
  interface Window {
    lamboorg: Bridge
  }
}

export {}
