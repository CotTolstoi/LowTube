# LowTube — instructions for coding agents (Android branch)

Read `ROADMAP_UK.md`, `ANDROID_FEATURE_PARITY_UK.md` and `ANDROID_RESOURCE_PROFILE_UK.md` before changes.
The `android-main` branch is a clean **Android-only** branch dedicated to the Android application at the repository root (Kotlin, Jetpack Compose, AndroidX Media3, SQLite, `minSdk 23`, current snapshot `0.1.137-android-dev`, `versionCode 138`).
The **Windows** WinForms client lives separately on the `lowtube-main` branch. Merging `android-main` into `lowtube-main` (or `lowtube-main` into `android-main`) is forbidden.

## User requirements

- Communicate in Ukrainian. Preserve all existing Android features; never remove a feature silently.
- Discuss substantial functional/architectural changes before implementing them.
- Target Android 6.0+ (`minSdk 23`, one unified feature set with API-appropriate fallbacks) and the user's physical **Xiaomi Pad 6 (`pipa`, `23043RP34G`, API 33)** alongside API 23/33 AVDs.
- **No equalizer on Android:** the user explicitly decided (2026-11-17) not to port EQ to Android. Do not add Android EQ UI or DSP.
- **No LowForge / no external resolver:** do not use LowForge or integrate an external resolver; QuickJS is allowed as the isolated JS engine.
- English is default UI; preserve English/Ukrainian/Russian catalogs (`Verify-LocaleResourceParity.ps1`) and light/dark themes.
- **YouTube session & privacy:** LowStream uses an embedded WebView login (`YouTubeBrowserLoginDialog`) and Netscape `cookies.txt` import persisted locally inside `YouTubeBrowserSessionStore` (AES-256-GCM in `noBackupFilesDir`), with guest fallback when signed out. Deprecated Google OAuth / Credential Manager / YouTube Data API v3 flows have been removed. Never auto-read external browser cookies, never bundle third-party OAuth client IDs or microG, and never commit/print client secrets, private e-mails, tokens, cookies or user data.

## Git workflow

- Start by checking `git status --short --branch`; preserve any existing local changes.
- Use one task branch from `android-main` per Android code or documentation task; merge completed task branches into `android-main` only after review and relevant validation.
- Clean `origin` (`CotTolstoi/LowTube`) tracks `origin/lowtube-main`, `origin/android-main`, and `origin/experiment/new-ui-0124` (former unrelated branches moved to `LowTube-archive`). `android-main` is Android-only: never merge `origin/lowtube-main` or archive release branches into `android-main`, and never merge `android-main` into `lowtube-main`.
- Stage explicit reviewed paths, not the whole workspace by default. Never commit `.apk`, `.gradle`, `build/`, user data, local diagnostics or secrets into code branches.
- Do not push changes (`git push`) or modify remote branches without an explicit user request.
- Use small commits with `<type>: <short description>` messages. Report the commit and validation result when finishing a task.

## Implementation and testing boundaries

- Build and test from the repository root using offline Gradle where cached:
  - `.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-configuration-cache`
  - `.\gradlew.bat :app:testDebugUnitTest --offline --no-configuration-cache`
- **NEVER run `connectedDebugAndroidTest` against a physical device (including Xiaomi Pad 6):** MIUI triggers `AdbInstallActivity` for the test package and risks uninstalling/resetting `com.lowtube.android`. Run instrumentation tests on AVDs only; on a physical device use `adb install -r` for `app-debug.apk` only when requested, without clearing data, and return LowTube `MainActivity` to the foreground afterward.
- **Strict playback test cap:** launch video playback only when player behavior changed; **never let a video play to completion** — stop well before the end (at most 2 minutes, and within the first few seconds for Shorts/short clips).
- Keep requested decoder preference separate from verified actual decoder; do not claim GPU/performance improvements without measured evidence (`tools/Measure-ResourceUsage.ps1`).
- Separate build, unit tests, AVD instrumentation and physical device observations in every report.
- Authoritative Android docs live at the repository root (`ROADMAP_UK.md`, `ANDROID_FEATURE_PARITY_UK.md`, `ANDROID_RESOURCE_PROFILE_UK.md`, `TEST_READY.md`), and the project overview is in `README.md`.
