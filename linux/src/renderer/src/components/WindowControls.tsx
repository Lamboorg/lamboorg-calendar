import { Copy, Minus, Square, X } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../api'

/** GNOME-style round window buttons for the frameless window. */
export function WindowControls() {
  const [maximized, setMaximized] = useState(false)

  useEffect(() => {
    void api.window.isMaximized().then(setMaximized)
    return api.window.onMaximizedChange(setMaximized)
  }, [])

  return (
    <div className="winctl">
      <button className="winctl__btn" aria-label="Minimize" onClick={() => void api.window.minimize()}>
        <Minus size={13} strokeWidth={2.2} />
      </button>
      <button
        className="winctl__btn"
        aria-label={maximized ? 'Restore' : 'Maximize'}
        onClick={() => void api.window.toggleMaximize().then(setMaximized)}
      >
        {maximized ? <Copy size={11} strokeWidth={2.2} /> : <Square size={11} strokeWidth={2.2} />}
      </button>
      <button className="winctl__btn winctl__btn--close" aria-label="Close" onClick={() => void api.window.close()}>
        <X size={13} strokeWidth={2.2} />
      </button>
    </div>
  )
}
