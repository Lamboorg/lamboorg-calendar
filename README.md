# Lamboorg Calendar

Android calendar + to-do app with the Lamboorg look (white/OLED-black, true-black dark mode).
Proton Calendar first, end-to-end encrypted, with reminders that actually fire on de-Googled phones.

## Features

- **Proton Calendar**: sign in with your Proton email, password and 2FA code. It uses SRP like
  proton.me, so the password never leaves the phone. (Proton's browser sign-in for third-party
  apps only grants Drive access, so it can't be used for the calendar.) Events are decrypted on
  the phone; new and edited events are encrypted and signed on the phone before they go to Proton.
- **Calendar links (no sign-in)**: add Proton Calendar's "Share with anyone" link, or any
  iCal/ICS link, as a read-only calendar. You get the events, the phone calendar mirror and
  Lamboorg reminders without signing in.
- **Two-way sync**: local edits are pushed first, then the server is pulled. If both sides changed
  an event, the newer change wins; events are only removed locally once the server confirms it twice.
- **Reminders without Google**: exact alarms scheduled on the phone (re-armed after reboot and clock
  changes). Works the same with or without Google Play services. Snooze from the notification.
- **Phone calendar**: optional read-only mirror into Android's calendar so other apps and widgets
  show your Proton events (reminders still come from Lamboorg, so no double alerts).
- **To-dos**: tap the red **Add task** button to type, or **hold it and talk**. Say something like
  "call mom tomorrow at 5pm" or 「明日の午後3時に歯医者」: the day and time are pulled out and a
  reminder is set. Uses the phone's speech service if there is one, otherwise offline Vosk models
  (40–48 MB, downloaded on first use). English and Japanese.
- **To-do sync** between devices, end-to-end encrypted with your sync passphrase: WebDAV
  (Nextcloud etc.), a tiny server you run yourself or on Cloudflare (`server/`), a file from
  Android's file picker (Syncthing folder etc.), and directly with other Lamboorg devices on the
  same Wi-Fi. Changes are merged by task UUID, done state and timestamps, never overwritten.
  Format: [docs/SYNC_FORMAT.md](docs/SYNC_FORMAT.md).
- **Self-updating**: checks GitHub releases, downloads and installs new versions (Android asks you
  to confirm the first time).

## Install

With [Obtainium](https://github.com/ImranR98/Obtainium): add `https://github.com/Lamboorg/lamboorg-calendar`.
Or download the APK from [Releases](https://github.com/Lamboorg/lamboorg-calendar/releases).

First run: **Settings → Proton account**, sign in. For to-do sync: **Settings → To-do sync**, set a
passphrase (same on every device) and pick how to sync.

## Building

CI (`.github/workflows/android.yml`) builds the APK, runs the unit tests and checks the OpenPGP
output against openpgp.js (the library Proton's web apps use). Locally:

```fish
./gradlew testDebugUnitTest assembleRelease
```

### Releasing

Bump `appVersionName` and `appVersionCode` in `gradle.properties` and push to `main`.
CI publishes a GitHub release for every new version.

### Signing

Without secrets, builds are signed with the development key in `signing/` (public, fine for testing).
For your own key, add these repository secrets: `LAMBOORG_KEYSTORE_B64` (base64 of the .jks),
`LAMBOORG_KEYSTORE_PASSWORD`, `LAMBOORG_KEY_ALIAS`, `LAMBOORG_KEY_PASSWORD`.
Switching keys means uninstalling once, because Android only accepts updates signed with the same key.

## Layout

```
app/src/main/java/com/lamboorg/calendar/
  proton/     sign-in, API client, keys, event encryption/decryption
  crypto/     OpenPGP on Bouncy Castle
  ical/       iCalendar parser/serializer, RRULE expansion
  sync/       Proton two-way sync, background worker
  reminders/  exact-alarm scheduler and notifications
  phone/      mirror into Android's calendar
  speech/     hold-to-talk (system or Vosk) and the EN/JA task parser
  update/     GitHub release updater
  ui/         Compose UI, themes in ui/theme
tools/pgp-interop/  openpgp.js test vectors and verifier
```

## Next

- Native Proton Drive as a to-do sync target.
- Linux app that syncs with this one.
