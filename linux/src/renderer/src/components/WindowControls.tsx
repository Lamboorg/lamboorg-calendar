import { Copy, Minus, Square, X } from 'lucide-react'
import { useEffect, useState } from 'react'
import { bridge, call } from '../lib/api'

/** GNOME-style round window buttons for the frameless window. */
export function WindowControls() {
  const [maximized, setMaximized] = useState(false)
  useEffect(() => {
    void call('win:isMaximized').then(setMaximized)
    return bridge.on('maximized', setMaximized)
  }, [])
  return (
    <div className="winctl">
      <button className="winctl__btn" aria-label="Minimize" onClick={() => void call('win:minimize')}>
        <Minus size={13} strokeWidth={2.2} />
      </button>
      <button className="winctl__btn" aria-label={maximized ? 'Restore' : 'Maximize'} onClick={() => void call('win:toggleMaximize')}>
        {maximized ? <Copy size={11} strokeWidth={2.2} /> : <Square size={11} strokeWidth={2.2} />}
      </button>
      <button className="winctl__btn winctl__btn--close" aria-label="Close" onClick={() => void call('win:close')}>
        <X size={13} strokeWidth={2.2} />
      </button>
    </div>
  )
}
