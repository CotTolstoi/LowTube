# LowTube — instructions for coding agents (Android branch)

Read `android/ROADMAP_UK.md`, `android/ANDROID_FEATURE_PARITY_UK.md`, `android/ANDROID_RESOURCE_PROFILE_UK.md` and `android/GOOGLE_SIGN_IN_SETUP_UK.md` before changes.
The `android-main` branch is dedicated to the **Android** application in `android/` (Kotlin, Jetpack Compose, AndroidX Media3, SQLite, `minSdk 23`, current snapshot `0.1.137-android-dev`, `versionCode 138`, including 403 quality-switch client exclusion awaiting bounded <= 2 min acceptance and a roadmap release entry).
The stable **Windows** WinForms `0.12.3` client lives on the `lowtube-main` branch. **Do not edit Windows `src/` on `android-main`.**

## User requirements

- Communicate in Ukrainian. Preserve all existing Android features; never remove a feature silently.
- Discuss substantial functional/architectural changes before implementing them.
- Target Android 6.0+ (`minSdk 23`, one unified feature set with API-appropriate fallbacks) and the user's physical **Xiaomi Pad 6 (`pipa`, `23043RP34G`, API 33)** alongside API 23/33 AVDs.
- **No equalizer on Android:** the user explicitly decided (2026-11-17) not to port EQ to Android. Do not add Android EQ UI or DSP.
- **No LowForge / no external resolver:** do not use LowForge or integrate an external resolver; QuickJS is allowed as the isolated JS engine.
- English is default UI; preserve English/Ukrainian/Russian catalogs (`Verify-LocaleResourceParity.ps1`) and light/dark themes.
- **Google sign-in & privacy:** Google Cloud branding name is `LowStream` with package `com.lowtube.android`. Credential Manager identity sign-in and `youtube.readonly` subscription sync work when local builds pass `-PgoogleSignInConfigured=true` and `-PgoogleWebClientId=<web-client-id>` or set them in untracked `android/local.properties` (priority: `-P -> local.properties -> default`; see `android/GOOGLE_SIGN_IN_SETUP_UK.md`). Never copy Windows/browser cookies automatically, never use embedded WebView sign-in, never bundle microG or third-party OAuth client IDs, and never commit/print client secrets, real client IDs, private e-mails, tokens, cookies or user data.

## Git workflow

- Follow `GIT_WORKFLOW_UK.md`. Start by checking `git status --short --branch`; preserve any existing local changes.
- Use one task branch from `android-main` per Android code or documentation task; merge completed task branches into `android-main` only after review and relevant validation.
- Clean `origin` (`CotTolstoi/LowTube`) tracks `origin/lowtube-main`, `origin/android-main`, and `origin/experiment/new-ui-0124` (former unrelated branches moved to `LowTube-archive`). Never merge `origin/lowtube-main` or archive release branches into `android-main`, and never overwrite Windows files from this branch.
- Stage explicit reviewed paths, not the whole workspace by default. Never commit `.apk`, `.gradle`, `build/`, user data, local diagnostics or secrets into code branches.
- Do not push changes (`git push`) or modify remote branches without an explicit user request.
- Use small commits with `<type>: <short description>` messages. Report the commit and validation result when finishing a task.

## Implementation and testing boundaries

- Build and test from `android/` using offline Gradle where cached:
  - `.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest --offline --no-configuration-cache`
  - `.\gradlew.bat :app:testDebugUnitTest --offline --no-configuration-cache`
- **NEVER run `connectedDebugAndroidTest` against a physical device (including Xiaomi Pad 6):** MIUI triggers `AdbInstallActivity` for the test package and risks uninstalling/resetting `com.lowtube.android`. Run instrumentation tests on AVDs only; on a physical device use `adb install -r` for `app-debug.apk` only when requested, without clearing data, and return LowTube `MainActivity` to the foreground afterward.
- **Strict playback test cap:** launch video playback only when player behavior changed; **never let a video play to completion** — stop well before the end (at most 2 minutes, and within the first few seconds for Shorts/short clips).
- Keep requested decoder preference separate from verified actual decoder; do not claim GPU/performance improvements without measured evidence (`android/tools/Measure-ResourceUsage.ps1`).
- Separate build, unit tests, AVD instrumentation and physical device observations in every report.
- `handoff/ANDROID_*.md` here are pointers only; the authoritative Android docs live in `android/`.
