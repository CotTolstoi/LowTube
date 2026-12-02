# LowTube Android — E2E & Verification Readiness (`TEST_READY.md`)

**Branch:** `android-main`
**Scope:** LowTube Android (`android/`) — Milestones M1–M5 (Features `#1`–`#17`)

---

## 1. Test Inventory & Tier Counts

| Scope | Files w/ `@Test` | Tier 1 (`t1_`) | Tier 2 (`t2_`) | Tier 3 (`t3_`) | Tier 4 (`t4_`) | Tier 5 (`t5_`) | Total `@Test` |
|---|---:|---:|---:|---:|---:|---:|---:|
| **JVM E2E** (`app/src/test/kotlin/com/lowtube/android/e2e/`) | 8 (+`E2eHttpHarness.kt`) | 140 | 133 | 31 | 16 | 22 | **342** |
| **Compose UI E2E** (`app/src/androidTest/kotlin/com/lowtube/android/e2e/`) | 4 (+`E2eUiHarness.kt`) | 34 | 7 | 0 | 1 | 3 | **45** |
| **All E2E Total** | **12** (+2 harnesses) | **174** | **140** | **31** | **17** | **25** | **387** |
| **Non-E2E JVM Unit** (`app/src/test/kotlin/`) | 49 | — | — | — | — | — | **249** |
| **Non-E2E AndroidTest** (`app/src/androidTest/kotlin/`) | 89 | — | — | — | — | — | **236** |
| **Grand Total** | **150** | — | — | — | — | — | **872** |

> Note: All `872` `@Test` methods across `150` test files (`591` JVM + `281` AndroidTest; `0` commented-out `@Test` annotations on disk, including all `10` active `@Test` methods in `YoutubePlayerClientComparisonDiagnosticTest.kt`) are active.

### E2E Suite Breakdown
- `app/src/test/kotlin/com/lowtube/android/e2e/E2eBrowseAccountTest.kt` — `103` (`52` T1, `51` T2): Core navigation keys, Search, Home, Subscriptions, Library, Account/Google Sign-In/Browser Session/Liked Videos (`LL`)
- `app/src/test/kotlin/com/lowtube/android/e2e/E2eMediaDownloadTest.kt` — `90` (`45` T1, `45` T2): Playback policies, QuickJS/cipher transforms, Queue, Downloads, Settings transfer, Localization, Decoder benchmark
- `app/src/test/kotlin/com/lowtube/android/e2e/E2eM24FeatTest.kt` — `80` (`43` T1, `37` T2): M2–M4 Features `#3`–`#16` (`LightColorScheme`, vector iconography, `MiniPlayerHost`, `Channel(url)`/`ChannelViewModel`, Search filters, Home refresh/`ForYouMixer`, Subscriptions `VideoCard`/Shorts/thumbnails, `LL` UI/paging/browser session, Downloads codec/filters, Settings subtitles/seek step, `WatchHudPolicy`/`PlaybackSeekPolicy`, Watch owner/comments/ratings/chapters, `MiniPlayerSwipePolicy`, `ShortsPlaybackPolicy`/continuation)
- `app/src/test/kotlin/com/lowtube/android/e2e/E2eTier3PairwiseTest.kt` — `21` (`21` T3): Baseline pairwise combinations (`t3_p01`–`t3_p21`)
- `app/src/test/kotlin/com/lowtube/android/e2e/E2eM24PairTest.kt` — `10` (`10` T3): M2–M4 pairwise combinations (`t3_p22`–`t3_p31`)
- `app/src/test/kotlin/com/lowtube/android/e2e/E2eTier4ScenariosTest.kt` — `10` (`10` T4): Baseline end-to-end user scenarios (`t4_s01`–`t4_s10`)
- `app/src/test/kotlin/com/lowtube/android/e2e/E2eM24ScenTest.kt` — `6` (`6` T4): M2–M4 end-to-end user scenarios (`t4_s11`–`t4_s16`)
- `app/src/test/kotlin/com/lowtube/android/e2e/E2eTier5AdvTest.kt` — `22` (`22` T5): White-box adversarial hardening (`JSONException -> IOException` across all Data API & Account History endpoints, `AccountSessionController` `signOut()`/`expireBrowserSessionIfRejected()` delayed-clear & auth/import races, `DownloadRepository.decodeDownloadVideo` strict validation, `ChannelViewModel` cleanup-before-overwrite races, `videoItemSaver` & `shortsState` `size=100` boundary windowing, `Channel` playlist return stack & new-search/tab-reselect reset, queue playlist expansion/peek 3-page bound & `CancellationException`/`IOException` handling, `LocalLibraryPolicy` play-next/queue-top/history-pause/playlist-limit checks, ISO duration overflow & `ar-EG` `Locale.ROOT` formatting, Light/Dark WCAG AA contrast, `SettingsTransferRepository` validation, `NavKey` serialization, EQ/locale full-placeholder parity)
- `app/src/androidTest/kotlin/com/lowtube/android/e2e/E2eShellNavUiTest.kt` — `14` (`10` T1, `4` T2 across `E2eShellNavUiTest` [`13`] + `E2eMainIntentUiTest` [`1`]): Shell navigation, onboarding, theme toggle, `ChannelScreen` tabs, `MiniPlayerHost`, external intents
- `app/src/androidTest/kotlin/com/lowtube/android/e2e/E2eLibraryQueueUiTest.kt` — `10` (`8` T1, `2` T2): Library, playlists, watch history, queue, downloads, settings
- `app/src/androidTest/kotlin/com/lowtube/android/e2e/E2ePlaybackUiTest.kt` — `9` (`7` T1, `1` T2, `1` T4 across `E2ePlaybackUiTest` [`8`] + `E2eFullscreenUiTest` [`1`]): Bounded Media3 playback (`<= 60_000L` ms, zero `STATE_ENDED`), external audio/subtitles, chapters, MiniPlayer, Shorts, PiP, fullscreen
- `app/src/androidTest/kotlin/com/lowtube/android/e2e/E2eM34UiTest.kt` — `12` (`9` T1, `3` T5): M2–M4 UI flows (`ChannelScreen` error/retry, Search clear/filters, Home pull-to-refresh, Subscriptions `VideoCard`/`onPlayShorts`/`onPlayNext`, Library "You" hub/`LL`/history search/pause, Queue `Play next`/Downloads filters, Settings subtitles/seek step, `WatchHudOverlay`/sheets, `MiniPlayerBar` swipes, `ShortsScreen` `VerticalPager` + right action bar + bounded playback, Tier 5 UI malformed JSON fallback, Watch Later 1000-item overflow, malformed cipher resilience, comments sheet state restoration)

