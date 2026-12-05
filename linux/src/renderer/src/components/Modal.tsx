import { ReactNode, useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { splitExt } from '../../lib/format'
import type { ConfirmOptions, PromptOptions } from '../../state/ui'

function ModalShell({ children, onCancel }: { children: ReactNode; onCancel: () => void }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onCancel()
    window.addEventListener('keydown', onKey, true)
    return () => window.removeEventListener('keydown', onKey, true)
  }, [onCancel])

  return createPortal(
    <div className="modal-backdrop" onMouseDown={(e) => e.target === e.currentTarget && onCancel()}>
      <div className="modal" role="dialog" aria-modal="true" onKeyDown={(e) => e.stopPropagation()}>
        {children}
      </div>
    </div>,
    document.body
  )
}

export function PromptModal({
  title,
  label,
  initial = '',
  confirmLabel = 'Save',
  selectStem,
  onDone
}: PromptOptions & { onDone: (value: string | null) => void }) {
  const [value, setValue] = useState(initial)
  const inputRef = useRef<HTMLInputElement>(null)

  useEffect(() => {
    const input = inputRef.current
    if (!input) return
    input.focus()
    const end = selectStem ? splitExt(initial)[0].length : initial.length
    input.setSelectionRange(0, end)
  }, [initial, selectStem])

  const submit = () => {
    const v = value.trim()
    if (v) onDone(v)
  }

  return (
    <ModalShell onCancel={() => onDone(null)}>
      <h2 className="modal__title">{title}</h2>
      {label && <label className="modal__label">{label}</label>}
      <input
        ref={inputRef}
        className="input modal__input"
        value={value}
        spellCheck={false}
        onChange={(e) => setValue(e.target.value)}
        onKeyDown={(e) => e.key === 'Enter' && submit()}
      />
      <div className="modal__actions">
        <button className="btn" onClick={() => onDone(null)}>
          Cancel
        </button>
        <button className="btn btn--primary" onClick={submit} disabled={!value.trim()}>
          {confirmLabel}
        </button>
      </div>
    </ModalShell>
  )
}

export function ConfirmModal({
  title,
  message,
  confirmLabel,
  danger,
  onDone
}: ConfirmOptions & { onDone: (ok: boolean) => void }) {
  const btnRef = useRef<HTMLButtonElement>(null)
  useEffect(() => btnRef.current?.focus(), [])
  return (
    <ModalShell onCancel={() => onDone(false)}>
      <h2 className="modal__title">{title}</h2>
      <p className="modal__message">{message}</p>
      <div className="modal__actions">
        <button className="btn" onClick={() => onDone(false)}>
          Cancel
        </button>
        <button
          ref={btnRef}
          className={`btn ${danger ? 'btn--danger' : 'btn--primary'}`}
          onClick={() => onDone(true)}
        >
          {confirmLabel}
        </button>
      </div>
    </ModalShell>
  )
}
