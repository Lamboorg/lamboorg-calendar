/// <reference types="vite/client" />
import type { DetailedHTMLProps, HTMLAttributes } from 'react'
import type { LamboorgBridge } from '@shared/bridge'

declare global {
  const __APP_VERSION__: string

  interface Window {
    lamboorgBridge: LamboorgBridge
  }
}

// Electron's <webview> tag (used for wrapped Proton pages).
declare module 'react' {
  namespace JSX {
    interface IntrinsicElements {
      webview: DetailedHTMLProps<HTMLAttributes<HTMLElement>, HTMLElement> & {
        src?: string
        partition?: string
        useragent?: string
        allowpopups?: string
      }
    }
  }
}

export {}
