> **Archived v1.x documentation:** This file is the old `Agent.md` from before Moonlight migrated to native Jetpack Compose in `v2.00.00`. It describes the legacy WebView/JavaScript architecture (`index.html`, `audio-player.js`, `MainActivity.kt`, etc.) and v1.x history, and is kept strictly for historical reference. For how the project works now, see [`Agent.md`](../Agent.md).

---

# Agent.md — Developer / AI Notes

This file is for AI agents and developers working on **Moonlight**, the music player that was carved out of the
Novel Reader app (the "Spotify mimic" part). User/install/usage docs are in [README.md](README.md).

## Where this came from

Until v1.15.01 the music player lived inside the reader app (`Chirag-S-Reddy/Reader-Android`) as a panel opened over the
chapters. It is now its own app, in its own repo, with its own `applicationId` (`com.scell.moonlight`) and its own
signed APKs and updates. **The reader app still contains its copy of the player until the owner removes it there; the two
do not share code, only the music folder.**

## Project map

- `app/src/main/assets/index.html` — the page: the music panel (`#audio-panel`, always open, fills the screen) plus the
  Lamplight/moon CSS inherited from the reader (many rules there match nothing now; harmless, a cleanup candidate).
- `app/src/main/assets/player-app.js` — **new glue**, replaces what `reader.js` did for the panel: `NovelAudio.init()`,
  the inset variables (`onStatusBarInset` / `onNavBarInset`), the sideways tab swipe, `window.handleBack`
  (dialog → "..." sheet → back to Home → leave), the message dialog and `window.onFolderPickError`.
- `app/src/main/assets/audio-player.js` — queue, engines (WebView `<audio>` + native Media3), library, audio feature framework.
- `app/src/main/assets/spotify-ui.js` — the four tabs (Home / Songs / Now playing / Download), mini player, "..." sheet, cover tint.
- `app/src/main/assets/song-download.js` + `SongDownloader.kt` — the Download tab (bundled yt-dlp + ffmpeg).
- `app/src/main/assets/moon-phase.js` + `moon-theme.js` — the moon badge on Home. `moon-phase.js` is just the two maths
  functions copied out of the reader's `moon-lock.js` (the night lock itself is not part of this app).
- `app/src/main/assets/settings-file.js` — mirrors the audio settings to `/storage/emulated/0/Moonlight/settings.txt`.
- `app/src/main/assets/app-update.js` + `AppUpdater.kt` — in-app updates from this repo's GitHub Releases.
- `app/src/main/assets/version.js` — `APP_VERSION`.
- `app/src/main/assets/splash.js` + `#ml-splash` in `index.html` — the launch screen (app icon, `splash-icon.png`) painted from the first frame and lifted once every script has run and the fonts are ready (min 500 ms, hard cap 2 s).
- `app/src/main/java/com/scell/moonlight/MainActivity.kt` — Android host: WebView, storage + notification permissions,
  `connectNativePlayer()`, the bridge, `runAudioScan()`, `serveAudio()`. Music folder `Novel/Audio` (`audioRoot`, kept so the
  existing library works), own folder `Moonlight/` (`playerRoot`, settings only).
- `PlaybackService.kt`, `NativeCrossfade.kt`, `NativeAudioEffects.kt`, `ReplayGainReader.kt`, `Id3Title.kt`, `SongNames.kt` — unchanged
  from the reader app apart from the package name.
- `tests/` — `node tests/<name>.test.js`; `player-app.test.js` guards the carve-out (nothing of the reader left, page and
  `MainActivity` agree on every bridge/callback name).

## What was removed from the reader's code, and why

Done mechanically from the reader app at v1.15.01 (see the Structure change log). Left out on purpose:
`reader.js`, `chapter-swipe.js`, `color-wheel.js`, `peek-mode.js`, `moon-lock.js` / `moon-puzzles.js` / `shatter-glass.js`
(the night lock and its puzzles), `ChapterTools.kt` + `assets/scripts/*.py` (Termux chapter tools), `AdaptiveBrightness.kt`,
`MoonUnlockStore.kt`, and from `MainActivity.kt` everything about novels (`listNovels`, `loadNovelChapters`, covers), the
moon unlock bridge, the night-lock timer, the volume-key *scrolling* (the volume keys now always change the media volume),
`setThemeColors`, `setMenuOpen`, `setAdaptiveBrightness`. The Termux permission and `queries` entry are gone from the manifest.

**Open question for the owner:** the reader's Moonlit Lock (12 AM–6 AM) also paused the music at night. It is *not*
carried over. Say if the player should have its own night rule.

## Version number

> **For any AI assistant / future chat working on this project:** bumping
> the version is part of every bug fix or feature. Do it automatically in
> the same change, without being asked, and state the new version in your
> reply.

The current version is shown at the bottom of the side menu (e.g. `v1.00.00`).
It lives in one place only: `APP_VERSION` in `app/src/main/assets/version.js`,
and you change it by hand — nothing bumps it automatically.

Format: `v MAJOR . MID . MINOR`

| Part | When it changes |
| --- | --- |
| **MAJOR** (the `1`) | Stays the same until *you* decide to change it |
| **MID** (middle) | +1 for a major update (e.g. a new feature), **or** when minor bug fixes pass 99. MINOR resets to `00` |
| **MINOR** (last) | +1 for every minor bug fix |

Examples: `v1.00.00` first tracked version → `v1.00.01` one small fix →
`v1.01.00` a new feature → `v1.01.99` then one more fix rolls over to
`v1.02.00`.

**Broken builds never change the version.** If a build fails or has to be
redone, the number stays as it is; only a real shipped fix or feature bumps
it. This is separate from Android's `versionCode`/`versionName` in
`app/build.gradle`, which follows the GitHub Actions run number so each APK
installs over the last one.

Start of this app's own numbering: `v1.00.00`.

## Build trigger (GitHub Actions)

`.github/workflows/build-apk.yml` has two jobs. `check` runs on every push to
`main`/`master` and decides; `build` only runs when `check` outputs
`should_build=true`. A push builds when **either** holds:

1. it is a manual run (`workflow_dispatch`), or
2. a version number matching `v<digits>.<digits>.<digits>` appears in any pushed
   commit message (e.g. `v1.04.02: fix volume keys`).

