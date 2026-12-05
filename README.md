# Lamboorg Calendar

Android calendar + to-do app with the Lamboorg look (white/OLED-black, true-black dark mode).
Proton Calendar first, end-to-end encrypted, with reminders that actually fire on de-Googled phones.

## Features

- **Proton Calendar**: sign in through Proton's own page in your browser (same session-fork flow as
  the official Proton Drive CLI). Events are decrypted on the phone; new and edited events are
  encrypted and signed on the phone before they go to Proton.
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
- **Self-updating**: checks GitHub releases, downloads and installs new versions (Android asks you
  to confirm the first time).

## Install

With [Obtainium](https://github.com/ImranR98/Obtainium): add `https://github.com/Lamboorg/lamboorg-calendar`.
Or download the APK from [Releases](https://github.com/Lamboorg/lamboorg-calendar/releases).

First run: **Settings → Sign in with Proton**, finish signing in in the browser, come back.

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

- To-do sync between devices (Proton Drive, Cloudflare, your own server, local network),
  end-to-end encrypted, merging by task UUID, done state and timestamps.
- Linux app that syncs with this one.
