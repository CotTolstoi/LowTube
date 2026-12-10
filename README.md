# LowTube for Android

A standalone, lightweight Android YouTube client built with Jetpack Compose and Media3, targeting **Android 6.0+ (`minSdk 23`, `targetSdk 36`)** with a focus on low RAM usage, controlled network overhead, and smooth playback on older or resource-constrained hardware. It operates directly against YouTube without external proxy servers or third-party backend services.

<!-- TODO: add screenshots (e.g., 1) Unified Feed & Search, 2) Watch Screen with HUD & Quality Controls, 3) Channel Screen or Downloads & Library) -->

## Key Features & Architecture

LowTube Android is structured as a single-module (`:app`) Jetpack Compose application with manual dependency wiring (no DI framework or Room runtime overhead).

- **Modern UI & Navigation:** Built entirely with Jetpack Compose (Material 3, light/dark themes, vector drawables) and AndroidX Navigation3. `AndroidView` is used only where required for `PlayerView` and the login `WebView`.
- **Direct Stream Resolution & JS Deobfuscation:** Resolves streams directly via YouTube InnerTube clients (`ANDROID`, `WEB`, `IOS`, `ANDROID_VR`, `MWEB`, `WATCH_PAGE`) with `403` quality-switch fallback. Embeds **QuickJS** (`quickjs-kt-android`) to execute `base.js` `n`-parameter and `signatureCipher` transforms locally in isolation.
- **Resource-Conscious Media3 Playback:** Powered by ExoPlayer (`Media3`) inside a foreground `MediaSessionService` (`PlaybackService`) supporting background playback, audio-only mode, Picture-in-Picture (API 26+, auto-enter on API 31+), mini-player, Shorts vertical feed, chapters, external SAF/YouTube captions, variable speed (`0.25x–2x`), and seek gestures. Defaults prioritize stability on modest hardware: 720p / 30 fps / H.264 preferences, bounded `DefaultLoadControl` RAM buffering (64 MiB default, 4 MiB back-buffer), finite HTTP Range chunking (`GoogleVideoRangeDataSource`), and a built-in decoder benchmark screen.
- **Browser-Session Authentication:** Supports optional account sync (personalized feed, history, subscriptions, Watch Later, Liked videos, ratings) via an embedded WebView session auto-importer or manual `cookies.txt` import, with guest-mode fallback. Session cookies are encrypted locally with **AES-256-GCM** inside `noBackupFilesDir`.
- **Local Storage & Background Work:** Uses raw `SQLiteOpenHelper` (`lowtube-library.db`) for watch history, local subscriptions, playlists, queue management, and library/settings export-import. Uses `WorkManager` for periodic subscription feed refreshes.
- **Downloads & Native Audio Transcoding:** Dedicated foreground `DownloadService` with a SQLite job queue, configurable speed limits, Storage Access Framework (SAF) destination support, MP4/WebM track muxing, and optional MP3 transcoding compiled via **Android NDK / CMake** (`libmp3lame` + JNI).
- **Localization:** Full string parity across English, Ukrainian, and Russian.

## Tech Stack

| Category | Technology / Version |
|---|---|
| Language & Toolchain | Kotlin `2.4.10`, JVM Toolchain `21`, Core Library Desugaring `2.1.5` |
| Build System | Gradle `9.4.1`, Android Gradle Plugin `9.2.0`, R8 minification & resource shrinking (`release`) |
| Android SDK | `minSdk 23` (Android 6.0), `targetSdk 36`, `compileSdk 36` |
| Native (NDK) | NDK `28.2.13676358`, CMake `3.22.1`, `libmp3lame` (JNI) |
| UI & Navigation | Jetpack Compose BOM `2026.03.01` (Material 3), Activity Compose `1.13.0`, Lifecycle `2.10.0`, Navigation3 `1.0.1` |
| Media & Player | AndroidX Media3 `1.11.0` (`exoplayer`, `hls`, `dash`, `ui`, `session`, `muxer`) |
| JS Execution | `io.github.dokar3:quickjs-kt-android:1.0.15` |
| Networking & Images | OkHttp `4.12.0`, `HttpURLConnection`, Coil 3 `3.4.0` |
| Storage & Background | Android `SQLiteOpenHelper`, WorkManager `2.11.2` |

## Build & Run

### Prerequisites

- **JDK 21**
- **Android SDK** with Platform API 36
- **Android NDK `28.2.13676358`** and **CMake `3.22.1`** (required to compile `libmp3lame` / `liblowtube_lame.so`)

### Gradle Commands

Run all commands from the `android/` directory (use `.\gradlew.bat` on Windows):

```bash
cd android

# Build debug APK
./gradlew :app:assembleDebug

# Build release APK (R8 minification & resource shrinking enabled)
./gradlew :app:assembleRelease

# Run JVM unit tests
./gradlew :app:testDebugUnitTest

# Compile Android instrumentation tests
./gradlew :app:compileDebugAndroidTestKotlin

# Run instrumentation tests on a connected AVD/emulator (avoid physical MIUI devices)
./gradlew :app:connectedDebugAndroidTest
```

For signed release builds, provide `releaseStoreFile`, `releaseStorePassword`, `releaseKeyAlias`, and `releaseKeyPassword` via Gradle `-P` properties or `android/local.properties`.

## Roadmap & Known Limitations

- **ExoPlayer Disk Cache & Resource Hardening:** Playback currently relies on a bounded in-memory buffer without a persistent `SimpleCache` layer; planned hardening also includes enabling SQLite WAL mode, consolidating repository/network/`MediaController` instances, moving remaining synchronous storage calls off the main thread, and adding ABI APK splits.
- **YouTube Protocol & PO-Token Resilience:** Stream extraction uses direct InnerTube client configurations and QuickJS `base.js` deobfuscation without automated PO-token generation, so upstream YouTube changes may periodically require client or parser updates.
- **Account Mutations Verification:** Authenticated playlist management and comment actions over browser-session cookies are covered by automated mock tests but still require broader live-endpoint verification.
- **Release R8 & Baseline Evolution:** Release builds with R8 enabled are still undergoing physical-device verification; once the `minSdk 23` baseline is stabilized, future work will focus on an Android 10+ (`minSdk 29`) target optimized further for battery and memory efficiency.
