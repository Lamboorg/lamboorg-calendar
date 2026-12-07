import { ReactNode, useEffect, useState } from 'react'
import { Bell, CalendarPlus, Cloud, FileText, HardDrive, Link2, LogOut, Moon, Network, RefreshCw, Server, ShieldCheck, Siren, Sun, Trash2, Wifi } from 'lucide-react'
import type { SyncMethod, ThemeName, UpdateStatus } from '@shared/types'
import { bridge, call } from '../lib/api'
import { updateSettings, useSettings, useSnapshot } from '../lib/state'
import { relativeTime } from '../lib/format'
import { EVENT_REMINDER_OPTIONS, REMINDER_OPTIONS } from '../lib/tasks'
import { confirm, toast, toastError } from '../components/ui'

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="settings__section">
      <h2 className="settings__title">{title}</h2>
      <div className="settings__card">{children}</div>
    </section>
  )
}

function Row({ label, desc, children, stack }: { label: string; desc?: ReactNode; children?: ReactNode; stack?: boolean }) {
  return (
    <div className={`setting${stack ? ' setting--stack' : ''}`}>
      <div className="setting__text">
        <div className="setting__label">{label}</div>
        {desc && <div className="setting__desc">{desc}</div>}
      </div>
      {children && <div className="setting__control">{children}</div>}
    </div>
  )
}

function Toggle({ on, onChange }: { on: boolean; onChange: (v: boolean) => void }) {
  return (
    <button className={`toggle${on ? ' is-on' : ''}`} role="switch" aria-checked={on} onClick={() => onChange(!on)}>
      <span className="toggle__knob" />
    </button>
  )
}

