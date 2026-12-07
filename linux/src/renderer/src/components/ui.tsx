import { ReactNode, useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore } from 'react'
import { createPortal } from 'react-dom'
import { Check, CircleAlert, X } from 'lucide-react'
import { Observable } from '../lib/state'

// ---- context menu ------------------------------------------------------------------

export type MenuEntry =
  | { label: string; icon?: ReactNode; onSelect: () => void; danger?: boolean; disabled?: boolean; hint?: string }
  | { separator: true }

const menuState = new Observable<{ x: number; y: number; items: MenuEntry[] } | null>(null)

export function openMenu(e: { clientX: number; clientY: number; preventDefault?: () => void; stopPropagation?: () => void }, items: MenuEntry[]): void {
  e.preventDefault?.()
  e.stopPropagation?.()
  menuState.set({ x: e.clientX, y: e.clientY, items })
}

export function openMenuAt(el: HTMLElement, items: MenuEntry[]): void {
  const r = el.getBoundingClientRect()
  menuState.set({ x: r.left, y: r.bottom + 4, items })
}

function ContextMenu({ x, y, items, onClose }: { x: number; y: number; items: MenuEntry[]; onClose: () => void }) {
  const ref = useRef<HTMLDivElement>(null)
  const [pos, setPos] = useState({ x, y })
  const [focus, setFocus] = useState(-1)
  const actionable = items.map((it, i) => ('separator' in it || it.disabled ? -1 : i)).filter((i) => i >= 0)

  useLayoutEffect(() => {
    const el = ref.current
    if (!el) return
    const { width, height } = el.getBoundingClientRect()
    setPos({ x: Math.min(x, window.innerWidth - width - 8), y: y + height > window.innerHeight - 8 ? Math.max(8, y - height) : y })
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

  return createPortal(
    <div
      ref={ref}
      className="menu"
      role="menu"
      tabIndex={-1}
      style={{ left: pos.x, top: pos.y }}
      onContextMenu={(e) => e.preventDefault()}
      onKeyDown={(e) => {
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
      }}
    >
      {items.map((entry, i) =>
        'separator' in entry ? (
          <div key={`sep-${i}`} className="menu__sep" />
        ) : (
          <button
            key={entry.label + i}
            role="menuitem"
            className={`menu__item${entry.danger ? ' is-danger' : ''}${focus === i ? ' is-focus' : ''}`}
            disabled={entry.disabled}
            onMouseEnter={() => setFocus(i)}
            onClick={() => select(entry)}
          >
            {entry.icon ?? <span className="menu__icon-gap" />}
            <span className="menu__label">{entry.label}</span>
            {entry.hint && <span className="menu__hint">{entry.hint}</span>}
          </button>
        )
      )}
    </div>,
    document.body
  )
}

// ---- modal --------------------------------------------------------------------------

export function Modal({ children, onClose, wide, className }: { children: ReactNode; onClose: () => void; wide?: boolean; className?: string }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose()
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  }, [onClose])
  return createPortal(
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className={`modal${wide ? ' modal--wide' : ''} ${className ?? ''}`} role="dialog" aria-modal="true" onKeyDown={(e) => e.stopPropagation()}>
        {children}
      </div>
    </div>,
    document.body
  )
}

interface Dialog {
  kind: 'confirm' | 'prompt'
  title: string
  message?: string
  confirmLabel?: string
  danger?: boolean
  initial?: string
  placeholder?: string
  resolve: (v: string | boolean | null) => void
}

const dialogState = new Observable<Dialog | null>(null)

export function confirm(opts: { title: string; message?: string; confirmLabel?: string; danger?: boolean }): Promise<boolean> {
  return new Promise((resolve) => dialogState.set({ kind: 'confirm', ...opts, resolve: (v) => resolve(v === true) }))
}

export function prompt(opts: { title: string; message?: string; initial?: string; placeholder?: string; confirmLabel?: string }): Promise<string | null> {
  return new Promise((resolve) => dialogState.set({ kind: 'prompt', ...opts, resolve: (v) => resolve(typeof v === 'string' ? v : null) }))
}

