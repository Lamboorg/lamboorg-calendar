import { useEffect, useState } from 'react'

/** Current time, refreshed every [ms] (for live timers and "overdue" states). */
export function useNow(ms = 1000): number {
  const [now, setNow] = useState(Date.now())
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), ms)
    return () => clearInterval(id)
  }, [ms])
  return now
}
