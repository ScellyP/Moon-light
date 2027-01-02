<div align="center">

# 🌙 Moonlight

**A Spotify-style music player for Android, built with Jetpack Compose and a moon-and-stars theme.**

Plays the music already on your phone, keeps going in the background, streams and downloads songs from links or YouTube Music, follows podcast channels, and files everything into playlists for you.

![Platform](https://img.shields.io/badge/platform-Android%207.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/native-Kotlin-7F52FF?logo=kotlin&logoColor=white)
![Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white)
![Media3](https://img.shields.io/badge/playback-Media3%20ExoPlayer-4285F4)
![Build](https://img.shields.io/badge/CI-GitHub%20Actions-2088FF?logo=githubactions&logoColor=white)
![AI-assisted](https://img.shields.io/badge/built%20with-AI%20assistance-8A2BE2)
![Status](https://img.shields.io/badge/status-learning%20project-orange)
![Version](https://img.shields.io/badge/version-v2.02.02-blueviolet)

[Download](https://github.com/ScellyP/Moon-light/releases) · [Features](#-features) · [Install](#-installation) · [Build](#-building-from-source) · [AI disclosure](#-ai-disclosure)

</div>

---

## About

Moonlight began as the music panel of my **Novel Reader** app and grew into an app of its own, with its own package (`com.scell.moonlight`), signed APKs, and in-app updates from GitHub Releases.

In **v2.00.00**, Moonlight moved from its original WebView/JavaScript UI to a **native Jetpack Compose** interface, keeping existing library data, playlists, settings backups, and the `ScellyP/Moon-light` signing and release system.

It is a **learning project**. I built it to learn how an Android app, native UI, background audio, media downloading, and CI/CD fit together. AI helped a lot along the way; exactly how, and which parts I wrote myself, is described in the [AI disclosure](#-ai-disclosure).

> 💻 **Companion Desktop App — [Moonlight for Windows](https://github.com/ScellyP/Moon-light-Windows)**
> Sync your playlists and missing songs automatically over Wi-Fi with the PC app in **Settings → Phone Sync**.
> ⚠️ *Note: The Windows version is still in **testing** and might have bugs.*

## Table of contents

- [Installation](#-installation)
- [Features](#-features)
- [Screens](#-screens)
- [Permissions](#-permissions)
- [Updating](#-updating)
- [Your data](#-your-settings-and-song-lists)
- [Tech stack](#-tech-stack)
- [Architecture](#-architecture)
- [Project structure](#-project-structure)
- [Building from source](#-building-from-source)
- [Testing](#-testing)
- [Release process](#-release-process)
- [Known limitations](#-known-limitations)
- [Legal note](#-legal-note)
- [AI disclosure](#-ai-disclosure)
- [Credits](#-credits)

---

## 📦 Installation

1. Go to [**Releases**](https://github.com/ScellyP/Moon-light/releases) and download `moonlight-vX.Y.Z.apk` (standard app, without downloading tools).
   > Want to download songs, chapters, podcasts, or Spotify playlists offline? Either tap **Download Downloader** inside **Settings → Downloads** after installing, or download `moonlight-downloader-vX.Y.Z.apk` directly from the same release.
   > Builds from the **Actions** tab or `Testing` pre-releases are work-in-progress. Use Releases unless you want to test.
2. Install it and allow **All files access** (Android 11+) and **notifications** (Android 13+) when asked.
3. Put your music in `Novel/Audio` (or `Moonlight/Songs`), open the app, and tap **Scan the sky** on Home if nothing shows up.

**Requirements:** Android 7.0 (API 24) or newer. Builds target `arm64-v8a` and `armeabi-v7a` (real phones). For x86 emulators, change the ABI filter in `app/build.gradle`.

---

## ✨ Features

### Playback
- **Background playback** with the screen off or the app closed (Media3 / ExoPlayer in `PlaybackService`).
- **Notification and lock-screen controls** with artwork, title/artist, play/pause, next/previous.
- **Bluetooth and headset buttons**; playback pauses when headphones or Bluetooth disconnect.
- **Audio focus handling**: ducks or pauses for calls and other apps.
- **Near-gapless playback**: the next track is pre-buffered while the current one plays.
- **Crossfade**: overlap tracks by 1–12 seconds (off on repeat-one).
- **Volume normalisation**: Off / Track / Album modes with Quiet (-19 LUFS), Normal (-14 LUFS), and Loud (-11 LUFS) targets, background loudness measurement (`LoudnessMeter` / `LoudnessWorker`), optional saving of tags to MP3 files, ReplayGain fallback, and clipping prevention.
- **A-B repeat** to loop a section of a song.
- **Sleep timer**: stop after N minutes or at the end of the current track.
- **Unplayable files are skipped** instead of stalling the player.
- **Pause at zero volume** when volume is turned all the way down.
- **Remembers the last song** and has it ready on the next launch.
- **Optional auto-start over Bluetooth**, with a playlist **autoplay blacklist** (*Never start by themselves*).

### Library and organisation
- **Library scan** reads folders and tags (title, artist, album, cover art).
- **Folder playlists** and **custom playlists** (create, rename, describe, reorder songs by dragging, set custom playlist covers).
- **Liked songs** and **Recently played** (newest first).
- **Visible "up next" queue** with drag-to-reorder and swipe-to-queue from song lists.
- **Shuffle in rounds**: every song plays once, in random order, before any repeats, persisted across restarts. **Repeat** has three modes: off / all / one.
- **Song options sheet** (`⋮` next to any song): edit info, share, like, add to playlist, move/remove, add to queue, loop, delete.
- **Multi-select playlist picker**: batch-add songs with checkboxes, *Liked songs* filter, and *Select all* / *Deselect all*.
- **Edit song info** (title, artist, album) saved as a non-destructive overlay in `song-edits.json`.
- **Duplicate clean-up**: prompts when adding or scanning songs matching an existing title/artist or source link, moving duplicates to `Moonlight/Duplicates`.
- **Share & `.moonlight` files**: share a song file, YouTube link, or title/artist text, and export/import playlists as `.moonlight` files (including WhatsApp `.bin` copies).
- **Delete** a song file permanently (with confirmation).

### Download songs & streaming
- **YouTube Music Home & streaming**: browse YouTube Music recommendation shelves on Home, stream tracks directly, tap Download from Now Playing, and optionally sync plays and likes back to your YouTube Music history.
- **YouTube Music online search (`@xxx`)**: type `@` followed by an artist or song in Search to browse tracks, artist discographies (Songs, Albums, Singles), and bulk-download selections.
- **Spotify playlist import**: paste a public Spotify playlist or album link in Settings > *Import from Spotify* to look up tracks on YouTube Music and download them into a matching playlist.
- **Paste links & playlist links**: paste individual video links or YouTube playlist links into the Download tab, or share links into Moonlight from other apps.
- A **bundled yt-dlp (with Python and ffmpeg)** downloads audio and converts it to MP3 with tags and cover art, updating yt-dlp automatically when a download fails.
- **Download wizard & bulk editing**: step-by-step **download → name it → pick a playlist → place it** flow, with cover cropping, inline edit (pencil icon) for waiting bulk tracks, duplicate-link/name checks, and background download notifications.
- **YouTube sign-in** (optional): in-app Google sign-in stored in private app storage (or drop a browser `cookies.txt` in the `Moonlight` folder).

### Podcasts
- **Podcast channels**: follow YouTube channels from Home, view recent episodes, optionally auto-download new episodes (with Wi-Fi-only and retention settings), get notifications with a Download action, remember playback position, and save playback speed per channel.

### Look and feel
- **Native Jetpack Compose UI** with draggable Now Playing sheet, mini player, and smooth transitions.
- **Light & dark themes**, **cover-art tinting**, and a **custom accent colour wheel** in Settings > Colours.
- **Moon theme** with star pattern, twinkling stars, occasional comets, and a **live moon-phase badge**.
- **Customisable dock order**, plus an option to hide the Download tab and open it from Settings.

### Settings, Phone Sync & updates
- **Phone Sync (Android ↔ Windows)**: connect once to **[Moonlight for Windows](https://github.com/ScellyP/Moon-light-Windows)** via QR or 6-digit code in **Settings → Phone Sync** to automatically keep playlists and missing playlist songs in sync over Wi-Fi *(Windows version is still in testing and might have bugs)*.
- Full-screen **Settings** hub (`Content and display`, `Colours`, `Playback`, `Downloads`, `YouTube Music`, `Podcasts`, `Import from Spotify`, `Open a playlist file`, `Library`, `Phone Sync`, `About and updates`).
- **In-app & background updates**: checks `ScellyP/Moon-light` GitHub Releases on launch and roughly every 6 hours (`UpdateJobService`), verifies APK size and SHA-256 checksum, opens Android's installer when ready, and links directly to the GitHub repository in **Settings → About and updates**.

---

## 📱 Screens

| Screen | What it does |
| --- | --- |
| <img src="docs/home.jpg" width="200"><br><br>**Home Tab** | • Greeting & live moon phase<br>• Quick tiles & Constellations (playlists)<br>• Made for you & YouTube Music shelves<br>• Scan the sky & Settings |
| <img src="docs/browse.jpg" width="200"><br><br>**Search Tab** | • Instant library search (songs, playlists, artists)<br>• `@` YouTube Music online search & artist discographies<br>• Browse all & From your library |
| <img src="docs/songs.jpg" width="200"><br><br>**Songs & Playlists** | • Full library, playlists & custom covers<br>• Filter inside a playlist (`Find in playlist`)<br>• Swipe-to-queue & song options |
| <img src="docs/now-playing.jpg" width="200"><br><br>**Now playing** | • Draggable sheet from mini player<br>• Artwork, seek bar, cover-art tint<br>• Shuffle, repeat, sleep timer, share & queue |
| <img src="docs/streaming.jpg" width="200"><br><br>**YouTube Music Streaming** | • Stream directly from YouTube Music<br>• Download streamed tracks straight from Now playing |
| <img src="docs/queue.jpg" width="200"><br><br>**Queue** | • Visible "up next" queue<br>• Drag the grip to reorder, swipe left to remove |
| <img src="docs/download.jpg" width="200"><br><br>**Download Tab** | • Paste video or playlist links<br>• Bulk edit & cover crop<br>• Step-by-step placement wizard |
| <img src="docs/podcasts.jpg" width="200"><br><br>**Podcasts** | • Follow YouTube channels<br>• Auto-download, per-channel speed & retention |
| <img src="docs/phone-sync.jpg" width="200"><br><br>**Phone Sync** | • Pair with Moonlight for Windows via QR or PIN<br>• Device picker & custom phone name<br>• Auto-sync playlists and missing songs over Wi-Fi |
| <img src="docs/settings.jpg" width="200"><br><br>**Settings** | • Display, sky effects & light theme<br>• Cover colours & accent colour wheel<br>• Playback, Downloader extension, Phone Sync & updates |

---

## 🔐 Permissions

| Permission | Why |
| --- | --- |
| `READ_EXTERNAL_STORAGE` (Android 12 and older) / `MANAGE_EXTERNAL_STORAGE` | Read your music and create the app folders |
| `WRITE_EXTERNAL_STORAGE` (Android 10 and older) | Create the music folder where "all files access" doesn't exist |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Background audio playback |
| `FOREGROUND_SERVICE_DATA_SYNC` | Keep song downloads running in the background (Android 14+) |
| `POST_NOTIFICATIONS` | Playback, download, podcast, and update notifications (Android 13+) |
| `INTERNET` | Song downloads, YouTube Music streaming/browse, podcasts, and update checks |
| `ACCESS_NETWORK_STATE` | Skip automatic update downloads on mobile data |
| `REQUEST_INSTALL_PACKAGES` | Install the updated APK |
| `RECEIVE_BOOT_COMPLETED` | Keep the background update and podcast checks scheduled after a reboot |

## 🔄 Updating

The app checks GitHub Releases when it opens and in the background about every 6 hours. If a newer version exists it downloads on Wi-Fi and offers **Install the update** under **Settings > About and updates**. Android asks you to confirm, and the first time to allow *Install unknown apps* for Moonlight. Later updates can run without confirmation on Android 12+. Turn off **Check for updates automatically** to stop background checks.

Prefer Termux? `tools/update-moonlight.sh` downloads the newest release, verifies its checksum, and installs it (root, Shizuku, or the normal Android installer). Options such as `--check` and `--force` are documented at the top of the script.

## 🗂 Your settings and song lists

Everything lives in `/storage/emulated/0/Moonlight/`. Copy it to a new phone and the app picks up where it left off.

```
Songs/              every downloaded song (one shared folder)
Podcasts/           downloaded podcast episodes per channel
playlists/          one readable JSON file per playlist (plus backups)
playlist-covers/    custom cover pictures chosen for playlists
Duplicates/         extra copies moved out of the way by duplicate clean-up
settings.txt        settings backup (restored automatically on fresh install)
downloads.txt       every song downloaded from a link: date, saved name, playlist, link, file path
favorites.txt       liked songs: date, title, artist, album, playlist, length, file path
recents.txt         recently played songs (newest first)
song-edits.json     your edits to song titles, artists, and albums
cookies.txt         (optional) your own browser cookies for yt-dlp
```

The `.txt` files are plain, tab-separated text with a `#` comment header, so they open in any editor or spreadsheet. On a fresh install, Moonlight restores your settings, followed channels, favourites, and recents from these files. The old music folder (`Novel/Audio`) is still read and never modified.

---

## 🧰 Tech stack

| Part | Technology |
| --- | --- |
| UI | **Jetpack Compose** (BOM 2024.06.00), Material 3, Navigation Compose, Core SplashScreen |
| Native | **Kotlin**, compileSdk/targetSdk 34, minSdk 24 |
| Playback | **Media3 ExoPlayer 1.4.1** + **media3-session** |
| Downloads | **youtubedl-android 0.18.1** (`full` flavor only — yt-dlp + Python + ffmpeg) |
| Sign-in | Android `WebView` (`YouTubeSignIn.kt`, used only for Google login cookies) |
| Build / CI | Gradle 8.7 (AGP 8.5.2, Kotlin 1.9.24), Java 17, **GitHub Actions** |
| Shrinking | R8 (`minifyEnabled true`, `-dontobfuscate` so stack traces stay readable) |

## 🏗 Architecture

```
┌─────────────────────────── Android app ────────────────────────────┐
│                                                                    │
│  ui/ (Jetpack Compose)             player/ & core Kotlin           │
│  ├─ ComposeActivity, ImportAct.    ├─ PlayerController, PlayQueue  │
│  ├─ screens/ (Home, Search,        ├─ LibraryScanner, SongMemory   │
│  │   Songs, NowPlaying, Download,  ├─ DownloadWizard, SongDownloader│
│  │   Podcasts, Settings, Spotify)  ├─ Ytm, YtHome, YtStream, YtSync│
│  ├─ components/ (MiniPlayer,       ├─ PlaybackService (Media3)    │
│  │   SongRow, SongSheet, SeekBar)  ├─ PodcastHub, Podcasts         │
│  │                                 ├─ LanSync* (sync/)             │
│  └─ theme/ & navigation/           └─ AppUpdate, UpdateJobService  │
│                                                                    │
└────────────────────────────────────────────────────────────────────┘
```

## 📁 Project structure

```
Moon-light/
├── app/
│   ├── build.gradle                              App config, version (appVersion), lite/full flavors, signing
│   └── src/
│       ├── main/
│       │   ├── java/com/scell/moonlight/
│       │   │   ├── ui/                           Compose screens, components, navigation, theme, icons
│       │   │   ├── player/                       State, scanner, queue, download wizard, updater, YTM
│       │   │   ├── sync/                         Phone Sync (mDNS discovery, client, scheduler, store)
│       │   │   └── *.kt                          PlaybackService, Podcasts, tags, backup, trimming
│       │   ├── assets/whats-new.txt              Release notes shown after an update
│       │   ├── res/                              Icons, splash screen, themes
│       │   └── AndroidManifest.xml
│       ├── lite/java/com/scell/moonlight/        Stub SongDownloader (default lightweight APK)
│       └── full/java/com/scell/moonlight/        Full SongDownloader (yt-dlp + FFmpeg) & DownloadLog
├── docs/                                         RELEASING.md, SECURITY_SETUP.md, HowItWorkedOld.md, screenshots
├── tests/                                        release-check.js + Kotlin JVM tests (tests/jvm)
├── tools/                                        release.ps1 / release.sh, release-notes.js, update-moonlight.sh, browse_spike.py
├── .github/
│   ├── dependabot.yml                            Automated dependency update checks
│   └── workflows/
│       ├── build-apk.yml                         CI: build lite/full, sign with secrets, publish Release
│       ├── build-testing-apk.yml                 CI: Testing branch pre-release (.testing package)
│       └── codeql.yml                            CI: CodeQL security scanning
├── Agent.md                                      Current architecture & developer/AI guide
├── SECURITY.md                                   Vulnerability reporting policy
└── README.md
```

---

## 🔨 Building from source

**Prerequisites:** JDK 17 and the Android SDK (platform 34, build-tools 34.0.0).

```bash
git clone https://github.com/ScellyP/Moon-light.git
cd Moon-light
./gradlew assembleLiteDebug      # Standard debug APK (no downloader)
./gradlew assembleLiteRelease    # Standard minified release APK
./gradlew assembleFullRelease    # Downloader edition (bundles yt-dlp + FFmpeg)
```

**Signing:** the key is **not** in the repo. CI reads four secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) for live builds, and `TESTING_*` secrets for `Testing` branch builds (`com.scell.moonlight.testing`). Without them, the build falls back to Android's debug key—that APK installs fine, but it **cannot update** an app installed from a build signed with the real key.

## ✅ Testing

The Compose UI and playback/download flows are verified through CI builds and manual testing on an Android device. Two automatic checks exist:

- `node tests/release-check.js` — the version, README badge and What's New agree and no merge markers are left (CI runs it before every build).
- `node tests/kotlin-jvm.test.js` — the pure-Kotlin parts (tags, parsers, song cutting, chapters, cover maths) on a plain JVM. Needs `kotlinc` and Java; set `JSON_JAR` to an `org.json` jar to include the chapter checks. Skipped when `kotlinc` is missing.

## 🚀 Release process

- A push to `master` / `main` **only builds if a commit message contains both `Release` and a version like `v2.00.00`**. Docs-only commits skip the build. A manual `workflow_dispatch` run always builds.
- The version lives in one place, `appVersion` in `app/build.gradle` (`vMAJOR.MID.MINOR`). **`tools/release.ps1 -Version 2.00.13 -Note "..."`** (or `tools/release.sh`) bumps it together with the README badge and What's New, checks them, commits as `Release v2.00.13 - ...` and pushes. Details and troubleshooting: [`docs/RELEASING.md`](docs/RELEASING.md).
- CI signs the APK with the live secrets and publishes `moonlight-vX.Y.Z.apk` as a GitHub Release, which is what the in-app updater reads.
- Pushes to the `Testing` branch containing a version number in the commit message trigger `.github/workflows/build-testing-apk.yml` to publish a side-by-side `Moonlight Testing` (`com.scell.moonlight.testing`) pre-release.

See [`Agent.md`](Agent.md) for current architecture and developer notes (and [`docs/HowItWorkedOld.md`](docs/HowItWorkedOld.md) for archived v1.x WebView history).

---

## ⚠️ Known limitations

- The music folder is fixed (`Novel/Audio` and `Moonlight/Songs`); there is no custom library folder picker yet.
- Song edits are stored by file name + size, so renaming or replacing a file starts its edits fresh.
- Downloads and streaming depend on `yt-dlp` working with external sites; sites change, and the app updates `yt-dlp` automatically after a failure.

## ⚖️ Legal note

The download feature is a general-purpose front end for [yt-dlp](https://github.com/yt-dlp/yt-dlp). Downloading content may violate a website's terms of service or copyright law depending on where you live and what you download. **Only download content you have the right to.** This project does not host or distribute any media and is not affiliated with any streaming service.

---

## 🤖 AI disclosure

This project was built **with AI assistance**. It is a learning project, and here is how the work splits:

| | |
| --- | --- |
| **Tools** | AI coding assistants used for architecture, Kotlin/Jetpack Compose implementation, and refactoring |
| **Documentation** | This README, `Agent.md`, and code comments are primarily AI-assisted and reviewed by the owner |
| **Owner's role** | Defined features, UI/UX direction, tested builds on real Android devices, reviewed diffs, and decided what shipped |
| **Accountability** | I am responsible for this project's content, accuracy, and fitness for purpose |

[`Agent.md`](Agent.md) documents the current project structure and developer conventions; archived v1.x notes live in [`docs/HowItWorkedOld.md`](docs/HowItWorkedOld.md).

---

## 🙏 Credits

Moonlight stands on other people's open-source work. Each project keeps its own licence.

**Playback, UI, and Android**
- [Jetpack Compose](https://developer.android.com/compose) and Material 3 for the native UI
- [Media3 / ExoPlayer and Media3 Session](https://developer.android.com/media/media3) for playback, the media notification, and lock-screen controls
- [AndroidX](https://developer.android.com/jetpack/androidx) (Activity, Core, Core SplashScreen, DocumentFile, Lifecycle, Navigation)

**Device pairing**
- [ZXing](https://github.com/zxing/zxing) and [`zxing-android-embedded`](https://github.com/journeyapps/zxing-android-embedded) for QR code scanning in Phone Sync

**Optional Downloader extension** *(only bundled in `moonlight-downloader-*.apk` when installed from Settings → Downloads)*
- [yt-dlp](https://github.com/yt-dlp/yt-dlp), kept on the [nightly builds](https://github.com/yt-dlp/yt-dlp-nightly-builds) because sites change faster than stable releases
- [youtubedl-android](https://github.com/JunkFood02/youtubedl-android) by JunkFood02, and the [original project](https://github.com/yausername/youtubedl-android) by yausername, which bundle Python and [FFmpeg](https://ffmpeg.org)

**Companion desktop app & UI reference**
- [Moonlight for Windows](https://github.com/ScellyP/Moon-light-Windows) for optional Wi-Fi playlist & missing-song syncing *(still in testing; may have bugs)*
- [Spotui](https://github.com/topics/spotui), an open-source Jetpack Compose Spotify-style player (GPL-3.0), used only as a reference for how the native UI should look and feel. No Spotui code or assets are included.

---

<div align="center">

Made by Chirag · If you like it, a ⭐ helps

</div>