function DialogView({ d }: { d: Dialog }) {
  const [value, setValue] = useState(d.initial ?? '')
  const done = (v: string | boolean | null) => {
    dialogState.set(null)
    d.resolve(v)
  }
  const ok = () => (d.kind === 'confirm' ? done(true) : value.trim() && done(value.trim()))
  return (
    <Modal onClose={() => done(null)}>
      <h2 className="modal__title">{d.title}</h2>
      {d.message && <p className="modal__message">{d.message}</p>}
      {d.kind === 'prompt' && (
        <input
          autoFocus
          className="input modal__input"
          value={value}
          placeholder={d.placeholder}
          onChange={(e) => setValue(e.target.value)}
          onKeyDown={(e) => e.key === 'Enter' && ok()}
          onFocus={(e) => e.currentTarget.select()}
        />
      )}
      <div className="modal__actions">
        <button className="btn" onClick={() => done(null)}>
          Cancel
        </button>
        <button autoFocus={d.kind === 'confirm'} className={`btn ${d.danger ? 'btn--danger' : 'btn--primary'}`} onClick={ok}>
          {d.confirmLabel ?? (d.kind === 'confirm' ? 'OK' : 'Save')}
        </button>
      </div>
    </Modal>
  )
}

// ---- toasts -------------------------------------------------------------------------

interface Toast {
  id: number
  kind: 'info' | 'success' | 'error'
  message: string
  action?: { label: string; run: () => void }
}

const toastState = new Observable<Toast[]>([])
let nextId = 1

/** Short messages at the top: 2 s (errors 5 s, with Undo 4 s). Swipe or click × to dismiss. */
export function toast(message: string, kind: Toast['kind'] = 'info', action?: Toast['action']): void {
  const t: Toast = { id: nextId++, kind, message, action }
  toastState.set([...toastState.get().slice(-2), t])
  setTimeout(() => dismiss(t.id), kind === 'error' ? 5000 : action ? 4000 : 2000)
}
export const toastError = (e: unknown) => toast(e instanceof Error ? e.message : String(e), 'error')

function dismiss(id: number) {
  toastState.set(toastState.get().filter((t) => t.id !== id))
}

function SwipeToast({ t, children }: { t: Toast; children: ReactNode }) {
  const [dx, setDx] = useState(0)
  const start = useRef<number | null>(null)
  return (
    <div
      className={`toast toast--${t.kind}${start.current != null ? ' is-dragging' : ''}`}
      style={{ transform: `translateX(${dx}px)`, opacity: Math.max(0, 1 - Math.abs(dx) / 160) }}
      onPointerDown={(e) => {
        if ((e.target as HTMLElement).closest('button')) return
        start.current = e.clientX
        e.currentTarget.setPointerCapture(e.pointerId)
      }}
      onPointerMove={(e) => start.current != null && setDx(e.clientX - start.current)}
      onPointerUp={() => {
        start.current = null
        if (Math.abs(dx) > 70) dismiss(t.id)
        else setDx(0)
      }}
      onPointerCancel={() => {
        start.current = null
        setDx(0)
      }}
    >
      {children}
    </div>
  )
}

/** Menus, dialogs and toasts live here, once, at the root. */
export function Overlays() {
  const menu = useSyncExternalStore(menuState.subscribe, menuState.get)
  const dialog = useSyncExternalStore(dialogState.subscribe, dialogState.get)
  const toasts = useSyncExternalStore(toastState.subscribe, toastState.get)
  return (
    <>
      {menu && <ContextMenu {...menu} onClose={() => menuState.set(null)} />}
      {dialog && <DialogView key={dialog.title} d={dialog} />}
      {createPortal(
        <div className="toasts">
          {toasts.map((t) => (
            <SwipeToast key={t.id} t={t}>
              <span className="toast__icon">{t.kind === 'error' ? <CircleAlert size={15} /> : <Check size={15} />}</span>
              <span className="toast__msg">{t.message}</span>
              {t.action && (
                <button
                  className="toast__action"
                  onClick={() => {
                    dismiss(t.id)
                    t.action!.run()
                  }}
                >
                  {t.action.label}
                </button>
              )}
              <button className="toast__close" onClick={() => dismiss(t.id)} aria-label="Dismiss">
                <X size={13} />
              </button>
            </SwipeToast>
          ))}
        </div>,
        document.body
      )}
    </>
  )
}