Nothing else builds: there is no `[build]` / `[skip build]` switch and tags do not
trigger it (GitHub's own `[skip ci]` still skips the whole workflow). Commit
messages are passed to the script through environment variables, never
interpolated into the shell, so keep it that way. `versionCode` is
`GITHUB_RUN_NUMBER`; skipped pushes use up numbers, which only leaves gaps.

When you give the owner a change, suggest a commit message that starts with the
new `APP_VERSION` number (e.g. `v1.04.02`) so the push builds; for docs-only or
CI-only changes, suggest a message without a version number.

## Auto-updater (in-app updates from GitHub Releases)

**Status: copied from the reader app (where it is written but not yet run on a device). Same code, repo name changed.**

**Goal:** the app finds out by itself that a newer build exists on GitHub, downloads it, and installs it over
the running copy, without the owner going to the Actions tab and hunting for an artifact.

**Why GitHub Releases and not Actions artifacts:** an Actions artifact needs a logged-in GitHub session to
download, so an app cannot fetch it. A Release asset has a public URL, and `api.github.com/repos/<owner>/<repo>/releases/latest`
answers without a token (the repo is public). So the workflow has to *publish a Release* for every real build.

### How it fits together

```
push with vX.Y.Z in the commit message
  -> build-apk.yml (check -> build) builds the signed release APK
  -> new last step "Publish GitHub Release": tag = APP_VERSION from version.js, asset = moonlight-vX.Y.Z.apk
       (only when the real signing key was used, see "Decisions" below)

app (AppUpdater.kt, on a worker thread)
  check     GET releases/latest -> tag_name + the .apk asset (url, size, sha256 digest if given)
            newer than the installed APP_VERSION?  (numeric compare of MAJOR.MID.MINOR, never string compare)
  download  asset -> cacheDir/updates/<name>.part -> checked (size, and sha256 when GitHub gives one) -> .apk
  install   PackageInstaller session (no FileProvider needed) -> Android's own confirm screen
page (app-update.js)  shows a bar in the side menu: available / downloading % / ready / failed, plus the
                      "Update automatically" switch
```

### Contract between page and native

- Bridge (all in `MainActivity.kt`'s `AndroidBridge`, each a one-line forward to `appUpdater`):
  `checkForUpdate()` (a manual check: always answers, even "up to date"), `downloadUpdate()`, `installUpdate()`,
  `updateState(): String` (latest state JSON, `""` before the first), `getAutoUpdate(): Boolean`, `setAutoUpdate(on)`.
- Native -> page: `window.onUpdateState(json)`, `json = {"status","current","version","percent","message","manual"}`;
  `status` is one of `checking | uptodate | available | downloading | ready | needpermission | installing | failed`.
  `current` = installed version, `version` = the newer one (empty unless one exists), `percent` 0-100 while downloading.
- Auto behaviour (when `getAutoUpdate()` is on, default on): a check at app start at most every 6 h; if a newer
  build exists it is downloaded in the background **only on an unmetered network** (the APK is large because of the
  bundled yt-dlp/ffmpeg); the install itself always needs one tap, because Android requires the user to confirm
  an install made by a normal app (Android 12+ may skip the confirm screen for later updates, we ask for that with
  `USER_ACTION_NOT_REQUIRED` but cannot rely on it).
- Never installs while music plays or a song/chapter job is running: the page only offers "Install" and the
  owner decides; `isBusy()` (checking/downloading/installing) also keeps `closeRunnable` from closing the app.
- "Install unknown apps" must be allowed for this app once (`canRequestPackageInstalls()`); if not, status
  `needpermission` and `installUpdate()` opens the system settings page for it; coming back continues the install.

### Decisions and reasons

- **Compare by `APP_VERSION` (`vMAJOR.MID.MINOR`), not by `versionCode`.** That number is the one the owner sees and
  it already lives in one place (`version.js`); native code reads it from the asset, so there is no second copy to forget.
  Consequence: a *redone* build with the same number is not offered as an update (the version rules already say a
  redone build keeps its number). To force one, bump the minor number.
- **Release tag = `APP_VERSION`.** A redone build of the same version updates the existing release's asset
  (`gh release upload --clobber`) instead of failing on a duplicate tag.
- **Only publish a Release when the build was signed with the real key.** Android refuses an update signed with a
  different key; a debug-signed Release would be offered to every phone and then fail to install.
- **PackageInstaller instead of an `ACTION_VIEW` intent + FileProvider.** No extra manifest provider or xml file,
  works with the same permission, and reports success/failure back to us.
- **Plain `HttpURLConnection`, no new library.** Two GET requests do not justify a dependency (and every new
  library has cost a build in this project before: see the media3 note in `app/build.gradle`).
- **Release APK only** (not the debug one): it is what the owner installs, and `minifyEnabled` keeps it smaller.

## Signing

Same four GitHub secrets as the reader app (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`,
`ANDROID_KEY_PASSWORD`), set in **this** repo's Settings → Secrets and variables → Actions. The same keystore may be reused:
the apps have different `applicationId`s, so they do not conflict. Without the secrets the build falls back to the debug
key and **publishes no Release** (such an APK could not update anything).

## Audio player architecture (inherited from the reader app)

> **NOTE (carved-out app):** this section was written in the reader app. Rows that mention `reader.js`, the chapter
> switcher, the library ("Switch novel") or reading breaks describe reader-only behaviour that does **not exist here**.
> The player itself (engines, queue, library, Home, Download, crossfade, replay gain) is unchanged.
>
> **NOTE:** the feature list below was **proposed, not specified.** This
> README originally said only "music player removed entirely" and
> contained no feature list, so this is a starting point to be edited
> rather than a requirement that came from anywhere. Change it freely.

The goal is a hybrid: **VLC's playback reliability with Spotify's user
experience.** Two playback engines share one UI/queue: a WebView `<audio>`
element (works everywhere, including outside the Android app) and a real
ExoPlayer instance running in a Media3 foreground service (true background
playback, lock-screen/notification controls). The app starts on the
former and switches to the latter automatically the moment it's ready —
mid-playback, at the same position, inaudibly. See `audio-player.js`'s
top-of-file comment for the architecture, and `PlaybackService.kt` /
`MainActivity.kt`'s `connectNativePlayer()` for the native half.

### Audio player feature status

**From VLC — playback that just works**

| Feature | Status |
| --- | --- |
| Broad format support (mp3, m4a/aac, flac, ogg, opus, wav) | **Working** |
| Near-gapless playback (next track pre-buffered) | **Working**¹ |
| Playback speed with pitch preservation | Removed — the speed control is gone; playback is always 1× |
| Volume normalisation (replay gain) | **Working**⁴ — off / track / album, from the ReplayGain tags in your files |
| Resume-at-position per track | Removed — every track starts at 0 (only a live engine hand-off keeps its position) |
| Remember the last song | **Working**⁶ — saved as `lastTrackId` in the audio prefs (so in `settings.txt`) every time a track starts; the next launch's first scan (`MediaLibrary.onScanned`) makes it the current song, not started, from 0. Dropped back to "All songs" if it is outside the saved playlist; ignored if the file is gone |
| Start by itself over Bluetooth | **Working**⁶ — `StartupPlayback` in `audio-player.js` waits for the first library scan *and* the native player, then, if `AndroidBridge.isBluetoothAudioConnected()` is true, plays the current song (or the first in the queue). Once per page load; skipped for an empty library or if something is already playing |
| A-B repeat | **Working** — A / B buttons under the seek bar |
| Graceful handling of unplayable files (skip, don't stall) | **Working** |

**From Spotify — how it feels to use**

| Feature | Status |
| --- | --- |
| Library scan (native folder scan + tags) | **Working** |
| Playlists via folders (a subfolder in Audio/ = a playlist) | **Working** |
| Curated playlists (hand-picked, not tied to a folder) | **Working** — "New playlist" in the Library, plus add-to-playlist |
| Visible "up next" queue | **Working** |
| Shuffle (real Fisher-Yates) + repeat (off / all / one) | **Working** — tapping shuffle (either shuffle button) while nothing plays turns it on *and* starts a random song (`setShuffle(true, false)` so a paused/remembered song is not pinned first); while playing it only reshuffles; turning it off never starts anything |
| Shuffle rounds (v1.00.01) | **Working** — shuffle plays every song once per "round" before any repeats. `PlaybackQueue` keeps `[songs played this round] + [unplayed, shuffled]`; the played list (short hashes of the song ids, per playlist) is kept in its own localStorage key `moonlight_shuffleRound`, deliberately NOT in the audio prefs: those are mirrored to settings.txt and `settings-file.js` rejects a `features` blob over 8192 characters. A small `shuffleRound` feature module only forwards `trackStart` to `PlaybackQueue.noteStarted`. A shuffled launch does not restore the last song (it picks an unplayed one, ready not started). Repeat all starts a fresh random round whose first song is not the one that just ended (`_pendingRound`, so preload and advance agree). Picking a song ahead moves it to "next" so skipped songs stay in the round. `tests/shuffle-round.test.js` |
| Double-tap to like | **Working** — `reader.js` (touchend handler): two taps within 280 ms and 48 px in the middle 40% × 40% of the reading pane call `NovelAudio.likeCurrent()` (add-only) and show the `#like-pop` heart. The first tap there is held back 280 ms so the double tap doesn't also scroll the page; this delay applies only while a song is current (`hasCurrentTrack()`). **The gesture wiring in `reader.js` is not covered by a test** (only the player half is); try it on a device |
| Swipe up on the chapter switcher | **Working** — `chapter-swipe.js` (attached by `reader.js`, loaded before it): listens on the whole document; a touch that starts on `#bottom-nav` (the Previous / Next bar), or within 16 px of it, and travels up at least 30 px steeper than 50° from horizontal opens the music panel, but only while no menu is open. Judged from the last position seen, so it still works when the browser takes over the drag and cancels the touch. Covered by `tests/chapter-swipe.test.js`; the wiring in `reader.js` is not, so try it on a device |
| Swipe up on the library ("Switch novel" screen) | **Working** — the same `chapter-swipe.js`, attached a second time by `reader.js` to `#novel-picker-player-hint`, a transparent handle fixed to the bottom of the library (it only shows while the library is open). A swipe up that starts on it, or within 16 px, opens the music panel *on top of* the library: while the library is open `body.picker-open` lifts `#audio-panel` above it (z 160 vs 150). Back, the ✕ or the ✕ or Back closes the player and returns to the library (`handleBack` closes the panel before the library; a sideways swipe no longer closes it, it switches tabs). Both swipe-up openings (this one and the chapter bar) make the panel rise from the bottom: `reader.js` `setAudioEntrance(true)` adds `.from-bottom` (translateY instead of the usual translateX from the right) while the panel is still hidden; the 🎧 buttons remove it so they still slide in from the right. The chapter-bar swipe is switched off while the library is open so the two never both fire. **The wiring in `reader.js` is not covered by a test**; try it on a device |
| Now-playing bar with artwork, seek scrubber | **Working** |
| Crossfade between tracks | **Working**⁵ — 🎧 panel → Crossfade slider, 1–12 s (native engine: built, see footnote) |
| Recently played / liked tracks | **Working** — heart button on the now-playing card; "Recently played" and "Liked" in the Library |

**Reader-specific / background playback**

| Feature | Status |
| --- | --- |
| Sleep timer (fixed minutes, or end-of-track), with a fade-out | **Working** |
| Auto-pause when a reading-break reminder appears, and resume on dismiss | **Working** |
| True background playback (screen off, app switched away) | **Working** |
| System media notification (artwork, title/artist, play/pause) | **Working** |
| Notification Next/Previous buttons | **Working**³ |
| Lock-screen transport controls, Bluetooth/headset buttons | **Working** |
| Audio-focus handling (ducks/pauses for calls, other apps) | **Working** |
| Pauses automatically when headphones/Bluetooth disconnect | **Working** |

Audio files are expected in `/storage/emulated/0/Novel/Audio` (created
automatically on first scan if it doesn't exist). Tap 🎧 → "Scan the sky" to load it.

**Playlists** are just subfolders of `Audio/` — no separate playlist
file or in-app "create playlist" step. A folder's name becomes the
playlist name shown in the picker, and every audio file inside it
(nested subfolders included) belongs to that playlist:

```text
Novel/Audio/
  Lo-fi Focus/2AM.mp3        -> playlist "Lo-fi Focus"
  Lo-fi Focus/Rain.mp3       -> playlist "Lo-fi Focus"
  Podcasts/Ep1/part1.mp3     -> playlist "Podcasts" (still one level of
                                 grouping — a folder inside a playlist
                                 folder doesn't create a nested playlist)
  standalone-track.mp3       -> not in a playlist
```

The 🎧 panel's "Playlist" dropdown (hidden entirely when your library
has no subfolders, so it isn't clutter for a flat collection) switches
between "All songs" and each folder found — picking one rebuilds the
queue from just those tracks, so shuffle, repeat, and next/previous all
stay within it. A file sitting directly in `Audio/` (not in any
subfolder) still plays fine under "All songs", it just has no playlist
of its own to filter down to. While viewing "All songs" with more than
one playlist present, each row in the queue shows a small tag (shown in
capitals) naming which playlist it came from.

¹ "Near"-gapless: the next track's file is pre-buffered while the
current one plays, which removes the network/disk delay that causes
most audible gaps, but the transition is still a normal src-swap rather
than a sample-accurate crossfade-capable handoff.

² The native engine turns quiet tracks up with Android's `LoudnessEnhancer` on
ExoPlayer's audio session (`NativeAudioEffects.kt`); the WebView engine can
only turn a track down. **That native half was written without being compiled
or run** — test it on a device before relying on it.

³ ExoPlayer only ever holds one track at a time (JS owns the queue —
see `audio-player.js`'s architecture note), so it normally has no
"next item" to report and the standard notification omits those
buttons entirely. `PlaybackService.kt`'s `QueueAwarePlayer` — a
`ForwardingPlayer` that always reports Next/Previous as available and
routes taps back into the JS queue — is what makes them show up and
work despite that.

⁴ **Volume normalisation.** 🎧 panel → **Normalise**: Off / Track / Album. It
reads the ReplayGain tags already in your files (it does not analyse audio):
MP3/AAC with ID3v2 (`TXXX`) or APEv2 tags, FLAC and Ogg Vorbis/Opus comments
(Opus `R128_*_GAIN` too), and iTunes-style M4A atoms. The number next to the
selector is what is being applied to the current track; "no tag" means the file
has none and plays unchanged. Louder-than-normal tracks are turned down; a
quieter track is turned *up* only by the background (native) player, and never
past the point where its tagged peak would clip. Tag your files with a tool such
as foobar2000, MP3Gain, rsgain or beets. Tags are read when you tap **Rescan**.
`tests/replaygain.test.js` checks the gain maths; `tests/replaygain-reader/run.sh`
checks the tag reader against real files made with ffmpeg.

⁵ **Crossfade.** 🎧 panel → **Crossfade** slider: Off, or 1–12 s. The end of a
track overlaps the start of the next on an equal-power curve (loudness stays
steady through the overlap), and each track keeps its own replay-gain level. It
is skipped for repeat-one, the "stop at end of track" sleep mode, an A-B loop,
or a timed sleep that ends inside the overlap; a track shorter than twice the
setting crossfades over half its length. Pausing, seeking or choosing another
track ends the overlap at once. WebView engine: a second `<audio>` element and
two timed volume ramps. Native engine: a second ExoPlayer in `PlaybackService`
(`NativeCrossfade.kt`) that takes over the media session the moment the overlap
starts, sharing the audio session so the loudness boost covers both players. **The
Kotlin half was written without being compiled or run** — test it on a device
before relying on it.
`tests/crossfade.test.js` checks the JS side.

⁶ `isBluetoothAudioConnected()` (MainActivity.kt) looks for a Bluetooth music output in
`AudioManager.getDevices()` (A2DP, hearing aid, BLE headset/speaker; not the phone-call SCO link),
which needs no permission. **That Kotlin half was written without being compiled or run** — test
it on a device with a real Bluetooth device before relying on it.

## Audio feature framework

The optional audio features all hang off one small framework in
`audio-player.js` (section **7b. AUDIO FEATURES FRAMEWORK**), so adding or
finishing one doesn't mean threading changes through both engines.

**How it works.** The engines and queue stay feature-agnostic; they only
announce what happened, and feature *modules* react. Each module is a plain
object passed to `AudioFeatures.register()`:

```js
{
  id: 'abRepeat', label: 'A-B repeat', status: 'logic-ready',
  defaults: { a: null, b: null },   // per-feature state -> state.features[id]
  persistKeys: [],                  // optional; omit = save all, [] = save none
  trackStart(track) {}  trackEnd(track) {}  progress({positionSec, durationSec}) {}
  engineChanged(engine) {}  libraryChanged() {}
  outputGain(track) {}              // linear multiplier <= 1, folded into gain()
}
```

Every hook is optional and wrapped in try/catch, so a broken feature can
never stall playback. Per-feature state is saved inside the existing audio
prefs blob (so it is mirrored to `settings.txt` for free) and restored by
`Prefs.load()`; restore only accepts keys the module declares, with the same
type as the default. Modules are reachable as `NovelAudio.features.<id>`, and
`NovelAudio.features.describe()` lists them with their status.

**Where the hooks fire** (all one-liners in the core): `trackStart` — in each
engine's `play()` when a new track loads; `progress` — the WebView
`timeupdate` event (~4 Hz) and the native progress callback (~2 Hz, every 500 ms);
`trackEnd` — `handleTrackEnded()`; `engineChanged` — `_switchToNative()`;
`libraryChanged` — after a scan.

**Status vocabulary** — `working` (behaviour + UI), `logic-ready` (works
through the JS API, no control yet), `framework` (plumbing in place, needs
data or native support), `stub` (stores a value, nothing consumes it),
`planned` (hook exists, behaviour not written).

| Module (`NovelAudio.features.…`) | Status | What exists | Next step |
| --- | --- | --- | --- |
| `abRepeat` | working | `setA()`, `setB()`, `clear()`, `get()`; loops via `AudioEngine.seek()`; cleared on every new track; never persisted. Loop can overshoot B by up to ~0.5 s (progress rate) | A/B buttons are in place under the seek bar. Possible later: a marker on the seek bar. Frame-accurate looping would need a native `ClippingMediaSource` |
| `replayGain` | working | `setMode('off'/'track'/'album')`, `describe(track)` for the UI. Cuts go through `gain()`; boosts go to the native `LoudnessEnhancer`; honours the track/album peak so it never clips. Tags are read natively by `ReplayGainReader.kt` and added to each scanned track as `replayGainTrackDb` / `replayGainAlbumDb` / `replayGainPeak` / `replayGainAlbumPeak` | Test on a device (see footnote ⁴). Possible later: pre-amp for untagged tracks, an in-app scanner that computes gain for files with no tags |
| `crossfade` | working | `setSeconds()` (0–12, whole seconds), persisted; `curve(t)` = equal-power fade. When the track is within `seconds + 0.5 s` of its end it calls `AudioEngine.beginCrossfade(nextId, seconds)`; the engine returns `false` to be asked again next tick. On success the queue/state move to the next track immediately and the engine fades the old one out underneath. WebView: second `<audio>` + timed ramps. Native: second ExoPlayer (`NativeCrossfade.kt`) | Test the native half on a device (see footnote ⁵). Possible later: per-track fade-out points, a gapless (no-fade) mode |
| `history` | working | Newest-first, deduped, capped at 100, persisted; virtual playlist `@recent` | Done: "Recently played" appears in the Library |
| `likes` | working | `toggle(id?)`, `isLiked()`, `getIds()`; virtual playlist `@liked` | Done: heart button on the now-playing card |
| `customPlaylists` | working | `create/remove/addTracks/removeTrack/list`; virtual playlist `@list:<id>` | Done: "New playlist" editor and picker entries. Possible later: drag to reorder |
| `nativeEffects` | framework | Pushes the replay-gain boost to the native side on engine switch and track start | Verify on a device (see footnote ²) |

**Virtual playlists.** `state.activePlaylist` may be `'all'`, a folder name,
or `'@recent'`, `'@liked'`, `'@list:<id>'`. `MediaLibrary.currentSelectionIds()`
resolves the virtual ones through `AudioFeatures.selectionFor()`, dropping any
track no longer in the library, so shuffle/repeat/next/previous work on them
unchanged.

**Native bridge added for this** (Kotlin side in `NativeAudioEffects.kt`,
created and released by `PlaybackService`): `nativeAudioSetBoostDb(db)`.
`NativeAudioEffects` keeps the last boost and re-applies it if the audio
session changes or the service restarts.

**Native bridge for crossfade:** `nativeAudioCrossfade(path, title, artist, album,
seconds, outGain, inGain)` always ends with the new track playing (it just switches
if it cannot overlap) and starts playback itself. `PlaybackService.crossfade`
(`NativeCrossfade`) owns two ExoPlayers that share one audio session; only the
active one handles audio focus and sits in the `MediaSession`. During an overlap
`nativeAudioSetVolume` only updates the incoming track's target level. The progress
poll in `MainActivity` runs every 500 ms (it was 1000 ms) so the trigger is timely.

**Adding a feature:** register a module (copy `likes` for plain data, or
`abRepeat` for something that reacts to playback), list it in the table above
with an honest status, and add checks to `tests/audio-features.test.js`.

**Crossfade checks.** `tests/crossfade.test.js` covers the trigger rules, the equal-power curve, the WebView engine's two-element ramp (with a fake clock), the native bridge call, and the guards against stale progress/ended reports from the old track. Run it from the project root: `node tests/crossfade.test.js`.

**Tests.** `tests/audio-features.test.js` loads `audio-player.js` under Node
with stubbed browser globals and checks the framework (registry, persistence,
A-B loop, replay-gain maths, virtual playlists, crossfade trigger). Run it from the project root: `node tests/audio-features.test.js`.
It cannot exercise the Kotlin side or real audio.

**Colour wheel.** The Page and Text colour swatches in the Reading panel open a
colour wheel (`color-wheel.js`: hue/saturation wheel, brightness slider, hex field)
instead of the system colour dialog. The native colour inputs stay in the page as
the source of truth, so saving, recent colours and presets work as before.

## Packaging rule for generated packages

Every zip generated for this app has **one top-level folder named `moonlight`** with the whole project inside it (`app/`,
`.github/`, `README.md`, ...). When uploading to GitHub, copy the *contents* of `moonlight/` into the repo root so that
`app/src/main/assets/index.html` and `.github/workflows/` sit at the top level. (The reader app's own rule names its folder
`novelreader`; that rule is for that project.)

## To be done

Nothing requested yet for this app. Ideas that came up while carving it out, **not started**: remove the unused reader CSS from
`index.html`; a picker for the music folder instead of the fixed `Novel/Audio`; a distinct launcher icon (it is still the
reader's); a night rule (see the open question above).

## Structure change log

- **v2.02.01 (2027-01-02) — Phone Sync status shows real reachability.** `LanSyncSection.kt` asks each paired PC for `/api/v1/info` every 5 s while open; green if it answers, red if not or if Wi-Fi and hotspot are off. `livePeerFor` is now `internal`. Removed the doubled "GMT".
- **v2.02.00 (2027-01-02) — Phone Sync screen redesigned as a device picker.** `LanSyncSection.kt`: hero block for the connected PC, one list of paired and nearby PCs, tap to expand Sync Now / Disconnect, single Add a PC button. `MoonIcons.kt`: new `Monitor` icon. No sync logic changed.
- **v1.19.11 (2026-11-28) — Download notification progress bar now moves while preparing; bigger ✕ in the Download songs header.** (1) `index.html`: `.dl-cancel-btn` is 44px and its icon 36px (was 40/22), so the X is about as tall as the heading's capitals. (2) `DownloadForegroundService.kt`: the bar is a bitmap and the indeterminate segment was drawn centred and static, with no updates arriving until the first percent. It now sweeps left to right and a main-thread ticker (`syncIndeterminateTicker`, 120 ms) reposts the notification only while progress is unknown; the ticker stops as soon as a percent arrives or the notification is dismissed.
- **v1.16.30 (2026-11-18) — Removed moon-icon bitmap, restored vector SVG moon, and enlarged crescent middle fullness.** (1) Completely removed `app/src/main/assets/moon-icon.webp`, reverted bitmap playlist covers, and removed thumbnail corner badges across `index.html`, `spotify-ui.js`, `audio-player.js`, `song-search.js`, `playlist-picker.js`, `playlist-editor.js`, and `song-download.js`. (2) `moon-theme.js`: restored vector SVG moon rendering (`<svg viewBox="0 0 24 24">` with disc `<circle>` and lit crescent `<path>`). (3) `moon-phase.js`: updated `moonPhasePath` so crescent phases scale the terminator line (`A rx ry`) for a fatter, fuller middle section (> 40% width in the middle) resembling the reference crescent design while maintaining astronomical phase progression. (4) `index.html`: updated SVG `<symbol id="i-moon">` and `<symbol id="i-moon-music">` with bolder, fuller crescent curves. (5) `tests/moon-sky.test.js`: updated test suite verifying complete bitmap removal, fatter crescent path calculations, and vector SVG moon rendering (10/10 checks passing).
- **v1.16.29 (2026-11-18) — Updated moon asset, playlist cover moon replacement, and notification-style corner badges.** (1) Replaced `moon-icon.webp` with the updated custom pixel-art asset (`Sprite-0002.webp`, 1366 bytes, 128x128). (2) Replaced the vector moon SVG (`#i-moon-music`) across all playlist covers, tiles, and headers with `.sp-cover-moon` (`moon-icon.webp`) in `index.html`, `spotify-ui.js`, `audio-player.js`, `song-search.js`, `song-download.js`, `playlist-picker.js`, and `playlist-editor.js`, while embedding `<image href="moon-icon.webp">` in `<symbol id="i-moon-music">` as a robust fallback. (3) Added media-notification-style corner moon badges (`.moon-corner-badge`) to all song thumbnails and artwork containers (Home quick tiles, shelf cards, recently played, Songs-tab header cover `#sp-album-cover`, Now Playing `#audio-artwork`, mini-player `#sp-mini-art`, bottom sheet `#sp-sheet-art`, search thumbnails `.srch-thumb`, playlist picker `.pp-art`, editor `.pe-art`, and downloads `.dl-thumb`), displaying the elevated circular pixel-art badge when custom artwork is present. (4) Updated `tests/moon-sky.test.js` (10/10 checks passing).
- **v1.16.27 (2026-11-18) — Portable music backup and restore system.** (1) New `SongBackup.kt`: collects downloaded songs from `Moonlight/Songs/`, playlist records from `Moonlight/playlists/`, covers from `Moonlight/playlist-covers/`, and permanent text lists (`settings.txt`, `downloads.txt`, `favorites.txt`, `recents.txt`), packaging them into an independently extractable standard ZIP archive in `/storage/emulated/0/Download/moonlight-backup-<timestamp>.zip` with an embedded `backup-manifest.json`. Audio files are copied bit-for-bit with zero transcoding or quality loss. Supports full restore extracting files back to `playerRoot` with atomic file operations and triggers `runAudioScan()` upon completion. (2) `MainActivity.kt`: added `@JavascriptInterface` methods `createBackup()`, `restoreBackup(filePath)`, and `listBackups()`, emitting progress and completion events (`onBackupProgress`, `onBackupComplete`, `onRestoreProgress`, `onRestoreComplete`). (3) New `app/src/main/assets/song-backup.js`: frontend manager providing reactive backup and restore triggers, progress feedback, error handling, and toast notifications. (4) `index.html`: added "Backup & Restore" section in Settings drawer (`#settings-drawer`) with `#backup-create-btn` and `#backup-restore-btn`. (5) Added `tests/song-backup.test.js` validating all 5 backup and restore lifecycle and bridge invariants.
- **v1.16.26 (2026-11-18) — Moonlight theme icon replacement and adaptive background.** (1) Copied the user-supplied custom pixel-art moon asset into `app/src/main/assets/moon-icon.webp`. (2) `moon-theme.js`: updated `paintMoonBadges` to replace the old thin SVG circle/path vector graphic with a crisp, pixelated `img.moon-icon-img` (`moon-icon.webp`), making the moon prominent, thicker, and fuller while preserving today's real moon phase name in `[data-moon-label]`. (3) `index.html`: updated `.moon-badge` with `object-fit: contain` and `image-rendering: pixelated`; adapted `#sp-lib-avatar` with dynamic theme variables (`var(--panel-2)`, `var(--bg)`, `var(--border)`) and `.theme-light` styling so the unlit inner part of the moon adapts seamlessly to both dark, light, and album-art-tinted backgrounds. (4) Updated `tests/moon-sky.test.js` validating custom image asset existence, format, pixel properties, and DOM rendering.
- **v1.16.25 (2026-11-18) — Random stars, random comets, and background visual effect settings.** (1) `moon-theme.js`: implemented `generateStarGradient` and `generateSkyLayers` generating varied, dynamic radial gradient star layers avoiding predictable static positions, injecting `--sky-stars-1` and `--sky-stars-2` into `.sky`. (2) `moon-theme.js`: implemented `createCometManager` spawning occasional natural comets drifting across the background with smooth GPU translation, soft glow, and auto-cleanup. (3) `index.html` & `settings-menu.js`: added Settings controls for "Star pattern" (`#set-stars` / `starPattern`) and "Random comets" (`#set-comets` / `randomComets`), toggling `body.no-stars` and `body.no-comets` to halt all rendering and animation loops when disabled or when document visibility is hidden. (4) Added `tests/moon-sky.test.js` validating all 6 star and comet visual effect invariants.
- **v1.16.24 (2026-11-18) — Dedicated Light mode implementation.** (1) Introduced dedicated light mode switch in Settings menu (`#set-light-mode`), backed by `NovelAudio.getSetting('lightMode')` / `setSetting('lightMode')` in `audio-player.js` and wired in `settings-menu.js` to toggle `.theme-light` on `<html>`. (2) `index.html`: added comprehensive `.theme-light` CSS variables replacing black/dark interface surfaces with clean light surfaces (`--bg: #f5f6f9`, `--panel: #ffffff`, `--panel-2: #eceef2`, `--raised: #e1e4ea`, `--border: #d4d8e2`), deep charcoal text (`--text: #14171f`, `--muted: #525866`, `--faint: #7b8292`), and high-contrast light-mode accents (`--accent: #992bb8`, `--accent-ink: #ffffff`); adapted `#srch-bar`, search input, `#sp-mini`, `#sp-nav`, `.sky` opacity, and dialog sheets for light backgrounds while keeping the existing dark mode completely intact. (3) Updated `tests/settings-menu.test.js` validating switch state, persistence, and `.theme-light` toggling.
- **v1.16.23 (2026-11-18) — Improved theme colour extraction, grey shade handling, and brightness conversion.** (1) `spotify-ui.js`: overhauled `dominantRgb` with dual-tier chromatic and general pixel extraction to accurately detect lighter colours and pastels without penalisation, and fall back to the cover's true neutral/monochrome shade instead of returning null for greyscale or black-and-white covers. (2) `spotify-ui.js`: updated `computeTintVars` and `applyTint` to convert overly bright colours into rich, darker usable shades in dark theme (e.g. golden amber for light yellows, deep sapphire for light sky blues, lush jade for light mints) with guaranteed WCAG AAA/AA readability, and produce a sleek monochromatic slate/silver palette for grey covers without any unwanted red hue corruption. (3) Added `tests/theme-extraction.test.js` validating all 11 colour extraction and conversion invariants.
- **v1.16.22 (2026-11-18) — Centred downloads loading layout and automatic missing-song removal on Scan Sky.** (1) `song-download.js`: updated `buildPlResolving()` to display `.dl-spinner` and animated progress `.dl-bar` with centered subtitle `.dl-sub` during initial playlist track-fetching. (2) `index.html`: styled `.dl-pl-step` and `#dl-stage[data-step="pl-resolving"]` to be horizontally and vertically centred; added `max-width: 520px; margin: 0 auto;` to `.dl-sp-page`, `.dl-sp-song-list`, and `.dl-sp-bar-wrap` to ensure the track-list container and loading indicators are aligned and centered; updated `#dl-stage` to align playlist pages (`pl-confirm`, `pl-downloading`, `pl-edit`, `pl-saving`) cleanly from the top. (3) `SongLibrary.kt`: in `relinkAndBackfill(files)` and `listJson()`, automatically pruned missing songs whose audio files no longer exist on local storage, updated playlist files and cleared missing artwork references, while safely guarding against temporary storage failures (`files.isEmpty()`). (4) `audio-player.js` & `song-memory.js`: on `MediaLibrary.onScanned`, cleaned missing song IDs from current track, remembered track, Liked songs, Recently Played, curated playlists, and download listings (`downloads.txt`), updating `favorites.txt`, `recents.txt` and triggering UI refresh via `SpotifyUI.refreshPlaylists()`. Tests updated in `tests/song-download.test.js`, `tests/playlist-records.test.js`, and `tests/song-memory.test.js`.
- **v1.16.21 (2026-11-18) — Horizontal flex track transitions, sliding tab indicator, and flicker-free navigation.** (1) `index.html`: arranged all 5 view panels inside `#sp-views-track`, a hardware-accelerated horizontal flex container utilizing `translate3d(-index * 100%, 0, 0)` with cubic-bezier easing (`0.2, 0, 0, 1`); added sliding tab indicator pill (`#sp-nav-pill`) inside `#sp-nav`; added startup `.no-transition` class; added `content-visibility: auto` to off-screen views; paused background animations on inactive views via `.sp-view:not(.is-active) * { animation-play-state: paused !important; }`. (2) `spotify-ui.js`: implemented `updateNavPill` dynamically calculating `offsetLeft` and `offsetWidth` to morph the active indicator pill to tab text lengths; updated `setView` to slide `#sp-views-track` smoothly across intermediate tabs in a single fluid gesture; added startup transition cleanup and font-loading recalculation on `document.fonts.ready` and resize. Tests updated in `tests/spotify-tabs.test.js`.
- **v1.16.20 (2026-11-17) — Spotify-style sliding tab animations.** (1) `spotify-ui.js`: enhanced `setView` with directional horizontal sliding animations between tabs. When jumping across non-adjacent tabs (e.g. Home directly to Downloads), sequentially sweeps through intermediate tabs in rapid sequence within <= 1 second total duration before settling. (2) `index.html`: added GPU-accelerated `translate3d` slide-out and slide-in keyframes (`spSlideOutLeft`, `spSlideOutRight`, `spSlideInRight`, `spSlideInLeft`) with Spotify cubic-bezier easing (`var(--ease)`). Tests updated in `tests/spotify-tabs.test.js`.
- **v1.16.19 (2026-11-17) — Download screen button and layout alignment.** In `index.html`: centre-aligned all download screen button contents and layouts (`.dl-primary`, `.dl-secondary`, `.dl-big`, `.dl-row`, `.dl-row-end`, `#sp-view-download button`, `.dl-crop-actions`, `.dl-drop`, `.dl-tile`, `.dl-tile-name`, `.dl-tile-sub`, `.dl-sp-action-bar`, `.dl-sp-act-btn`, `.dl-sp-save-btn`, `.dl-sp-discard-btn`). Tests updated in `tests/song-download.test.js`.
- **v1.16.18 (2026-11-17) — Automatic Scan the Sky execution after playlist creation and deletion.** (1) `audio-player.js`: `deletePlaylist(key)` and curated list `.pl-del` now automatically invoke `MediaLibrary.scan()`, running Scan the Sky in the background immediately when a playlist is deleted (preserving existing deletion behaviour without interrupting playback or user flow). (2) `MediaLibrary.onScanned` invokes `window.SpotifyUI.refreshPlaylists()` on completion, ensuring immediate refresh of the Home and Songs playlist interfaces. (3) `spotify-ui.js`: exposed `SpotifyUI.refreshPlaylists()`. Tests updated in `tests/playlist-records.test.js`.
- **v1.16.03 (2026-11-11) — removed — The Rickroll Easter egg is gone, on purpose. Do not re-add it.** It silently downloaded a file, auto-opened an external link, hid the file from the library, and silently edited the user's playlists. That exact pattern (silent download + auto external redirect + hidden file + silent data modification) reads as a dropper to Google Play Protect, which started flagging the app (and, through the signing key's reputation, older versions too) as harmful. A later "opt-in" patch did not fix this: the toggle defaulted to on and the risky code path was still present and reachable, so Play Protect still saw it. Removed: `rickroll.js`, its hooks in `song-download.js` / `player-app.js` / `index.html`, `MediaLibrary.isHidden` / `visibleTracks` and `NovelAudio.getHiddenTrack` / `playHiddenTrack` / `injectIntoPlaylists` / `rescanThen` / `AudioFeatures.customPlaylists.setOrderAnyLength` in `audio-player.js`, the native `openExternalLink` bridge method and the `onAppPause` / `onAppResume` page callbacks in `MainActivity.kt` (the `playAfterRescan` feature's own use of `MediaLibrary._waiters` was kept), and `tests/rickroll.test.js` / `tests/hidden-song.test.js`. If an Easter egg is wanted again, it must not auto-redirect, auto-download, hide a file, or silently edit user data — ask first, show what happened.
- **v1.16.00 (2026-11-10) — Edit playlist screen, Songs-tab layout, share source links.** (1) New `playlist-editor.js` (loaded after `playlist-picker.js`): `window.PlaylistEditor.open(key, title)` / `close()` / `isOpen()`, the full-screen "Edit playlist": back, title, **Save** (off until something changes), rows with a minus, artwork (lazy, one per frame), title/artist and a drag grip, bottom **Select** pill (tick songs, **Remove n**). It works on a COPY: dragging moves one element (fixed 72px rows, so the position is `index * ROW_H`, with auto-scroll), the minus drops a row from the copy, and **Save** sends everything in ONE call, `NovelAudio.applyPlaylistEdit(key, orderIds, removedIds)` (removals through `removeSongFromPlaylist(key, id, true)` so a folder playlist keeps its exclusions, then one `savePlaylist`, one redraw; songs whose file is missing keep their place at the end). Back asks before discarding changes; 100 rows are drawn at a time. It replaces the old up/down order view and its per-move saves (that was the slow part): `showPlaylistOrder`/`drawOrder` and the `.sm-ord*` CSS are gone; "Reorder or remove songs" in Name & details opens the new screen. (2) **Songs-tab layout** (as the Spotify reference): **Find in playlist** bar on top (`#sp-album-find-input`, hides non-matching rows with class `sp-find-miss`, clears on a playlist change, re-applies after the list is rebuilt), cover, title, meta, then share / more / shuffle / play, then the chips **Add** (picker), **Edit** (this screen), **Name and details** (sheet) for playlists with a record (`#sp-album-chips`). The ... sheet in playlist mode now has Add songs, Edit songs, Name and details, Share source links, Change cover, Delete playlist. (3) **Share source links:** `NovelAudio.getPlaylistLinksText(uiName, title)` builds a text file (`# Moonlight playlist links`, `# name:`, `# description:`, `# songs: n (m with a source link)`, then per song a `# Title - Artist` note and the link on its own line; repeats once; songs without a link only counted) and `sharePlaylistLinks()` hands it to the new native `playlistShareLinks(fileName, text)` in `MainActivity.kt`, which writes `cache/playlist-links/<name>.txt` (one file at a time) and opens the share sheet through the existing FileProvider (`res/xml/share_paths.xml` got `<cache-path name="playlist_links" path="playlist-links/" />`). Lines starting with `#` are notes, so the same file can be read back by an **import** (next step: upload it in Settings). (4) The add-songs picker's + / check answers at once (optimistic, with a small pop animation `pp-pop`) and the native write follows one song per task (`kick()` / `step()` in `playlist-picker.js`; a tap and its undo before the write cost nothing; a failed write puts the button back and says so; closing flushes what is left), which removes the lag of one blocking bridge call per tap. The share icon on the Songs tab does nothing yet (the links file is in the ... menu); the Songs-view top buttons are circles like the reference. Tests: `tests/playlist-editor.test.js`, `tests/playlist-header.test.js`, more in `tests/playlist-records.test.js`; `tests/fake-dom.js` gained `insertBefore`, `removeChild`, `parentNode`, `removeEventListener`.
- **v1.15.04 (2026-11-10) — Song colours everywhere, scan after a new playlist, tick removes.** (1) **Dynamic colours:** `spotify-ui.js` used to set the song colours (`--bg --text --muted --accent --accent-strong --accent-ink --accent-soft --accent-line`) on the music panel only, so the sheets, the add-songs picker and settings (all outside it) showed the plain purple theme. Now `applyTint` keeps `tintVars` and `pushTint()` copies them (or removes them) on the panel AND every element with class `dyn-colours` (`SpotifyUI.syncTint()` is called when a screen is built); `.dyn-colours` in `index.html` also defines the `--sp-*` aliases. No song with cover art, or Settings > cover tint off = the plain theme (the default). (2) `NovelAudio.createPlaylist` runs `MediaLibrary.scan()` ("Scan the sky") after a playlist is made. (3) In the add-songs picker the check is a button: tapping it takes the song out of the playlist (`removeSongFromPlaylist(key, id, true)`), the + puts it back; on closing the message says what changed (a song added and taken out again counts as nothing). Tests updated.
- **v1.15.03 (2026-11-09) — New playlist sheet with a cover, real input sizes, less lag.** (1) **Why the name box stayed small:** the base `.sm-input` has `flex: 1`, which inside the column forms ignores `height`; `.sm-form .sm-input` / `.sm-form-plain .sm-input` now set `flex: none`, 62px height, 19px text, radius 10px, colours made from the app's own `--text` / `--panel` (no bright accent ring; focus = a lighter tint + soft border); description is 92px min (3 rows). (2) `showCreate()` in `song-menu.js` is rebuilt like Name & details: Cancel / New playlist / Create (disabled until a name is typed), a cover tile that opens the gallery (`playlistCoverPick('@draft:new')`; the answer reaches `SongMenu.draftCoverPicked(ok)` through `window.onPlaylistCoverPicked` in `spotify-ui.js`; Create then saves it with `playlistCoverSave(<playlist key>, uri)`; Cancel/close drops the temporary picture with `playlistCoverClear`), name, short description. (3) **Lag:** `MediaLibrary.playlistFiles()` is no longer re-read when `infoRev` changes (song title edits, likes), only after a scan or a playlist change (`_playlistsChanged` marks it dirty) - each read makes the phone open every playlist file; the add-songs picker asks for artwork only for rows that are on screen (IntersectionObserver, one picture per animation frame), rows use `content-visibility: auto`, search waits 200 ms. Not profiled on a phone: if something still lags, say where (Songs list, picker, opening a sheet, scrolling...). Tests updated.
- **v1.15.02 (2026-11-09) — Bigger name and description boxes** in the New playlist and Edit playlist sheets: full width, 60px name box with 18px text, 4-row description (min 124px), accent ring on focus, labelled Name / Description; the edit sheet now shows the cover centred above them instead of squeezed beside them. CSS `.sm-form .sm-input` in `index.html`; `showPlaylistEdit()` in `song-menu.js`.
- **v1.15.01 (2026-11-09) — Bug fix: the Songs-tab "..." menu is about the PLAYLIST, not the song playing.** `openSheet()` in `spotify-ui.js` sets `data-sheet-mode` on `#sp-sheet` (`playlist` on the Songs tab, `song` elsewhere); `index.html` marks song actions `sp-song-only` (Like, Add to playlist, Edit/loop/playlists) and playlist actions `sp-pl-only` (**Add songs**, **Edit playlist**, **Change cover**, **Delete playlist**), with one CSS rule choosing which show; Sleep timer and Scan the sky stay in both. In playlist mode the menu's picture is the playlist's cover (`syncSheetCover`) and its text is the playlist name and count/length. Add songs / Edit / Delete need a playlist record (`getPlaylistInfo`: `canEdit` / `canDelete`; All songs, Liked and Recent only get Change cover). New `SongMenu.openDelete(key, title)` opens the delete confirmation directly. Tests in `tests/playlist-sheet.test.js`.
- **v1.15.00 (2026-11-09) — Add songs to a playlist (brief prompt 08).** New `playlist-picker.js` (loaded after `song-menu.js`): `window.PlaylistPicker.open(key, title)` / `close()` / `isOpen()`. A full-screen "Add to this playlist" screen listing EVERY song in the library (`NovelAudio.getTracks()`; drawn 60 rows at a time while scrolling), artwork (asked 4 at a time from `AndroidBridge.getArtwork`), title, artist, a search box at the bottom (`NovelAudio.searchTracks`) and a + per row. + appends a reference through `NovelAudio.addSongToPlaylist(key, id, true)` (the file is never copied or moved); a song already in the playlist shows a check and cannot be added twice; the playlist stays the one chosen for as long as the picker is open. `addSongToPlaylist` got a `quiet` argument (no redraw per add) and returns early for a song already in a file playlist; the picker calls the new `NovelAudio.refreshPlaylists()` once when it closes and shows "Added N songs to ...". Entry points: the new **+** button (`#sp-album-add`) on the Songs tab for playlists with a record, and straight after **New playlist** is created. Back closes it first (`handleBack` in `player-app.js`). Tests: `tests/playlist-picker.test.js`, plus an API check in `tests/playlist-records.test.js`. Not done yet: the **Liked songs** source chip (prompt 09), recommendations (prompt 12), multi-select.
- **v1.14.03 (2026-11-09) — Playlist bug sweep.** (1) The "Edit playlist" entry in the Songs-tab "..." sheet ignored `.hidden` (`#sp-sheet-list button` sets `display`), so it showed for every list: added `#sp-sheet-list button.hidden`. (2) `_nameTaken` now also checks every playlist FILE name (a folder playlist with no songs yet is not in `getPlaylists()`), so create/rename can no longer make a second file with the same name. (3) Reordering a hand-picked list swaps with the neighbour that is shown (`customPlaylists.swap`), not with the id of a deleted song that sits between. (4) The song menu's "New playlist" box now says why a name is refused (already exists / empty) instead of "Could not create". Tests added.
- **v1.14.02 (2026-11-09) — Make private/public row removed from the Name & details sheet** (not wanted). The page API still accepts `privacy`, nothing in the UI uses it.
- **v1.14.01 (2026-11-09) — Edit playlist sheet fixed and redesigned.** The Songs-tab "..." sheet only had song actions, so the way to "edit" opened the song editor; it now has **Edit playlist** first (`data-sp-act="editpl"`, shown on the Songs tab when `NovelAudio.getPlaylistSummary(key).canEdit`), and the pencil button stays. `song-menu.js` `showPlaylistEdit()` is now the "Name & details" sheet: Cancel / title / Save on top, cover (tap = cover sheet), name, description, Make private/Make public (saved in the file's `privacy`, files default to private), Reorder songs (own view, `showPlaylistOrder()`, moves save at once, typed text is kept when going there and back), Delete playlist (confirmation). `editPlaylist(key, { name, description, privacy })` accepts `privacy`; `getPlaylistInfo` returns `canPrivacy` / `privacy`. Tests updated.
- **v1.14.00 (2026-11-09) — Playlist records: create, edit, reorder, delete, saved order.** Brief prompts 07/10/11 (first part). `SongLibrary.create(name, description)` makes an empty playlist file (never overwrites a taken name) and `SongLibrary.deleteByName(name)` MOVES a `source: "user"` playlist file (+ .bak) to `playlists/.deleted/` (songs are never touched; folder playlists cannot be deleted); bridge methods `playlistCreate(name, description)` and `playlistDelete(name)` in `MainActivity.kt`. Rename, description and reorder reuse `savePlaylist(json, true)`. `audio-player.js`: `MediaLibrary.playlistFiles()` is now cached (`_pf`, reset by a scan, `infoRev`, or `playlistFilesChanged()`), `playlistRecord(name)`, `tracksInPlaylist(name)` now follows the order SAVED in the playlist file (songs that belong only by folder follow in library order), `getPlaylists()` also lists empty `source: "user"` files; new `NovelAudio` calls `getPlaylistInfo/getPlaylistSummary/getPlaylistOrder/createPlaylist/editPlaylist/movePlaylistSong/deletePlaylist` work on both kinds of key (`name:<name>` = playlist file, `list:<id>` = older hand-picked list in the prefs, description capped at 120 characters there because of the 8192-character features limit); `createPlaylistWith` and the Now-playing name box now make playlist FILES (hand-picked lists are only created when there is no native bridge). Renaming a file playlist carries its chosen cover to the new name. `song-menu.js`: new sheets `openCreate()` / `openEdit(key, title)` (name, description, Save/Cancel, order list with up/down buttons that save at once, Delete with confirmation); a form with unsaved changes is not closed by a stray tap (`close()` asks, `closeNow()` discards). `spotify-ui.js` / `index.html`: pencil button `#sp-album-edit` and description `#sp-album-desc` on the Songs tab for playlists with a record; the Home "New playlist" card opens the create sheet. Tests: `tests/playlist-records.test.js`, `tests/playlist-sheet.test.js`. Not done yet: the add-songs picker (08/09/12), unavailable-song rows in the detail page, drag reorder.
- **v1.13.02 (2026-11-05) — YouTube sign-in moved to Settings.** The "YouTube: signed in / not signed in" line and Sign in / Sign out button left the Download tab (`song-download.js`: `buildYouTubeLine`, `ytStatus`, the `onYouTubeSignIn` handler and their two call sites are gone). They live in the Settings drawer as a new **Downloads** group (`index.html`: `#yt-account-row`, `#yt-account-status`, `#yt-account-btn`; `settings-menu.js`: `refreshYouTube()`, `window.onYouTubeSignIn`, refreshed each time the drawer opens; hidden outside the Android app). A failed download that hit YouTube's bot check now shows an **Open Settings** button (`SettingsMenu.open()`), and the two bot-check messages in `SongDownloader.explainFailure` say "Open Settings" instead of "tap Sign in below". The native side (`YouTubeSignIn.kt`, the bridge methods) is unchanged. *Why:* the owner wanted the account control in Settings, not on the Download tab.
- **v1.13.01 (2026-11-05) — Search landing order.** In `song-search.js` `renderEmpty()`, the category-tile section ("Browse your library": Artists, Albums, Genres, Liked Songs, All songs) and its `categoryTiles()` helper were removed, and the "From your library" rail now sits under the "Browse all" playlist grid: recent searches → Browse all → From your library. The album/genre pages the rail opens (`openCollection` / `renderBrowse`) are unchanged. *Why:* the owner wanted playlists first and no extra tile block.
- **v1.13.00 (2026-11-05) — Share the song's link.** New bridge method `AndroidBridge.shareText(text): Boolean` in `MainActivity.kt`: `ACTION_SEND` as `text/plain` through `Intent.createChooser`, only for `http(s)` links up to 2000 characters (no file, no FileProvider). Page side: `song-menu.js` gets a **Share** row (icon `i-link`, added to `index.html`) under **Share song**, shown only when the song has a `source` (the WOAS tag the downloader writes, or yt-dlp's `purl`; see `Id3Tag.kt`), and `shareLink()` which falls back to the browser's share or the clipboard outside the app. *Why:* the owner wanted a plain **Share** that sends the song's link (small, no mp3), next to **Share song**, which sends the file. `tests/song-share-link.test.js` checks the row (only with a link, sends exactly the link, closes the sheet, clipboard fallback) and that the bridge method exists and rejects non-web text. **The Kotlin half was written without being compiled or run.**
- **v1.12.00 (2026-11-04) — Share song.** New bridge method `AndroidBridge.songShare(path): Boolean` in `MainActivity.kt` (storage permission check, `resolveAudioFile`, then `ACTION_SEND` through `Intent.createChooser`, MIME type from the existing `audioMimeType(ext)`). New `<provider>` in the manifest: `androidx.core.content.FileProvider`, authority `${applicationId}.songshare` (Kotlin builds it as `"$packageName.songshare"`; the two must stay equal), paths in the new `res/xml/share_paths.xml`, which lists only `Moonlight/Songs/` and `Novel/Audio/`. Page side: `NovelAudio.shareSong(id)` in `audio-player.js`, a **Share song** row (icon `i-share`, added to `index.html`) in `song-menu.js`, right under "Edit song info". *Why:* the owner wanted to send a song file to messaging apps. A `content://` URI through FileProvider is the only way another app can read a file in shared storage on Android 7+ (a `file://` URI throws `FileUriExposedException`). The earlier note that the updater avoids FileProvider still holds for the updater (it uses PackageInstaller); this provider exists for sharing only. `tests/song-share.test.js` checks the page API, the menu row and that bridge, authority and folders agree. **The Kotlin half was written without being compiled or run** — test it on a device (share to WhatsApp, Telegram and Bluetooth).

- **v1.06.00 — Purple default colour scheme, launch screen.** The default accent is now `#bc44dd` (`--accent`, `--accent-strong` `#cb6fe5`, `--accent-ink` `#19051e`, and every hard-coded `rgba(188,68,221,…)` glow/shadow in `index.html`; `PlaybackService.ACCENT_FALLBACK` matches). The cover tint still recolours the panel from album art when it is on. New launch screen: `#ml-splash` + `splash.js` (see the project map). New launcher icons (adaptive foreground/background/monochrome). Not run on a device.

- **v1.03.01 — Termux updater, honest update messages.** `tools/update-moonlight.sh`: curl -> GitHub `releases/latest` -> the `.apk` asset (checksum = the `digest` line after the .apk's `name`) -> download to `~/storage/downloads/Moonlight` (or `~/moonlight-updates`) -> verify sha256 -> install by root (`su`), else Shizuku (`rish -c "pm install -r"`), else `termux-open --view` (Android installer, one tap). Versions compared numerically; `--check`, `--force`, `--installed vX`, `MOONLIGHT_REPO`. It remembers the installed tag in `~/.moonlight-installed-version` only when it knows the install happened (root/Shizuku, or the user answers yes). Reason: an app built while `OWNER_REPO` still named the old repository gets 404 and used to answer "You're up to date" forever; `AppUpdater.check(manual=true)` now fails with "No release found at <repo>…" for 404 and "…has no APK attached yet" for an APK-less release (background checks stay silent). Also: no stray top line/padding on `#app-version` inside the Settings menu. Tests: `tests/update-script.test.js` (runs the real script with mock curl/termux-open/rish/su).

- **v1.03.00 — Search, song memory, mute fix, gear icon.**
  *Mute fix:* muting the phone pauses the music by design (`MainActivity.handleMuteChange`); the "nothing playing for 10 min" shutdowns (`closeRunnable` -> `finishAndRemoveTask`, and `PlaybackService.idleStopRunnable`) used to treat that pause as idle, so a phone left at volume 0 closed the app by itself. Now `PlaybackService.muteHeldSince` (set just BEFORE the mute pause, cleared on resume or any playing) makes both skip the shutdown for `MUTE_HOLD_MS` (3 h). `autoclose_log.txt` and `crash_log.txt` (Android/data/com.scell.moonlight/files/) say what closed the app.
  *Gear icon:* `#i-settings` is the Lucide gear (the old hand-drawn sliders icon looked wrong).
  *Search tab (`song-search.js`, 5th tab, 2nd in `VIEWS`):* pure `searchLibrary` (every typed word must match title/artist/album/playlist; word-start > inside a word; typo tolerance from 4 letters; spaces-insensitive; a like is a tie-breaker only) + `highlight` + `addRecentSearch`, and the tab UI (top result, songs, playlists, artists, chips, recent searches in localStorage `moonlight_recentSearches`, Browse all tiles). `SpotifyUI.getPlaylistRows/openPlaylist`, and `NovelAudio.getTracks/getTrackInfo/getCurrentTrackId/getLikedIds/isLiked/toggleLike/getHistoryIds/setLikedIds/setHistoryIds/playTrack` were added for it.
  *Song memory (`song-memory.js`):* three whitelisted text files via `AndroidBridge.readDataFile/writeDataFile` (`DATA_FILES` in `MainActivity.kt`, atomic write, 1 MB cap): `downloads.txt`, `favorites.txt`, `recents.txt` in `/storage/emulated/0/Moonlight/` (tab separated, `#` header). `Prefs.save()` calls `SongMemory.changed()` (debounced rewrite when the liked/played lists change; nothing is written before the first `restore()`); the first scan calls `SongMemory.restore()` (adopts the files only if the app's own list is empty). Song dates live in localStorage `moonlight_songTimes`. `normalizeUrl` makes YouTube/Spotify/other links comparable; `similarity/findSimilar` ignore case, accents, "(Official Video)" noise and word order, treat only small edit distances as typos, and skip the slow spelling check unless letter pairs overlap.
  *Download tab:* `reviewLinks` flags links found in `downloads.txt` ("Already downloaded", an "Again" switch per link, files that are gone default to on); `showSimilar` lists similar names under the name box with a warning for the same name and a "Don't keep this song" button -> `wizard.dropCurrent()` -> `AndroidBridge.discardStagedSong(path)` (only that song's own staging folder). `createWizard` got `onPlaced` (records the download) and `discardOne`.
  Tests: `song-memory`, `song-search`, `download-memory`, `song-memory-hooks`; `tests/fake-dom.js` is a tiny fake page shared by them. Not run on a device.

- **v1.02.00 — Settings menu.** New `settings-menu.js` + `#settings-layer` markup in `index.html` (drawer `#settings-drawer`, scrim `#settings-scrim`). Opens by swiping right on Home (`#sp-view-library`) or with `#settings-btn` (the Home top-bar button that replaced the hidden close button). Gesture = the standard drawer recipe: Pointer Events + `touch-action: pan-y` on Home, 10 px slop with horizontal axis lock, drawer follows the finger via `transform` (and scrim `opacity`) written once per animation frame, release decides by velocity over the last 100 ms (flick >= 0.3 px/ms decides by direction, otherwise past half-way = open), settle is a CSS transition 140-380 ms, grabbing mid-settle continues from the current position. Drags that start on inputs/selects or sideways-scrolling shelves are ignored. `window.SettingsMenu = {open, close, isOpen}`; `handleBack` closes it first. **Moved into the drawer (same ids, so their scripts are unchanged):** `#audio-rg-row` (Normalise), `#audio-xf-row` (Crossfade), and the whole update block (`#update-bar`, `#update-auto`, `#app-version`) which sits in `.sd-foot` at the bottom, plus a new `#update-check` button wired in `app-update.js`. **New stored switches** in the `appSettings` feature module (`audio-player.js`; read/written via `NovelAudio.getSetting/setSetting`): `btAutoStart` (gates `StartupPlayback`), `animatedSky` (body class `no-sky-motion`), `coverTint` (gates `updateTint()` in `spotify-ui.js`, `SpotifyUI.refreshTint()`). Ids must stay unique: `tests/settings-menu.test.js` checks that and the drawer layout, and runs the gesture on a fake page. Not run on a device: check the feel of the swipe on the phone.

- **v1.01.00 — Background updates (no Firebase).** New `BackgroundUpdater.kt` (holds `BackgroundUpdater`, `UpdateJobService`, `UpdateInstallReceiver`). `JobScheduler` (framework, no new library) runs `UpdateJobService` about every 6 h on an unmetered network (battery not low, persisted over reboot; needs `RECEIVE_BOOT_COMPLETED`). It asks GitHub Releases like `AppUpdater`, downloads the APK to `cacheDir/updates` (temp name `*.bg`, because `AppUpdater.download()` deletes `*.part`), checks size + sha256, then commits a PackageInstaller session with `USER_ACTION_NOT_REQUIRED` (Android 12+ may then update silently). If Android wants a confirm, `UpdateInstallReceiver` posts a notification that opens the install screen (an app may not start it from the background). Install is held back, with a 30 min retry job, while music plays (`PlaybackService.playingNow`), a download/update runs (`MainActivity.busyCheck`) or the app is open (`MainActivity.inForeground`; the in-app updater owns that case). The existing "Update automatically" switch (`updater` prefs, key `auto`) schedules/cancels the job via `setAutoUpdate`. Test: `tests/background-update.test.js`. Written without being run on a device.

- **v1.00.02 — Speed pass.** `MediaLibrary.getTrack` is now an indexed Map look-up (it was a linear search, and `AudioUI.render()` called it once per queued song, so every render was O(songs squared): 20 renders of a 5000-song library took ~3.7 s, now ~60 ms). CSS: `content-visibility: auto` on song rows, entrance animations only on the first rows, `.sky` star layers contained, the five `#audio-panel:has(#audio-play-btn.is-playing)` selectors replaced by the `.sp-playing` class that `spotify-ui.js` already sets, the Home mini progress bar moved to `transform: scaleX()`. Shuffle round storage moved out of the prefs (see the shuffle row above). `tests/audio-harness.js` `launch()` takes `extraStore` to carry other localStorage keys between launches.

**Rule for every AI assistant / chat working here:** whenever you change the *structure* of the project (a new or removed file,
a renamed class, a new bridge method, a moved responsibility, a new workflow step, a changed contract between page and native),
add a line here in the same change: **date, what changed, and why**. Newest first. Behaviour-only fixes do not need a line.

- **v1.19.00 (2026-11-25) — Swipe between tabs follows the finger; "Current playback order" moved to the Now playing menu; no "Tap to check for updates" line.** (1) Tab swipe: `player-app.js` now tracks the finger (10 px to decide sideways vs scrolling) and calls `SpotifyUI.dragView(dx)` (the track moves with the finger, transition off) and on release `SpotifyUI.releaseView(dx, vx)`: past a third of the width, or a flick over 0.5 px/ms, slides on to the next page; otherwise slides back (transition back on, started from the dragged position). Home dragged right is left to the Settings drawer; the first/last page do not move past the end. `.sp-view { touch-action: pan-y }` so the browser leaves sideways drags to the page. (2) The Playing order drop-down in the Songs view is gone; `#audio-order` is now a full screen (editor look) opened by the Now playing "..." menu option `Current playback order` (`data-sp-act="playorder"`, song-only) via `NovelAudio.openPlayingOrder()`; Back closes it first; drag-to-reorder and tap-to-play are unchanged. (3) Settings version box: the hint line `Tap to check for updates` was removed (the box still checks when tapped). Tests: `spotify-tabs`, `playing-order`, `update-script`.
- **v1.18.05 (2026-11-25) — Reopening the app carries on with the song you were on, at its position (not the next song of the queue).** (1) New `ResumePoint` in `audio-player.js`: the playing position of the current song is written to localStorage `moonlight_resume` ({id, sec}) every 5 s while playing (`NativeAudioEngine.onProgress`), on pause and at every song start. (2) `MediaLibrary.onScanned`: the remembered song (`lastTrackId`) now comes back with shuffle on too, as the current song, paused at its saved position (before, shuffle showed the next unplayed song, and Bluetooth auto start then played that one); with shuffle on it is only restored when it had not finished (position < length - 3 s). `state.resumeSeek` makes the first `NativeAudioEngine.play()` of that same song seek there; playing another song clears it. (3) `_switchToNative` only hands a position over when a song is really playing (a shown, remembered song would otherwise leak its position into the next song played). (4) `onPageFinished` re-announces the native player in the same order as `connectNativePlayer` (running song first). Tests in `tests/audio-resume.test.js`. Local (WebView <audio>) engine does not write the position.
- **v1.18.04 (2026-11-25) — The screen always follows the song the player really has.** Fixes "the previous song's name and picture with the next song's audio" after reopening the app. Three changes: (1) The progress report from `MainActivity` now carries the mediaId of the song the native player really has (`onNativeAudioProgress(pos, dur, path)`); `NativeAudioEngine._followNativeSong` adopts that song (via `_syncActiveTrack`) when it differs from the shown one for two reports in a row, ignoring the first 3 s after the page itself loaded or crossfaded (`_lastLoadAt`) and during the crossfade grace. (2) `_nativeOnActive` (sent at every `onResume`) ignores the report for 3 s after the page's own load, so a stale "previous song" from the controller can no longer put the old song back. (3) `_syncActiveTrack` with the song already shown only refreshes play state / position; it no longer rebuilds the queue, which re-shuffled what plays next at every return to the app. Tests added to `tests/audio-resume.test.js`.
- **v1.18.03 (2026-11-25) — Reopening the app no longer starts another song over the one already playing.** Cause: `MainActivity.connectNativePlayer` announced `onNativeAudioReady` BEFORE reporting the song already loaded in the background player (`onNativeAudioActive`). With the library already scanned and a Bluetooth device connected, `StartupPlayback` took "ready" as its cue and started the remembered song, replacing the running one; the late report then made the page show the old song's name over the new audio. Now `syncNativePlaybackState()` runs first, and `NovelAudio._nativeOnActive` marks `StartupPlayback.done` at once (a loaded song, playing or paused, is never replaced by the start-up auto play). New `tests/audio-resume.test.js`. Known limit: the queue lives in the page, so when the app is swiped away the current song plays to its end and then stops (nothing is there to pick the next song until the app is opened again).
- **v1.18.02 (2026-11-25) — Duplicate checker no longer flags the same songs at every launch.** Three causes fixed in `audio-player.js`: (1) "Keep both" was remembered per pair (kept copy vs other copy), but which copy of a group counts as the one to keep changes between launches (playing song, likes, playlists), so a group of 3+ copies produced new, never-reviewed pairs; `removeDuplicates` now skips a copy that was reviewed against ANY other copy of its group. (2) Closing the dialog without choosing (tap outside, Android Back) remembered nothing; it now counts as "keep the rest" (`dismissDuplicateDialog`, nothing is moved). (3) A "Move" whose file could not be moved was asked about again at every launch; it is now remembered too, with a toast. New `tests/duplicates-reflag.test.js`.
- **v1.18.01 (2026-11-25) — Songs in the "Playing order" menu can be dragged.** Every row has the editor's drag handle (`.pe-grip`, `i-menu`); dragging works like the playlist editor (fixed 72px rows, row moves in whole rows plus a transform, auto-scroll near the edges; `AudioUI._startOrderDrag` / `_followOrder` / `_endOrderDrag`). On drop `PlaybackQueue.setQueueOrder(newIds)` replaces the queue (same songs only, otherwise refused), `queueIndex` follows the song playing now, numbers are redrawn. The playlist's own order is not touched (that is still the Edit screen). Not saved across app restarts; a rescan, a playlist switch or turning shuffle off rebuilds the queue. With shuffle off the song list is the queue, so a drag there also moves the song in the list until the queue is rebuilt. New `tests/playing-order-drag.test.js` (drag maths with a small fake DOM) and 3 more checks in `tests/playing-order.test.js`.
- **v1.18.00 (2026-11-25) — Shuffle no longer reorders the song list; new "Playing order" drop-down.** Shuffle now changes only the order songs PLAY in (`state.queue`). The Songs list (`#audio-queue`) is drawn from `PlaybackQueue.displayOrder()`, which is the playlist's own order while shuffle is on and the queue when it is off (so "Add to queue" still shows where a song will play). New `#audio-order` drop-down above the list (closed by default): header "Playing order" with the song count and shuffle on/off, open it to see `PlaybackQueue.playingOrder()` as numbered rows in the playlist editor's look (`.pe-row`, `.pe-art`, `.pe-text`; the song playing now in the accent colour, songs already played dimmed); tapping a row plays that song; rows are drawn 100 at a time (`AudioUI._renderOrder` / `_drawMoreOrder`). Row pictures come from `PlaylistEditor.art(tile, track)` (new export of the editor's picture loader). New `tests/playing-order.test.js`.
- **v1.17.09 (2026-11-25) — A-B repeat jumps back right at B.** `abRepeat.progress` in `audio-player.js` now sets a short timer when B falls before the next progress report (reports come every 0.25-0.5 s), so the loop no longer overshoots B by up to half a second; the timer is cancelled by every newer report, by `clear()` and by a new track, and does nothing when paused. New `tests/ab-repeat.test.js`. Reviewed `ReplayGainReader.kt`, `NativeCrossfade.kt` and the replay-gain / crossfade code in `audio-player.js` by reading: no bug found (still untested on a device). Known small limit: the native loudness boost is one effect on the shared audio session, so during a native crossfade the old track's boost switches to the new track's boost at once.
- **v1.17.08 (2026-11-25) — Dominant cover colour by area, Share song in Now playing, new tab order, library rail gap.** (1) `spotify-ui.js` `dominantRgb`: colour must cover at least 50% of the cover (or 20% and be vivid) to win; otherwise the black/white/grey pixels are averaged, so a black cover with thin coloured bars gets the slate theme, not a coloured one. (2) Now playing "..." sheet: `Scan the sky` is now playlist-only (`sp-pl-only`) and a song-only `Share song` (`data-sp-act="sharesong"`) calls `NovelAudio.shareSong` for the current track (the audio file, not a link or playlist file). (3) Bottom bar and swipe order is Home, Songs, Search, Now playing, Download (`VIEWS` in `spotify-ui.js` and `#sp-nav` in `index.html`). (4) `.srch-rail` side spacing 14px to match `#srch-body`, plus `scroll-padding-inline`, so the first "From your library" card keeps its gap. (5) The view panels inside `#sp-views-track` are in the same order as `VIEWS` (Songs panel before Search panel), because the slide offset is `index * 100%`; with the old panel order the Songs tab showed Search and the other way round. Tests updated: `theme-extraction`, `spotify-tabs`, `song-search`, `playlist-sheet`.
- **v1.17.07 (2026-11-24) — Default .moonlight file association and simplified import playlist button label.**
  1. *Default .moonlight File Association:* Configured explicit `ACTION_VIEW` intent-filters with `android:priority="100"` in `AndroidManifest.xml` across `content` and `file` schemes, covering custom MIME `application/x-moonlight`, broad types (`*/*`, `application/octet-stream`, `text/*`, `text/plain`) with `android:pathPattern=".*\\.moonlight"` and `android:pathSuffix=".moonlight"`, as well as file/content URIs with no MIME type. Updated `MainActivity.kt` (`handleIncomingViewIntent`) to resolve incoming URIs from `intent.data` or fallback to `intent.clipData`, robustly reading stream content, decoding display file names, and dispatching to `onIncomingMoonlightFile` for both Moonlight and Moonlight Testing.
  2. *Simplified Import Playlist Button Label:* In Downloads (`song-download.js`), updated the action button text to "Import playlist" (replacing "Import playlist .moonlight / .txt") and set its accessibility label to "Import playlist".
  3. *Tests:* Added regression checks in `tests/song-download.test.js` validating priority-100 manifest intent filters, clipData uri resolution, and simplified button labels (34/34 passing).

- **v1.17.06 (2026-11-24) — Background playback continuity on app reopen and autoplay playlist blacklist.**
  1. *Background Playback Continuity:* When Moonlight is cleared from recents while `PlaybackService` continues playing in the background, reopening the app reconnects to `mediaController`, retrieves the active track, position, duration, and playing state via `syncNativePlaybackState()` and `onNativeAudioActive()`. `audio-player.js` synchronizes the active song and progress, marks `StartupPlayback.done = true`, and sets `NativeAudioEngine._loadedTrackId` to prevent restarting or jumping to track zero or a shuffle song.
  2. *Autoplay Playlist Blacklist:* Added an autoplay playlist blacklist feature in Settings (`#autoplay-blacklist-row`) and `#blacklist-dialog-layer` modal (supporting dynamic cover colours). Users can exclude specific playlists from automatically starting when Bluetooth or headphones connect. `StartupPlayback._tryStart()` respects the blacklist for the active playlist and for tracks belonging exclusively to blacklisted playlists.

- **v1.17.05 (2026-11-24) — Complete native download cancellation and ACTION_SEND stream intent support.**
  1. *Complete Download Cancellation:* In `song-download.js`, updated `cancelAnyDownload()` and `onIncomingMoonlightFile()` to call `b.cancelSongDownload()` and `b.discardStagedSongs()`, ensuring running playlist batches halt child yt-dlp processes and clean up temporary files without leaving ghost processes.
  2. *ACTION_SEND Stream Intent Support:* In `AndroidManifest.xml` and `MainActivity.kt`, added `ACTION_SEND` intent-filter for `application/x-moonlight` and stream URI resolution (`EXTRA_STREAM`), enabling Moonlight to automatically handle `.moonlight` files and playlist text when shared from other apps.

- **v1.17.04 (2026-11-24) — Topbar download cancel button across all steps and Paste more immediate clipboard paste.**
  1. *Download Cancel Button:* Moved download cancel "X" button (`.dl-cancel-btn`) to the top right of the Downloads view header (`.sp-topbar`) next to `Download songs` in light grey (`#c8c8c8`), keeping it visible and accessible across all download steps to stop downloads, clean up staged files, and reset.
  2. *Paste More Clipboard Action:* Updated "Paste more" button on the completion screen to immediately read the clipboard and start downloading the link directly instead of resetting to an empty paste button.

- **v1.17.03 (2026-11-24) — Version box update check UI, Moonlight intent reading fallback, and download race cleanup.**
  1. *Version Box Update Check:* In Settings menu footer, replaced the separate "Check for updates" button and separate auto-update switch row with a single styled version box (`#update-check.sd-version-box`) displaying Moonlight and the version badge. Tapping the box triggers update checking on tap, with `#update-bar` displaying status above it.
  2. *Moonlight Intent Scheme Fallback:* In `MainActivity.kt`, added safe direct file fallback when reading incoming `.moonlight` files via `file://` scheme URIs if ContentResolver stream open fails. In `playlistShareLinks`, sanitized file names to prevent double `.moonlight.moonlight` extensions.
  3. *Download Race Cleanup:* In `song-download.js`, cancel active single-song downloads cleanly on incoming `.moonlight` file arrival to avoid job collisions, and deduplicated click handlers on child version element.

- **v1.17.02 (2026-11-24) — .moonlight format, background downloads, cancel button, and share fix.**
  1. *Playlist Menu Share Fix:* Fixed playlist share button in `spotify-ui.js` and `audio-player.js` to correctly resolve active playlist key (`state.activePlaylist`, folder name, or curated playlist ID) and export source links.
  2. *Download Indicator Stability:* Fixed download UI flickering between "downloading" and "loading" states by removing `emit()` full re-renders on progress ticks, updating metrics in-place, and preventing negative percentages from resetting active downloads.
  3. *.moonlight File Format:* Updated playlist export to use `.moonlight` extension (`application/x-moonlight`). Registered `ACTION_VIEW` intent-filters in `AndroidManifest.xml` and wired `MainActivity` (`onCreate` / `onNewIntent`) and `song-download.js` (`onIncomingMoonlightFile`) to automatically open Downloads and start downloading tracks without requiring extra taps.
  4. *Single-Song Cancel Button:* Added plain white top-right "X" button (`.dl-cancel-btn`) during single-song downloads, stopping the download and cleaning up partial staged files.
  5. *Background Downloads:* Enabled background download execution for single songs using `DownloadForegroundService` with notification cancel action connected to `SongDownloader.cancel()`.

- **v1.21.04 (2026-11-30) — YouTube Music Online Search (@xxx), Artist Discography Browsing, Bulk Downloads, and Podcast Options Menu.**
  1. *Unified Online `@xxx` Search:* Integrated `@` prefix detection into the pre-existing search bar (`song-search.js` on `#sp-view-search`). Typing `@` shows empty search guidance and suggestion chips. Queries like `@Queen` or `@Shape of You` execute unified search on YouTube Music via `WEB_REMIX` endpoints (`YtMusicBrowse.search()`), returning matching artists with avatars and playable tracks.
  2. *Smart Spelling Correction & Typo Tolerance:* Added support for YouTube Music's backend phonetic typo tolerance and Did-You-Mean renderer (`didYouMeanRenderer` / `showingResultsForRenderer`). Renders a prominent clickable suggestion pill ("Did you mean: `@correctedQuery`?") that re-executes search on click.
  3. *Artist Discography & Multi-Section Browsing:* Tapping an artist opens their discography view (`renderYtmArtistPage`), displaying category tabs (Songs, Albums, Singles) and full tracklists. Supports continuation token pagination ("Load more songs") to browse deep catalogues.
  4. *Track Selection & Bulk Downloads:* Added interactive track checkboxes, Select All / Deselect All toggling, and a sticky bottom download bar. Downloads can be queued in bulk (`bridge.ytmBulkDownload`) or single-tapped. Integrated with `SongDownloader.kt` for duplicate detection, multi-song progress notification updates (`onYtmBulkProgress`), and cancellation support.
  5. *Zero-Dependency Kotlin Backend:* Added pure JVM `YtMusicAuth.kt` (SAPISIDHASH generation & Netscape cookie parser) and `YtMusicBrowse.kt` (recursive-descent JSON parser & YouTube Music HTTP client). Integrated background executor thread pool and `@JavascriptInterface` methods in `MainActivity.kt`.
  6. *Podcast 3-Dots Options Menu & Long-Press Descriptions:* Moved channel-level controls (Check now, Notify me, Auto-download, Wi-Fi only, Retention limit, Storage info, Delete all downloads, Remove channel) from the channel page header into a clean 3-dots bottom sheet (`#pc-menu-layer`) styled like the existing song menu. Holding/long-pressing any option opens an explanation dialogue box (`#pc-help-layer`) describing the feature. Tapping outside the sheet (the top region) or the Close button cleanly dismisses the menu.
  7. *Tests:* Expanded test suites with 24/24 passing tests in `tests/song-search.test.js`, 32/32 in `tests/podcasts.test.js`, 8/8 in `tests/player-app.test.js`, 29/29 assertions in `tests/jvm/YtMusicBrowseTest.kt`, and 14/14 in `tests/jvm/YtMusicAuthTest.kt`.

- **v1.17.01 (2026-11-19) — Playlist header share button wiring to source links.**
  1. *Playlist Header Share Button:* In `spotify-ui.js`, wired the `#sp-album-share` header button (which was previously an empty placeholder returning immediately) to call `shareLinks()`. Tapping the share icon on any playlist header now invokes `NovelAudio.sharePlaylistLinks(name, title)` and opens Android's system share sheet with a text file (`.txt`) containing the playlist's source links.
  2. *Tests:* Updated `tests/playlist-header.test.js` to 5/5 passing checks verifying `#sp-album-share` is wired to `shareLinks()`.

- **v1.17.00 (2026-11-19) — Multi-select playlist picker checkboxes, novel reader code trim, duplicate choice memory, and release hardening.**
  1. *Multi-Select Playlist Picker:* In `playlist-picker.js`, added multi-select mode with interactive row checkboxes (`.pp-check-box`), "Select all" / "Deselect all" toggling, batch addition ("Add N songs") with real-time selection counters, and "Cancel" pill. Single-tap `+` and check buttons remain preserved when not selecting. Added filter chips bar with "All songs" and "Liked songs" filter chip for quick library subsetting. Added back button handling to exit multi-select mode before closing the dialog.
  2. *Novel Reader Code & CSS Trimming:* Removed all dead Novel Reader legacy CSS rules and selectors from `index.html` (`#novel-select`, `#library-btn`, `#open-chapters-btn`, `#chapters-folder-status`, `#chapter-search`, `#chapter-list`, `.chapter-item-label`, `#bookmark-chapter-btn`, `#bookmarks-panel`, `#bookmarks-list`, `.paragraph-bookmarked`, `#reader-scroll`, `#reader`, `@keyframes pageFlipNext/Prev`, `#chapter-title`, `#chapter-text`, `#welcome`, `#bottom-nav`, `#delete-chapters-btn`, `#novel-picker`, `.novel-card`, `.novel-cover`, `#night-lock-puzzle`, `.pz-*`, `#font-family-select`), reducing stylesheet size and parse overhead.
  3. *Duplicate Choice Memory:* Added persistent duplicate memory so choosing "Keep both" or "Keep all remaining" in the duplicate confirmation dialog (`#dupe-dialog-layer`) permanently remembers the user's choice across subsequent scans ("Scan the sky"). Registered `duplicates` feature module in `AudioFeatures` (`state.features.duplicates.ignoredPairs = [...]`), backed by `localStorage['moonlight_ignored_duplicates']` and `Prefs.save()`. Filtered candidate pairs in `MediaLibrary.removeDuplicates()` via `isDuplicateIgnored(pathA, pathB)` using canonical normalized path pair keys. Added `ignoreDuplicatePair`, `ignoreRemainingDuplicates`, and `clearIgnoredDuplicates` to `MediaLibrary` and `NovelAudio`.
  4. *Tests:* All unit test suites passing verifying multi-select playlist picker, duplicate memory, and core functionality.

- **v1.16.37 (2026-11-19) — Real-time per-song download progress.** (1) Native downloader: Connected yt-dlp execution progress callback in `SongDownloader.kt` to capture progress percentage (`Float`), ETA in seconds (`Long`), and stdout stream lines; parsed metrics (downloaded/total size, speed, ETA) and throttled updates to the UI via `onPage("onSongDownloadProgress", ...)`. Added `MainActivity.notifySongDownloadProgress` forwarding to `callPage("onSongDownloadProgress", ...)`. (2) UI layer: In `song-download.js`, updated single-song wizard (`buildDownload`) to render determinate progress bar (`.dl-bar.dl-determinate`), real percentage, and speed/ETA metadata. Updated playlist download grid (`buildPlDownloading`) to render individual progress bars (`.dl-sp-item-bar`), percentage labels, speed/ETA metadata, and state tags (`queued`, `completed`, `failed`). Added per-song inline Retry button to re-queue failed songs without restarting other downloads. (3) Styling: Added determinate progress bar and playlist progress bar CSS in `index.html`. (4) Tests: Expanded `tests/song-download.test.js` to 32/32 passing tests verifying `formatEta`, multi-song independent progress tracking, native wiring, and UI CSS agreement.

- **v1.16.36 (2026-11-19) — Duplicate confirmation prompt before moving files.** Instead of automatically moving all detected duplicate audio files to `Moonlight/Duplicates` on scan completion, Moonlight now prompts the user for each detected duplicate song (`#dupe-dialog-layer`). The dialog displays the song title, artist, kept file location, and duplicate file location, asking the user whether to move the duplicate or keep both versions. Also provides "Keep all remaining" and "Move all remaining" options when multiple duplicate candidates are found. Back button and Escape key dismiss the dialog without moving files. (Added `tests/duplicates-confirmation.test.js`, 4/4 passing).

- **v1.16.35 (2026-11-19) — Shared playlist source links .txt file import & system share sheet receiver.**
  1. *Shared Playlist Source Links .txt File Import:* Added an "Import playlist .txt" button and hidden HTML5 file picker in the Downloads tab (`song-download.js`). Added `parsePlaylistLinksText` to parse `# name:`, `# description:`, and track URLs from exported playlist link files (or pasted links text). Added `startCustomPlaylistFlow` which bypasses YouTube playlist resolving and displays the playlist confirmation card directly with the parsed title and tracks, downloading and placing songs cleanly into the target playlist folder.
  2. *HTML5 File Picker in WebView:* Added `fileChooserLauncher` (`ActivityResultContracts.StartActivityForResult()`) and implemented `WebChromeClient.onShowFileChooser` in `MainActivity.kt`, allowing standard HTML `<input type="file">` dialogs to open Android's native system file picker.
  3. *System Share Sheet Receiver:* Configured `android.intent.action.SEND` with `mimeType="text/plain"` and `launchMode="singleTask"` for `MainActivity` in `AndroidManifest.xml`. Implemented `handleIncomingSendIntent` in `MainActivity.kt` (`onCreate` and `onNewIntent`) to parse incoming URLs shared from apps like YouTube, SoundCloud, or browsers; excludes Spotify links; routes valid media links to `window.onIncomingShareLink(url)`. In `song-download.js`, `onIncomingShareLink` automatically switches to the Downloads tab (`SpotifyUI.setView('download')`) and initiates the download flow.
  4. *Tests:* Added regression tests in `tests/song-download.test.js` validating `parsePlaylistLinksText`, filename fallback, manifest/activity intent wiring, and UI buttons (29/29 passing).

- **v1.16.33 (2026-11-18) — Restored classic bottom navigation buttons.** (1) `index.html`: removed sliding tab pill (`#sp-nav-pill`), restoring clean, minimal classic bottom navigation buttons with springy icon pop animation (`#sp-nav button.active .ico { animation: spNavPop ... }`). (2) `spotify-ui.js`: removed `updateNavPill` and dynamic resize/font observers in favor of simple, crisp active class toggling (`setNavHighlight`). Tests updated in `tests/spotify-tabs.test.js`.

- **v1.16.32 (2026-11-18) — Fix layout overlap and tab transition flickering.** (1) `index.html`: updated `.sp-view` to `display: block;` with `.sp-view > * { flex-shrink: 0; }` and removed `content-visibility: auto; contain-intrinsic-size: 1000px;`, fixing vertical element collapsing and overlap across Home shelves, tiles, and song rows; added `-webkit-backface-visibility: hidden; backface-visibility: hidden;` to `#sp-views-track` and `.sp-view`; set initial `#audio-panel` view to `library` (Home). (2) `spotify-ui.js`: eliminated delayed `sp-enter` / `@keyframes spIn` fade-in pop-up, adding `.is-active` immediately on tab switch so views slide smoothly without flashing or disappearing.

- **v1.16.31 (2026-11-18) — Redesigned moon SVG icons.** Updated `<symbol id="i-moon-music">` and `<symbol id="i-moon">` in `index.html` with the clean, bold, tilted crescent moon path matching the target artwork, replacing the vertical crescent and music note across all playlists, album artwork fallbacks, search results, and download tiles.

- **v1.00.00 (2026-10-27) — Named Moonlight (before the first install).** The app was first called "Moon Player"; the owner chose
  **Moonlight**. Display name, package/`applicationId` `com.scell.moonlight` (can't be changed after release without becoming a different
  app, so it was changed now), data folder `/storage/emulated/0/Moonlight/`, repo name, APK/artifact names (`moonlight-vX.Y.Z.apk`) all follow.
- **v1.00.00 (2026-10-27) — Moonlight created from the reader app (v1.15.01).**
  - NEW app/repo, `applicationId` `com.scell.moonlight`, package `com.scell.moonlight`. *Why:* the owner asked for the Spotify-mimic
    part as a separate app in a different repo.
  - NEW `player-app.js`. *Why:* `reader.js` used to open the panel and call `NovelAudio.init()`; without it something has to.
  - NEW `moon-phase.js`. *Why:* `moon-theme.js` needs `NovelMoonLock.moonPhaseInfo`, which lived in `moon-lock.js` (the night lock, left behind).
  - NEW `MainActivity.kt` is the reader's with the novel/chapter/night-lock/moon-unlock/brightness parts cut out; new
    `onStorageReady()` and `ensureFolders()` replace `listNovels()` / `ensureNovelFolders()`. *Why:* storage access now only has to
    make the folders and start the music scan.
  - CHANGED settings file: `Moonlight/settings.txt` (was `Novel/settings.txt`), only `audio.*` lines. *Why:* two apps rewriting one
    file would overwrite each other's settings.
  - CHANGED updater: `OWNER_REPO` = this repo, files `moonlight-vX.Y.Z.apk`. *Why:* one Release feed per app.

## AI assistant instructions

- **Bump the version automatically** in the same change for every real bug fix or feature. State the new version in your reply.
  Follow `Agent.md#version-number`. Broken builds never change it.
- **Update `README.md`** for user-facing changes and **`Agent.md`** for internal ones.
- **Keep tests updated** (`tests/`). `player-app.test.js` must keep passing: it is what stops reader code creeping back in.
- **Log structure changes** with the reason in `Agent.md#structure-change-log`, same change.
- **Always `git add -A`** (a plain `git commit -am` leaves new files out, which has broken a build before).
- **Suggest a commit message** starting with the new version (e.g. `v1.00.01: fix crossfade`) so the push builds; docs/CI-only
  changes get a message without a version number.
- **Dynamic colours are the rule for every screen.** Use only the theme variables (`--bg --text --muted --accent --accent-ink` and the `--sp-*` aliases), never fixed colours, and give any screen that sits outside `#audio-panel` (sheets, pickers, full-screen editors, toasts) the class `dyn-colours` and a call to `SpotifyUI.syncTint()` when it is built, so it follows the colours of the song playing. The plain theme colours show only when no song with cover art is loaded or Settings > cover tint is off.
- **Do not commit keystores.**