export function SettingsView() {
  const settings = useSettings()
  const snap = useSnapshot()

  return (
    <div className="scroll">
      <div className="settings">
        <div className="settings__head">
          <div className="home__title">Settings</div>
        </div>

        <ProtonAccount />
        <CalendarLinks />

        <Section title="REMINDERS · SHARED WITH YOUR PHONE">
          <Row label="Default task reminder" desc="Every new task with a due date gets this. Date-only tasks count from 09:00.">
            <select
              className="select"
              value={snap.synced.defaultTaskReminder == null ? 'none' : String(snap.synced.defaultTaskReminder)}
              onChange={(e) => void call('synced:update', { defaultTaskReminder: e.target.value === 'none' ? null : Number(e.target.value) }).catch(toastError)}
            >
              {REMINDER_OPTIONS.map((o) => (
                <option key={String(o.value)} value={o.value == null ? 'none' : String(o.value)}>
                  {o.label}
                </option>
              ))}
            </select>
          </Row>
          <Row label="Default event reminder" desc="New events start with these reminders. “Calendar default” uses what the calendar itself has set." stack>
            <div className="reminder-chips">
              <button
                className={`chip${snap.synced.defaultEventReminder == null ? ' is-on' : ''}`}
                onClick={() => void call('synced:update', { defaultEventReminder: null })}
              >
                Calendar default
              </button>
              {EVENT_REMINDER_OPTIONS.map((o) => {
                const cur = snap.synced.defaultEventReminder
                const on = !!cur?.includes(o.value)
                return (
                  <button
                    key={o.value}
                    className={`chip${on ? ' is-on' : ''}`}
                    onClick={() => {
                      const set = new Set(cur ?? [])
                      if (on) set.delete(o.value)
                      else set.add(o.value)
                      void call('synced:update', { defaultEventReminder: [...set].sort((a, b) => a - b) })
                    }}
                  >
                    {o.label}
                  </button>
                )
              })}
              <button
                className={`chip${snap.synced.defaultEventReminder?.length === 0 ? ' is-on' : ''}`}
                onClick={() => void call('synced:update', { defaultEventReminder: [] })}
              >
                None
              </button>
            </div>
          </Row>
          <Row label="Snooze length" desc="For urgent alarms (you can still pick 5 or 10 on the alarm).">
            <div className="segmented">
              {[5, 10, 15].map((m) => (
                <button key={m} className={snap.synced.snoozeMinutes === m ? 'is-on' : ''} onClick={() => void call('synced:update', { snoozeMinutes: m })}>
                  {m} min
                </button>
              ))}
            </div>
          </Row>
          <Row label="Notifications" desc="Reminders while the app runs (also from the tray with the window closed).">
            <Toggle on={settings.notifications} onChange={(v) => void updateSettings({ notifications: v })} />
          </Row>
          <Row label="Urgent alarm" desc="Mark a task or event as Urgent and its reminder fills the screen until you swipe it.">
            <button className="btn btn--small" onClick={() => void call('alarm:test')}>
              <Siren size={14} /> Try it
            </button>
          </Row>
        </Section>

        <TaskSyncSection />

        <Section title="APPEARANCE">
          <Row label="Theme" desc="Same themes as Lamboorg Drive.">
            <div className="theme-cards">
              {(['light', 'dark'] as ThemeName[]).map((t) => (
                <button key={t} className={`theme-card theme-card--${t}${settings.theme === t ? ' is-on' : ''}`} onClick={() => void updateSettings({ theme: t })}>
                  <span className="theme-card__preview">
                    <span className="tp-side" />
                    <span className="tp-main">
                      <span className="tp-line" />
                      <span className="tp-line tp-line--short" />
                      <span className="tp-btn" />
                    </span>
                  </span>
                  <span className="theme-card__label">
                    {t === 'light' ? <Sun size={13} /> : <Moon size={13} />} {t === 'light' ? 'Light' : 'Dark'}
                  </span>
                </button>
              ))}
            </div>
          </Row>
          <Row label="24-hour clock">
            <Toggle on={settings.clock24} onChange={(v) => void updateSettings({ clock24: v })} />
          </Row>
          <Row label="Week starts on">
            <div className="segmented">
              <button className={settings.weekStart === 1 ? 'is-on' : ''} onClick={() => void updateSettings({ weekStart: 1 })}>
                Monday
              </button>
              <button className={settings.weekStart === 7 ? 'is-on' : ''} onClick={() => void updateSettings({ weekStart: 7 })}>
                Sunday
              </button>
            </div>
          </Row>
          <Row label="Show finished tasks">
            <Toggle on={settings.showDone} onChange={(v) => void updateSettings({ showDone: v })} />
          </Row>
          <Row label="Sound when a task is done" desc="A short ding when you tick something off.">
            <Toggle on={settings.completionSound} onChange={(v) => void updateSettings({ completionSound: v })} />
          </Row>
        </Section>

        <Section title="VOICE">
          <Row label="Talk button language" desc="Offline recognition, nothing leaves your PC. The model downloads once (about 40 MB). Japanese text you've typed switches it to Japanese automatically.">
            <div className="segmented">
              <button className={settings.voiceLang === 'en' ? 'is-on' : ''} onClick={() => void updateSettings({ voiceLang: 'en' })}>
                English
              </button>
              <button className={settings.voiceLang === 'ja' ? 'is-on' : ''} onClick={() => void updateSettings({ voiceLang: 'ja' })}>
                日本語
              </button>
            </div>
          </Row>
        </Section>

        <AppSection />
      </div>
    </div>
  )
}

