# Agent.md — Developer / AI Guide

This document describes how **Moonlight** works **today** (v2.02.02+, native Jetpack Compose).
For user-facing installation, features, and screenshots, see [README.md](README.md).
For historical v1.x WebView/JavaScript notes and old changelogs, see [docs/HowItWorkedOld.md](docs/HowItWorkedOld.md).

---

## Project Overview

Moonlight (`com.scell.moonlight`) is a native Android music player built with **Kotlin**, **Jetpack Compose**, **Material 3**, and **Media3 ExoPlayer**.

- **Origin:** Carved out of `Novel Reader` in v1.x; completely migrated from WebView/JS to native Jetpack Compose in **v2.00.00**.
- **Editions (Gradle product flavors):**
  - `lite` *(default)* — Lightweight player APK (`moonlight-vX.Y.Z.apk`), `BuildConfig.HAS_DOWNLOADER = false`. Does **not** bundle `youtubedl-android`/Python/FFmpeg.
  - `full` — Downloader APK (`moonlight-downloader-vX.Y.Z.apk`), `BuildConfig.HAS_DOWNLOADER = true`. Bundles `youtubedl-android` (`library` + `ffmpeg` `0.18.1`).
- **Companion apps:** Optional Wi-Fi Phone Sync with `Moonlight for Windows` (and in-progress Linux companion) via mDNS (`_moonlight._tcp.local.`), QR code (ZXing), or 6-digit PIN.

---

## Tech Stack & Toolchain

| Area | Details |
| --- | --- |
| Language / JVM | Kotlin `1.9.24`, Java `17` |
| Android SDK | `minSdk 24`, `compileSdk 34`, `targetSdk 34`, AGP `8.5.2`, Gradle `8.7` |
| UI | Jetpack Compose BOM `2024.06.00`, Compose Compiler `1.5.14`, Material 3, Navigation Compose `2.7.7`, Core SplashScreen `1.0.1` |
| Playback | `androidx.media3:media3-exoplayer:1.4.1` and `media3-session:1.4.1` (**pinned deliberately** — newer Media3 requires higher `compileSdk`) |
| Pairing / QR | `com.journeyapps:zxing-android-embedded:4.3.0` |
| Downloader (`full` only) | `io.github.junkfood02.youtubedl-android:library:0.18.1` and `:ffmpeg:0.18.1` (`abiFilters 'arm64-v8a', 'armeabi-v7a'`, `useLegacyPackaging = true`) |
| Release shrinking | R8 enabled (`minifyEnabled true`, `-dontobfuscate` for readable stack traces) |

> **Note:** Do not bump Media3 past `1.4.1` without also bumping `compileSdk`/`targetSdk` and verifying AGP compatibility.

---

## Directory & Package Map

```text
Moon-light/
├── app/
│   ├── build.gradle                              # Version (appVersion), lite/full flavors, signing, dependencies
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── assets/whats-new.txt              # Release notes shown after updates & used by CI
│       │   ├── res/                              # Launcher icons, themes, XML configs
│       │   └── java/com/scell/moonlight/
│       │       ├── *.kt                          # Core services & pure-Kotlin utilities
│       │       ├── player/                       # Playback state, queue, scanner, settings, YTM, backups, updates
│       │       ├── sync/                         # LAN / Phone Sync client, discovery, schedule, store
│       │       └── ui/                           # Jetpack Compose UI (activities, nav, screens, components, theme, icons)
│       ├── lite/java/com/scell/moonlight/
│       │   └── SongDownloader.kt                 # No-op stub for lite flavor
│       └── full/java/com/scell/moonlight/
│           ├── SongDownloader.kt                 # yt-dlp + FFmpeg downloader implementation
│           └── DownloadLog.kt                    # Downloader output logging (toggleable in Settings)
├── docs/
│   ├── RELEASING.md                              # Release process & troubleshooting
│   ├── SECURITY_SETUP.md                         # GitHub repository security settings
│   ├── HowItWorkedOld.md                         # Archived v1.x WebView/JS Agent.md
│   ├── archive/                                  # Archived v1.x planning docs
│   └── *.jpg                                     # README screenshots
├── tests/
│   ├── release-check.js                          # Validates version, README badge, whats-new.txt, conflict markers, tabs
│   ├── kotlin-jvm.test.js                        # Compiles & runs pure-Kotlin tests on plain JVM (if kotlinc/java exist)
│   ├── jvm/                                      # Pure-Kotlin JVM unit checks
│   └── fixtures/ytmusic/                         # JSON fixtures for YouTube Music browse tests
├── tools/
│   ├── release.ps1 / release.sh                  # Automated version bump, check, commit, optional push
│   ├── release-notes.js                          # Extracts release notes from whats-new.txt
│   ├── update-moonlight.sh                       # Termux APK updater
│   └── browse_spike.py                           # Standalone Python spike for YTM SAPISIDHASH browsing
├── .github/
│   ├── dependabot.yml                            # Dependency update checks
│   └── workflows/
│       ├── build-apk.yml                         # Builds & signs lite/full release + lite debug; publishes Release
│       ├── build-testing-apk.yml                 # Testing branch side-by-side pre-release (.testing suffix)
│       └── codeql.yml                            # CodeQL static analysis
├── Agent.md                                      # This file
├── README.md                                     # User-facing documentation
├── SECURITY.md                                   # Vulnerability reporting policy
└── LICENSE
```