---

## 2. Offline Verification Commands (Run inside `android/`)

1. **EN/UK/RU Localization Parity**:
   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File ".\tools\Verify-LocaleResourceParity.ps1"
   ```
   Expected: Exit `0`, equal EN/UK/RU counts (`571/571/571`), `missing: 0; extra: 0`.

2. **Debug APK, AndroidTest APK & Full JVM Unit/E2E Suite (Offline, Re-run)**:
   ```powershell
   .\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest --rerun-tasks --offline --no-configuration-cache
   ```
   Expected: Exit `0`, all `591` JVM tests (`342` E2E + `249` unit) pass (`0` failures).

3. **Release APK + R8 Shrink/Obfuscation Build (Offline)**:
   ```powershell
   .\gradlew.bat :app:assembleRelease --offline --no-configuration-cache
   ```
   Expected: Exit `0`; all 8 `NavKey` routes (`Main`, `Settings`, `Library`, `Queue`, `Downloads`, `DecoderBenchmark`, `Player`, `Channel`) retained in `app/build/outputs/mapping/release/seeds.txt`.

4. **Optional On-Emulator Instrumentation Run (ONLY when an authorized AVD/device is explicitly targeted)**:
   - Never run `connectedDebugAndroidTest` or ADB against physical devices without explicit user authorization.
   - Instrumented E2E classes (`6` classes across `4` files): `com.lowtube.android.e2e.E2eShellNavUiTest`, `com.lowtube.android.e2e.E2eMainIntentUiTest` (in `E2eShellNavUiTest.kt`), `com.lowtube.android.e2e.E2eLibraryQueueUiTest`, `com.lowtube.android.e2e.E2ePlaybackUiTest`, `com.lowtube.android.e2e.E2eFullscreenUiTest` (in `E2ePlaybackUiTest.kt`), `com.lowtube.android.e2e.E2eM34UiTest`.

---

## 3. Feature Checklist (`#1`–`#17`)