function ProtonAccount() {
  const snap = useSnapshot()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [code, setCode] = useState('')
  const step = snap.signIn
  const s = snap.calendarSync

  if (snap.account) {
    return (
      <Section title="PROTON CALENDAR">
        <Row label={snap.account.email || 'Signed in'} desc={<span className={s.error ? 'status-line is-error' : 'status-line'}>{s.error ? s.error : s.running ? 'Syncing…' : `End-to-end encrypted · synced ${relativeTime(s.lastSync)}`}</span>}>
          <div className="row">
            <button className="btn btn--small" onClick={() => void call('cal:sync')}>
              <RefreshCw size={13} /> Sync
            </button>
            <button
              className="btn btn--small btn--danger-ghost"
              onClick={async () => {
                if (await confirm({ title: 'Sign out of Proton?', message: 'Proton calendars are removed from this PC. Your to-dos stay.', confirmLabel: 'Sign out', danger: true })) await call('auth:signOut')
              }}
            >
              <LogOut size={13} /> Sign out
            </button>
          </div>
        </Row>
      </Section>
    )
  }

  const busy = step.kind === 'working'
  return (
    <Section title="PROTON CALENDAR">
      {(step.kind === 'idle' || step.kind === 'working' || step.kind === 'failed') && (
        <Row label="Sign in with Proton" desc="Same login as the phone and Lamboorg Drive. Your password never leaves this PC (SRP)." stack>
          <div className="grid2">
            <input className="input" placeholder="Proton email" value={email} onChange={(e) => setEmail(e.target.value)} autoComplete="username" />
            <input
              className="input"
              type="password"
              placeholder="Password"
              value={password}
              autoComplete="current-password"
              onChange={(e) => setPassword(e.target.value)}
              onKeyDown={(e) => e.key === 'Enter' && email && password && void call('auth:signIn', email, password)}
            />
          </div>
          <div className="row">
            <button className="btn btn--primary" disabled={!email || !password || busy} onClick={() => void call('auth:signIn', email, password)}>
              <ShieldCheck size={14} /> {busy ? 'Signing in…' : 'Sign in'}
            </button>
            {step.kind === 'failed' && <span className="status-line is-error">{step.message}</span>}
          </div>
        </Row>
      )}
      {step.kind === 'verification' && (
        <Row label="Proton wants a quick check" desc="Finish it in the window that opened. If you closed it, open it again.">
          <div className="row">
            <button className="btn btn--primary btn--small" onClick={() => void call('auth:openVerification')}>
              Open verification
            </button>
            <button className="btn btn--small" onClick={() => void call('auth:cancel')}>
              Cancel
            </button>
          </div>
        </Row>
      )}
      {(step.kind === 'twoFactor' || step.kind === 'mailboxPassword') && (
        <Row label={step.kind === 'twoFactor' ? 'Two-factor code' : 'Mailbox password'} desc={step.kind === 'twoFactor' ? 'The 6-digit code from your authenticator app.' : 'Your account uses a second (mailbox) password.'}>
          <div className="row">
            <input
              autoFocus
              className="input"
              style={{ width: 170 }}
              type={step.kind === 'twoFactor' ? 'text' : 'password'}
              inputMode={step.kind === 'twoFactor' ? 'numeric' : undefined}
              value={code}
              onChange={(e) => setCode(e.target.value)}
              onKeyDown={(e) => {
                if (e.key !== 'Enter' || !code) return
                void call(step.kind === 'twoFactor' ? 'auth:twoFactor' : 'auth:mailboxPassword', code)
                setCode('')
              }}
            />
            <button
              className="btn btn--primary btn--small"
              disabled={!code}
              onClick={() => {
                void call(step.kind === 'twoFactor' ? 'auth:twoFactor' : 'auth:mailboxPassword', code)
                setCode('')
              }}
            >
              Continue
            </button>
            <button className="btn btn--small" onClick={() => void call('auth:cancel')}>
              Cancel
            </button>
          </div>
        </Row>
      )}
    </Section>
  )
}

