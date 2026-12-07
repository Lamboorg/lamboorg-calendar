import '@fontsource-variable/inter'
import '@fontsource/michroma'
import './styles/index.css'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import type { AlarmInfo } from '@shared/types'

const root = createRoot(document.getElementById('root') as HTMLElement)
const alarm = new URLSearchParams(location.hash.slice(1)).get('alarm')

if (alarm) {
  // Full-screen urgent alarm window.
  document.documentElement.dataset.theme = 'dark'
  void import('./views/AlarmScreen').then(({ AlarmScreen }) => root.render(<AlarmScreen info={JSON.parse(alarm) as AlarmInfo} />))
} else {
  void import('./App').then(({ App }) =>
    root.render(
      <StrictMode>
        <App />
      </StrictMode>
    )
  )
}
