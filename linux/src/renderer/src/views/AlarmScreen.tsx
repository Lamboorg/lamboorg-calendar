import { useEffect, useRef, useState } from 'react'
import { DateTime } from 'luxon'
import { AlarmClockOff, Check, ChevronsLeft, ChevronsRight, Siren } from 'lucide-react'
import type { AlarmInfo } from '@shared/types'
import { bridge } from '../lib/api'
import { useNow } from '../lib/hooks'

/** Generated alarm tone (no audio files): two-tone beeps, looping until handled. */
function useAlarmSound(on: boolean) {
  useEffect(() => {
    if (!on) return
    const ctx = new AudioContext()
    let stopped = false
    const beep = (t: number, f: number) => {
      const o = ctx.createOscillator()
      const g = ctx.createGain()
      o.type = 'square'
      o.frequency.value = f
      g.gain.setValueAtTime(0.0001, t)
      g.gain.exponentialRampToValueAtTime(0.25, t + 0.02)
      g.gain.exponentialRampToValueAtTime(0.0001, t + 0.18)
      o.connect(g).connect(ctx.destination)
      o.start(t)
      o.stop(t + 0.2)
    }
    const loop = () => {
      if (stopped) return
      const t = ctx.currentTime + 0.05
      beep(t, 880)
      beep(t + 0.25, 1175)
      beep(t + 0.5, 880)
      beep(t + 0.75, 1175)
      setTimeout(loop, 1800)
    }
    loop()
    return () => {
      stopped = true
      void ctx.close()
    }
  }, [on])
}

/** Full-screen alarm for urgent reminders. Swipe right = turn off, left = snooze. */
export function AlarmScreen({ info }: { info: AlarmInfo }) {
  const now = useNow(1000)
  const [snooze, setSnooze] = useState(info.snoozeMinutes === 5 ? 5 : 10)
  const [dx, setDx] = useState(0)
  const [dragging, setDragging] = useState(false)
  const [done, setDone] = useState(false)
  const track = useRef<HTMLDivElement>(null)
  const startX = useRef(0)
  useAlarmSound(!done)

  const finish = (action: 'dismiss' | 'snooze' | 'done') => {
    if (done) return
    setDone(true)
    bridge.alarm(action, snooze)
  }

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'ArrowRight' || e.key === 'Enter') finish('dismiss')
      if (e.key === 'ArrowLeft' || e.key === 'Escape') finish('snooze')
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  })

  const limit = () => (track.current ? track.current.clientWidth / 2 - 40 : 240)
  const progress = Math.max(-1, Math.min(1, dx / limit()))
  const when = info.kind === 'event' ? `${info.at > now ? 'Starts' : 'Started'} ${DateTime.fromMillis(info.at).toFormat('HH:mm')}` : info.body

  return (
    <div className="alarm" style={{ '--ac': info.color } as React.CSSProperties}>
      <span className="alarm__tag">
        <Siren size={14} /> Urgent {info.kind === 'task' ? 'task' : 'event'}
      </span>
      <div className="alarm__clock">{DateTime.fromMillis(now).toFormat('HH:mm')}</div>
      <div className="alarm__title">{info.title}</div>
      <div className="alarm__body">{info.kind === 'event' ? `${when} · ${info.body}` : when}</div>

      <div className="alarm__snooze">
        {[5, 10].map((m) => (
          <button key={m} className={snooze === m ? 'is-on' : ''} onClick={() => setSnooze(m)}>
            Snooze {m} min
          </button>
        ))}
      </div>

      <div className="slider" ref={track}>
        <div
          className="slider__fill"
          style={{
            left: progress < 0 ? `${50 + progress * 50}%` : '50%',
            right: progress > 0 ? `${50 - progress * 50}%` : '50%',
            background: progress < 0 ? 'rgba(255,200,80,0.35)' : 'rgba(80,220,150,0.35)'
          }}
        />
        <div className="slider__hint">
          <span>
            <ChevronsLeft size={16} style={{ verticalAlign: -3 }} /> Snooze {snooze} min
          </span>
          <span>
            Turn off <ChevronsRight size={16} style={{ verticalAlign: -3 }} />
          </span>
        </div>
        <div
          className={`slider__knob${dragging ? ' is-dragging' : ' is-back'}`}
          style={{ transform: `translateX(${dx}px)` }}
          onPointerDown={(e) => {
            startX.current = e.clientX - dx
            setDragging(true)
            e.currentTarget.setPointerCapture(e.pointerId)
          }}
          onPointerMove={(e) => dragging && setDx(Math.max(-limit(), Math.min(limit(), e.clientX - startX.current)))}
          onPointerUp={() => {
            setDragging(false)
            if (progress >= 0.85) finish('dismiss')
            else if (progress <= -0.85) finish('snooze')
            else setDx(0)
          }}
        >
          {progress < -0.2 ? <AlarmClockOff size={26} /> : <Siren size={26} />}
        </div>
      </div>

      {info.taskId && (
        <button className="alarm__done" onClick={() => finish('done')}>
          <Check size={15} style={{ verticalAlign: -3 }} /> Mark task as done
        </button>
      )}
    </div>
  )
}
