# ZeroSync

Offline-first, private, pure-black AMOLED Android app. Kotlin + Jetpack Compose.
The developer is new to Kotlin/Android: explain briefly, keep code simple.

## Environment (no Android Studio)
- Editor: VS Code only. Build with the Gradle wrapper from the terminal.
- Android SDK via command-line tools (`sdkmanager`), device via `adb`. See `docs/setup.md`.
- JDK 21, Kotlin 2.4.x, Gradle 9.x. AGP decides compatible versions.
- Test device: Redmi Turbo 4, Android 16 (API 36), HyperOS 3. See `docs/device.md`.

## Commands
- Build debug: `./gradlew assembleDebug`
- Install on phone: `./gradlew installDebug`
- Unit tests: `./gradlew test`
- Lint: `./gradlew lint`
- Performance claims: only after testing a release build (`./gradlew assembleRelease`).

## APK signing: DEBUG MODE (for now only)
- **IMPORTANT: DEBUG MODE.** Every APK uses the SAME signature as the app on the phone: the DEBUG key
  (`~/.android/debug.keystore`, SHA-256 `7fdf09a5…`). Any other key conflicts and forces an
  uninstall = the user's data is lost.
- Update APK: `./gradlew assembleRelease -PsignWithDebug` (bump `versionCode` first).
  Output: `app/build/outputs/apk/release/app-release.apk`.
- Before building any APK: first say which one ("release, debug-signed") and wait for the
  user to say go. Don't build until told.
- Temporary: in future the app moves to the release key (`keystore.properties`). Only switch
  when the user says so; until then never use the release key.

## Hard rules
- NEVER add the `INTERNET` permission. App must work fully offline.
- No data in/out to other apps: no exported components (except those Android requires
  for the default-dialer and default-SMS roles), no ContentProviders, no share intents, backups disabled.
  Exception: Camera's per-file Public switch copies a file to shared storage (user-approved).
  Exception: Backup/Restore uses Android's "Save to…"/"Open…" picker, only for that feature (user-approved 2026-12-08).
- Ask before adding ANY dependency, SDK, or Gradle plugin: use the `package-decision` skill.
- Features with real trade-offs: ask priority first (see `package-decision` skill).
- No animations by default. Approved exceptions: 120 ms pop-in of the music hold menu; 1.2 s count-up of the music time ring on open (display only); call answer-bar handle glide (≤180 ms); 200 ms slide of the camera mode strip (Passport · ID · PDF). No background work, services, or polling unless approved (approved: alarm scheduling + boot re-schedule + ringing service, see docs/features/alarm.md).
- Prefer Android/Jetpack built-ins over third-party packages.
- Adaptive layouts only; never hardcode screen pixel sizes.
- Portrait only: every activity has `screenOrientation="portrait"`; never use auto-rotate (user rule).
  Exceptions (fixed landscape, never the sensor): the PowerPoint slideshow while open; the Gallery
  feed Rotate button while on (default off, user-toggled); the same Rotate button on a Files video
  (default off, user-approved 2026-12-08).
- Handle backgrounding, process death, config changes, low memory.

## Where things live (read only what the task needs)
- Feature specs: `docs/features/<feature>.md` (phone, contacts, gallery, music, files, camera, messages, alarm)
- Architecture & navigation: `docs/architecture.md`
- Open questions / decisions log: `docs/decisions.md`
- Theme/UI rules auto-load from `.claude/rules/` when editing UI files.

## Workflow
- One feature per session. Read that feature's spec before coding.
- Plan first for anything touching more than ~3 files.
- If a spec is empty or unclear, ask instead of guessing.
