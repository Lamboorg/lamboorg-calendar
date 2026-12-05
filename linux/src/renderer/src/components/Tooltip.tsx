import { cloneElement, ReactElement, useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { useSettings } from '../../state/settings'

type Side = 'right' | 'bottom'

interface Props {
  label: string
  /** Extra line under the label, e.g. a keyboard shortcut. */
  hint?: string
  side?: Side
  /** Override the hover delay (defaults to Settings → tooltip delay). */
  delay?: number
  children: ReactElement<React.HTMLAttributes<HTMLElement>>
}

/**
 * Hover label that only appears after you rest on an element for a while,
 * so the icon-only sidebar stays clean. Rendered in a portal so it is never
 * clipped by overflow.
 */
export function Tooltip({ label, hint, side = 'right', delay, children }: Props) {
  const { settings } = useSettings()
  const [rect, setRect] = useState<DOMRect | null>(null)
  const timer = useRef<number | undefined>(undefined)
  const wait = delay ?? settings.tooltipDelay

  useEffect(() => () => window.clearTimeout(timer.current), [])

  const show = (el: HTMLElement) => {
    window.clearTimeout(timer.current)
    timer.current = window.setTimeout(() => setRect(el.getBoundingClientRect()), wait)
  }
  const hide = () => {
    window.clearTimeout(timer.current)
    setRect(null)
  }

  const child = cloneElement(children, {
    onMouseEnter: (e: React.MouseEvent<HTMLElement>) => {
      children.props.onMouseEnter?.(e)
      show(e.currentTarget)
    },
    onMouseLeave: (e: React.MouseEvent<HTMLElement>) => {
      children.props.onMouseLeave?.(e)
      hide()
    },
    onMouseDown: (e: React.MouseEvent<HTMLElement>) => {
      children.props.onMouseDown?.(e)
      hide()
    },
    'aria-label': children.props['aria-label'] ?? label
  })

  const style =
    rect &&
    (side === 'right'
      ? { left: rect.right + 12, top: rect.top + rect.height / 2 }
      : { left: rect.left + rect.width / 2, top: rect.bottom + 10 })

  return (
    <>
      {child}
      {rect &&
        createPortal(
          <div className={`tooltip tooltip--${side}`} style={style ?? undefined} role="tooltip">
            <span className="tooltip__label">{label}</span>
            {hint && <kbd className="tooltip__hint">{hint}</kbd>}
          </div>,
          document.body
        )}
    </>
  )
}