### Key Code Areas

- **Core (`com.scell.moonlight`)**
  - `PlaybackService.kt` — Media3 `MediaSessionService`, background playback, notification/lock-screen controls, `NativeCrossfade.kt`, `NativeAudioEffects.kt`. Waits 3 s on `onForegroundServiceStartNotAllowedException()` before showing the "Playback paused" notice (`PAUSED_NOTICE_ID = 4711`) and cancels it when playback is active.
  - `DownloadForegroundService.kt` — Keeps downloads alive in background with progress notification.
  - `SongLibrary.kt`, `SongEdits.kt`, `SongNames.kt`, `SongBackup.kt` — Playlist JSON files, non-destructive edit overlays, backups.
  - `Id3Tag.kt`, `Id3Title.kt`, `ReplayGainReader.kt`, `Mp3Trim.kt`, `TrimUndo.kt` — Audio metadata and lossless MP3 trimming.
  - `Chapters.kt`, `ChapterSources.kt`, `CoverCrop.kt`, `PlaylistCovers.kt` — Video chapter detection and cover handling.
  - `PodcastFeed.kt`, `Podcasts.kt` — Podcast RSS/channel parsing and retention.
  - `YouTubeSignIn.kt`, `YtMusicAuth.kt`, `YtMusicBrowse.kt` — Optional Google sign-in WebView and pure-Kotlin YTM API/parser.

- **Player (`com.scell.moonlight.player`)**
  - `PlayerController.kt`, `PlayerState.kt`, `PlayerViewModel.kt`, `PlayQueue.kt` — Central state, shuffle rounds, repeat modes, queue management.
  - `LibraryScanner.kt`, `SongMemory.kt`, `SongSearch.kt`, `SongSimilarity.kt`, `DuplicateReview.kt` — Scanning, persistence (`downloads.txt`, `favorites.txt`, `recents.txt`), fuzzy search, deduplication.
  - `AppSettings.kt`, `SettingsBackup.kt`, `BackupTool.kt` — Preferences and `/storage/emulated/0/Moonlight/settings.txt` mirroring.
  - `LoudnessMeter.kt`, `LoudnessStore.kt`, `LoudnessWorker.kt`, `ReplayGain` integration — Volume normalisation.
  - `DownloadWizard.kt`, `SpotifyImport.kt`, `ShareIntake.kt`, `ShareAction.kt`, `MoonlightFile.kt` — Download flow, Spotify link import, `.moonlight` playlist sharing/import.
  - `Ytm.kt`, `YtHome.kt`, `YtStream.kt`, `YtSync.kt` — YouTube Music home shelves, streaming, play/like sync.
  - `AppUpdate.kt`, `UpdateJobService.kt` — GitHub Releases checker/downloader/PackageInstaller updater (~6 h background checks).
  - `PodcastHub.kt`, `SleepTimer.kt`, `VolumeGuard.kt`, `MoonPhase.kt`, `ThumbnailFit.kt`, `ThumbnailMath.kt`.

- **Phone Sync (`com.scell.moonlight.sync`)**
  - `LanSyncCoordinator.kt`, `LanSyncClient.kt`, `LanSyncDiscovery.kt`, `LanSyncStore.kt`, `LanSyncModels.kt` — mDNS discovery, QR/PIN pairing, 3-way sync with deleted-song tombstones first after initial sync. `LanSyncSection.kt` polls `/api/v1/info` every 5 s while open for real PC reachability status.
  - `LanSyncSchedule.kt`, `LanSyncAlarmReceiver.kt`, `LanSyncJobService.kt`, `AndroidSyncEngine.kt` — Background Wi-Fi/hotspot sync on 15-minute GMT boundaries.

