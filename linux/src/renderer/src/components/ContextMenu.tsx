import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import type { MenuEntry } from '../../state/ui'

interface Props {
  x: number
  y: number
  items: MenuEntry[]
  onClose: () => void
}

/** Floating menu used for right-click menus and "⋯" buttons. Keyboard navigable. */
export function ContextMenu({ x, y, items, onClose }: Props) {
  const ref = useRef<HTMLDivElement>(null)
  const [pos, setPos] = useState({ x, y })
  const [focus, setFocus] = useState(-1)
  const actionable = items
    .map((it, i) => ('separator' in it || it.disabled ? -1 : i))
    .filter((i) => i >= 0)

  useLayoutEffect(() => {
    const el = ref.current
    if (!el) return
    const { width, height } = el.getBoundingClientRect()
    const pad = 8
    setPos({
      x: Math.min(x, window.innerWidth - width - pad),
      y: y + height > window.innerHeight - pad ? Math.max(pad, y - height) : y
    })
    el.focus()
  }, [x, y])

  useEffect(() => {
    const close = (e: Event) => {
      if (e.type === 'mousedown' && ref.current?.contains(e.target as Node)) return
      onClose()
    }
    window.addEventListener('mousedown', close, true)
    window.addEventListener('blur', close)
    window.addEventListener('resize', close)
    window.addEventListener('wheel', close, true)
    return () => {
      window.removeEventListener('mousedown', close, true)
      window.removeEventListener('blur', close)
      window.removeEventListener('resize', close)
      window.removeEventListener('wheel', close, true)
    }
  }, [onClose])

  const select = (entry: MenuEntry) => {
    if ('separator' in entry || entry.disabled) return
    onClose()
    entry.onSelect()
  }

  const onKeyDown = (e: React.KeyboardEvent) => {
    e.stopPropagation()
    if (e.key === 'Escape') onClose()
    else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
      e.preventDefault()
      const cur = actionable.indexOf(focus)
      const next = e.key === 'ArrowDown' ? cur + 1 : cur - 1
      setFocus(actionable[(next + actionable.length) % actionable.length])
    } else if (e.key === 'Enter' && focus >= 0) {
      e.preventDefault()
      select(items[focus])
    }
  }

  return createPortal(
    <div
      ref={ref}
      className="menu"
      role="menu"
      tabIndex={-1}
      style={{ left: pos.x, top: pos.y }}
      onKeyDown={onKeyDown}
      onContextMenu={(e) => e.preventDefault()}
    >
      {items.map((entry, i) =>
        'separator' in entry ? (
          <div key={`sep-${i}`} className="menu__sep" />
        ) : (
          <button
            key={entry.label}
            role="menuitem"
            className={`menu__item${entry.danger ? ' is-danger' : ''}${focus === i ? ' is-focus' : ''}`}
            disabled={entry.disabled}
            onMouseEnter={() => setFocus(i)}
            onClick={() => select(entry)}
          >
            {entry.icon ? <entry.icon size={15} strokeWidth={1.8} /> : <span className="menu__icon-gap" />}
            <span className="menu__label">{entry.label}</span>
            {entry.hint && <kbd className="menu__hint">{entry.hint}</kbd>}
          </button>
        )
      )}
    </div>,
    document.body
  )
}