function CalendarLinks() {
  const snap = useSnapshot()
  const [name, setName] = useState('')
  const [url, setUrl] = useState('')
  const [busy, setBusy] = useState(false)
  const add = async () => {
    setBusy(true)
    try {
      await call('cal:addLink', name.trim() || 'Calendar', url.trim())
      setName('')
      setUrl('')
      toast('Calendar added', 'success')
    } catch (e) {
      toastError(e)
    } finally {
      setBusy(false)
    }
  }
  return (
    <Section title="CALENDAR LINKS (READ-ONLY)">
      {snap.icsLinks.map((l) => (
        <Row key={l.id} label={l.name} desc="Read-only link. You can still set your own reminders and Urgent on its events.">
          <button className="icon-btn" aria-label="Remove" onClick={async () => (await confirm({ title: `Remove “${l.name}”?`, confirmLabel: 'Remove', danger: true })) && call('cal:removeLink', l.id)}>
            <Trash2 size={15} />
          </button>
        </Row>
      ))}
      <Row label="Add a calendar link" desc="A Proton “share with anyone” link or any .ics address." stack>
        <div className="row">
          <input className="input" style={{ width: 160 }} placeholder="Name" value={name} onChange={(e) => setName(e.target.value)} />
          <input className="input grow" placeholder="https://…" value={url} onChange={(e) => setUrl(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && url && add()} />
          <button className="btn btn--small" disabled={!url || busy} onClick={add}>
            <CalendarPlus size={14} /> Add
          </button>
        </div>
      </Row>
    </Section>
  )
}

const METHODS: { id: SyncMethod; label: string; icon: ReactNode }[] = [
  { id: 'off', label: 'Off', icon: null },
  { id: 'proton_drive', label: 'Proton Drive', icon: <Cloud size={13} /> },
  { id: 'webdav', label: 'WebDAV', icon: <HardDrive size={13} /> },
  { id: 'server', label: 'Own server', icon: <Server size={13} /> },
  { id: 'file', label: 'File', icon: <FileText size={13} /> }
]

function TaskSyncSection() {
  const settings = useSettings()
  const snap = useSnapshot()
  const cfg = settings.taskSync
  const st = snap.taskSync
  const [pass, setPass] = useState('')
  const [secret, setSecret] = useState('')
  const [url, setUrl] = useState(cfg.url)
  const [user, setUser] = useState(cfg.user)
  useEffect(() => {
    setUrl(cfg.url)
    setUser(cfg.user)
  }, [cfg.url, cfg.user])
  const setCfg = (patch: Partial<typeof cfg>) => void updateSettings({ taskSync: { ...cfg, ...patch } })

  return (
    <Section title="TO-DO SYNC · END-TO-END ENCRYPTED">
      <Row label="Sync through" desc="Tasks, projects, timers, urgent flags and these settings sync with the phone. Smart merge, nothing gets overwritten." stack>
        <div className="row" style={{ flexWrap: 'wrap' }}>
          {METHODS.map((m) => (
            <button key={m.id} className={`chip${cfg.method === m.id ? ' is-on' : ''}`} style={{ height: 30, padding: '0 12px' }} onClick={() => setCfg({ method: m.id })}>
              {m.icon} {m.label}
            </button>
          ))}
        </div>
        {cfg.method === 'proton_drive' && (
          <div className={snap.account ? 'status-line' : 'status-line is-error'}>
            {snap.account ? 'Uses your Proton sign-in. File: My files › Lamboorg › lamboorg-tasks.lmb (same as the phone).' : 'Sign in to Proton above first.'}
          </div>
        )}
        {(cfg.method === 'webdav' || cfg.method === 'server') && (
          <>
            <input className="input" placeholder={cfg.method === 'webdav' ? 'https://cloud.example.com/remote.php/dav/files/me/lamboorg-tasks.lmb' : 'https://sync.example.com/tasks'} value={url} onChange={(e) => setUrl(e.target.value)} onBlur={() => url !== cfg.url && setCfg({ url: url.trim() })} />
            <div className="row">
              {cfg.method === 'webdav' && <input className="input grow" placeholder="User" value={user} onChange={(e) => setUser(e.target.value)} onBlur={() => user !== cfg.user && setCfg({ user: user.trim() })} />}
              <input className="input grow" type="password" placeholder={st.hasSecret ? '•••••••• (saved)' : cfg.method === 'webdav' ? 'Password / app password' : 'Access token'} value={secret} onChange={(e) => setSecret(e.target.value)} />
              <button
                className="btn btn--small"
                disabled={!secret}
                onClick={() => {
                  void call('tasksync:setSecret', secret).then(() => toast('Saved'))
                  setSecret('')
                }}
              >
                Save
              </button>
            </div>
          </>
        )}
        {cfg.method === 'file' && (
          <div className="row">
            <input className="input grow" readOnly value={cfg.filePath} placeholder="e.g. a file inside your Syncthing folder" />
            <button
              className="btn btn--small"
              onClick={async () => {
                const p = await call('app:pickFile', false)
                if (p) setCfg({ filePath: p })
              }}
            >
              Open…
            </button>
            <button
              className="btn btn--small"
              onClick={async () => {
                const p = await call('app:pickFile', true)
                if (p) setCfg({ filePath: p })
              }}
            >
              New…
            </button>
          </div>
        )}
      </Row>
      <Row label="Sync passphrase" desc={st.hasPassphrase ? 'Set. Use the same one on every device. Nobody can read the file without it.' : 'Pick one and use the same on your phone. It encrypts everything before it leaves this PC.'}>
        <div className="row">
          <input className="input" style={{ width: 200 }} type="password" placeholder={st.hasPassphrase ? '•••••••• (set)' : 'At least 8 characters'} value={pass} onChange={(e) => setPass(e.target.value)} />
          <button
            className="btn btn--small"
            disabled={pass.length < 8}
            onClick={() =>
              void call('tasksync:setPassphrase', pass)
                .then(() => {
                  setPass('')
                  toast('Passphrase saved')
                })
                .catch(toastError)
            }
          >
            Save
          </button>
        </div>
      </Row>
      <Row
        label="Same Wi-Fi"
        desc={
          st.peers.length
            ? `Syncs directly with: ${st.peers.map((p) => p.name).join(', ')}`
            : 'Finds the phone app on your network and syncs directly, no server needed.'
        }
      >
        <div className="row">
          {cfg.lan ? <Wifi size={15} className="muted" /> : <Network size={15} className="muted" />}
          <Toggle on={cfg.lan} onChange={(v) => setCfg({ lan: v })} />
        </div>
      </Row>
      <Row label="Status" desc={<span className={st.error ? 'status-line is-error' : 'status-line'}>{st.error ?? (st.running ? 'Syncing…' : `Last sync ${relativeTime(st.lastSync)}`)}</span>}>
        <button className="btn btn--small" disabled={st.running} onClick={() => void call('tasksync:now')}>
          <RefreshCw size={13} /> Sync now
        </button>
      </Row>
    </Section>
  )
}

function AppSection() {
  const settings = useSettings()
  const snap = useSnapshot()
  const [upd, setUpd] = useState<UpdateStatus>({ state: 'idle' })
  useEffect(() => {
    void call('update:status').then(setUpd)
    return bridge.on('update', setUpd)
  }, [])
  const updText =
    upd.state === 'checking'
      ? 'Checking…'
      : upd.state === 'available'
        ? `Version ${upd.version} is available`
        : upd.state === 'downloading'
          ? `Downloading ${upd.version}… ${upd.percent ?? 0}%`
          : upd.state === 'ready'
            ? `Version ${upd.version} is ready`
            : upd.state === 'none'
              ? 'You have the latest version'
              : upd.state === 'unsupported'
                ? 'Updates work in the AppImage build'
                : upd.state === 'error'
                  ? (upd.message ?? 'Update check failed')
                  : `Version ${snap.version}`
  return (
    <Section title="APP">
      <Row label="Keep running in the tray" desc="Closing the window keeps reminders and urgent alarms working. Quit from the tray menu.">
        <Toggle on={settings.closeToTray} onChange={(v) => void updateSettings({ closeToTray: v })} />
      </Row>
      <Row label="Start at login" desc="Starts hidden in the tray, so alarms work right after you log in.">
        <Toggle on={settings.autostart} onChange={(v) => void updateSettings({ autostart: v })} />
      </Row>
      <Row label="Install updates automatically">
        <Toggle on={settings.autoUpdate} onChange={(v) => void updateSettings({ autoUpdate: v })} />
      </Row>
      <Row label="Updates" desc={<span className={upd.state === 'error' ? 'status-line is-error' : 'status-line'}>{updText}</span>}>
        {upd.state === 'ready' ? (
          <button className="btn btn--primary btn--small" onClick={() => void call('update:restart')}>
            Restart to update
          </button>
        ) : upd.state === 'available' ? (
          <button className="btn btn--small" onClick={() => void call('update:download')}>
            Download
          </button>
        ) : (
          <button className="btn btn--small" disabled={upd.state === 'checking' || upd.state === 'downloading'} onClick={() => void call('update:check')}>
            <RefreshCw size={13} /> Check now
          </button>
        )}
      </Row>
      <Row label="Lamboorg Calendar" desc={`Version ${snap.version} · github.com/Lamboorg/lamboorg-calendar`}>
        <button className="btn btn--small" onClick={() => void call('app:openExternal', 'https://github.com/Lamboorg/lamboorg-calendar')}>
          <Link2 size={13} /> GitHub
        </button>
      </Row>
      <Row label="Reminders while closed" desc="Notifications and alarms come from the tray app. If you quit it completely, the phone still rings.">
        <Bell size={16} className="muted" />
      </Row>
    </Section>
  )
}