- [x] `#1` M1 Account & Auth Isolation (`AccountSessionController`, `GoogleAuthGateway`, `YouTubeDataApiRepository`, `YouTubeAccountHistoryRepository`, dual-key `signOut()`, `LL` repo)
- [x] `#2` Baseline E2E Tiers 1–4 Suite (`E2eBrowseAccountTest`, `E2eMediaDownloadTest`, `E2eTier3PairwiseTest`, `E2eTier4ScenariosTest`, UI suites + harnesses)
- [x] `#3` YouTube-authentic `LightColorScheme` & WCAG AA contrast (`Theme.kt`, `Color.kt`, `E2eM24FeatTest`, `E2eShellNavUiTest`)
- [x] `#4` Vector Iconography Replacement (`res/drawable/ic_*.xml`, zero legacy Unicode icon glyphs)
- [x] `#5` Root `MiniPlayerHost` Slot (`Navigation.kt`, `MiniPlayerHostTest`, `E2eM24FeatTest`, `E2eShellNavUiTest`, `E2eM34UiTest`)
- [x] `#6` Dedicated `Channel(url)` Route & `ChannelScreen` (`ChannelViewModel`, 6 tabs, error/retry, backstack preservation on `onOpenPlaylist`)
- [x] `#7` Search Filters & Clear Button (`SearchFilterParams`, `LowTubeSearchScreen`, `E2eM24FeatTest`, `E2eM34UiTest`)
- [x] `#8` Home Pull-to-Refresh & Feed Polish (`PullToRefreshBox`, `ForYouMixer`, `E2eM24FeatTest`, `E2eM34UiTest`)
- [x] `#9` Subscriptions Unified `VideoCard` & Shorts (`VideoCard`, `onPlayShorts`, `onPlayNext`, channel navigation)
- [x] `#10` Library / "You" Hub, `LL` UI, History Search & Pause (`LibraryScreen`, `LocalLibraryRepository.isWatchHistoryPaused`)
- [x] `#11` Queue & Downloads Thumbnails + `Play next` (`enqueueAtFront`, `moveQueueEntryToTop`, `DownloadRecord.thumbnailUrl`, `Dispatchers.IO` queue expansion)
- [x] `#12` Settings Subtitles & Double-Tap Seek Step (`5/10/15/30`s, `SettingsTransferRepository`, strictly zero EQ)
- [x] `#13` Watch Screen In-Player HUD & Fullscreen Gestures (`WatchHudOverlay`, `PlaybackSeekGestureOverlay`, `PlayerView.onRelease`)
- [x] `#14` Watch Screen Bottom Sheets & Interactivity (`WatchSheets`, `WatchDetailsPane`, comments restoration, `Channel(url)` navigation)
- [x] `#15` Persistent `MiniPlayerBar` Redesign & Gestures (`MiniPlayerBar`, `MiniPlayerSwipePolicy`, controller reset)
- [x] `#16` Shorts Parity (`REPEAT_MODE_ONE`, `VerticalPager`, right action bar, `shortsState` saveability, Shorts clipboard URL)
- [x] `#17` Final E2E Tiers 1–4 Expansion, Tier 5 Adversarial Hardening, R8 & EN/UK/RU Parity Audit

---

## 4. Safety & Isolation Invariants

- **Offline Isolation**: All JVM & AndroidTest E2E suites use `E2eHttpHarness` / `E2eUiHarness.UiLoopbackServer` on `127.0.0.1`, `AccountSessionDependencies.testOverride`, and staged local WebM/WAV fixtures (`0` live network/credential calls).
- **Bounded Playback**: Active Media3 playback checks enforce `<= 60_000L` ms (`E2eUiHarness.MAX_BOUNDED_PLAYBACK_MS`) and assert `playbackState != Player.STATE_ENDED` for normal videos.
- **Zero Equalizer**: Verified `0` EQ / `equalizer` / `AudioEffect` occurrences across `app/src/main/kotlin` and `app/src/main/res`.
- **Path Hygiene**: Verified `0` `e2e/` `.class` paths `>= 260` chars and `0` M2–M5 touched main/unit `.class` paths `>= 260` chars.
