import type { ThemeName } from './types'

/**
 * Theme registry. The actual colors live in
 * src/renderer/src/styles/themes/<name>.css. This file only lists the themes
 * and the window background used before the page has painted (avoids a flash).
 */
export const THEMES: Record<ThemeName, { label: string; windowBackground: string }> = {
  light: { label: 'Light', windowBackground: '#ffffff' },
  dark: { label: 'Dark', windowBackground: '#000000' }
}

export const THEME_NAMES = Object.keys(THEMES) as ThemeName[]