- **UI (`com.scell.moonlight.ui`)**
  - `ComposeActivity.kt` (main entry point), `ImportActivity.kt` (handles incoming `.moonlight` / shared links), `CrashReporter.kt`, `ViewModels.kt`.
  - `navigation/` — `Routes.kt`, `MoonlightNavHost.kt`, `MainBottomNavigation.kt`, `NowPlayingHost.kt`, `BottomChromeInset.kt`.
  - `screens/` — `HomeScreen`, `SearchScreen`, `SongsScreen`, `NowPlayingScreen`, `DownloadScreen`, `PodcastsScreen`, `SettingsScreen` (includes GitHub repository link in About and updates), `LanSyncSection`, `SpotifyImportScreen`, `MoonlightImportScreen`, `PlaylistManager`, `BackupSection`, `DuplicateSection`, `CoverSection`, `FitCoversSection`, `AccentPicker`, `ColorWheel`, `DockOrderDialog`, `YtmBrowse`, `YtmUi`.
  - `components/` — `MiniPlayer`, `PlayerSheet`, `QueueSheet`, `SeekBar`, `SongRow`, `SongSheet`, `SleepTimerSheet`, `Starfield`, `StartupDialogs` (LoginGate, Welcome, What's New, and 2nd-launch GitHub star prompt), `TrackCover`, `TrimDialog`, `DragReorder`, `MultiSelect`, `Motion`, `UrlImage`.
  - `theme/` — `Theme.kt`, `Color.kt`, `Type.kt`, `AccentPalette.kt`, `CoverTint.kt`.
  - `icons/MoonIcons.kt` — Custom vector icons.

---

## On-Device Storage Layout

All Moonlight data lives in `/storage/emulated/0/Moonlight/` (legacy `Novel/Audio/` is still scanned read-only):

- `Songs/` — Shared folder for downloaded audio files
- `Podcasts/` — Downloaded episodes grouped by channel
- `playlists/` — One JSON file per playlist (plus backups and `.deleted/` tombstones)
- `playlist-covers/` — Custom playlist cover art
- `Duplicates/` — Copies moved by duplicate clean-up
- `settings.txt`, `downloads.txt`, `favorites.txt`, `recents.txt` — Plain tab-separated backups with `#` headers
- `song-edits.json` — Non-destructive title/artist/album edits
- `cookies.txt` — Optional user-supplied browser cookies for yt-dlp

---

## Versioning & Releases

- Single source of truth: `def appVersion = "vMAJOR.MID.MINOR"` in [`app/build.gradle`](app/build.gradle).
- Android `versionCode` comes from `GITHUB_RUN_NUMBER` (defaults to `1` locally).
- **Release script (preferred):**
  - Windows: `.\tools\release.ps1 -Version 2.02.01 -Note "Short summary"` (add `-NoPush` or `-DryRun` as needed)
  - POSIX: `tools/release.sh 2.02.01 "Short summary"`
- **Checks:** `node tests/release-check.js` ensures `app/build.gradle`, the `README.md` version badge, and `app/src/main/assets/whats-new.txt` (`## Highlights`) agree and contain no merge-conflict markers or tabs in `.github/`.
- **CI triggers:**
  - `master` / `main` (`.github/workflows/build-apk.yml`): Builds **only** when a commit message contains **both** `Release` and `vX.Y.Z` (or on `workflow_dispatch`). Publishes a GitHub Release with `moonlight-vX.Y.Z.apk` (`lite`) and `moonlight-downloader-vX.Y.Z.apk` (`full`) only when live signing secrets (`ANDROID_KEYSTORE_*`, `ANDROID_KEY_*`) are configured.
  - `Testing` (`.github/workflows/build-testing-apk.yml`): Builds side-by-side `Moonlight Testing` (`com.scell.moonlight.testing`) signed with `TESTING_*` secrets and publishes a pre-release (ignored by live `AppUpdate.kt`). Keeps the latest 5 testing pre-releases.

---

## Verification Commands

```bash
# Always run before releasing or after doc/version edits:
node tests/release-check.js

# Run pure-Kotlin JVM checks (requires kotlinc + java; set JSON_JAR for chapter tests):
node tests/kotlin-jvm.test.js

# Build locally:
./gradlew assembleLiteDebug
./gradlew assembleLiteRelease
./gradlew assembleFullRelease
```

---

## Guidelines for Future Changes

- Keep `lite` and `full` flavors compiling independently — anything touching `youtubedl-android` belongs only in `app/src/full/`.
- Do not re-add the removed Rickroll Easter egg (flagged by Google Play Protect — see [docs/HowItWorkedOld.md](docs/HowItWorkedOld.md)).
- Keep `README.md`'s version badge, `app/build.gradle`'s `appVersion`, and `app/src/main/assets/whats-new.txt` in sync whenever cutting a release.
- Prefer updating this file concisely when architecture, flavors, workflows, or top-level structure changes; avoid pasting large historical logs here.
