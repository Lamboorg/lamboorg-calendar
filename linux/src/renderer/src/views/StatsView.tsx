import { useMemo, useState } from 'react'
import { DateTime } from 'luxon'
import { BarChart3, CheckCheck, Clock3, Flame, Folder, Timer } from 'lucide-react'
import { cssColor } from '@shared/types'
import { useSnapshot } from '../lib/state'
import { useNow } from '../lib/hooks'
import { humanDuration, overlap } from '../lib/tasks'

type Range = 'week' | 'month' | 'year'

/** Done tasks and time spent, per day, per task and per project. */
export function StatsView() {
  const snap = useSnapshot()
  const now = useNow(30_000)
  const [range, setRange] = useState<Range>('week')

  const data = useMemo(() => {
    const today = DateTime.local().startOf('day')
    const buckets =
      range === 'week'
        ? Array.from({ length: 7 }, (_, i) => {
            const d = today.minus({ days: 6 - i })
            return { label: d.toFormat('ccc'), from: d, to: d.plus({ days: 1 }) }
          })
        : range === 'month'
          ? Array.from({ length: 30 }, (_, i) => {
              const d = today.minus({ days: 29 - i })
              return { label: i % 5 === 4 ? d.toFormat('d') : '', from: d, to: d.plus({ days: 1 }) }
            })
          : Array.from({ length: 12 }, (_, i) => {
              const d = today.startOf('month').minus({ months: 11 - i })
              return { label: d.toFormat('LLL'), from: d, to: d.plus({ months: 1 }) }
            })
    const from = buckets[0].from.toMillis()
    const to = buckets[buckets.length - 1].to.toMillis()
    const doneTasks = snap.tasks.filter((t) => t.done && t.doneAt != null && t.doneAt >= from && t.doneAt < to)
    const entries = snap.timeEntries.filter((e) => !e.deleted)
    const bars = buckets.map((b) => {
      const f = b.from.toMillis()
      const t = b.to.toMillis()
      return {
        label: b.label,
        done: doneTasks.filter((x) => x.doneAt! >= f && x.doneAt! < t).length,
        time: entries.reduce((s, e) => s + overlap(e, f, t, now), 0)
      }
    })
    const perTask = new Map<string, number>()
    for (const e of entries) {
      const ms = overlap(e, from, to, now)
      if (ms > 0) perTask.set(e.taskUuid, (perTask.get(e.taskUuid) ?? 0) + ms)
    }
    const taskById = new Map(snap.tasks.map((t) => [t.uuid, t]))
    const perProject = new Map<string | null, { time: number; done: number }>()
    for (const [id, ms] of perTask) {
      const pid = taskById.get(id)?.projectId ?? null
      const v = perProject.get(pid) ?? { time: 0, done: 0 }
      v.time += ms
      perProject.set(pid, v)
    }
    for (const t of doneTasks) {
      const v = perProject.get(t.projectId) ?? { time: 0, done: 0 }
      v.done++
      perProject.set(t.projectId, v)
    }
    const totalTime = [...perTask.values()].reduce((a, b) => a + b, 0)
    // Streak: days in a row (ending today or yesterday) with at least one task done.
    const doneDays = new Set(snap.tasks.filter((t) => t.done && t.doneAt).map((t) => DateTime.fromMillis(t.doneAt!).toISODate()))
    let streak = 0
    let d = doneDays.has(today.toISODate()) ? today : today.minus({ days: 1 })
    while (doneDays.has(d.toISODate())) {
      streak++
      d = d.minus({ days: 1 })
    }
    return {
      bars,
      doneCount: doneTasks.length,
      totalTime,
      streak,
      topTasks: [...perTask.entries()].sort((a, b) => b[1] - a[1]).slice(0, 10).map(([id, ms]) => ({ task: taskById.get(id), ms })),
      projects: [...perProject.entries()].sort((a, b) => b[1].time - a[1].time || b[1].done - a[1].done),
      recentDone: doneTasks.sort((a, b) => b.doneAt! - a.doneAt!).slice(0, 12)
    }
  }, [snap.tasks, snap.timeEntries, range, now])

  const maxDone = Math.max(1, ...data.bars.map((b) => b.done))
  const maxTime = Math.max(1, ...data.bars.map((b) => b.time))
  const projectName = (id: string | null) => (id ? (snap.projects.find((p) => p.uuid === id)?.name ?? 'Deleted project') : 'Inbox')
  const projectColor = (id: string | null) => {
    const p = id ? snap.projects.find((x) => x.uuid === id) : null
    return p ? cssColor(p.color) : 'var(--text-3)'
  }
  const maxProjectTime = Math.max(1, ...data.projects.map(([, v]) => v.time))

  return (
    <div className="scroll">
      <div className="statsview">
        <div className="home__head">
          <div>
            <div className="home__title">Stats</div>
            <div className="home__sub">What got done and where your time went</div>
          </div>
          <div className="segmented segmented--lg">
            {(['week', 'month', 'year'] as Range[]).map((r) => (
              <button key={r} className={range === r ? 'is-on' : ''} onClick={() => setRange(r)}>
                {r === 'week' ? '7 days' : r === 'month' ? '30 days' : '12 months'}
              </button>
            ))}
          </div>
        </div>

        <div className="stats-strip">
          <div className="stat">
            <div className="stat__value">{data.doneCount}</div>
            <div className="stat__label">
              <CheckCheck size={12} /> Tasks done
            </div>
          </div>
          <div className="stat">
            <div className="stat__value">{humanDuration(data.totalTime).replace('< 1 min', '0 min')}</div>
            <div className="stat__label">
              <Timer size={12} /> Time tracked
            </div>
          </div>
          <div className="stat">
            <div className="stat__value">{data.doneCount ? humanDuration(data.totalTime / data.doneCount).replace('< 1 min', '0 min') : '–'}</div>
            <div className="stat__label">
              <Clock3 size={12} /> Per finished task
            </div>
          </div>
          <div className="stat">
            <div className="stat__value">{data.streak}</div>
            <div className="stat__label">
              <Flame size={12} /> Day streak
            </div>
          </div>
        </div>

        <div className="twocol">
          <div className="panel">
            <div className="panel__head">
              <BarChart3 size={15} /> Tasks done
            </div>
            <div className="bars">
              {data.bars.map((b, i) => (
                <div key={i} className="bars__col" title={`${b.done} done`}>
                  <div className="bars__bar" style={{ height: `${(b.done / maxDone) * 100}%` }} />
                  <span className="bars__label">{b.label}</span>
                </div>
              ))}
            </div>
          </div>
          <div className="panel">
            <div className="panel__head">
              <Timer size={15} /> Time worked
            </div>
            <div className="bars">
              {data.bars.map((b, i) => (
                <div key={i} className="bars__col" title={humanDuration(b.time)}>
                  <div className="bars__bar bars__bar--time" style={{ height: `${(b.time / maxTime) * 100}%` }} />
                  <span className="bars__label">{b.label}</span>
                </div>
              ))}
            </div>
          </div>
        </div>

        <div className="twocol">
          <div className="panel">
            <div className="panel__head">
              <Timer size={15} /> Time per task
            </div>
            <div className="panel__body">
              {data.topTasks.length === 0 && <div className="muted">Press ▶ on a task to start its timer.</div>}
              {data.topTasks.map(({ task, ms }, i) => (
                <div className="rank" key={i}>
                  <span className="rank__name">
                    <span className="dot" style={{ background: projectColor(task?.projectId ?? null) }} />
                    {task?.title ?? 'Deleted task'}
                  </span>
                  <span className="rank__val">{humanDuration(ms)}</span>
                  <div className="progress">
                    <div className="progress__fill" style={{ width: `${(ms / data.topTasks[0].ms) * 100}%`, '--fill': projectColor(task?.projectId ?? null) } as React.CSSProperties} />
                  </div>
                </div>
              ))}
            </div>
          </div>
          <div className="panel">
            <div className="panel__head">
              <Folder size={15} /> By project
            </div>
            <div className="panel__body">
              {data.projects.length === 0 && <div className="muted">Nothing yet in this period.</div>}
              {data.projects.map(([id, v]) => (
                <div className="rank" key={id ?? 'inbox'}>
                  <span className="rank__name">
                    <span className="dot" style={{ background: projectColor(id) }} />
                    {projectName(id)}
                  </span>
                  <span className="rank__val">
                    {v.done} done · {humanDuration(v.time).replace('< 1 min', '0 min')}
                  </span>
                  <div className="progress">
                    <div className="progress__fill" style={{ width: `${(v.time / maxProjectTime) * 100}%`, '--fill': projectColor(id) } as React.CSSProperties} />
                  </div>
                </div>
              ))}
            </div>
          </div>
        </div>

        {data.recentDone.length > 0 && (
          <div className="panel" style={{ marginTop: 12 }}>
            <div className="panel__head">
              <CheckCheck size={15} /> Recently finished
            </div>
            <div className="panel__body">
              {data.recentDone.map((t) => (
                <div className="rank" key={t.uuid}>
                  <span className="rank__name">
                    <span className="dot" style={{ background: projectColor(t.projectId) }} />
                    {t.title}
                  </span>
                  <span className="rank__val">{DateTime.fromMillis(t.doneAt!).toFormat('ccc d LLL, HH:mm')}</span>
                </div>
              ))}
            </div>
          </div>
        )}
      </div>
    </div>
  )
}
