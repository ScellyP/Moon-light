/* =========================================================================
   Moonlight — Audio Player (carved out of the Novel Reader app)
   =========================================================================

   "VLC reliability + Spotify experience" hybrid player.

   TWO PLAYBACK ENGINES, one shared UI/queue/library:

     LocalAudioEngine  — a plain WebView <audio> element. Works anywhere
                          (including outside the Android app, e.g. a
                          desktop browser), but Android suspends it once
                          the WebView is backgrounded, so it cannot play
                          reliably with the screen off or the app
                          switched away from.

     NativeAudioEngine — talks over the JS bridge to a real ExoPlayer
                          instance running inside a Media3
                          MediaSessionService (see PlaybackService.kt).
                          This is what makes true background playback,
                          the lock-screen/notification transport controls,
                          and correct audio-focus/headset behaviour
                          possible — none of which a WebView <audio>
                          element can do. See MainActivity.kt's
                          nativeAudio* bridge methods for the other half.

   The app starts on LocalAudioEngine (so it works immediately, and works
   at all in non-Android environments) and switches to NativeAudioEngine
   the moment the native side reports itself ready (window.onNativeAudioReady,
   fired once MainActivity has a live MediaController — see
   NovelAudio._switchToNative()). If anything is already playing at that
   moment, playback hands off to the native engine at the same position
   rather than restarting.

   Both engines implement the same shape — play/pause/toggle/seek/
   setVolume/onTrackEnded/onError — and everything else in this
   file (PlaybackQueue, AudioUI, the reading-session break integration)
   talks to whichever one is current through the single `AudioEngine`
   binding, never to a specific engine by name. That's what lets the
   switch happen invisibly mid-session.

   ARCHITECTURE
   ------------
     MediaLibrary        — knows what files exist and their metadata
     PlaybackQueue        — knows what plays next (order, shuffle, repeat)
     LocalAudioEngine      — plays sound via a WebView <audio> element
     NativeAudioEngine     — plays sound via native ExoPlayer, over the bridge
     AudioEngine (a `let`) — whichever of the two is currently active
     AudioUI               — renders state to the DOM, turns clicks into intents

   State flows one way: UI intent → Queue/Engine → state change → UI
   re-render. Nothing reads the DOM to decide what to do.

   Everything below is exposed as `window.NovelAudio`.
   ========================================================================= */

window.NovelAudio = (function () {
  'use strict';

  // Builds an <svg class="ico"> pointing at a symbol in index.html's
  // shared sprite. A local copy of reader.js's helper of the same name
  // rather than a call across files: this file loads before reader.js
  // (see the <script> order in index.html), so referencing that one
  // would only work by accident, via window, and only for calls that
  // happen to run after both files have finished loading.
  function svgIcon(id) {
    const NS = 'http://www.w3.org/2000/svg';
    const svg = document.createElementNS(NS, 'svg');
    svg.setAttribute('class', 'ico');
    const use = document.createElementNS(NS, 'use');
    use.setAttribute('href', '#' + id);
    svg.appendChild(use);
    return svg;
  }

  // The volume slider controls the phone's real media volume (STREAM_MUSIC)
  // through the native bridge — this is what actually changes loudness for
  // both playback engines. When that bridge isn't there (desktop browser)
  // it falls back to the engine's own gain.
  function sysVolBridge() {
    const b = window.AndroidBridge;
    return (b && b.setSystemVolume && b.getSystemVolume) ? b : null;
  }
  function gain() {
    const base = sysVolBridge() ? 1 : state.volume;
    // Features (replay gain) may scale the level down. try/catch: gain() can
    // run before AudioFeatures exists, and a feature must never silence audio.
    try { return base * AudioFeatures.outputGain(); } catch (e) { return base; }
  }
  function applySystemVolume(v) {
    const b = sysVolBridge();
    if (b) { try { b.setSystemVolume(v); } catch (e) { /* ignore */ } }
  }
  function syncVolumeFromSystem() {
    const b = sysVolBridge();
    if (!b) return;
    try {
      const v = b.getSystemVolume();
      if (typeof v === 'number' && v >= 0 && v <= 1) state.volume = v;
    } catch (e) { /* ignore */ }
  }

  /* Muting pauses the music and raising the volume again carries on. Only a
     pause that muting caused is undone: if you press play yourself, or never
     had music playing, turning the volume up changes nothing. */
  const MUTE_AT = 0.005;
  const MuteGuard = {
    pausedByMute: false,
    check() {
      if (state.volume <= MUTE_AT) {
        if (state.playing && !this.pausedByMute) {
          this.pausedByMute = true;
          AudioEngine.pause();
        }
      } else if (this.pausedByMute) {
        this.pausedByMute = false;
        if (!state.playing) AudioEngine.play();
      }
    },
    // The listener took over (play pressed, notification button, headset...).
    clear() { this.pausedByMute = false; },
  };

  /* =======================================================================
     1. STATE
     =======================================================================
     One plain object holds everything, shared by both engines — that's
     what makes switching engines mid-session just a matter of pointing
     `AudioEngine` at a different object; the position/volume/queue data
     it reads and writes doesn't move.
  ======================================================================= */

  const state = {
    // Library
    tracks: [],              // [{ id, path, title, artist, album, durationSec }]
    scanning: false,

    // Queue
    queue: [],               // array of track ids, in play order
    queueIndex: -1,          // position within queue
    shuffle: false,
    repeat: 'off',           // 'off' | 'all' | 'one'
    activePlaylist: 'all',   // 'all' | a playlist name

    // Playback
    currentTrackId: null,
    // The song that was current when the app was last closed (read from the saved prefs at
    // launch). onScanned() brings it back as the current song, from the start.
    lastTrackId: null,
    playing: false,
    positionSec: 0,
    durationSec: 0,
    volume: 0.8,             // 0..1

    // Extras
    sleepTimerMinutes: 0,    // 0 = off, -1 = stop at end of current track
    sleepTimerDeadline: null,
    // Mid-playback handoff between LocalAudioEngine and NativeAudioEngine
    // (see _switchToNative()) — NOT a per-track saved position: it's
    // consumed once by the engine being switched to and cleared
    // immediately after, so a track never resumes from here on a later,
    // separate play() of the same id. Every track always starts at 0.
    handoffPositionSec: null,
    duckedForBreak: false,   // true while a reading-break overlay paused us

    // Per-feature state for the optional features (see 7b. AUDIO FEATURES
    // FRAMEWORK) — keyed by module id, filled in by AudioFeatures.register().
    features: {},
  };

  const PREFS_KEY = 'novelReader_audioPrefs';

  /* =======================================================================
     2. MEDIA LIBRARY
     =======================================================================
     Owns discovery and metadata. Nothing here touches playback.
  ======================================================================= */

  /* Podcast episodes (podcasts.js): downloaded into their own folder, Moonlight/Podcasts, which the music scan never
     reads. They are kept here, apart from state.tracks, so they stay out of All songs, Search, playlists, counts
     and Recently played, but they can still be played: getTrack() finds them, and the virtual playlist
     '@podcast:<channel id>' is the queue (the channel's downloaded episodes, in the order the page gave). */
  const PodcastTracks = {
    byId: new Map(),
    byChannel: new Map(),
    speeds: new Map(),            // channel id -> playback speed (0.5 to 3), remembered per channel
    set(list) {
      this.byId = new Map();
      this.byChannel = new Map();
      (Array.isArray(list) ? list : []).forEach((e) => {
        if (!e || typeof e.path !== 'string' || !e.path || typeof e.channelId !== 'string') return;
        const track = { id: e.path, path: e.path, title: String(e.title || ''), artist: String(e.artist || ''), album: 'Podcasts',
          playlist: '', durationSec: Number(e.durationSec) > 0 ? Number(e.durationSec) : 0, podcast: true, podcastChannel: e.channelId,
          resumeSec: Number(e.resumeSec) > 0 ? Number(e.resumeSec) : 0 };
        if (Number(e.speed) >= 0.5 && Number(e.speed) <= 3) this.speeds.set(e.channelId, Number(e.speed));
        this.byId.set(track.id, track);
        if (!this.byChannel.has(e.channelId)) this.byChannel.set(e.channelId, []);
        this.byChannel.get(e.channelId).push(track.id);
      });
    },
    speedFor(channelId) { return this.speeds.get(channelId) || 1; },
    idsFor(channelId) {
      const ids = this.byChannel.get(channelId);
      return ids ? ids.slice() : null;
    },
  };

  const MediaLibrary = {
    /* Scan the audio folder via the native bridge.
     *
     * The native side (MainActivity.kt → AndroidBridge.scanAudio()) walks
     * /storage/emulated/0/Novel/Audio recursively, reads tags with
     * MediaMetadataRetriever, and calls back into
     * window.onAudioListed(json) — mirroring the existing loadNovel()
     * chapter-scanning bridge. See MainActivity.kt for the Kotlin side.
     *
     * STILL TO DO, not required for basic playback to work:
     *   - Cache the scan result keyed by folder mtime so the library
     *     appears instantly on the next launch instead of waiting for a
     *     fresh scan every time.
     *   - Report scan progress incrementally for very large libraries
     *     instead of one callback at the end.
     */
    scan(atStartup) {
      state.scanning = true;
      AudioUI.setNote('');
      AudioUI.render();

      // At start-up the native side has usually already begun (or finished)
      // scanning, so ask for that result instead of starting a second scan.
      if (atStartup === true && window.AndroidBridge && window.AndroidBridge.scanAudioStartup) {
        window.AndroidBridge.scanAudioStartup();
      } else if (window.AndroidBridge && window.AndroidBridge.scanAudio) {
        window.AndroidBridge.scanAudio();
      } else {
        // Running outside the Android app (e.g. this repo's test suite,
        // or the page opened directly in a desktop browser) — there's no
        // bridge to call, so fail visibly rather than hanging on
        // "Scanning…" forever.
        state.scanning = false;
        AudioUI.setNote('Scanning for music only works in the installed Android app.');
        AudioUI.render();
        this._flushWaiters();
      }
    },

    // Callbacks waiting for the next scan result (see NovelAudio.playAfterRescan).
    _waiters: [],
    _flushWaiters() {
      const fns = this._waiters;
      this._waiters = [];
      fns.forEach((fn) => { try { fn(); } catch (e) { /* one listener must not stop the others */ } });
    },

    // Synchronises player state with an ongoing background playback session
    _syncActiveTrack(active) {
      if (!active || !active.path || !Array.isArray(state.tracks) || !state.tracks.length) return;
      const norm = (p) => (p || '').replace(/\\/g, '/').toLowerCase();
      const target = norm(active.path);
      const track = state.tracks.find(t => norm(t.path) === target) || state.tracks.find(t => t.id === active.path);
      if (!track) return;

      const alreadyShown = state.currentTrackId === track.id && AudioEngine === NativeAudioEngine && state.queue.includes(track.id);
      state.currentTrackId = track.id;
      NativeAudioEngine._loadedTrackId = track.id;
      if (alreadyShown) {
        // Coming back to the app with the same song playing: keep the queue (a rebuild would reshuffle what plays next).
        if (typeof active.playing === 'boolean') state.playing = active.playing;
        if (typeof active.positionSec === 'number') state.positionSec = active.positionSec;
        if (typeof active.durationSec === 'number' && active.durationSec > 0) state.durationSec = active.durationSec;
        StartupPlayback.done = true;
        AudioUI.render();
        return;
      }
      if (typeof active.playing === 'boolean') state.playing = active.playing;
      if (typeof active.positionSec === 'number') state.positionSec = active.positionSec;
      state.durationSec = (typeof active.durationSec === 'number' && active.durationSec > 0)
        ? active.durationSec
        : (track.durationSec || 0);

      StartupPlayback.done = true;
      AudioEngine = NativeAudioEngine;

      if (!this.currentSelectionIds().includes(track.id)) {
        state.activePlaylist = 'all';
      }
      const ids = this.currentSelectionIds();
      PlaybackQueue.buildFrom(ids);
      PlaybackQueue.jumpTo(track.id);

      AudioUI.render();
      AudioFeatures.emit('engineChanged', NativeAudioEngine);
      AudioFeatures.emit('trackStart', track);
    },

    /* Called by the native side with the scan result. Each track may
     * carry a `playlist` field (the name of the subfolder it lives in
     * under Audio/, or null/undefined for a file directly in Audio/ —
     * see MainActivity.kt's listAudioFiles()). */
    onScanned(tracks) {
      state.tracks = Array.isArray(tracks) ? tracks : [];
      state.scanning = false;

      // When storage is verified and tracks are returned, purge missing songs from all in-app state & storage
      if (state.tracks.length > 0) {
        const validTrackIds = new Set(state.tracks.map((t) => t.id));
        let prefsChanged = false;

        // Clean missing songs from current track
        if (state.currentTrackId && !validTrackIds.has(state.currentTrackId)) {
          state.currentTrackId = null;
          state.durationSec = 0;
          state.positionSec = 0;
        }

        // Clean missing songs from Liked tracks
        if (state.features && state.features.likes && Array.isArray(state.features.likes.ids)) {
          const prevLen = state.features.likes.ids.length;
          state.features.likes.ids = state.features.likes.ids.filter((id) => validTrackIds.has(id));
          if (state.features.likes.ids.length !== prevLen) prefsChanged = true;
        }

        // Clean missing songs from Recently Played
        if (state.features && state.features.history && Array.isArray(state.features.history.ids)) {
          const prevLen = state.features.history.ids.length;
          state.features.history.ids = state.features.history.ids.filter((id) => validTrackIds.has(id));
          if (state.features.history.ids.length !== prevLen) prefsChanged = true;
        }

        // Clean missing songs from curated playlists
        if (state.features && state.features.customPlaylists && Array.isArray(state.features.customPlaylists.lists)) {
          state.features.customPlaylists.lists.forEach((pl) => {
            if (Array.isArray(pl.ids)) {
              const prevLen = pl.ids.length;
              pl.ids = pl.ids.filter((id) => validTrackIds.has(id));
              if (pl.ids.length !== prevLen) prefsChanged = true;
            }
          });
        }

        if (prefsChanged) Prefs.save();

        // Invalidate cached playlist files so they are re-read cleanly
        this.playlistFilesChanged();
        delete this._pf;
        this.infoRev++;

        // Clean stale entries from download listings (downloads.txt / SongMemory)
        try {
          if (window.SongMemory && typeof window.SongMemory.cleanMissing === 'function') {
            window.SongMemory.cleanMissing(validTrackIds);
          }
        } catch (e) { /* non-fatal */ }
      }

      // First scan after launch: if native playback is already active in the background,
      // sync with that playing song instead of resetting or picking a new track.
      if (state.pendingActivePlayback) {
        this._syncActiveTrack(state.pendingActivePlayback);
        state.pendingActivePlayback = null;
      } else {
        // The song you were on carries on from where it was, also with shuffle on (it used to show the NEXT song of the
        // queue instead). With shuffle on that needs a saved position inside the song: a song that had finished is over.
        const last = !state.currentTrackId && state.lastTrackId ? this.getTrack(state.lastTrackId) : null;
        const rp = last ? ResumePoint.read() : null;
        const resumeSec = rp && rp.id === last.id && (!(last.durationSec > 0) || rp.sec < last.durationSec - 3) ? rp.sec : 0;
        const remembered = last && (!state.shuffle || (rp && rp.id === last.id && (!(last.durationSec > 0) || rp.sec < last.durationSec - 3))) ? last : null;
        if (remembered) {
          state.currentTrackId = remembered.id;
          state.durationSec = remembered.durationSec || 0;
          state.positionSec = resumeSec;
          state.resumeSeek = resumeSec > 0 ? { id: remembered.id, sec: resumeSec } : null;
          if (!this.currentSelectionIds().includes(remembered.id)) state.activePlaylist = 'all';
        }
      }

      try { this.relinkMovedIds(); } catch (e) { /* a failed relink only leaves old entries unavailable */ }
      setTimeout(() => { try { this.removeDuplicates(); } catch (e) { /* duplicates are only a tidy-up: never break the scan */ } }, 0);
      AudioFeatures.emit('libraryChanged');
      try { this.migrateCuratedToFiles(); } catch (e) { /* playlist files are an addition: never break the scan */ }
      // First scan of this launch: bring back the liked / recent songs from their text files if the app lost them.
      try { if (window.SongMemory) window.SongMemory.restore(); } catch (e) { /* non-fatal */ }
      AudioUI.setNote(state.tracks.length ? '' : 'No audio files found in /storage/emulated/0/Novel/Audio.');
      AudioUI.renderPlaylistOptions();

      // Rebuild the queue from whichever playlist is currently selected
      // (defaulting to "All songs"), not always the full library — a
      // rescan while viewing one playlist shouldn't silently widen the
      // queue back out to everything. If something was already playing,
      // keep it playing at its place in the new queue instead of
      // resetting to track zero.
      const currentId = state.currentTrackId;
      const ids = this.currentSelectionIds();
      PlaybackQueue.buildFrom(ids);
      if (currentId && ids.includes(currentId)) {
        PlaybackQueue.jumpTo(currentId);
      }
      // Shuffle on and nothing loaded yet (a fresh launch): get the next unplayed song ready (not started).
      if (state.shuffle && !currentId && !state.currentTrackId && PlaybackQueue.current()) {
        const first = this.getTrack(PlaybackQueue.current());
        if (first) {
          state.currentTrackId = first.id;
          state.durationSec = first.durationSec || 0;
          state.positionSec = 0;
        }
      }
      AudioUI.render();
      StartupPlayback.libraryScanned(state.tracks.length > 0);
      this._flushWaiters();
      try { if (window.SpotifyUI && typeof window.SpotifyUI.refreshPlaylists === 'function') window.SpotifyUI.refreshPlaylists(); } catch (e) { /* non-fatal */ }
    },

    // O(1) look-up. (A linear search here made every render O(songs squared) with a big library.)
    // The index is rebuilt whenever the tracks array is replaced or changes length.
    _index: null, _indexFor: null, _indexLen: -1,
    getTrack(id) {
      if (this._indexFor !== state.tracks || this._indexLen !== state.tracks.length) {
        const map = new Map();
        for (const t of state.tracks) map.set(t.id, t);
        this._index = map; this._indexFor = state.tracks; this._indexLen = state.tracks.length;
      }
      return this._index.get(id) || PodcastTracks.byId.get(id) || null;
    },

    /* Distinct playlist names among the current library, sorted for a
     * stable menu order. Files with no `playlist` (sitting directly in
     * Audio/) are excluded here — they're still playable, just as part
     * of "All songs" only, since there's no dedicated filter for them. */
    // The playlists a track belongs to: `playlists` (its old folder plus every playlist file that
    // lists it, from the native scan), or just the single `playlist` of an older scan result.
    _namesOf(t) {
      if (Array.isArray(t.playlists)) return t.playlists;
      return t.playlist ? [t.playlist] : [];
    },

    getPlaylists() {
      const names = new Set();
      state.tracks.forEach(t => { this._namesOf(t).forEach(n => names.add(n)); });
      // A playlist made in the app has a file from the start, so it is listed while it is still empty.
      this.playlistFiles().forEach(m => { if (m && m.source === 'user' && m.name) names.add(m.name); });
      return Array.from(names).sort((a, b) => a.localeCompare(b));
    },

    // The songs of a playlist in the order SAVED in its file (ordered song references). Songs that belong to it
    // only by folder (not listed in the file) follow after those, in library order. No file: library order.
    tracksInPlaylist(name) {
      const mine = state.tracks.filter(t => this._namesOf(t).indexOf(name) !== -1);
      const rec = this.playlistRecord(name);
      if (!rec || !Array.isArray(rec.songs) || !rec.songs.length) return mine;
      const pos = new Map();
      rec.songs.forEach((s, i) => { if (s && s.ref && !pos.has(s.ref)) pos.set(s.ref, i); });
      const listed = [], rest = [];
      mine.forEach(t => { (t.ref && pos.has(t.ref) ? listed : rest).push(t); });
      listed.sort((a, b) => pos.get(a.ref) - pos.get(b.ref));
      return listed.concat(rest);
    },

    /* ---- Search over the local song records ---------------------------------
       One normalised text per song (title, every artist, album artist, album, genre), built once from
       the canonical record the native scan sends. Case-insensitive, accents and full-width forms folded,
       surrounding space trimmed, any Unicode text. A query matches when every word of it appears
       somewhere in that text (partial words are fine: "bey" finds "Beyonc\u00e9"). Nothing leaves the phone. */
    normalize(s) {
      return String(s == null ? '' : s)
        .normalize('NFKD').replace(/[\u0300-\u036f]/g, '')
        .toLowerCase().replace(/\s+/g, ' ').trim();
    },

    searchKey(t) {
      if (t._sk === undefined) {
        const artists = Array.isArray(t.artists) && t.artists.length ? t.artists : [t.artist];
        // A missing tag stays missing: empty fields add nothing. The title is the tag, or the file name.
        t._sk = [t.title].concat(artists, [t.albumArtist, t.album, t.genre])
          .map(x => this.normalize(x)).filter(Boolean).join('\n');
      }
      return t._sk;
    },

    // Tracks matching `query`, in library order. An empty query matches nothing.
    search(query) {
      const words = this.normalize(query).split(' ').filter(Boolean);
      if (!words.length) return [];
      return state.tracks.filter(t => { const k = this.searchKey(t); return words.every(w => k.indexOf(w) !== -1); });
    },


    /* ---- Duplicate songs ------------------------------------------------------------------------------
       The same song downloaded twice by accident. Two songs are copies of each other when
         * they have the same title and the same artist(s) AND play for about the same time (within 2 seconds), so a
           live version, a remix or a remaster (a different title or length) is never taken for a copy, or
         * they were downloaded from the same source link (the same video, whatever the tags now say).
       Songs with no artist tag, or whose title is only the file name, are never matched on title. Of each group the
       song you most likely care about stays: the one playing now, a liked one, the one in the most playlists, an
       edited one, then the oldest file. The others are MOVED to Moonlight/Duplicates (nothing is deleted), and
       everything that pointed at them (playlists, likes, history, the queue) points at the kept song instead.
       At most 100 songs are moved per scan. Turn it off in Settings. */
    _normText(s) { return this.normalize ? this.normalize(s) : String(s || '').toLowerCase().trim(); },

    _sourceKey(url) {
      if (!url) return '';
      const m = /(?:youtube\.com\/watch\?[^#]*\bv=|youtu\.be\/|youtube\.com\/shorts\/)([\w-]{11})/i.exec(String(url));
      return m ? 'yt:' + m[1] : String(url).trim().toLowerCase().replace(/#.*$/, '');
    },

    // [{ keep, drop: [...] }]: the groups of copies in `tracks` (nothing is changed).
    findDuplicates(tracks) {
      const n = tracks.length;
      const parent = tracks.map((_, i) => i);
      const find = (i) => { while (parent[i] !== i) { parent[i] = parent[parent[i]]; i = parent[i]; } return i; };
      const join = (a, b) => { const x = find(a), y = find(b); if (x !== y) parent[y] = x; };

      // 1. same title + same artists + about the same length
      const byKey = new Map();
      tracks.forEach((t, i) => {
        if (!(t.durationSec > 0)) return;
        const title = this._normText(t.title);
        if (!title || (t.titleFromTag === false && !t.edited)) return;       // a title that is only the file name proves nothing
        const names = String(t.artist || '').split(';').map(x => this._normText(x)).filter(Boolean).sort();
        if (!names.length) return;
        const key = title + '\u0001' + names.join('|');
        (byKey.get(key) || byKey.set(key, []).get(key)).push(i);
      });
      byKey.forEach((idx) => {
        if (idx.length < 2) return;
        idx.sort((a, b) => tracks[a].durationSec - tracks[b].durationSec);
        for (let k = 1; k < idx.length; k++) {
          if (tracks[idx[k]].durationSec - tracks[idx[k - 1]].durationSec <= 2) join(idx[k - 1], idx[k]);
        }
      });
      // 2. the same source link
      const bySource = new Map();
      tracks.forEach((t, i) => {
        const key = this._sourceKey(t.source);
        if (key) (bySource.get(key) || bySource.set(key, []).get(key)).push(i);
      });
      bySource.forEach((idx) => { for (let k = 1; k < idx.length; k++) join(idx[0], idx[k]); });

      const groups = new Map();
      for (let i = 0; i < n; i++) { const r = find(i); (groups.get(r) || groups.set(r, []).get(r)).push(i); }
      const lists = AudioFeatures.customPlaylists.list();
      const listIds = lists.map(p => AudioFeatures.customPlaylists.getIds(p.id) || []);
      const out = [];
      groups.forEach((idx) => {
        if (idx.length < 2) return;
        const score = (t) => [
          t.id === state.currentTrackId ? 1 : 0,
          AudioFeatures.likes.isLiked(t.id) ? 1 : 0,
          listIds.filter(ids => ids.indexOf(t.id) !== -1).length + this._namesOf(t).length,
          t.edited ? 1 : 0,
        ];
        const better = (a, b) => {                                  // is song a a better one to keep than b?
          const x = score(a), y = score(b);
          for (let k = 0; k < x.length; k++) if (x[k] !== y[k]) return x[k] > y[k];
          return (a.modified || 0) < (b.modified || 0);             // older file first
        };
        const group = idx.map(i => tracks[i]).sort((a, b) => (better(a, b) ? -1 : better(b, a) ? 1 : 0));
        out.push({ keep: group[0], drop: group.slice(1) });
      });
      return out;
    },

    _dupeQueue: [],
    _dupeIndex: 0,
    _dupeMovedCount: 0,

    _dupePairKey(pathA, pathB) {
      const norm = (p) => String(p || '').trim().replace(/\\/g, '/').toLowerCase().replace(/^\/+/, '');
      const a = norm(pathA);
      const b = norm(pathB);
      return a < b ? a + ' <-> ' + b : b + ' <-> ' + a;
    },

    isDuplicateIgnored(pathA, pathB) {
      const key = this._dupePairKey(pathA, pathB);
      const st = state.features.duplicates;
      if (st && Array.isArray(st.ignoredPairs) && st.ignoredPairs.indexOf(key) !== -1) return true;
      try {
        const ls = JSON.parse(localStorage.getItem('moonlight_ignored_duplicates') || '[]');
        if (Array.isArray(ls) && ls.indexOf(key) !== -1) return true;
      } catch (e) { /* ignore */ }
      return false;
    },

    ignoreDuplicatePair(pathA, pathB) {
      const key = this._dupePairKey(pathA, pathB);
      if (!state.features.duplicates) state.features.duplicates = { ignoredPairs: [] };
      if (!Array.isArray(state.features.duplicates.ignoredPairs)) state.features.duplicates.ignoredPairs = [];
      if (state.features.duplicates.ignoredPairs.indexOf(key) === -1) {
        state.features.duplicates.ignoredPairs.push(key);
      }
      try {
        let ls = [];
        try { ls = JSON.parse(localStorage.getItem('moonlight_ignored_duplicates') || '[]'); } catch (e) { ls = []; }
        if (!Array.isArray(ls)) ls = [];
        if (ls.indexOf(key) === -1) {
          ls.push(key);
          localStorage.setItem('moonlight_ignored_duplicates', JSON.stringify(ls));
        }
      } catch (e) { /* ignore */ }
      Prefs.save();
    },

    ignoreRemainingDuplicates() {
      const remaining = this._dupeQueue.slice(this._dupeIndex);
      remaining.forEach(p => {
        this.ignoreDuplicatePair(p.keep || p.keepId, p.drop || p.dropId);
      });
      this.closeDuplicateDialog();
    },

    clearIgnoredDuplicates() {
      if (state.features.duplicates) state.features.duplicates.ignoredPairs = [];
      try { localStorage.removeItem('moonlight_ignored_duplicates'); } catch (e) { /* ignore */ }
      Prefs.save();
    },

    isDuplicateDialogOpen() {
      const layer = typeof document !== 'undefined' && document.getElementById('dupe-dialog-layer');
      return !!(layer && !layer.classList.contains('hidden'));
    },

    // Closing the dialog without choosing (tap outside, Back) is "keep the rest as they are": they are remembered, so the
    // same songs are not asked about again at every launch. Nothing is moved or deleted.
    dismissDuplicateDialog() {
      if (this._dupeQueue.length && this._dupeIndex < this._dupeQueue.length) this.ignoreRemainingDuplicates();
      else this.closeDuplicateDialog();
    },

    closeDuplicateDialog() {
      const layer = typeof document !== 'undefined' && document.getElementById('dupe-dialog-layer');
      if (layer) layer.classList.add('hidden');
      this._dupeQueue = [];
      this._dupeIndex = 0;
      if (this._dupeMovedCount > 0 && window.SongMenu && window.SongMenu.toast) {
        window.SongMenu.toast(this._dupeMovedCount === 1 ? 'Moved 1 duplicate song' : 'Moved ' + this._dupeMovedCount + ' duplicate songs');
      }
      this._dupeMovedCount = 0;
    },

    // After a scan: prompts the user before moving duplicate songs to Moonlight/Duplicates.
    removeDuplicates(opts) {
      const b = window.AndroidBridge;
      if (!b || typeof b.songsMergeDuplicates !== 'function') return 0;
      if (state.features.appSettings && state.features.appSettings.removeDuplicates === false) return 0;     // switched off in Settings
      if (state.tracks.length < 2 || state.scanning) return 0;
      const found = this.findDuplicates(state.tracks);
      if (!found.length) return 0;
      const pairs = [];
      found.forEach(g => g.drop.forEach(d => {
        if (d.id !== state.currentTrackId && pairs.length < 100) {
          // "Keep both" is remembered per pair, but which copy of a group counts as the one to keep can change from
          // one launch to the next (the song playing, a like, a playlist...). So a copy you already reviewed against
          // ANY other copy of its group stays reviewed; otherwise a group of 3 would be flagged again at every launch.
          const members = [g.keep].concat(g.drop);
          if (members.some(m => m !== d && this.isDuplicateIgnored(m.path || m.id, d.path || d.id))) return;
          const keepFolder = g.keep.playlist || (g.keep.path && g.keep.path.indexOf('/Novel/Audio') !== -1 ? 'Novel/Audio' : 'Moonlight/Songs');
          const dropFolder = d.playlist || (d.path && d.path.indexOf('/Novel/Audio') !== -1 ? 'Novel/Audio' : 'Moonlight/Songs');
          pairs.push({
            keep: g.keep.path,
            drop: d.path,
            keepId: g.keep.id,
            dropId: d.id,
            title: g.keep.title || d.title || 'Unknown title',
            artist: g.keep.artist || d.artist || '',
            keepName: g.keep.path ? g.keep.path.split(/[\\/]/).pop() : (g.keep.title || ''),
            dropName: d.path ? d.path.split(/[\\/]/).pop() : (d.title || ''),
            keepFolder: keepFolder,
            dropFolder: dropFolder,
          });
        }
      }));
      if (!pairs.length) return 0;

      // In non-browser / headless test environment or if autoConfirm is explicitly set
      if (opts && opts.autoConfirm) {
        let moved = [];
        try { moved = JSON.parse(b.songsMergeDuplicates(JSON.stringify(pairs.map(p => ({ keep: p.keep, drop: p.drop })))) || '[]'); } catch (e) { moved = []; }
        let count = 0;
        pairs.forEach(p => { if (moved.indexOf(p.drop) !== -1) { this.mergeInto(p.dropId, p.keepId); count++; } });
        if (count) {
          Prefs.save();
          AudioUI.render();
          if (window.SongMenu && window.SongMenu.toast) window.SongMenu.toast(count === 1 ? 'Removed 1 duplicate song' : 'Removed ' + count + ' duplicate songs');
        }
        return count;
      }

      this.promptDuplicates(pairs);
      return pairs.length;
    },

    promptDuplicates(pairs) {
      if (typeof document === 'undefined') return;
      const layer = document.getElementById('dupe-dialog-layer');
      if (!layer) return;

      this._dupeQueue = pairs.slice();
      this._dupeIndex = 0;
      this._dupeMovedCount = 0;
      if (window.SpotifyUI && window.SpotifyUI.syncTint) window.SpotifyUI.syncTint();
      this._showCurrentDuplicate();
    },

    _showCurrentDuplicate() {
      const layer = document.getElementById('dupe-dialog-layer');
      if (!layer) return;
      const q = this._dupeQueue;
      const idx = this._dupeIndex;
      if (!q || idx >= q.length) {
        this.closeDuplicateDialog();
        return;
      }

      const pair = q[idx];
      const total = q.length;

      const titleEl = document.getElementById('dupe-dialog-title');
      const subEl = document.getElementById('dupe-dialog-sub');
      const keepNameEl = document.getElementById('dupe-keep-name');
      const keepLocEl = document.getElementById('dupe-keep-loc');
      const dropNameEl = document.getElementById('dupe-drop-name');
      const dropLocEl = document.getElementById('dupe-drop-loc');
      const footerEl = document.getElementById('dupe-dialog-footer');

      if (titleEl) {
        titleEl.textContent = total === 1 ? 'Duplicate song found' : 'Duplicate song found (' + (idx + 1) + ' of ' + total + ')';
      }
      if (subEl) {
        subEl.textContent = pair.title + (pair.artist ? ' \u2022 ' + pair.artist : '');
      }
      if (keepNameEl) keepNameEl.textContent = pair.keepName;
      if (keepLocEl) keepLocEl.textContent = pair.keepFolder;
      if (dropNameEl) dropNameEl.textContent = pair.dropName;
      if (dropLocEl) dropLocEl.textContent = pair.dropFolder;

      if (footerEl) {
        footerEl.classList.toggle('hidden', total <= 1);
      }

      layer.classList.remove('hidden');
    },

    _handleDuplicateChoice(moveCurrent, moveAllRemaining) {
      const b = window.AndroidBridge;
      if (!b || typeof b.songsMergeDuplicates !== 'function') {
        this.closeDuplicateDialog();
        return;
      }

      if (moveAllRemaining) {
        const remaining = this._dupeQueue.slice(this._dupeIndex);
        let moved = [];
        try { moved = JSON.parse(b.songsMergeDuplicates(JSON.stringify(remaining.map(p => ({ keep: p.keep, drop: p.drop })))) || '[]'); } catch (e) { moved = []; }
        remaining.forEach(p => {
          if (moved.indexOf(p.drop) !== -1) {
            this.mergeInto(p.dropId, p.keepId);
            this._dupeMovedCount++;
          } else {
            this.ignoreDuplicatePair(p.keep || p.keepId, p.drop || p.dropId);      // could not be moved: leave it alone from now on
          }
        });
        if (this._dupeMovedCount > 0) {
          Prefs.save();
          AudioUI.render();
        }
        this.closeDuplicateDialog();
        return;
      }

      if (moveCurrent) {
        const pair = this._dupeQueue[this._dupeIndex];
        if (pair) {
          let moved = [];
          try { moved = JSON.parse(b.songsMergeDuplicates(JSON.stringify([{ keep: pair.keep, drop: pair.drop }])) || '[]'); } catch (e) { moved = []; }
          if (moved.indexOf(pair.drop) !== -1) {
            this.mergeInto(pair.dropId, pair.keepId);
            this._dupeMovedCount++;
            Prefs.save();
            AudioUI.render();
          } else {
            // The file could not be moved (it stays where it is): do not ask about it again at every launch.
            this.ignoreDuplicatePair(pair.keep || pair.keepId, pair.drop || pair.dropId);
            if (window.SongMenu && window.SongMenu.toast) window.SongMenu.toast('Could not move that song, so it was left where it is');
          }
        }
      } else {
        // User chose "Keep both" for this candidate pair: record so future scans skip it
        const pair = this._dupeQueue[this._dupeIndex];
        if (pair) {
          this.ignoreDuplicatePair(pair.keep || pair.keepId, pair.drop || pair.dropId);
        }
      }

      this._dupeIndex++;
      this._showCurrentDuplicate();
    },

    // A duplicate was moved away: everything that pointed at it points at the kept song (no list gets it twice).
    mergeInto(dropId, keepId) {
      const drop = this.getTrack(dropId);
      const keep = this.getTrack(keepId);
      if (drop && keep) {                                           // the kept song joins the playlists of the dropped one
        const names = this._namesOf(keep).slice();
        this._namesOf(drop).forEach(nm => { if (names.indexOf(nm) === -1) names.push(nm); });
        keep.playlists = names;
        if (!keep.playlist && names.length) keep.playlist = names[0];
      }
      state.tracks = state.tracks.filter(t => t.id !== dropId);
      const swap = (arr) => {                                       // replace dropId by keepId in a list of ids, keeping it free of repeats
        const had = arr.indexOf(keepId) !== -1;
        for (let i = arr.length - 1; i >= 0; i--) {
          if (arr[i] !== dropId) continue;
          if (had) arr.splice(i, 1); else arr[i] = keepId;
        }
      };
      const at = state.queue.indexOf(dropId);
      if (at !== -1) {
        if (state.queue.indexOf(keepId) !== -1) { state.queue.splice(at, 1); if (at < state.queueIndex) state.queueIndex--; }
        else state.queue[at] = keepId;                              // the kept song takes its place in the queue
      }
      swap(PlaybackQueue._originalOrder);
      const cyc = PlaybackQueue._cycle(); cyc.played = cyc.played || []; swap(cyc.played); PlaybackQueue._saveCycle();
      const walk = (v) => {
        if (Array.isArray(v)) {
          swap(v);
          v.forEach(x => { if (x && typeof x === 'object') walk(x); });
        } else if (v && typeof v === 'object') {
          Object.keys(v).forEach(k => {
            if (typeof v[k] === 'string' && v[k] === dropId) v[k] = keepId;
            else if (v[k] && typeof v[k] === 'object') walk(v[k]);
            if (k === dropId && !Object.prototype.hasOwnProperty.call(v, keepId)) { v[keepId] = v[k]; delete v[k]; }
            else if (k === dropId) delete v[k];
          });
        }
      };
      walk(state.features);
      const hist = AudioFeatures.history;
      hist._load();
      const seenIds = new Set();
      hist.items = hist.items.map(e => (e.id === dropId ? Object.assign({}, e, { id: keepId }) : e))
        .filter(e => { if (seenIds.has(e.id)) return false; seenIds.add(e.id); return true; });
      hist._save();
      this.infoRev++;
    },

    // A song was deleted from the phone: forget it everywhere the page keeps it (the library, the queue, the shuffle
    // round, likes, hand-picked playlists, history). If it was the song playing, the song that slides into its place
    // starts, or playback just ends when nothing is left.
    forget(id, wasCurrent) {
      const at = state.queue.indexOf(id);
      state.tracks = state.tracks.filter(t => t.id !== id);
      if (at !== -1) {
        state.queue.splice(at, 1);
        if (at < state.queueIndex) state.queueIndex--;
      }
      PlaybackQueue._originalOrder = PlaybackQueue._originalOrder.filter(x => x !== id);
      const cyc = PlaybackQueue._cycle();
      cyc.played = (cyc.played || []).filter(x => x !== id);
      PlaybackQueue._saveCycle();
      const purge = (v) => {
        if (Array.isArray(v)) {
          for (let i = v.length - 1; i >= 0; i--) {
            if (v[i] === id) v.splice(i, 1);
            else if (v[i] && typeof v[i] === 'object') purge(v[i]);
          }
        } else if (v && typeof v === 'object') {
          Object.keys(v).forEach(k => {
            if (k === id) delete v[k];
            else if (v[k] && typeof v[k] === 'object') purge(v[k]);
          });
        }
      };
      purge(state.features);
      const hist = AudioFeatures.history;
      hist._load();
      hist.items = hist.items.filter(e => e.id !== id);
      hist._save();
      this.infoRev++;
      if (wasCurrent) {
        state.currentTrackId = null;
        const next = at !== -1 ? state.queue[Math.min(at, state.queue.length - 1)] : null;
        if (next) { state.queueIndex = state.queue.indexOf(next); AudioEngine.play(next); }
        else state.queueIndex = -1;
      }
      Prefs.save();
      AudioUI.render();
    },

    // Shows a song's new info after an edit (from the native side): title, artist, album and the artist list.
    infoRev: 0,
    applyInfo(track, info) {
      this.infoRev++;
      ['title', 'artist', 'artists', 'album', 'titleFromTag', 'edited'].forEach(k => { if (info[k] !== undefined) track[k] = info[k]; });
      delete track._sk;                       // the search text is built again from the new info
    },

    /* ---- Playlist files (see SongLibrary.kt) --------------------------------
       The playlists as readable JSON files with ordered song references. Songs whose file is gone
       come back with `available: false` and stay listed. [] outside the Android app. */
    playlistFiles() {
      const b = window.AndroidBridge;
      if (!b || !b.listPlaylists) return [];
      // Read once per library state: the page asks for it for every playlist count and row, and each read makes the
      // phone open every playlist file. Only a scan (new tracks array) or a playlist change (_playlistsChanged,
      // playlistFilesChanged) makes it read again; editing a song's title or a like does not.
      const c = this._pf;
      if (c && c.tracks === state.tracks && !c.dirty) return c.list;
      let list = [];
      try {
        list = JSON.parse(b.listPlaylists() || '[]');
        if (!Array.isArray(list)) list = [];
      } catch (e) { list = []; }
      this._pf = { tracks: state.tracks, rev: this.infoRev, list: list, dirty: false };
      return list;
    },
    _pf: null,
    playlistFilesChanged() { if (this._pf) this._pf.dirty = true; },

    // The playlist FILE called `name` (never a hand-picked copy), or null: folder playlists have one too.
    playlistRecord(name) {
      const list = this.playlistFiles();
      for (let i = 0; i < list.length; i++) {
        const m = list[i];
        if (m && m.source !== 'curated' && m.name === name) return m;
      }
      return null;
    },

    /* ---- Songs moved into Moonlight/Songs ---------------------------------------------------------
       The page knows a song by its path (its id), so moving the file changes the id, and everything that
       stored the old path (liked songs, hand-picked playlists, history, play counts, ...) would lose it.
       After each scan, every stored path whose file is gone is pointed at the song's new place when that
       is certain: the same file name, ONE song in the whole library with that name, and it lies in
       Moonlight/Songs. Several songs with the same name, or a match outside Songs, leave the old entry
       alone (it simply stays unavailable) rather than guessing. Playlist FILES are relinked natively
       (SongLibrary.relinkAndBackfill) with the file size as well. */
    relinkMovedIds() {
      const AUDIO = /\.(mp3|m4a|aac|flac|ogg|opus|wav)$/i;
      if (!state.tracks.some(t => t.inSongs)) return;
      const known = new Set(state.tracks.map(t => t.id));
      const base = (str) => String(str).replace(/^.*\//, '').toLowerCase();
      const byName = {};
      state.tracks.forEach(t => { const k = base(t.id); (byName[k] = byName[k] || []).push(t); });
      const seen = {};
      const consider = (str) => {
        if (typeof str !== 'string' || str.charAt(0) !== '/' || !AUDIO.test(str) || known.has(str)) return str;
        if (Object.prototype.hasOwnProperty.call(seen, str)) return seen[str];
        const list = byName[base(str)] || [];
        seen[str] = list.length === 1 && list[0].inSongs ? list[0].id : str;
        return seen[str];
      };
      let changed = false;
      const walk = (v) => {
        if (Array.isArray(v)) {
          for (let i = 0; i < v.length; i++) {
            const x = v[i];
            if (typeof x === 'string') { const y = consider(x); if (y !== x) { v[i] = y; changed = true; } }
            else if (x && typeof x === 'object') walk(x);
          }
        } else if (v && typeof v === 'object') {
          Object.keys(v).forEach(k => {
            const x = v[k];
            if (typeof x === 'string') { const y = consider(x); if (y !== x) { v[k] = y; changed = true; } }
            else if (x && typeof x === 'object') walk(x);
            const nk = consider(k);                       // ids are also used as keys (play counts, ...)
            if (nk !== k && !Object.prototype.hasOwnProperty.call(v, nk)) { v[nk] = v[k]; delete v[k]; changed = true; }
          });
        }
      };
      walk(state.features);
      // The history keeps its own store (see the history feature).
      const hist = AudioFeatures.history;
      hist._load();
      hist.items.forEach(e => {
        const y = consider(e.id);
        if (y !== e.id) { e.id = y; e.ref = hist._refOf(y, this.getTrack(y)); changed = true; }
      });
      if (changed) { hist._save(); Prefs.save(); }
    },

    /* Copies each curated list (kept in the app's prefs) into its own playlist file, once. The prefs copy
       is left exactly as it is, so nothing is lost or changed; the native side never overwrites an existing
       file, which makes repeating this harmless. A song is stored by its ref (see below); one
       whose file is missing is stored too (shown as unavailable later). */
    migrateCuratedToFiles() {
      const b = window.AndroidBridge;
      if (!b || !b.savePlaylist) return;
      let done = [];
      try { done = JSON.parse(localStorage.getItem('moonlight_curatedFilesDone') || '[]'); } catch (e) { done = []; }
      if (!Array.isArray(done)) done = [];
      let changed = false;
      (state.features.customPlaylists ? state.features.customPlaylists.lists : []).forEach(p => {
        const key = String(p.id);
        if (done.indexOf(key) !== -1) return;
        const songs = [];
        (p.ids || []).forEach(id => {
          // A song is stored by its ref: "Songs/x.mp3" (Moonlight/Songs) or "Audio/Folder/x.mp3" (the old
          // Novel/Audio folder), the same form the native scan reports in `ref`.
          const sid = String(id);
          const t = this.getTrack(id);
          let ref = t && t.ref ? t.ref : '';
          if (!ref) {
            const a = /\/Moonlight\/Songs\/(.+)$/.exec(sid);
            const b = /\/Novel\/Audio\/(.+)$/.exec(sid);
            ref = a ? 'Songs/' + a[1] : b ? 'Audio/' + b[1] : '';
          }
          if (!ref) return;
          songs.push({ ref: ref, title: t ? t.title : ref.replace(/^.*\//, '').replace(/\.[^.]+$/, '') });
        });
        const manifest = { id: 'curated-' + key.replace(/[^0-9a-z]/gi, ''), name: p.name, source: 'curated',
          legacy: { curatedId: key }, songs: songs };
        let ok = false;
        try { ok = !!b.savePlaylist(JSON.stringify(manifest), false); } catch (e) { ok = false; }
        if (ok) { done.push(key); changed = true; }
      });
      if (changed) { try { localStorage.setItem('moonlight_curatedFilesDone', JSON.stringify(done)); } catch (e) { /* retried next scan */ } }
    },

    /* Track ids for whatever `state.activePlaylist` currently selects —
     * 'all' (everything) or a specific playlist name. This is the single
     * place that turns "which playlist is selected" into "which tracks
     * build the queue", so the queue, shuffle, repeat, and next/prev all
     * automatically operate within just that selection once
     * PlaybackQueue.buildFrom() is called with its result — nothing
     * downstream needs to know playlists exist. */
    currentSelectionIds() {
      const sel = state.activePlaylist;
      const virtual = AudioFeatures.selectionFor(sel);   // '@recent' / '@liked' / '@list:<id>'
      if (virtual) return virtual;
      if (!sel || sel === 'all') return state.tracks.map(t => t.id);
      return this.tracksInPlaylist(sel).map(t => t.id);
    },
  };

  /* =======================================================================
     3. PLAYBACK QUEUE
     =======================================================================
     Owns ordering. Deliberately kept independent of which engine is
     currently playing — the queue doesn't know or care whether the next
     track will be handed to LocalAudioEngine or NativeAudioEngine.
  ======================================================================= */

  const PlaybackQueue = {
    _originalOrder: [],

    buildFrom(trackIds) {
      this._originalOrder = trackIds.slice();
      this._pending = null;
      if (state.shuffle) {
        // Shuffle already on (restored preference, rescan, playlist switch): the rebuilt queue
        // must come out shuffled too, and must remember which songs this round already played.
        this._shuffleInto(trackIds, state.currentTrackId);
      } else {
        state.queue = trackIds.slice();
        state.queueIndex = trackIds.length ? 0 : -1;
      }
    },

    current() {
      return state.queue[state.queueIndex] || null;
    },

    // The order the song list shows. Shuffle changes only the order the songs PLAY in (state.queue): the
    // playlist itself keeps its own order, so with shuffle on the list is the unshuffled selection. The
    // order they play in is shown in the "Playing order" menu (playingOrder()).
    displayOrder() {
      return state.shuffle && this._originalOrder.length ? this._originalOrder : state.queue;
    },

    // The order the songs will really play in (and have played in, for a shuffle round): the queue.
    playingOrder() {
      return state.queue.slice();
    },

    // The user dragged songs in the "Playing order" menu. newIds must be the same songs as the queue, in the new order; the
    // song playing now keeps playing and queueIndex follows it. The playlist itself (its own order) is not touched.
    setQueueOrder(newIds) {
      if (!Array.isArray(newIds) || newIds.length !== state.queue.length) return false;
      const a = newIds.slice().sort();
      const b = state.queue.slice().sort();
      for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
      const cur = this.current();
      state.queue = newIds.slice();
      state.queueIndex = cur ? state.queue.indexOf(cur) : state.queueIndex;
      return true;
    },

    // "Add to Queue": the song plays right after the one that is playing now. Picking another playlist or a
    // rescan builds the queue from the playlist again, which drops it. False when it is the song playing now.
    addNext(id) {
      if (!MediaLibrary.getTrack(id)) return false;
      if (state.queue[state.queueIndex] === id) return false;
      const old = state.queue.indexOf(id);
      if (old !== -1) {
        state.queue.splice(old, 1);
        if (old < state.queueIndex) state.queueIndex--;
      }
      state.queue.splice(state.queueIndex + 1, 0, id);
      if (this._originalOrder.indexOf(id) === -1) this._originalOrder.push(id);   // turning shuffle off keeps it
      AudioUI.render();
      return true;
    },

    /* SHUFFLE = a "round". Every song of the selection is played once, in random order, before any
     * song is played again. The songs already played this round are remembered (and saved, so the
     * round survives closing the app): the queue is always
     *     [songs already played, in the order they were played] + [songs not yet played, shuffled]
     * so a new launch, a rescan or a playlist re-open never starts over with the same song, it carries
     * on with songs that have not come up yet. When every song has been played the round is over:
     * repeat "off" stops, repeat "all" starts a fresh random round (its first song is never the one
     * that just played). */
    _shuffleList(list) {                       // Fisher-Yates, in place (unbiased)
      for (let i = list.length - 1; i > 0; i--) {
        const j = Math.floor(Math.random() * (i + 1));
        const tmp = list[i]; list[i] = list[j]; list[j] = tmp;
      }
      return list;
    },

    // A fresh random order of `ids` whose first song is not `lastId` (when there is a choice).
    _newRound(ids, lastId) {
      const round = this._shuffleList(ids.slice());
      if (round.length > 1 && round[0] === lastId) {
        const k = 1 + Math.floor(Math.random() * (round.length - 1));
        const tmp = round[0]; round[0] = round[k]; round[k] = tmp;
      }
      return round;
    },

    // The round is kept in its own localStorage key (not in the audio prefs, which are mirrored to
    // settings.txt with a small size limit). Songs are stored as short hashes of their id.
    _cyc: null,
    _hash(id) {                                   // FNV-1a, 32 bit, base 36
      let h = 0x811c9dc5;
      for (let i = 0; i < id.length; i++) { h ^= id.charCodeAt(i); h = Math.imul(h, 0x01000193) >>> 0; }
      return h.toString(36);
    },
    _cycle() {
      if (!this._cyc) {
        let c = null;
        try { c = JSON.parse(localStorage.getItem('moonlight_shuffleRound') || 'null'); } catch (e) { c = null; }
        this._cyc = c && typeof c.key === 'string' && Array.isArray(c.played)
          ? { key: c.key, played: c.played.filter(x => typeof x === 'string') }
          : { key: 'all', played: [] };
      }
      const key = state.activePlaylist || 'all';
      if (this._cyc.key !== key) { this._cyc.key = key; this._cyc.played = []; }   // another playlist = another round
      return this._cyc;
    },
    _saveCycle() {
      try { localStorage.setItem('moonlight_shuffleRound', JSON.stringify(this._cyc)); } catch (e) { /* non-fatal */ }
    },

    // Builds state.queue for shuffle. currentId (optional) is the song that is loaded right now: it
    // counts as played and queueIndex points at it. Without it queueIndex points at the first song
    // not played yet, i.e. a fresh song.
    _shuffleInto(ids, currentId) {
      const cyc = this._cycle();
      const inSel = new Set(ids);
      const byHash = new Map();
      ids.forEach(id => byHash.set(this._hash(id), id));
      const seen = new Set();
      let played = [];
      cyc.played.forEach(h => { const id = byHash.get(h); if (id && !seen.has(id)) { seen.add(id); played.push(id); } });
      const cur = currentId && inSel.has(currentId) ? currentId : null;
      if (cur && !seen.has(cur)) { seen.add(cur); played.push(cur); }
      let rest = ids.filter(id => !seen.has(id));
      if (!rest.length && ids.length && !cur) {
        // The round is complete and nothing is loaded: begin a new one (its first song is not the last one played).
        const last = played[played.length - 1] || null;
        played = [];
        rest = this._newRound(ids, last);
      } else {
        this._shuffleList(rest);
      }
      cyc.played = played.map(id => this._hash(id));
      this._saveCycle();
      state.queue = played.concat(rest);
      state.queueIndex = !state.queue.length ? -1 : (cur ? played.indexOf(cur) : Math.min(played.length, state.queue.length - 1));
      this._pending = null;
    },

    // Called whenever a song starts (a feature module, below): it is now "played" for this round.
    noteStarted(id) {
      if (!state.shuffle || !id) return;
      const cyc = this._cycle();
      const h = this._hash(id);
      if (cyc.played.indexOf(h) === -1) { cyc.played.push(h); this._saveCycle(); }
    },

    // keepCurrent: the current song stays first in the shuffled queue (so turning shuffle on
    // mid-song doesn't move it). Pass false to start from a fresh random song instead.
    setShuffle(enabled, keepCurrent = true) {
      state.shuffle = enabled;
      this._pending = null;
      const currentId = keepCurrent ? (state.currentTrackId || null) : null;

      if (enabled) {
        this._shuffleInto(this._originalOrder, currentId);
      } else {
        state.queue = this._originalOrder.slice();
        state.queueIndex = currentId ? state.queue.indexOf(currentId) : (state.queue.length ? 0 : -1);
      }
      AudioUI.render();
    },

    // The shuffle button. Starts a brand-new shuffle of the songs now shown and plays it from its first song. The
    // old round is forgotten (nothing is pinned to the front or skipped), and the new shuffle never opens with the
    // song that was just playing when there is another to choose. Returns false when the list is empty.
    startNewShuffle() {
      const ids = MediaLibrary.currentSelectionIds();
      if (!ids.length) return false;
      const before = state.currentTrackId;
      state.shuffle = true;
      const cyc = this._cycle();
      cyc.played = [];
      this._saveCycle();
      state.currentTrackId = null;
      this.buildFrom(ids);
      if (state.queue.length > 1 && state.queue[0] === before) {
        const k = 1 + Math.floor(Math.random() * (state.queue.length - 1));
        const tmp = state.queue[0]; state.queue[0] = state.queue[k]; state.queue[k] = tmp;
      }
      state.queueIndex = 0;
      AudioEngine.play(state.queue[0]);
      return true;
    },

    cycleRepeat() {
      const order = ['off', 'all', 'one'];
      state.repeat = order[(order.indexOf(state.repeat) + 1) % order.length];
      AudioUI.render();
    },

    /* Returns the next track id, honouring repeat mode, or null at the
     * end of the queue. Kept pure (no side effects) so it can be unit
     * tested and so LocalAudioEngine can *preload* the next track
     * without committing to it. */
    peekNext() {
      if (state.repeat === 'one') return this.current();
      const nextIndex = state.queueIndex + 1;
      if (nextIndex < state.queue.length) return state.queue[nextIndex];
      if (state.repeat !== 'all' || !state.queue.length) return null;
      const pending = this._pendingRound();
      return pending ? pending[0] : (state.queue[0] || null);
    },

    // Shuffle + repeat all, at the end of the queue: the next round (same songs, new random order).
    // Worked out once and kept, so the preload (peekNext) and the real step (advance) agree.
    _pendingRound() {
      if (!state.shuffle || !state.queue.length) return null;
      if (!this._pending) this._pending = this._newRound(state.queue, state.queue[state.queue.length - 1]);
      return this._pending;
    },

    _adoptPending() {
      state.queue = this._pending;
      state.queueIndex = 0;
      this._pending = null;
      this._cycle().played = [];
      this._saveCycle();
    },

    advance() {
      if (state.repeat === 'one') return this.current();
      const nextIndex = state.queueIndex + 1;
      if (nextIndex < state.queue.length) {
        state.queueIndex = nextIndex;
      } else if (state.repeat === 'all' && state.queue.length) {
        if (this._pendingRound()) this._adoptPending();
        else state.queueIndex = 0;
      } else {
        return null;
      }
      return this.current();
    },

    previous() {
      // Standard behaviour: restart the track if more than ~3s in,
      // otherwise go to the actual previous track.
      if (state.positionSec > 3) return this.current();
      if (state.queueIndex > 0) {
        state.queueIndex -= 1;
      } else if (state.repeat === 'all' && state.queue.length) {
        state.queueIndex = state.queue.length - 1;
      }
      return this.current();
    },

    jumpTo(trackId) {
      // The crossfade steps into the next round before advance() runs.
      if (this._pending && state.queueIndex === state.queue.length - 1 && trackId === this._pending[0]) {
        this._adoptPending();
        return this.current();
      }
      const idx = state.queue.indexOf(trackId);
      if (idx !== -1) {
        // Picking a song that is still ahead: it moves up to "next" so the songs it jumps over
        // stay unplayed in this round instead of being left behind.
        if (state.shuffle && state.queueIndex >= 0 && idx > state.queueIndex + 1) {
          state.queue.splice(idx, 1);
          state.queue.splice(state.queueIndex + 1, 0, trackId);
          state.queueIndex += 1;
        } else {
          state.queueIndex = idx;
        }
      }
      return this.current();
    },
  };

  /* =======================================================================
     4. SHARED "TRACK FINISHED / FAILED" LOGIC
     =======================================================================
     Both engines report track-end and track-error the same way — this is
     one function each so the actual *behaviour* (repeat modes, the
     sleep-timer "stop at end of track" mode, auto-advance, resume-point
     cleanup, error messaging) can't quietly drift apart between the two
     engines over time. Each engine's onTrackEnded()/onError() is a thin
     wrapper that calls these with itself as `engine`.
  ======================================================================= */

  function handleTrackEnded(engine) {
    AudioFeatures.emit('trackEnd', MediaLibrary.getTrack(state.currentTrackId));
    if (state.sleepTimerMinutes === -1) {
      // "Stop at end of track" sleep mode — this was that track.
      AudioUI.setSleepTimer(0);
      engine.pause();
      return;
    }

    const next = PlaybackQueue.advance();
    if (next) {
      engine.play(next);
    } else {
      state.playing = false;
      AudioUI.render();
    }
  }

  function handleError(engine, detail) {
    // VLC's reliability is largely about degrading gracefully — one
    // unplayable/corrupt file should never stall the whole queue.
    const failedTrack = MediaLibrary.getTrack(state.currentTrackId);
    console.error('Audio playback error', detail, failedTrack && failedTrack.path);
    AudioUI.setNote('Couldn\u2019t play \u201c' + (failedTrack ? failedTrack.title : 'that track') + '\u201d, so it was skipped.');

    const next = PlaybackQueue.advance();
    if (next) {
      engine.play(next);
    } else {
      state.playing = false;
      AudioUI.render();
    }
  }

  /* Shared bookkeeping for a crossfade — see the Crossfade feature module in
   * section 7b. Both engines call this the moment a crossfade starts. From
   * then on the NEXT track is "the" current track as far as the app is
   * concerned (queue position, title, seek bar, history, replay-gain level),
   * while the engine keeps playing the tail of the old one underneath. The
   * engine-specific part is `startAudio(outGain, inGain)`: the linear levels
   * of the track fading out and the track fading in (each includes that
   * track's own replay gain). It runs BEFORE the 'trackStart' event so that
   * the gain refresh that event triggers already finds the crossfade live and
   * is redirected instead of making the level jump. */
  function switchForCrossfade(nextId, startAudio) {
    const next = MediaLibrary.getTrack(nextId);
    if (!next) return false;
    const prev = MediaLibrary.getTrack(state.currentTrackId);
    const outGain = gain();                    // the level of the track that is fading out
    AudioFeatures.emit('trackEnd', prev);
    state.currentTrackId = nextId;
    PlaybackQueue.jumpTo(nextId);
    state.durationSec = next.durationSec || 0;
    state.positionSec = 0;
    startAudio(outGain, gain());               // gain() now describes the incoming track
    AudioFeatures.emit('trackStart', next);
    AudioUI.render();
    return true;
  }

  // <audio>.volume throws if it is ever outside 0..1.
  function clamp01(v) { return v > 1 ? 1 : (v > 0 ? v : 0); }

  /* =======================================================================
     5. LOCAL AUDIO ENGINE (WebView <audio> element)
     =======================================================================
     IMPLEMENTATION: a plain HTML <audio> element, given the track's
     `webUrl` (https://appassets.androidplatform.net/audio/<path under
     Audio/>), which MainActivity.kt serves from Novel/Audio with Range
     support so seeking works. The page runs on that same https origin, so
     the WebView needs no file:// access at all. (`path`, the file:// URI, is still what the
     native engine and artwork lookups use.) mediaPlaybackRequiresUserGesture
     is false so programmatic play() calls aren't blocked.

     WHAT THIS GETS YOU: play/pause/seek/volume, shuffle/repeat, and auto-skip past a file that fails to
     decode.

     WHAT IT STILL DOESN'T GET YOU: reliable playback once the WebView is
     backgrounded (Android suspends it), lock-screen/notification
     controls, and true gapless transitions — that's what
     NativeAudioEngine below is for, and the app switches to it
     automatically once it's ready. This engine remains in place as the
     fallback for anywhere NativeAudioEngine can't run (outside the
     Android app) and as what plays audio in the brief window before the
     native side finishes connecting.
  ======================================================================= */

  const LocalAudioEngine = {
    _el: null,             // the HTMLAudioElement that is actually playing
    _el2: null,            // the spare element: takes over during a crossfade (the two swap roles each time)
    _xf: null,             // the crossfade in progress, or null (see beginCrossfade)
    _preloadEl: null,      // hidden element used to pre-buffer the next track
    _preloadedTrackId: null,
    _pendingSeek: null,    // seconds to apply once 'loadedmetadata' fires

    init() {
      this._el = new Audio();
      this._el2 = new Audio();
      [this._el, this._el2].forEach(el => {
        el.preload = 'auto';
        el.volume = el === this._el ? gain() : 0;
        this._wire(el);
      });

      this._preloadEl = new Audio();
      this._preloadEl.preload = 'auto';
      this._preloadEl.volume = 0; // never audible — it's only there to warm the cache
    },

    /* Event wiring for one of the two playback elements. The two swap roles
     * on every crossfade, so each handler first checks that its element is
     * the LIVE one (this._el) — the element that is just fading out must not
     * move the seek bar, report "ended", or flip the play button. */
    _wire(el) {
      const live = () => el === this._el;

      el.addEventListener('loadedmetadata', () => {
        if (!live()) return;
        // Only trust the tag-reported duration as a fallback; once the
        // file is actually loaded, the real duration is authoritative
        // (tags can be wrong or missing).
        if (el.duration && isFinite(el.duration)) {
          state.durationSec = el.duration;
        }
        if (this._pendingSeek !== null) {
          el.currentTime = this._pendingSeek;
          this._pendingSeek = null;
        }
        AudioUI.render();
      });

      // Fires ~4x/sec while playing. Re-rendering the whole panel that
      // often is wasteful, so this updates only the seek bar/time labels
      // directly; a full render() only happens on track/state changes.
      el.addEventListener('timeupdate', () => {
        if (!live()) return;
        state.positionSec = el.currentTime || 0;
        AudioUI.updateProgressOnly();
        this._applySleepFadeIfDue();
        AudioFeatures.emit('progress', { positionSec: state.positionSec, durationSec: state.durationSec });
      });

      el.addEventListener('ended', () => { if (live()) this.onTrackEnded(); });
      el.addEventListener('error', (e) => { if (live()) this.onError(e); });

      // Keep `state.playing` in sync with the element's own play/pause
      // events (not just our own play()/pause() calls) — e.g. Android
      // can pause an <audio> element for reasons outside our control.
      el.addEventListener('play', () => {
        if (!live()) return;
        state.playing = true;
        AudioUI.setNote(''); // a prior error/skip note is now superseded
        AudioUI.render();
      });
      el.addEventListener('pause', () => {
        if (!live()) return;
        state.playing = false;
        AudioUI.render();
      });
    },

    /* Load and play a track. Safe to call with no argument to
     * resume/start whatever is current. */
    play(trackId) {
      const id = trackId || state.currentTrackId || PlaybackQueue.current();
      if (!id) return;
      const track = MediaLibrary.getTrack(id);
      if (!track) return;

      MuteGuard.clear(); // playback started on purpose: forget any pause-on-mute
      const isAlreadyLoaded = id === state.currentTrackId && this._el.src;

      // Picking a different track (next/previous/queue tap) while a
      // crossfade is still running ends it on the spot.
      if (!isAlreadyLoaded) this._endCrossfade();

      if (!isAlreadyLoaded) {
        state.currentTrackId = id;
        PlaybackQueue.jumpTo(id);
        this._el.src = track.webUrl || track.path;
        state.durationSec = track.durationSec || 0;
        state.positionSec = 0;
        // Always starts from the beginning — no resume-from-last-position.
        this._pendingSeek = null;
        AudioFeatures.emit('trackStart', track);
      }

      this._applyVolume();

      // Set optimistically, then correct via events if needed — see the
      // 'play'/'pause' listeners above. Waiting for the element's own
      // event before updating the UI would leave the pause icon, queue
      // highlight, and disabled states stale for however long buffering
      // takes.
      state.playing = true;
      AudioUI.render();

      const playResult = this._el.play();
      // Autoplay-policy rejections are the single most common cause of
      // "the play button silently does nothing" bug reports — always
      // handle the promise, never fire-and-forget it.
      if (playResult && typeof playResult.catch === 'function') {
        playResult.catch(() => {
          state.playing = false;
          AudioUI.setNote('Playback was blocked. Tap Play again to start it.');
          AudioUI.render();
        });
      }

      this._preloadNext();
    },

    pause() {
      this._endCrossfade();          // silence the fading-out tail too
      this._el.pause();
      if (state.playing) {
        state.playing = false;
        AudioUI.render();
      }
    },

    toggle() {
      if (state.playing) this.pause();
      else this.play();
    },

    /* The one place the live element's level is set from gain(). While a
     * crossfade is running the ramp owns the element's volume, so this only
     * records the new target level for it to fade towards. */
    _applyVolume() {
      if (this._xf) { this._xf.inGain = gain(); return; }
      if (this._el) this._el.volume = clamp01(gain());
    },

    /* Seek to an absolute position in seconds. Setting .currentTime
     * before the element has metadata is silently ignored by the
     * platform, which is why naive seek implementations "sometimes
     * don't work" — readyState >= 1 (HAVE_METADATA) is required first;
     * otherwise the seek is queued and applied by the loadedmetadata
     * handler above. */
    seek(seconds) {
      if (!state.durationSec) return;
      this._endCrossfade();
      const clamped = Math.max(0, Math.min(state.durationSec, seconds));
      if (this._el.readyState >= 1) {
        this._el.currentTime = clamped;
      } else {
        this._pendingSeek = clamped;
      }
      state.positionSec = clamped;
      AudioUI.updateProgressOnly();
    },

    /* Playback speed (podcasts; songs always play at 1). */
    setSpeed(rate) {
      [this._el, this._el2].forEach((el) => { if (el) el.playbackRate = rate; });
    },

    setVolume(v) {
      state.volume = Math.max(0, Math.min(1, v));
      applySystemVolume(state.volume);
      MuteGuard.check();
      this._applyVolume();
      Prefs.save();
      AudioUI.render();
    },

    onTrackEnded() { handleTrackEnded(this); },
    onError(e) { handleError(this, e); },

    /* Warms the OS/WebView cache for whatever plays next, so that when
     * onTrackEnded() actually switches this._el.src to it, the bytes are
     * already local instead of being fetched from disk cold. */
    _preloadNext() {
      const nextId = PlaybackQueue.peekNext();
      if (!nextId || nextId === this._preloadedTrackId) return;
      const track = MediaLibrary.getTrack(nextId);
      if (!track) return;
      this._preloadEl.src = track.webUrl || track.path;
      this._preloadEl.load();
      this._preloadedTrackId = nextId;
    },

    /* Sleep timer: fades playback volume linearly to 0 over the final
     * ~20 seconds before the deadline, then pauses and restores volume
     * to the user's normal level for next time. Driven off a wall-clock
     * timestamp, not a countdown, so it stays correct across
     * backgrounding. Only relevant for the "N minutes" sleep mode —
     * "stop at end of track" is handled in handleTrackEnded(). */
    _applySleepFadeIfDue() {
      if (!state.sleepTimerDeadline || state.sleepTimerMinutes <= 0) return;
      const remainingMs = state.sleepTimerDeadline - Date.now();

      if (remainingMs <= 0) {
        this._endCrossfade();
        this._el.volume = clamp01(gain()); // restore for the next play()
        this.pause();
        AudioUI.setSleepTimer(0);
        return;
      }

      const FADE_WINDOW_MS = 20000;
      if (remainingMs <= FADE_WINDOW_MS && !this._xf) {
        this._el.volume = clamp01(gain() * (remainingMs / FADE_WINDOW_MS));
      }
    },

    /* -------------------------------------------------------------------
       Crossfade. Called once by the crossfade feature module when the
       playing track is inside the crossfade window (see section 7b).

       The spare <audio> element starts the next track at volume 0, the two
       swap roles (so `_el` is again "the element that is playing"), and a
       timer ramps them against each other on an equal-power curve —
       cos for the track going out, sin for the one coming in — which keeps
       the loudness steady through the overlap (a straight linear fade
       dips by about 3 dB in the middle). The ramp follows the wall clock,
       not the tick count, so a late timer can't stretch it.

       Returns false when it can't crossfade (nothing playing, a crossfade
       already running, or under 0.3 s of the old track left); the track
       then just ends and the next one starts the normal way.
       ------------------------------------------------------------------- */
    beginCrossfade(nextId, seconds) {
      if (this._xf || !state.playing || !this._el || !this._el.src) return false;
      const next = MediaLibrary.getTrack(nextId);
      if (!next || !(seconds > 0)) return false;
      const left = (this._el.duration || 0) - (this._el.currentTime || 0);
      const fadeMs = Math.min(seconds, left) * 1000;
      if (!(fadeMs >= 300)) return false;

      const outEl = this._el, inEl = this._el2;
      const started = switchForCrossfade(nextId, (outGain, inGain) => {
        inEl.src = next.webUrl || next.path;
        inEl.volume = 0;

        this._el = inEl;                 // from here on the new track is the live element
        this._el2 = outEl;
        this._pendingSeek = null;
        this._xf = { outEl, inEl, outGain, inGain, fadeMs, createdMs: Date.now(), startMs: null, timer: null };
        this._xf.timer = setInterval(() => this._xfTick(), 40);

        const r = inEl.play();
        if (r && typeof r.catch === 'function') {
          r.catch(() => {
            this._endCrossfade();
            state.playing = false;
            AudioUI.setNote('Playback was blocked. Tap Play again to start it.');
            AudioUI.render();
          });
        }
      });
      if (started) this._preloadNext();     // warm the track after the new one
      return started;
    },

    _xfTick() {
      const xf = this._xf;
      if (!xf) return;
      const now = Date.now();
      if (xf.startMs === null) {
        // Hold the old track at full level until the new one can really play
        // (normally a few ms for a local file), then start the clock.
        if (xf.inEl.readyState < 3 && now - xf.createdMs < 1500) return;
        xf.startMs = now;
        const left = ((xf.outEl.duration || 0) - (xf.outEl.currentTime || 0)) * 1000;
        xf.fadeMs = Math.min(xf.fadeMs, left);
        if (!(xf.fadeMs >= 50)) { this._endCrossfade(); return; }
      }
      const c = AudioFeatures.crossfade.curve((now - xf.startMs) / xf.fadeMs);
      xf.inEl.volume = clamp01(c.inn * xf.inGain);
      xf.outEl.volume = clamp01(c.out * xf.outGain);
      if (now - xf.startMs >= xf.fadeMs) this._endCrossfade();
    },

    /* Finishes (or abandons) the crossfade: the old element is stopped and
     * emptied, the live one snaps to its full level. Safe to call any time. */
    _endCrossfade() {
      const xf = this._xf;
      if (!xf) return;
      clearInterval(xf.timer);
      this._xf = null;
      try {
        xf.outEl.pause();
        xf.outEl.removeAttribute('src');
        xf.outEl.load();               // drops the file so it can be reused as the spare
        xf.outEl.volume = 0;
      } catch (e) { /* ignore */ }
      if (this._el) this._el.volume = clamp01(gain());
    },
  };

  /* =======================================================================
     6. NATIVE AUDIO ENGINE (ExoPlayer via the JS bridge)
     =======================================================================
     This object never touches audio hardware itself — every method is a
     thin call across the bridge to MainActivity.kt, which forwards to a
     MediaController connected to PlaybackService's MediaSession (real
     ExoPlayer, running in a foreground Service). The matching native
     callbacks (window.onNativeAudio*, wired at the bottom of this file)
     report state back the same way LocalAudioEngine's <audio> event
     listeners do — this object is deliberately shaped to mirror
     LocalAudioEngine method-for-method, which is what lets `AudioEngine`
     be reassigned between the two without anything else in this file
     caring which one is live.

     Queue ownership stays here in JS on purpose (see PlaybackQueue above)
     — the native side only ever holds ONE MediaItem at a time, the one
     JS just told it to load. That keeps shuffle/repeat logic in a single
     place instead of duplicated in Kotlin, at the cost of native-quality
     gapless transitions (a further step — see the note on
     PlaybackService.kt's QueueAwarePlayer for the equivalent tradeoff on
     the Next/Previous transport buttons, which DO need special handling
     precisely because native only ever sees one item).
  ======================================================================= */

  const NativeAudioEngine = {
    _pendingSeek: null,
    // Which track id the NATIVE side actually has loaded — deliberately
    // separate from state.currentTrackId, which may already equal the
    // id we're about to play (e.g. right after switching over from
    // LocalAudioEngine, which sets state.currentTrackId itself). Using
    // the shared field for this check would skip the load() call on
    // first use of this engine, leaving nothing loaded natively even
    // though state *looked* like playback had already started.
    _loadedTrackId: null,
    // When this page last asked the native player to load / crossfade to a song: for a moment after that the native
    // side still reports the OLD song, which must not be taken for "the player is on another song".
    _lastLoadAt: 0,
    _mismatch: 0,
    // Until this time, a "paused" report from native is ignored: right after
    // a crossfade starts the new player is briefly buffering, which reads as
    // "not playing" for a few tens of ms and would make the play button blink.
    _xfGraceUntil: 0,

    init() {
      // Nothing to set up locally — this engine has no DOM/media element
      // of its own. See window.onNativeAudioReady etc. at the bottom of
      // this file for where its half of the wiring lives.
    },

    _bridge() {
      return window.AndroidBridge || null;
    },

    play(trackId) {
      const bridge = this._bridge();
      if (!bridge) return;
      const id = trackId || state.currentTrackId || PlaybackQueue.current();
      if (!id) return;
      const track = MediaLibrary.getTrack(id);
      if (!track) return;

      MuteGuard.clear(); // playback started on purpose: forget any pause-on-mute
      const isAlreadyLoaded = id === this._loadedTrackId;
      state.currentTrackId = id;
      PlaybackQueue.jumpTo(id);

      // Optimistic UI update, same reasoning as LocalAudioEngine.play():
      // don't make the pause icon wait on a round trip through the
      // bridge and back before it can update. Note NOT cleared here —
      // see onStateChanged() below, which clears it only once native
      // confirms playback actually started; clearing it here would wipe
      // out a "couldn't play X, skipping" message before anyone reads
      // it, since handleError() calls play() on the very next line
      // after setting that note.
      state.playing = true;
      AudioUI.render();

      if (!isAlreadyLoaded) {
        state.durationSec = track.durationSec || 0;
        state.positionSec = 0;
        // A pending mid-playback handoff from LocalAudioEngine (see
        // _switchToNative()) is consumed here, once, then cleared —
        // this is the ONE case a track doesn't start at 0: continuing
        // the same play-through across an engine switch, not resuming a
        // track that was previously left partway through and revisited
        // later. Every other path (a fresh play() of any track,
        // including this same one next time) always starts at 0.
        this._pendingSeek = state.handoffPositionSec;
        state.handoffPositionSec = null;
        // The song remembered from the last launch carries on from where it was; any other song starts at 0.
        if (state.resumeSeek && state.resumeSeek.id === id && this._pendingSeek === null) this._pendingSeek = state.resumeSeek.sec;
        state.resumeSeek = null;
        // A podcast episode carries on from where it was left (podcasts.js saves the position while it plays).
        if (this._pendingSeek === null && track.podcast && track.resumeSec > 3) this._pendingSeek = track.resumeSec;
        this._lastLoadAt = Date.now();
        bridge.nativeAudioLoad(track.path, track.title || '', track.artist || '', track.album || '');
        this._loadedTrackId = id;
        AudioFeatures.emit('trackStart', track);
      }

      bridge.nativeAudioPlay();
      this._scheduleStateCheck();
    },

    // The UI flips to the pause icon optimistically (above). If the
    // native side never actually starts, or its state callback is lost,
    // that would leave the buttons showing the wrong state. A couple of
    // short follow-up checks ask the native player what it is really
    // doing; its answer arrives through onStateChanged() and corrects
    // the UI either way.
    _stateCheckTimers: [],
    _scheduleStateCheck() {
      this._stateCheckTimers.forEach(clearTimeout);
      const bridge = this._bridge();
      if (!bridge || !bridge.nativeAudioSyncState) return;
      this._stateCheckTimers = [1200, 3500].map(ms => setTimeout(() => {
        if (AudioEngine === NativeAudioEngine) bridge.nativeAudioSyncState();
      }, ms));
    },

    pause() {
      const bridge = this._bridge();
      if (bridge) bridge.nativeAudioPause();
      if (state.playing) {
        state.playing = false;
        AudioUI.render();
      }
    },

    toggle() {
      if (state.playing) this.pause();
      else this.play();
    },

    seek(seconds) {
      const bridge = this._bridge();
      if (!bridge || !state.durationSec) return;
      const clamped = Math.max(0, Math.min(state.durationSec, seconds));
      bridge.nativeAudioSeek(clamped);
      state.positionSec = clamped;
      AudioUI.updateProgressOnly();
    },

    setSpeed(rate) {
      const bridge = this._bridge();
      if (bridge && bridge.nativeAudioSetSpeed) bridge.nativeAudioSetSpeed(rate);
    },

    setVolume(v) {
      state.volume = Math.max(0, Math.min(1, v));
      applySystemVolume(state.volume);
      MuteGuard.check();
      const bridge = this._bridge();
      if (bridge) bridge.nativeAudioSetVolume(gain());
      Prefs.save();
      AudioUI.render();
    },

    // Called by window.onNativeAudioLoaded once the native side reaches
    // STATE_READY — this engine's equivalent of the <audio> element's
    // 'loadedmetadata' event.
    onLoaded(durationSec) {
      if (durationSec) state.durationSec = durationSec;
      if (this._pendingSeek !== null) {
        const bridge = this._bridge();
        if (bridge) bridge.nativeAudioSeek(this._pendingSeek);
        state.positionSec = this._pendingSeek;
        this._pendingSeek = null;
      }
      AudioUI.render();
    },

    // Called by window.onNativeAudioState({playing}) — corrects
    // state.playing for changes we didn't directly cause: the system
    // media notification's own pause button, a Bluetooth remote, or
    // audio focus lost to another app.
    onStateChanged(playing) {
      if (playing) AudioUI.setNote(''); // confirmed playback supersedes any prior error/skip note
      if (playing) MuteGuard.clear();   // started from the notification/headset: not ours to undo
      if (!playing && Date.now() < this._xfGraceUntil) return; // see _xfGraceUntil
      if (state.playing === playing) return;
      state.playing = playing;
      if (!playing) ResumePoint.flush();
      AudioUI.render();
    },

    // Called by window.onNativeAudioProgress(posSec, durSec), a couple
    // of times a second while playing.
    // True when the song the native player really has differs from the one this page shows, for two reports in a row
    // and not just after this page asked for a change. Then the page follows the player: what you hear is what is shown.
    _followNativeSong(path, positionSec, durationSec) {
      if (!path) return false;
      const cur = MediaLibrary.getTrack(state.currentTrackId);
      const now = Date.now();
      if (!cur || now < this._xfGraceUntil || now - this._lastLoadAt < 3000) { this._mismatch = 0; return false; }
      const norm = (p) => String(p || '').replace(/\\/g, '/').toLowerCase();
      if (norm(cur.path) === norm(path)) { this._mismatch = 0; return false; }
      if (++this._mismatch < 2) return false;
      this._mismatch = 0;
      const before = state.currentTrackId;
      MediaLibrary._syncActiveTrack({ path: path, playing: true, positionSec: positionSec, durationSec: durationSec });
      return state.currentTrackId !== before;
    },

    onProgress(positionSec, durationSec, path) {
      // Reports already on their way from the OLD track when a crossfade began
      // would drag the seek bar back to its end (and re-trigger a crossfade).
      if (Date.now() < this._xfGraceUntil) return;
      if (this._followNativeSong(path, positionSec, durationSec)) return;
      state.positionSec = positionSec;
      ResumePoint.tick();
      if (durationSec) state.durationSec = durationSec;
      AudioUI.updateProgressOnly();
      this._applySleepFadeIfDue();
      AudioFeatures.emit('progress', { positionSec: state.positionSec, durationSec: state.durationSec });
    },

    // Called by window.onNativeAudioSkipNext/Previous — the
    // notification's Next/Previous buttons arrive here, forwarded from
    // PlaybackService's QueueAwarePlayer (see PlaybackService.kt), NOT
    // through MainActivity's own MediaController. Same intent as the
    // in-app next/prev buttons, just a different origin.
    onSkipNext() {
      const next = PlaybackQueue.advance();
      if (next) this.play(next); else AudioUI.render();
    },
    onSkipPrevious() {
      const prev = PlaybackQueue.previous();
      if (prev) this.play(prev); else AudioUI.render();
    },

    /* Crossfade, native side. AndroidBridge.nativeAudioCrossfade() hands the
     * next file to PlaybackService, which starts it on a second ExoPlayer,
     * ramps the two against each other and makes the new one the session's
     * player (see NativeCrossfade.kt). The native call ALWAYS ends with the
     * next track playing: if it can't overlap (e.g. the old track has almost
     * no time left) it simply cuts over, so the app never ends up with its
     * state pointing at a track that isn't playing. Everything is timed
     * natively — nothing here relies on JS timers, which a backgrounded
     * WebView may pause.
     *
     * Returns false (and does nothing) when the installed native side
     * predates this method, so an older host just keeps the normal gap. */
    beginCrossfade(nextId, seconds) {
      const bridge = this._bridge();
      if (!bridge || typeof bridge.nativeAudioCrossfade !== 'function') return false;
      if (!state.playing) return false;
      const track = MediaLibrary.getTrack(nextId);
      if (!track) return false;
      return switchForCrossfade(nextId, (outGain, inGain) => {
        this._pendingSeek = null;
        state.handoffPositionSec = null;
        this._loadedTrackId = nextId;
        this._lastLoadAt = Date.now();
        this._xfGraceUntil = Date.now() + 1500;
        try {
          bridge.nativeAudioCrossfade(track.path, track.title || '', track.artist || '',
            track.album || '', seconds, outGain, inGain);
        } catch (e) {
          // The bridge call itself failed: fall back to an ordinary start of the next track.
          console.error('native crossfade failed', e);
          this._xfGraceUntil = 0;
          this._loadedTrackId = null;
          this.play(nextId);
          return;
        }
        this._scheduleStateCheck();
      });
    },

    onTrackEnded() {
      if (Date.now() < this._xfGraceUntil) return; // the old track's end, already handled by the crossfade
      handleTrackEnded(this);
    },
    onError(message) {
      // Force the next play() to reload the item rather than assume the
      // native side still has a usable one.
      this._loadedTrackId = null;
      handleError(this, message);
    },

    /* Same fade behaviour as LocalAudioEngine, applied by repeatedly
     * nudging the native volume down across the last ~20s instead of an
     * <audio> element's .volume. */
    _applySleepFadeIfDue() {
      if (!state.sleepTimerDeadline || state.sleepTimerMinutes <= 0) return;
      const remainingMs = state.sleepTimerDeadline - Date.now();
      const bridge = this._bridge();

      if (remainingMs <= 0) {
        if (bridge) bridge.nativeAudioSetVolume(gain()); // restore for next time
        this.pause();
        AudioUI.setSleepTimer(0);
        return;
      }

      const FADE_WINDOW_MS = 20000;
      if (remainingMs <= FADE_WINDOW_MS && bridge) {
        bridge.nativeAudioSetVolume(gain() * (remainingMs / FADE_WINDOW_MS));
      }
    },
  };

  // The engine everything else in this file actually talks to. Starts
  // local; NovelAudio._switchToNative() below repoints this at
  // NativeAudioEngine once the native side is ready. Because this is a
  // `let` at module scope, every arrow-function handler elsewhere that
  // reads `AudioEngine` picks up the reassignment automatically — they
  // look it up at call time, not at the time the handler was defined.
  let AudioEngine = LocalAudioEngine;

  /* =======================================================================
     7. PREFERENCES
     ======================================================================= */

  const Prefs = {
    load() {
      try {
        const saved = JSON.parse(localStorage.getItem(PREFS_KEY) || '{}');
        if (typeof saved.volume === 'number') state.volume = saved.volume;
        if (typeof saved.shuffle === 'boolean') state.shuffle = saved.shuffle;
        if (typeof saved.repeat === 'string') state.repeat = saved.repeat;
        if (typeof saved.activePlaylist === 'string') state.activePlaylist = saved.activePlaylist;
        if (typeof saved.lastTrackId === 'string') state.lastTrackId = saved.lastTrackId;
        AudioFeatures.restore(saved.features);
        AudioFeatures.history.migrate(saved.features ? saved.features.history : null);
      } catch (e) { /* corrupt prefs are not worth crashing over */ }
    },

    save() {
      try {
        localStorage.setItem(PREFS_KEY, JSON.stringify({
          volume: state.volume,
          shuffle: state.shuffle,
          repeat: state.repeat,
          activePlaylist: state.activePlaylist,
          // Kept even before anything has played this session, so opening the app and closing
          // it again never forgets the song.
          lastTrackId: state.currentTrackId || state.lastTrackId,
          features: AudioFeatures.serialize(),
        }));
      } catch (e) { /* storage full — non-fatal */ }
      // The liked / recent songs are also kept in text files (song-memory.js); it checks if they changed.
      try { if (window.SongMemory) window.SongMemory.changed(); } catch (e) { /* non-fatal */ }
    },
  };

  /* =======================================================================
     7b. AUDIO FEATURES FRAMEWORK
     =======================================================================
     One place for the optional audio features (see README → "Audio feature
     framework"). The core engines/queue stay feature-agnostic: they only
     announce what happened, and feature modules react.

     A MODULE is a plain object registered with AudioFeatures.register():

       {
         id: 'abRepeat',                 // unique; also the key in state.features
         label: 'A-B repeat',
         status: 'working' | 'logic-ready' | 'framework' | 'stub' | 'planned',
         defaults: { ... },              // initial per-feature state
         persistKeys: ['a', 'b'],        // optional: only these keys are saved
                                         //   (omit = save everything, [] = save nothing)
         // Any of these hooks, all optional, all wrapped in try/catch so a
         // broken feature can never stall playback:
         trackStart(track)  trackEnd(track)  progress({positionSec, durationSec})
         engineChanged(engine)  libraryChanged()
         outputGain(track)  -> linear multiplier (<= 1) folded into gain()
       }

     Per-feature state lives in state.features[id], is saved inside the
     existing audio prefs blob (so settings.txt mirrors it for free), and is
     restored through the same Prefs.load() path. Modules are also reachable
     as NovelAudio.features.<id> for the UI and for debugging.

     "status" is honest bookkeeping, not marketing:
       working      — behaviour and UI both exist
       logic-ready  — behaviour works through the JS API, no UI control yet
       framework    — plumbing exists; needs data or native support to do anything
       stub         — stores a value; nothing consumes it yet
       planned      — hook points exist; the behaviour itself isn't written
  ======================================================================= */

  const AudioFeatures = {
    _modules: {},
    _order: [],

    register(mod) {
      this._modules[mod.id] = mod;
      this._order.push(mod.id);
      this[mod.id] = mod;                      // NovelAudio.features.<id>
      state.features[mod.id] = JSON.parse(JSON.stringify(mod.defaults || {}));   // deep copy: arrays must not be shared with the defaults
      return mod;
    },

    // Per-feature state object (shared by reference with state.features).
    st(id) { return state.features[id]; },

    emit(name, payload) {
      for (const id of this._order) {
        const mod = this._modules[id];
        if (!mod || typeof mod[name] !== 'function') continue;
        try { mod[name](payload); } catch (e) { console.error('[audio feature ' + id + '] ' + name + ' failed', e); }
      }
      // A podcast episode that played to its end: the Podcasts page asks whether to delete it.
      if (name === 'trackEnd' && payload && payload.podcast && typeof window.onPodcastEpisodeEnded === 'function') {
        try { window.onPodcastEpisodeEnded(payload.path); } catch (e) { console.error('podcast end handler failed', e); }
      }
    },

    // Product of every module's outputGain(); always a finite number in (0, 1].
    outputGain() {
      let g = 1;
      let track;                                 // looked up lazily: gain() runs several times a second
      for (const id of this._order) {
        const mod = this._modules[id];
        if (!mod || typeof mod.outputGain !== 'function') continue;
        try {
          if (track === undefined) track = MediaLibrary.getTrack(state.currentTrackId);
          const v = mod.outputGain(track);
          if (typeof v === 'number' && isFinite(v) && v > 0) g *= Math.min(1, v);
        } catch (e) { /* a bad module must not silence playback */ }
      }
      return g;
    },

    // Re-apply the current output level to whichever engine is live — for
    // when a feature changes the gain without the user touching the slider.
    refreshGain() {
      try {
        if (AudioEngine === LocalAudioEngine) {
          LocalAudioEngine._applyVolume();
        } else {
          const b = window.AndroidBridge;
          if (b && b.nativeAudioSetVolume) b.nativeAudioSetVolume(gain());
          this.nativeEffects.pushBoost();
        }
      } catch (e) { console.error('refreshGain failed', e); }
    },

    // Called from Prefs.load(): merge saved values over the defaults, but
    // only keys the module declares and only if the type still matches, so
    // an old or hand-edited settings file can't inject junk.
    restore(saved) {
      if (!saved || typeof saved !== 'object') return;
      for (const id of this._order) {
        const mod = this._modules[id];
        const src = saved[id];
        if (!mod || !src || typeof src !== 'object') continue;
        const target = state.features[id];
        Object.keys(mod.defaults || {}).forEach(k => {
          if (!(k in src)) return;
          const want = mod.defaults[k];
          const ok = Array.isArray(want) ? Array.isArray(src[k])
                   : want === null ? true
                   : typeof src[k] === typeof want;
          if (ok) target[k] = src[k];
        });
      }
    },

    // Called from Prefs.save().
    serialize() {
      const out = {};
      for (const id of this._order) {
        const mod = this._modules[id];
        const st = state.features[id];
        const keys = mod.persistKeys || Object.keys(st);
        if (!keys.length) continue;
        out[id] = {};
        keys.forEach(k => { out[id][k] = st[k]; });
      }
      return out;
    },

    // Who is who and how finished — for the README, a future "about audio"
    // screen, or the console: NovelAudio.features.describe()
    describe() {
      return this._order.map(id => ({ id, label: this._modules[id].label, status: this._modules[id].status }));
    },

    /* Virtual playlists: state.activePlaylist may be '@recent', '@liked' or
     * '@list:<id>' as well as 'all' / a folder name. Returns the track ids
     * for such a name, or null when `name` isn't virtual. Ids that are no
     * longer in the library are dropped, so a deleted file never ends up
     * in a queue. */
    selectionFor(name) {
      if (typeof name !== 'string' || name.charAt(0) !== '@') return null;
      let ids = null;
      if (name === '@recent') ids = this.history.getIds();
      else if (name === '@liked') ids = this.likes.getIds();
      else if (name.indexOf('@list:') === 0) ids = this.customPlaylists.getIds(name.slice(6));
      else if (name.indexOf('@podcast:') === 0) return PodcastTracks.idsFor(name.slice(9));   // null until the page has registered them
      if (!ids) return null;
      const known = new Set(state.tracks.map(t => t.id));
      return ids.filter(id => known.has(id));
    },
  };

  /* ---- A-B repeat -------------------------------------------------------
     Loops the section between two points of the current track. Works on
     both engines through AudioEngine.seek(). The engine reports progress at
     ~4 Hz (local) / ~2 Hz (native); when B falls before the next report a timer
     makes the jump right at B (the seek itself still takes a few ms), so the
     overshoot is small, not up to half a second. A fully frame-accurate loop would
     need a native ClippingMediaSource. Cleared whenever a new track starts. UI: the A / B
     buttons under the seek bar. */
  AudioFeatures.register({
    id: 'abRepeat', label: 'A-B repeat', status: 'working',
    defaults: { a: null, b: null },
    persistKeys: [],
    trackStart() { const s = state.features.abRepeat; s.a = null; s.b = null; this._clearTimer(); },
    _timer: null,
    _clearTimer() { if (this._timer !== null) { clearTimeout(this._timer); this._timer = null; } },
    progress(p) {
      const s = state.features.abRepeat;
      this._clearTimer();
      if (s.a === null || s.b === null) return;
      if (p.positionSec >= s.b) { AudioEngine.seek(s.a); return; }
      // The progress reports come only every 0.25-0.5 s, so when B is about to be reached inside the next
      // report, a timer jumps back right at B instead of waiting for the report that is already too late.
      const left = s.b - p.positionSec;
      if (state.playing && left < 0.75) {
        this._timer = setTimeout(() => {
          this._timer = null;
          const f = state.features.abRepeat;
          if (f.a === null || f.b === null || !state.playing) return;
          if (Math.abs(state.positionSec - f.b) > 1.5) return;     // the user moved on in the meantime
          AudioEngine.seek(f.a);
        }, Math.max(0, left * 1000 - 40));
      }
    },
    setA() {
      const s = state.features.abRepeat;
      s.a = state.positionSec;
      if (s.b !== null && s.b <= s.a + 0.5) s.b = null;
      return s.a;
    },
    setB() {
      const s = state.features.abRepeat;
      if (s.a === null || state.positionSec < s.a + 0.5) return null; // B must come after A
      s.b = state.positionSec;
      return s.b;
    },
    clear() { const s = state.features.abRepeat; s.a = null; s.b = null; this._clearTimer(); },
    isActive() { const s = state.features.abRepeat; return s.a !== null && s.b !== null; },
    get() { const s = state.features.abRepeat; return { a: s.a, b: s.b }; },
  });

  /* ---- Replay gain (volume normalisation) -------------------------------
     Reads `replayGainTrackDb` / `replayGainAlbumDb` and the peaks
     `replayGainPeak` (track) / `replayGainAlbumPeak` off the track object.
     MainActivity.listAudioFiles() fills those in from the file's own tags
     (ReplayGainReader.kt: ID3 TXXX, APEv2, Vorbis comments, Opus R128, MP4
     free-form atoms). A track with no tag is left alone.
     Modes: 'off' | 'track' | 'album'. 'track' uses the track gain (falling
     back to the album gain if only that exists); 'album' uses the album gain
     (falling back to the track gain), which keeps an album's own dynamics.
     Cuts (negative dB) are applied in JS through gain(); boosts (positive dB)
     are passed to the native LoudnessEnhancer, since a WebView <audio>
     element can't exceed 1.0. With `preventClipping` on, the result is
     limited so the track's peak never goes past full scale. */
  const isNum = (v) => typeof v === 'number' && isFinite(v);
  AudioFeatures.register({
    id: 'replayGain', label: 'Volume normalisation (replay gain)', status: 'working',
    defaults: { mode: 'off', preventClipping: true },     // mode: 'off' | 'track' | 'album'
    _pick(track) {
      const s = state.features.replayGain;
      const t = track.replayGainTrackDb, a = track.replayGainAlbumDb;
      const wantAlbum = s.mode === 'album';
      const useAlbum = wantAlbum ? isNum(a) : !isNum(t) && isNum(a);
      const db = useAlbum ? a : (isNum(t) ? t : null);
      let peak = useAlbum ? track.replayGainAlbumPeak : track.replayGainPeak;
      if (!isNum(peak) || peak <= 0) peak = useAlbum ? track.replayGainPeak : track.replayGainAlbumPeak;
      return { db, peak: isNum(peak) && peak > 0 ? peak : null };
    },
    _db(track) {
      const s = state.features.replayGain;
      if (!track || s.mode === 'off') return 0;
      const pick = this._pick(track);
      if (pick.db === null) return 0;
      let db = pick.db;
      if (s.preventClipping && pick.peak !== null) {
        db = Math.min(db, -20 * Math.log10(pick.peak)); // never push the peak past full scale
      }
      return Math.max(-24, Math.min(12, db));
    },
    outputGain(track) { const db = this._db(track); return db < 0 ? Math.pow(10, db / 20) : 1; },
    boostDb(track) { const db = this._db(track); return db > 0 ? db : 0; },
    // For the UI: null = nothing to show (off / no track), otherwise
    // { tagged, db } where db is the adjustment actually being asked for.
    describe(track) {
      if (!track || state.features.replayGain.mode === 'off') return null;
      const pick = this._pick(track);
      return { tagged: pick.db !== null, db: this._db(track) };
    },
    trackStart() { AudioFeatures.refreshGain(); },
    setMode(mode) {
      if (mode !== 'off' && mode !== 'track' && mode !== 'album') return;
      state.features.replayGain.mode = mode;
      Prefs.save();
      AudioFeatures.refreshGain();
    },
  });

  /* ---- Crossfade ----------------------------------------------------------
     Overlaps the end of one track with the start of the next: the old one
     fades out while the new one fades in. 0 = off (the default); 1–12 s.
     UI: the Crossfade slider in the 🎧 panel.

     This module only decides WHEN. When `seconds` > 0 and the playing track
     is within that window of its end, it calls the live engine's
     beginCrossfade(nextTrackId, seconds); each engine does the audio:
       LocalAudioEngine   a second <audio> element + two timed volume ramps
       NativeAudioEngine  a second ExoPlayer in PlaybackService
                          (AndroidBridge.nativeAudioCrossfade, NativeCrossfade.kt)
     beginCrossfade returns true once it has taken over. If it returns false
     (cannot crossfade right now) the module asks again on the next
     progress tick, so a crossfade that was refused because the previous one
     was still running starts a moment later, and a track that never gets to
     crossfade just ends and the next one starts the normal way.

     The window is `seconds + LEAD`, because progress arrives only ~2 times a
     second (native); the engine shortens the fade to whatever really remains.
     Not used when: repeat-one is on, "stop at end of track" sleep mode is on,
     an A-B loop is set, a timed sleep ends inside the fade, or a track is
     too short — a track under 2× the setting crossfades over half its
     length instead. The fade curve is equal-power (see curve()). */
  AudioFeatures.register({
    id: 'crossfade', label: 'Crossfade', status: 'working',
    defaults: { seconds: 0 },
    LEAD: 0.5,
    _armedFor: null,           // track already handed to an engine that gave no answer: ask only once
    trackStart() { this._armedFor = null; },
    // Equal-power fade: for t = 0..1 (0 = start of the overlap) the outgoing
    // track is at `out` and the incoming at `inn`. out² + inn² = 1, so the
    // combined loudness stays flat; a linear fade would dip ~3 dB mid-way.
    curve(t) {
      const a = (t > 1 ? 1 : t > 0 ? t : 0) * Math.PI / 2;
      return { out: Math.cos(a), inn: Math.sin(a) };
    },
    progress(p) {
      const s = state.features.crossfade;
      if (!s.seconds || typeof AudioEngine.beginCrossfade !== 'function') return;
      if (this._armedFor === state.currentTrackId) return;
      if (!(p.durationSec > 0) || !state.playing) return;
      if (state.repeat === 'one' || state.sleepTimerMinutes === -1) return;
      if (AudioFeatures.abRepeat.isActive()) return;
      const sec = Math.min(s.seconds, p.durationSec / 2);
      const remaining = p.durationSec - p.positionSec;
      if (remaining <= 0 || remaining > sec + this.LEAD) return;
      // A timed sleep that would end (or start its own 20 s fade-out) inside the overlap.
      if (state.sleepTimerMinutes > 0 && state.sleepTimerDeadline &&
          state.sleepTimerDeadline - Date.now() < (sec + 20) * 1000) return;
      const next = PlaybackQueue.peekNext();
      if (!next) return;
      // Podcasts do not crossfade: they play at their own speed, and an episode just ends.
      const here = MediaLibrary.getTrack(state.currentTrackId);
      const there = MediaLibrary.getTrack(next);
      if ((here && here.podcast) || (there && there.podcast)) { this._armedFor = state.currentTrackId; return; }
      // On success the new track becomes current, so there is nothing to arm. An
      // explicit `false` means "not now" and is asked again on the next tick; any
      // other answer from an engine that did not switch tracks counts as handled.
      const cur = state.currentTrackId;
      const result = AudioEngine.beginCrossfade(next, sec);
      if (result !== false && state.currentTrackId === cur) this._armedFor = cur;
    },
    setSeconds(sec) {
      const v = Number(sec);
      if (!isFinite(v)) return;
      state.features.crossfade.seconds = Math.max(0, Math.min(12, Math.round(v)));
      Prefs.save();
    },
  });

  /* ---- Podcast playback speed --------------------------------------------
     A podcast episode plays at its channel's remembered speed; everything else at 1. Applied whenever a track starts. */
  AudioFeatures.register({
    id: 'podcastPlayback', label: 'Podcast playback', status: 'working',
    defaults: {},
    persistKeys: [],
    rate: 1,
    trackStart(track) { this.apply(track); },
    apply(track) {
      this.rate = track && track.podcast ? PodcastTracks.speedFor(track.podcastChannel) : 1;
      try { if (AudioEngine && AudioEngine.setSpeed) AudioEngine.setSpeed(this.rate); } catch (e) { console.error('setSpeed failed', e); }
      if (typeof updatePodcastControls === 'function') updatePodcastControls(track);
    },
  });

  /* ---- Recently played ----------------------------------------------------
     Newest-first list of track ids, capped. Recorded when a track starts.
     Selectable as the virtual playlist '@recent'. */
  AudioFeatures.register({
    id: 'history', label: 'Recently played', status: 'working',
    // NOT part of the audio prefs: those are mirrored to settings.txt, which has to stay small. The history
    // is its own bounded store, newest first, at most MAX entries of a few hundred bytes, in localStorage
    // under `moonlight_history`. recents.txt (song-memory.js) is its durable copy next to settings.txt.
    defaults: {},
    persistKeys: [],
    MAX: 100,
    KEY: 'moonlight_history',
    items: [],                    // [{ id, ref, t, title, artist }]: id = the song's path, ref = its canonical local identity
    _loaded: false,

    // The canonical local identity of a song: "Songs/x.mp3" (Moonlight/Songs) or "Audio/Folder/x.mp3"
    // (the old Novel/Audio folder). The scan reports it as `ref`; this works it out from the path otherwise.
    _refOf(id, track) {
      if (track && track.ref) return track.ref;
      const str = String(id);
      let m = /\/Moonlight\/Songs\/(.+)$/.exec(str);
      if (m) return 'Songs/' + m[1];
      m = /\/Novel\/Audio\/(.+)$/.exec(str);
      return m ? 'Audio/' + m[1] : '';
    },
    _load() {
      if (this._loaded) return;
      this._loaded = true;
      try {
        const d = JSON.parse(localStorage.getItem(this.KEY) || 'null');
        if (d && Array.isArray(d.items)) {
          this.items = d.items.filter(e => e && typeof e.id === 'string' && e.id).slice(0, this.MAX).map(e => ({
            id: e.id, ref: typeof e.ref === 'string' ? e.ref : '', t: +e.t || 0,
            title: typeof e.title === 'string' ? e.title.slice(0, 200) : '',
            artist: typeof e.artist === 'string' ? e.artist.slice(0, 200) : '',
          }));
        }
      } catch (e) { this.items = []; }
    },
    _save() { try { localStorage.setItem(this.KEY, JSON.stringify({ v: 1, items: this.items })); } catch (e) { /* storage full: non-fatal */ } },

    // Once: older versions kept the ids inside the audio prefs (and so inside settings.txt). Prefs.load()
    // hands that old list over here; it is only used when this store is still empty.
    migrate(old) {
      this._load();
      if (this.items.length || !old || !Array.isArray(old.ids)) return;
      this.items = old.ids.filter(x => typeof x === 'string' && x).slice(0, this.MAX)
        .map(id => ({ id: id, ref: this._refOf(id), t: 0, title: '', artist: '' }));
      this._save();
    },

    trackStart(track) {
      if (!track || track.podcast) return;          // podcasts are not songs: not in Recently played
      this._load();
      const ref = this._refOf(track.id, track);
      const entry = { id: track.id, ref: ref, t: Date.now(),
        title: String(track.title || '').slice(0, 200), artist: String(track.artist || '').slice(0, 200) };
      // One entry per song, newest first. The same song under another path (the folder was moved) is the same entry.
      this.items = [entry].concat(this.items.filter(e => e.id !== entry.id && !(ref && e.ref === ref))).slice(0, this.MAX);
      this._save();
      Prefs.save();       // lets song-memory.js notice the change and rewrite recents.txt
    },

    // The library record of an entry: by path, else by its canonical identity.
    _resolve(e) {
      let t = MediaLibrary.getTrack(e.id);
      if (!t && e.ref) t = state.tracks.find(x => x.ref === e.ref) || null;
      return t;
    },

    // Entries newest first, each with the current library record (`track`, null when the file is not in the
    // library any more) and `id` = that record's id. Entries that resolve to the same song appear once.
    getEntries(limit) {
      this._load();
      const seen = new Set();
      const out = [];
      for (const e of this.items) {
        const track = this._resolve(e);
        const id = track ? track.id : e.id;
        if (seen.has(id)) continue;
        seen.add(id);
        out.push({ id: id, ref: e.ref, t: e.t, title: e.title, artist: e.artist, track: track, available: !!track });
        if (limit && out.length >= limit) break;
      }
      return out;
    },
    getIds() { return this.getEntries().map(e => e.id); },
    setIds(ids) {
      this._load();
      this.items = ids.filter(x => typeof x === 'string' && x).slice(0, this.MAX)
        .map(id => ({ id: id, ref: this._refOf(id, MediaLibrary.getTrack(id)), t: 0, title: '', artist: '' }));
      this._save();
    },
    clear() { this.items = []; this._loaded = true; this._save(); Prefs.save(); },
  });

  /* ---- Shuffle round ---------------------------------------------------------
     Tells the queue that a song started, so it counts as played in the current shuffle round
     (see PlaybackQueue "SHUFFLE = a round"). Its data lives in PlaybackQueue._cyc, saved under its
     own localStorage key, not in the audio prefs. */
  AudioFeatures.register({
    id: 'shuffleRound', label: 'Shuffle round', status: 'working',
    defaults: {},
    persistKeys: [],
    trackStart(track) { if (track) PlaybackQueue.noteStarted(track.id); },
  });

  /* ---- App settings (the Settings menu) --------------------------------------
     The on/off choices in the Settings menu that are not playback tuning (crossfade and volume
     normalisation have their own modules above). Read and written through NovelAudio.getSetting /
     setSetting; settings-menu.js applies them to the page.
       btAutoStart  start playing on its own when the app opens with Bluetooth audio connected
       starPattern  randomized starfield pattern in the background
       animatedSky  the twinkling stars behind the screens (off = still stars, calmer, easier on battery)
       randomComets randomly spawning comets moving across the sky background
       coverTint    colour the screens from the current cover art
       removeDuplicates  after a scan, move copies of the same song (same title and artist, or the same source link) out of the library
       lightMode    clean light surfaces with dark text
       podcastsEnabled  the Podcast channels feature (Home shelf, background checks); off until switched on in Settings
       dockOrder    the order of the bottom bar (and of swiping between screens), view names joined by commas; '' = the default order */
  AudioFeatures.register({
    id: 'appSettings', label: 'App settings', status: 'working',
    defaults: { btAutoStart: true, starPattern: true, animatedSky: true, randomComets: true, coverTint: true, removeDuplicates: true, lightMode: false, backgroundDownloads: true, userName: '', dockOrder: '', podcastsEnabled: false },
  });

  /* ---- Duplicate song memory ----------------------------------------------------
     Remembers pairs of duplicate candidate files that the user chose to keep, so
     repeated scans ("Scan the sky") never re-prompt for acknowledged duplicates. */
  AudioFeatures.register({
    id: 'duplicates', label: 'Duplicate song memory', status: 'working',
    defaults: { ignoredPairs: [] },
    persistKeys: ['ignoredPairs'],
  });

  /* ---- Autoplay playlist blacklist ----------------------------------------------
     Playlists that the user excluded from starting automatically on connect. */
  AudioFeatures.register({
    id: 'autoplayBlacklist', label: 'Autoplay playlist blacklist', status: 'working',
    defaults: { keys: [] },
    persistKeys: ['keys'],
    isBlacklisted(key) {
      if (!key) return false;
      const clean = String(key).trim();
      const keys = (state.features.autoplayBlacklist && state.features.autoplayBlacklist.keys) || [];
      return keys.includes(clean);
    },
    toggle(key) {
      if (!key) return;
      const clean = String(key).trim();
      const keys = (state.features.autoplayBlacklist.keys = state.features.autoplayBlacklist.keys || []);
      const idx = keys.indexOf(clean);
      if (idx === -1) keys.push(clean);
      else keys.splice(idx, 1);
      Prefs.save();
    },
    getBlacklist() {
      return ((state.features.autoplayBlacklist && state.features.autoplayBlacklist.keys) || []).slice();
    }
  });

  /* ---- Remember where in the song you were -------------------------------------
     The last song is remembered by Prefs (lastTrackId). This remembers the position in it, written every few seconds
     while it plays and when it pauses, so reopening the app (also after Android closed it) carries on with that song
     from there instead of picking the next one in the queue. Kept apart from Prefs: it is written often, and cheap. */
  const RESUME_KEY = 'moonlight_resume';
  const ResumePoint = {
    _lastWrite: 0,
    write(id, sec) {
      try { localStorage.setItem(RESUME_KEY, JSON.stringify({ id: id, sec: Math.max(0, Math.floor(sec || 0)) })); } catch (e) { /* non-fatal */ }
    },
    read() {
      try {
        const o = JSON.parse(localStorage.getItem(RESUME_KEY) || 'null');
        return o && typeof o.id === 'string' && typeof o.sec === 'number' ? o : null;
      } catch (e) { return null; }
    },
    tick() {                                       // during playback: at most every 5 seconds
      const now = Date.now();
      if (!state.currentTrackId || now - this._lastWrite < 5000) return;
      this._lastWrite = now;
      this.write(state.currentTrackId, state.positionSec);
    },
    flush() {                                      // on pause
      if (!state.currentTrackId) return;
      this._lastWrite = Date.now();
      this.write(state.currentTrackId, state.positionSec);
    },
  };

  /* ---- Remember the last song ---------------------------------------------------
     Every time a track starts, the audio prefs are saved with it as `lastTrackId`
     (see Prefs.save), so the next launch can bring that song back. */
  AudioFeatures.register({
    id: 'lastTrack', label: 'Remember last song', status: 'working',
    defaults: {},
    persistKeys: [],
    trackStart(track) {
      Prefs.save();
      if (track && !track.podcast) ResumePoint.write(track.id, state.currentTrackId === track.id ? state.positionSec : 0);
    },
  });

  /* ---- Liked tracks ---------------------------------------------------------
     A set of track ids (stored as an array). Virtual playlist '@liked'.
     toggle() with no argument acts on the track that is playing. */
  AudioFeatures.register({
    id: 'likes', label: 'Liked tracks', status: 'working',
    defaults: { ids: [] },
    getIds() { return state.features.likes.ids.slice(); },
    isLiked(id) { return state.features.likes.ids.indexOf(id || state.currentTrackId) !== -1; },
    toggle(id) {
      const target = id || state.currentTrackId;
      if (!target) return false;
      const s = state.features.likes;
      const i = s.ids.indexOf(target);
      if (i === -1) s.ids.push(target); else s.ids.splice(i, 1);
      Prefs.save();
      return i === -1;               // true = now liked
    },
  });

  /* ---- Curated playlists --------------------------------------------------
     Hand-picked lists that don't depend on folders. Each is { id, name,
     ids[] }. Selectable as '@list:<id>'. Pure data + CRUD; the UI is the
     picker (select / delete) and the "add to playlist" button on the
     now-playing card. */
  AudioFeatures.register({
    id: 'customPlaylists', label: 'Curated playlists', status: 'working',
    defaults: { lists: [], nextId: 1 },
    list() { return state.features.customPlaylists.lists.map(p => ({ id: p.id, name: p.name, count: p.ids.length })); },
    info(id) { const p = this._find(id); return p ? { id: p.id, name: p.name, description: p.description || '', ids: p.ids.slice() } : null; },
    // Rename / description (kept short: the whole features block has an 8192-character limit).
    update(id, patch) {
      const p = this._find(id);
      if (!p) return false;
      if (typeof patch.name === 'string') p.name = patch.name;
      if (typeof patch.description === 'string') { if (patch.description) p.description = patch.description; else delete p.description; }
      Prefs.save(); return true;
    },
    // Writes a whole new order (the same ids, as the edit screen left them).
    setOrder(id, ids) {
      const p = this._find(id);
      if (!p || !Array.isArray(ids) || ids.length !== p.ids.length) return false;
      p.ids = ids.slice();
      Prefs.save(); return true;
    },
    // Swaps two songs of this list (the caller picks the shown neighbours).
    swap(id, a, b) {
      const p = this._find(id);
      if (!p) return false;
      const i = p.ids.indexOf(a), j = p.ids.indexOf(b);
      if (i < 0 || j < 0 || i === j) return false;
      const t = p.ids[i]; p.ids[i] = p.ids[j]; p.ids[j] = t;
      Prefs.save(); return true;
    },
    getIds(id) { const p = this._find(id); return p ? p.ids.slice() : null; },
    _find(id) { return state.features.customPlaylists.lists.find(p => String(p.id) === String(id)) || null; },
    create(name, ids) {
      const s = state.features.customPlaylists;
      const clean = String(name || '').trim().slice(0, 60);
      if (!clean) return null;
      const p = { id: s.nextId++, name: clean, ids: Array.isArray(ids) ? ids.slice() : [] };
      s.lists.push(p);
      Prefs.save();
      return p.id;
    },
    remove(id) {
      const s = state.features.customPlaylists, n = s.lists.length;
      s.lists = s.lists.filter(p => String(p.id) !== String(id));
      if (s.lists.length === n) return false;
      if (state.activePlaylist === '@list:' + id) state.activePlaylist = 'all';
      Prefs.save(); return true;
    },
    addTracks(id, trackIds) {
      const p = this._find(id);
      if (!p) return false;
      (trackIds || []).forEach(t => { if (p.ids.indexOf(t) === -1) p.ids.push(t); });
      Prefs.save(); return true;
    },
    removeTrack(id, trackId) {
      const p = this._find(id);
      if (!p) return false;
      p.ids = p.ids.filter(t => t !== trackId);
      Prefs.save(); return true;
    },
  });

  /* ---- Native loudness boost (replay gain) -------------------------------------
     The WebView engine can only turn a track down (volume <= 1); a quiet track
     is turned UP by Android's LoudnessEnhancer on ExoPlayer's audio session
     (see NativeAudioEffects.kt). This module pushes that boost to the native
     side when the native engine takes over and whenever a track starts. */
  AudioFeatures.register({
    id: 'nativeEffects', label: 'Native loudness boost', status: 'framework',
    defaults: {},
    persistKeys: [],
    pushBoost() {
      const b = window.AndroidBridge;
      if (!b || !b.nativeAudioSetBoostDb) return;
      const db = AudioFeatures.replayGain.boostDb(MediaLibrary.getTrack(state.currentTrackId));
      try { b.nativeAudioSetBoostDb(db); } catch (e) { /* ignore */ }
    },
    engineChanged(engine) { if (engine === NativeAudioEngine) this.pushBoost(); },
    trackStart() { if (AudioEngine === NativeAudioEngine) this.pushBoost(); },
  });

  /* =======================================================================
     8. UI
     =======================================================================
     Pure render: reads `state`, writes the DOM. Every handler dispatches
     an intent to the modules above (via the current `AudioEngine`) and
     lets the resulting render update the screen.
  ======================================================================= */

  const els = {};

  /* Cover art: the native side extracts embedded album art (or a
     cover/folder image next to the file) and returns it as a small
     data: URI; cached here per track so each is only fetched once. */
  const artCache = {};
  let queueRenderKey = null;
  let artShownFor = null;
  /* The extra row under the transport buttons, shown only while a podcast episode is the current track: skip back 15 s,
     the speed (tap to step through 0.75x to 2x; remembered for the channel), skip forward 30 s. */
  const PODCAST_SPEEDS = [0.75, 1, 1.25, 1.5, 1.75, 2];
  const speedLabel = (rate) => String(Math.round(rate * 100) / 100) + '\u00d7';
  function updatePodcastControls(track) {
    if (!els.podControls) return;
    const on = !!(track && track.podcast);
    els.podControls.hidden = !on;
    if (els.panel) els.panel.classList.toggle('podcast-art', on);
    if (on && els.podSpeed) els.podSpeed.textContent = speedLabel(PodcastTracks.speedFor(track.podcastChannel));
  }

  const currentPodcast = () => {
    const t = state.currentTrackId ? MediaLibrary.getTrack(state.currentTrackId) : null;
    return t && t.podcast ? t : null;
  };
  function podcastSkip(delta) {
    if (!currentPodcast()) return false;
    AudioEngine.seek(Math.max(0, state.positionSec + delta));
    return true;
  }
  // Sets (and remembers, per channel) the playback speed of the podcast that is playing; returns the speed, 0 if it is not one.
  function setPodcastSpeed(rate) {
    const track = currentPodcast();
    if (!track) return 0;
    const r = Math.max(0.5, Math.min(3, Number(rate) || 1));
    PodcastTracks.speeds.set(track.podcastChannel, r);
    AudioFeatures.podcastPlayback.apply(track);
    if (typeof window.onPodcastSpeedChanged === 'function') {
      try { window.onPodcastSpeedChanged(track.podcastChannel, r); } catch (e) { console.error('podcast speed handler failed', e); }
    }
    return r;
  }
  function cyclePodcastSpeed() {
    const track = currentPodcast();
    if (!track) return 0;
    const now = PodcastTracks.speedFor(track.podcastChannel);
    const at = PODCAST_SPEEDS.findIndex((r) => Math.abs(r - now) < 0.01);
    return setPodcastSpeed(PODCAST_SPEEDS[(at + 1) % PODCAST_SPEEDS.length]);
  }

  function updateArtwork(track) {
    if (!els.artwork) return;
    const id = track ? track.id : null;
    if (id === artShownFor) return;
    artShownFor = id;
    let uri = '';
    if (track) {
      if (artCache[id] === undefined) {
        const b = window.AndroidBridge;
        try { artCache[id] = (b && b.getArtwork) ? (b.getArtwork(track.path) || '') : ''; }
        catch (e) { artCache[id] = ''; }
      }
      uri = artCache[id];
    }
    els.artwork.innerHTML = uri
      ? '<img alt="" src="' + uri + '">'
      : '<svg class="ico"><use href="#i-moon-music"/></svg>';
    els.artwork.classList.toggle('has-art', !!uri);
  }

  function formatTime(seconds) {
    const s = Math.max(0, Math.floor(seconds || 0));
    const m = Math.floor(s / 60);
    return m + ':' + String(s % 60).padStart(2, '0');
  }

  // Keeps a range input's amber fill (--pct, see index.html) in sync
  // whenever its value is set from code rather than dragged by the user.
  function syncSliderFill(el) {
    if (!el) return;
    const min = parseFloat(el.min) || 0;
    const max = parseFloat(el.max) || 100;
    const val = parseFloat(el.value) || 0;
    const pct = max > min ? ((val - min) / (max - min)) * 100 : 0;
    el.style.setProperty('--pct', Math.max(0, Math.min(100, pct)) + '%');
  }

  // Human label for any playlist selection: 'all', a folder name, or a
  // virtual '@recent' / '@liked' / '@list:<id>'.
  function playlistLabel(name) {
    if (name === 'all') return 'All songs';
    if (name === '@recent') return 'Recently played';
    if (name === '@liked') return 'Liked';
    if (typeof name === 'string' && name.indexOf('@podcast:') === 0) return 'Podcast';
    if (typeof name === 'string' && name.indexOf('@list:') === 0) {
      const l = AudioFeatures.customPlaylists.list().find(x => String(x.id) === name.slice(6));
      return l ? l.name : 'Playlist';
    }
    return name;
  }

  const AudioUI = {
    cacheElements() {
      els.panel = document.getElementById('audio-panel');
      els.topBtn = document.getElementById('audio-toggle-top');
      els.sideBtn = document.getElementById('audio-toggle');
      els.scanBtn = document.getElementById('audio-scan-btn');
      els.artwork = document.getElementById('audio-artwork');
      els.npTitle = document.getElementById('audio-np-title');
      els.npArtist = document.getElementById('audio-np-artist');
      els.elapsed = document.getElementById('audio-elapsed');
      els.duration = document.getElementById('audio-duration');
      els.seek = document.getElementById('audio-seek');
      els.playBtn = document.getElementById('audio-play-btn');
      els.prevBtn = document.getElementById('audio-prev-btn');
      els.nextBtn = document.getElementById('audio-next-btn');
      els.shuffleBtn = document.getElementById('audio-shuffle-btn');
      els.repeatBtn = document.getElementById('audio-repeat-btn');
      els.podControls = document.getElementById('audio-podcast-controls');
      els.podBack = document.getElementById('audio-pod-back');
      els.podSpeed = document.getElementById('audio-pod-speed');
      els.podFwd = document.getElementById('audio-pod-fwd');
      els.volume = document.getElementById('audio-volume');
      els.volumeValue = document.getElementById('audio-volume-value');
      els.sleep = document.getElementById('audio-sleep');
      els.rgMode = document.getElementById('audio-rg-mode');
      els.rgValue = document.getElementById('audio-rg-value');
      els.xf = document.getElementById('audio-xf');
      els.xfValue = document.getElementById('audio-xf-value');
      els.queue = document.getElementById('audio-queue');
      els.order = document.getElementById('audio-order');
      els.orderBack = document.getElementById('audio-order-back');
      els.orderSub = document.getElementById('audio-order-sub');
      els.orderList = document.getElementById('audio-order-list');
      els.empty = document.getElementById('audio-empty');
      els.note = document.getElementById('audio-status-note');
      els.playlistRow = document.getElementById('audio-playlist-row');
      els.playlistBtn = document.getElementById('audio-playlist-btn');
      els.playlistBtnLabel = document.getElementById('audio-playlist-btn-label');
      els.playlistBtnCount = document.getElementById('audio-playlist-btn-count');
      els.likeBtn = document.getElementById('audio-like-btn');
      els.addtoBtn = document.getElementById('audio-addto-btn');
      els.addtoList = document.getElementById('audio-addto-list');
      els.abRow = document.getElementById('audio-ab-row');
      els.abA = document.getElementById('audio-ab-a');
      els.abB = document.getElementById('audio-ab-b');
      els.abClear = document.getElementById('audio-ab-clear');
      els.abReadout = document.getElementById('audio-ab-readout');
      els.newRow = document.getElementById('audio-newlist-row');
      els.newInput = document.getElementById('audio-newlist-input');
      els.newSave = document.getElementById('audio-newlist-save');
      els.playlistList = document.getElementById('audio-playlist-list');
    },

    bindEvents() {
      els.scanBtn.addEventListener('click', () => MediaLibrary.scan());

      // Expands/collapses the inline playlist list in place (see the
      // #audio-playlist-list CSS comment for why this replaced a
      // separate floating menu). Nothing here ever rebuilds the list's
      // own DOM as a result of a click on one of its items — that's
      // handled once, in renderPlaylistOptions(), on open only.
      // Swipe left/right on the playlist button to jump to the next or
      // previous playlist without opening the list. A swipe also swallows
      // the click that follows it so it doesn't toggle the list.
      let plSwipeX = 0, plSwipeY = 0, plSwiping = false, plSwiped = false;
      els.playlistBtn.addEventListener('pointerdown', (e) => {
        plSwipeX = e.clientX; plSwipeY = e.clientY; plSwiping = true; plSwiped = false;
      });
      els.playlistBtn.addEventListener('pointermove', (e) => {
        if (!plSwiping || plSwiped) return;
        const dx = e.clientX - plSwipeX, dy = e.clientY - plSwipeY;
        if (Math.abs(dx) > 36 && Math.abs(dx) > Math.abs(dy) * 1.5) {
          plSwiped = true;
          AudioUI.stepPlaylist(dx < 0 ? 1 : -1);
        }
      });
      ['pointerup', 'pointercancel', 'pointerleave'].forEach(ev =>
        els.playlistBtn.addEventListener(ev, () => { plSwiping = false; }));

      els.playlistBtn.addEventListener('click', () => {
        if (plSwiped) { plSwiped = false; return; }
        if (els.playlistBtn.getAttribute('aria-expanded') === 'true') AudioUI.closePlaylistList();
        else AudioUI.openPlaylistList();
      });

      els.playBtn.addEventListener('click', () => AudioEngine.toggle());

      els.nextBtn.addEventListener('click', () => {
        const next = PlaybackQueue.advance();
        if (next) AudioEngine.play(next);
        else AudioUI.render();
      });

      els.prevBtn.addEventListener('click', () => {
        const prev = PlaybackQueue.previous();
        if (prev) AudioEngine.play(prev);
        else AudioUI.render();
      });

      // ── Media player shuffle button (audio-shuffle-btn) ──────────────────
      // TAP when shuffle is ON  → turn shuffle OFF and resume in playlist order from the current song.
      // TAP when shuffle is OFF → start a brand-new shuffle of the current selection.
      // (The old hold-to-turn-off is replaced by the simpler tap-to-toggle.)
      els.shuffleBtn.addEventListener('click', () => {
        if (state.shuffle) {
          PlaybackQueue.setShuffle(false);
          Prefs.save();
          AudioUI.render();
          if (window.SongMenu && window.SongMenu.toast) window.SongMenu.toast('Shuffle off');
        } else {
          if (PlaybackQueue.startNewShuffle()) {
            Prefs.save();
            if (window.SongMenu && window.SongMenu.toast) window.SongMenu.toast('New shuffle');
          }
        }
      });

      // ── Playlist-view shuffle button (sp-album-shuffle) ──────────────────
      // Tapping this picks a random song from the current playlist that has not been
      // played recently (uses the shuffle-round played list to exclude recent plays),
      // then plays it immediately. If every song has been played recently, the whole
      // recently-played list is cleared and a fresh random pick is made.
      const spAlbumShuffle = document.getElementById('sp-album-shuffle');
      if (spAlbumShuffle && spAlbumShuffle.addEventListener) {
        spAlbumShuffle.addEventListener('click', () => {
          const ids = MediaLibrary.currentSelectionIds();
          if (!ids.length) return;

          // Build the set of recently-played hashes from the cycle store.
          const cyc = PlaybackQueue._cycle();
          const playedSet = new Set(cyc.played || []);

          // Filter out recently-played songs; if all have been played, start fresh.
          let candidates = ids.filter(id => !playedSet.has(PlaybackQueue._hash(id)));
          if (!candidates.length) {
            // All songs played — clear the cycle so the round restarts.
            cyc.played = [];
            PlaybackQueue._saveCycle();
            candidates = ids.slice();
          }

          // Also exclude the song currently playing so we always move to something different.
          const current = state.currentTrackId;
          const others = candidates.filter(id => id !== current);
          const pool = others.length ? others : candidates;

          // Pick at random and play.
          const pick = pool[Math.floor(Math.random() * pool.length)];
          if (pick) {
            AudioEngine.play(pick);
            if (window.SongMenu && window.SongMenu.toast) window.SongMenu.toast('Random pick');
          }
        });
      }

      els.repeatBtn.addEventListener('click', () => {
        PlaybackQueue.cycleRepeat();
        Prefs.save();
      });

      if (els.podBack) els.podBack.addEventListener('click', () => podcastSkip(-15));
      if (els.podFwd) els.podFwd.addEventListener('click', () => podcastSkip(30));
      if (els.podSpeed) els.podSpeed.addEventListener('click', cyclePodcastSpeed);

      els.volume.addEventListener('input', () => {
        AudioEngine.setVolume(parseInt(els.volume.value, 10) / 100);
        syncSliderFill(els.volume);
      });

      if (els.rgMode) {
        els.rgMode.addEventListener('change', () => {
          AudioFeatures.replayGain.setMode(els.rgMode.value);
          AudioUI.render();
        });
      }

      if (els.xf) {
        els.xf.addEventListener('input', () => {
          AudioFeatures.crossfade.setSeconds(parseInt(els.xf.value, 10));
          syncSliderFill(els.xf);
          els.xfValue.textContent = AudioUI.crossfadeLabel();
        });
      }

      els.sleep.addEventListener('change', () => {
        AudioUI.setSleepTimer(parseInt(els.sleep.value, 10));
      });

      els.seek.addEventListener('input', () => {
        syncSliderFill(els.seek);
        if (!state.durationSec) return;
        AudioEngine.seek((parseInt(els.seek.value, 10) / 1000) * state.durationSec);
      });

      // Like / add to playlist (now-playing card).
      if (els.likeBtn) {
        els.likeBtn.addEventListener('click', () => {
          if (!state.currentTrackId) return;
          AudioFeatures.likes.toggle();
          AudioUI.render();
          if (navigator.vibrate) navigator.vibrate(8);
        });
      }
      if (els.addtoBtn) {
        els.addtoBtn.addEventListener('click', () => {
          if (!state.currentTrackId) return;
          if (!els.addtoList.classList.contains('hidden')) AudioUI.closeAddTo();
          else AudioUI.openAddTo();
        });
      }

      // A-B repeat.
      if (els.abA) {
        els.abA.addEventListener('click', () => {
          if (!state.currentTrackId) return;
          AudioFeatures.abRepeat.setA();
          AudioUI.render();
        });
        els.abB.addEventListener('click', () => {
          if (!state.currentTrackId) return;
          if (AudioFeatures.abRepeat.setB() === null) {
            AudioUI.setNote('Set A first, then tap B further along in the track.');
          } else {
            AudioUI.setNote('');
          }
          AudioUI.render();
        });
        els.abClear.addEventListener('click', () => {
          AudioFeatures.abRepeat.clear();
          AudioUI.setNote('');
          AudioUI.render();
        });
      }

      // New playlist name entry.
      if (els.newSave) {
        els.newSave.addEventListener('click', () => AudioUI._createList());
        els.newInput.addEventListener('keydown', (e) => {
          if (e.key === 'Enter') { e.preventDefault(); AudioUI._createList(); }
        });
      }

      els.queue.addEventListener('click', (e) => {
        const li = e.target.closest('li[data-track-id]');
        if (!li) return;
        const next = PlaybackQueue.jumpTo(li.dataset.trackId);
        if (next) AudioEngine.play(next);
      });

      // "Current playback order" screen: the back arrow closes it, a row plays that song, scrolling loads more rows.
      if (els.orderBack && els.orderBack.addEventListener) els.orderBack.addEventListener('click', () => AudioUI.closeOrder());
      if (els.orderList && els.orderList.addEventListener) {
        els.orderList.addEventListener('click', (e) => {
          if (e.target.closest && e.target.closest('.pe-grip')) return;       // the handle only drags
          const row = e.target.closest && e.target.closest('[data-order-id]');
          if (!row) return;
          const next = PlaybackQueue.jumpTo(row.getAttribute('data-order-id'));
          if (next) AudioEngine.play(next);
        });
        els.orderList.addEventListener('pointerdown', (e) => {
          const grip = e.target.closest && e.target.closest('.pe-grip');
          const row = grip && grip.closest('.po-row');
          if (row) AudioUI._startOrderDrag(row, e, grip);
        });
        els.orderList.addEventListener('scroll', () => {
          if (els.orderList.scrollTop + els.orderList.clientHeight >= els.orderList.scrollHeight - 400) AudioUI._drawMoreOrder();
        });
      }

      // Duplicate confirmation dialog wiring
      const dupeLayer = document.getElementById('dupe-dialog-layer');
      const dupeKeep = document.getElementById('dupe-btn-keep');
      const dupeMove = document.getElementById('dupe-btn-move');
      const dupeKeepAll = document.getElementById('dupe-btn-keep-all');
      const dupeMoveAll = document.getElementById('dupe-btn-move-all');

      if (dupeKeep) dupeKeep.addEventListener('click', () => MediaLibrary._handleDuplicateChoice(false, false));
      if (dupeMove) dupeMove.addEventListener('click', () => MediaLibrary._handleDuplicateChoice(true, false));
      if (dupeKeepAll) dupeKeepAll.addEventListener('click', () => MediaLibrary.ignoreRemainingDuplicates());
      if (dupeMoveAll) dupeMoveAll.addEventListener('click', () => MediaLibrary._handleDuplicateChoice(false, true));

      if (dupeLayer) {
        dupeLayer.addEventListener('click', (e) => {
          if (e.target === dupeLayer) MediaLibrary.dismissDuplicateDialog();
        });
      }

      // Autoplay blacklist dialog wiring
      const blLayer = document.getElementById('blacklist-dialog-layer');
      const blClose = document.getElementById('blacklist-dialog-close');
      const blDone = document.getElementById('blacklist-dialog-done');
      if (blClose) blClose.addEventListener('click', () => AudioUI.closeBlacklistDialog());
      if (blDone) blDone.addEventListener('click', () => AudioUI.closeBlacklistDialog());
      if (blLayer) {
        blLayer.addEventListener('click', (e) => {
          if (e.target === blLayer) AudioUI.closeBlacklistDialog();
        });
      }
      AudioUI.updateBlacklistStatus();

      AudioUI.renderPlaylistOptions();
    },

    /* Populates the playlist <select> from the current library, and
     * shows/hides the whole row — a library with no playlist subfolders
     * shouldn't show a picker with nothing to pick between. Rebuilt in
     * full each time (unlike the EQ sliders) since a <select> isn't
     * mid-drag state a rebuild could disrupt. */
    // Applies a playlist selection: rebuilds the queue from it, keeping
    // whatever's currently playing at its place in the new queue if it's
    // still in it (switching to a playlist that still contains what's
    // playing shouldn't interrupt it). Called from the playlist list
    // item's own click handler (see renderPlaylistOptions() below) —
    // critically, this must NOT rebuild #audio-playlist-list's DOM
    // (e.g. via innerHTML = '' or removing/re-adding <li> elements)
    // synchronously here, since that was the root cause of the
    // "selecting a playlist closes the whole panel" bug: destroying the
    // very <li> that's still mid-click detaches it from the document
    // before the click finishes bubbling, so document-level listeners
    // (closeOnOutsideClick in reader.js) see a target no longer inside
    // #audio-panel and close the panel as if the tap had landed outside
    // it entirely. Updating classes/text on the existing, still-attached
    // <li> elements (in _updatePlaylistSelectionUI below) avoids that
    // failure mode completely.
    selectPlaylist(name) {
      state.activePlaylist = name;
      Prefs.save();
      const currentId = state.currentTrackId;
      const ids = MediaLibrary.currentSelectionIds();
      PlaybackQueue.buildFrom(ids);
      if (currentId && ids.includes(currentId)) PlaybackQueue.jumpTo(currentId);
      AudioUI._updatePlaylistSelectionUI();
      AudioUI.render();
    },

    // Updates the playlist button's label and the list's active-row
    // highlight to match state.activePlaylist, WITHOUT touching the
    // list's DOM structure (no innerHTML, no add/removeChild) — safe to
    // call from inside a list item's own click handler. See the comment
    // on selectPlaylist() above for why that distinction matters.
    _updatePlaylistSelectionUI() {
      if (!els.playlistBtn) return;
      els.playlistBtnLabel.textContent = playlistLabel(state.activePlaylist);
      if (els.playlistBtnCount) {
        const n = MediaLibrary.currentSelectionIds().length;
        els.playlistBtnCount.textContent = n > 0 ? String(n) : '';
      }
      if (els.playlistList) {
        els.playlistList.querySelectorAll('li').forEach(li => {
          li.classList.toggle('active', li.dataset.playlistName === state.activePlaylist);
        });
      }
    },

    // Opens the playlist list with a staggered entrance. Rebuilds the rows
    // (safe: this runs from the button's click, never from a row's own
    // click) and parks the sliding highlight on the active row.
    openPlaylistList() {
      if (!els.playlistList) return;
      clearTimeout(AudioUI._plCloseT);
      AudioUI.renderPlaylistOptions();
      els.playlistList.classList.remove('hidden', 'closing');
      void els.playlistList.offsetHeight;
      els.playlistList.classList.add('open');
      els.playlistBtn.setAttribute('aria-expanded', 'true');
      AudioUI._movePlaylistIndicator(false);
      const active = els.playlistList.querySelector('li.active');
      if (active) els.playlistList.scrollTop = Math.max(0, active.offsetTop - 48);
    },

    // Fades the list out, then hides it.
    closePlaylistList() {
      if (!els.playlistList || els.playlistBtn.getAttribute('aria-expanded') !== 'true') return;
      els.playlistBtn.setAttribute('aria-expanded', 'false');
      els.playlistList.classList.remove('open');
      els.playlistList.classList.add('closing');
      clearTimeout(AudioUI._plCloseT);
      AudioUI._plCloseT = setTimeout(() => {
        els.playlistList.classList.add('hidden');
        els.playlistList.classList.remove('closing');
      }, 190);
    },

    // Slides the highlight pill (a CSS ::before on the list) to the active
    // row. animate=false snaps it there (used when the list opens).
    _movePlaylistIndicator(animate) {
      const list = els.playlistList;
      if (!list || list.classList.contains('hidden')) return;
      const li = list.querySelector('li.active');
      if (!li) { list.style.setProperty('--ind-o', '0'); return; }
      if (!animate) list.classList.add('no-ind-anim');
      list.style.setProperty('--ind-y', li.offsetTop + 'px');
      list.style.setProperty('--ind-h', li.offsetHeight + 'px');
      list.style.setProperty('--ind-o', '1');
      if (!animate) { void list.offsetHeight; list.classList.remove('no-ind-anim'); }
    },

    // Swipe on the playlist button: dir = +1 next, -1 previous. At either
    // end the button just gives a small nudge.
    stepPlaylist(dir) {
      const names = AudioUI._playlistNames();
      let i = names.indexOf(state.activePlaylist);
      if (i < 0) i = 0;
      const next = i + dir;
      const btn = els.playlistBtn;
      if (next < 0 || next >= names.length) {
        btn.classList.remove('pl-nudge-l', 'pl-nudge-r');
        void btn.offsetWidth;
        btn.classList.add(dir > 0 ? 'pl-nudge-l' : 'pl-nudge-r');
        return;
      }
      AudioUI.selectPlaylist(names[next]);
      AudioUI._movePlaylistIndicator(true);
      if (navigator.vibrate) navigator.vibrate(6);
      const lab = els.playlistBtnLabel;
      lab.classList.remove('pl-slide-next', 'pl-slide-prev');
      void lab.offsetWidth;
      lab.classList.add(dir > 0 ? 'pl-slide-next' : 'pl-slide-prev');
    },

    // Rebuilds the playlist list's DOM from scratch — only ever called
    // when the list is being opened (see the click handler in
    // bindEvents()), never as a side effect of selecting an item, so
    // there's no click still bubbling through a node this is about to
    // remove.
    // Every selectable playlist, in picker order: All songs, folder
    // playlists, then the virtual ones (recently played, liked, curated).
    _playlistNames() {
      const out = ['all', ...MediaLibrary.getPlaylists(), '@recent', '@liked'];
      AudioFeatures.customPlaylists.list().forEach(p => out.push('@list:' + p.id));
      return out;
    },

    _playlistCount(name) {
      if (name === 'all') return state.tracks.length;
      const v = AudioFeatures.selectionFor(name);
      return v ? v.length : MediaLibrary.tracksInPlaylist(name).length;
    },

    renderPlaylistOptions() {
      if (!els.playlistBtn) return;

      const folders = MediaLibrary.getPlaylists();

      // If the previously-active playlist no longer exists (folder
      // renamed/removed, curated list deleted), fall back to "All songs"
      // rather than silently showing an empty queue. Skipped before the
      // first scan of a session (state.tracks still empty) — we don't know
      // yet whether a restored preference is valid, and guessing "invalid"
      // would overwrite it with 'all' before the library had loaded.
      if (state.tracks.length > 0) {
        const a = state.activePlaylist;
        const stillValid = a === 'all' || folders.includes(a) || AudioFeatures.selectionFor(a) !== null;
        if (!stillValid) state.activePlaylist = 'all';
      }

      const names = AudioUI._playlistNames();
      const currentTrack = state.tracks.find(t => t.id === state.currentTrackId) || null;

      els.playlistList.innerHTML = '';
      names.forEach((name, i) => {
        const virtual = name.charAt(0) === '@';
        const li = document.createElement('li');
        li.dataset.playlistName = name;
        li.style.setProperty('--i', String(i));
        if (virtual) li.classList.add('pl-virtual');
        if (name === '@recent') li.classList.add('pl-first-virtual');

        const label = document.createElement('span');
        label.className = 'pl-name';
        label.textContent = playlistLabel(name);
        li.appendChild(label);

        // Track count pill.
        const n = AudioUI._playlistCount(name);
        if (n > 0) {
          const count = document.createElement('span');
          count.className = 'pl-count';
          count.textContent = String(n);
          li.appendChild(count);
        }

        // Little equalizer on the playlist the current track belongs to
        // (it dances while audio is playing — see the CSS). Folder lists
        // and "All songs" only.
        if (!virtual && currentTrack && (name === 'all' || currentTrack.playlist === name)) {
          const eq = document.createElement('span');
          eq.className = 'pl-eq';
          eq.setAttribute('aria-hidden', 'true');
          eq.innerHTML = '<i></i><i></i><i></i>';
          li.appendChild(eq);
        }

        // Curated lists can be deleted (tap once to arm, again to confirm).
        if (name.indexOf('@list:') === 0) {
          const listId = name.slice(6);
          const del = document.createElement('button');
          del.type = 'button';
          del.className = 'pl-del';
          del.setAttribute('aria-label', 'Delete playlist');
          del.appendChild(svgIcon('i-trash'));
          del.addEventListener('click', (e) => {
            e.stopPropagation();
            if (!del.classList.contains('confirm')) {
              del.classList.add('confirm');
              setTimeout(() => del.classList.remove('confirm'), 2500);
              return;
            }
            const wasActive = state.activePlaylist === name;
            AudioFeatures.customPlaylists.remove(listId);
            li.remove();
            if (wasActive) AudioUI.selectPlaylist('all');
            AudioUI._movePlaylistIndicator(false);
            MediaLibrary.scan();                    // a deleted playlist: "Scan the sky" runs by itself so the library is up to date
          });
          li.appendChild(del);
        }

        // Every row carries a check; CSS only reveals it on the active row,
        // so it follows the selection without any DOM rebuild.
        const check = svgIcon('i-check');
        check.classList.add('pl-check');
        li.appendChild(check);

        if (name === state.activePlaylist) li.classList.add('active');

        // Only updates classes/text, slides the highlight and closes the
        // list shortly after — never rebuilds #audio-playlist-list's own
        // DOM (see the comment on selectPlaylist() above).
        li.addEventListener('click', () => {
          AudioUI.selectPlaylist(name);
          AudioUI._movePlaylistIndicator(true);
          if (navigator.vibrate) navigator.vibrate(6);
          setTimeout(() => AudioUI.closePlaylistList(), 260);
        });
        els.playlistList.appendChild(li);
      });

      // "New playlist" row: opens the name box instead of selecting.
      const add = document.createElement('li');
      add.className = 'pl-new';
      add.style.setProperty('--i', String(names.length));
      add.appendChild(svgIcon('i-plus'));
      const addLabel = document.createElement('span');
      addLabel.className = 'pl-name';
      addLabel.textContent = 'New playlist';
      add.appendChild(addLabel);
      add.addEventListener('click', () => {
        AudioUI.closePlaylistList();
        AudioUI.showNewListRow(false);
      });
      els.playlistList.appendChild(add);

      els.playlistBtnLabel.textContent = playlistLabel(state.activePlaylist);
      if (els.playlistBtnCount) {
        const total = MediaLibrary.currentSelectionIds().length;
        els.playlistBtnCount.textContent = total > 0 ? String(total) : '';
      }
      // The picker is always available now: Recently played, Liked and
      // curated playlists live in it alongside the folder playlists.
      if (els.playlistRow) els.playlistRow.classList.remove('hidden');
      AudioUI._movePlaylistIndicator(false);
    },

    /* ---- Add current track to a curated playlist -------------------------- */
    openAddTo() {
      AudioUI.renderAddToList();
      els.addtoList.classList.remove('hidden');
      void els.addtoList.offsetHeight;
      els.addtoList.classList.add('open');
      els.addtoBtn.classList.add('active');
    },
    closeAddTo() {
      els.addtoList.classList.add('hidden');
      els.addtoList.classList.remove('open');
      els.addtoBtn.classList.remove('active');
    },
    renderAddToList() {
      const track = state.currentTrackId;
      els.addtoList.innerHTML = '';
      const heading = document.createElement('li');
      heading.className = 'addto-heading';
      heading.textContent = 'Add to playlist';
      els.addtoList.appendChild(heading);

      AudioFeatures.customPlaylists.list().forEach(p => {
        const li = document.createElement('li');
        const has = () => (AudioFeatures.customPlaylists.getIds(p.id) || []).indexOf(track) !== -1;
        const name = document.createElement('span');
        name.className = 'pl-name';
        name.textContent = p.name;
        const count = document.createElement('span');
        count.className = 'pl-count';
        count.textContent = String(p.count);
        const check = svgIcon('i-check');
        check.classList.add('pl-check');
        li.appendChild(name); li.appendChild(count); li.appendChild(check);
        li.classList.toggle('active', has());
        li.addEventListener('click', () => {
          if (has()) AudioFeatures.customPlaylists.removeTrack(p.id, track);
          else AudioFeatures.customPlaylists.addTracks(p.id, [track]);
          li.classList.toggle('active', has());
          count.textContent = String((AudioFeatures.customPlaylists.getIds(p.id) || []).length);
          if (navigator.vibrate) navigator.vibrate(6);
        });
        els.addtoList.appendChild(li);
      });

      const add = document.createElement('li');
      add.className = 'pl-new';
      add.appendChild(svgIcon('i-plus'));
      const lab = document.createElement('span');
      lab.className = 'pl-name';
      lab.textContent = 'New playlist';
      add.appendChild(lab);
      add.addEventListener('click', () => {
        AudioUI.closeAddTo();
        AudioUI.showNewListRow(true);
      });
      els.addtoList.appendChild(add);
    },

    /* ---- Name box for a new curated playlist ------------------------------ */
    _newListAddsCurrent: false,
    showNewListRow(addCurrent) {
      if (!els.newRow) return;
      AudioUI._newListAddsCurrent = !!addCurrent;
      els.newRow.classList.remove('hidden');
      els.newInput.value = '';
      els.newInput.focus();
    },
    /* ---- "Current playback order": a screen (Now playing "..." menu) showing the order the songs play in ----
       The bar says how many songs and whether shuffle is on. Rows are in the look of the playlist
       editor (picture, title, artist), numbered, the song playing now marked, songs already played dimmed.
       Rows are drawn 100 at a time while scrolling so a long playlist does not slow the page down. */
    _orderOpen: false,
    _orderKey: '',
    _orderIds: [],
    _orderDrawn: 0,
    _ORDER_CHUNK: 100,
    openOrder() {
      if (!els.order || !state.queue.length) return false;
      this._orderOpen = true;
      this._orderKey = '';
      this._renderOrder(true);
      return true;
    },
    closeOrder() {
      if (this._orderDrag) this._endOrderDrag();
      this._orderOpen = false;
      if (els.order) els.order.classList.add('hidden');
    },
    _renderOrder(force) {
      if (!els.order) return;
      const total = state.queue.length;
      els.order.classList.toggle('hidden', !this._orderOpen);
      if (els.orderSub) els.orderSub.textContent = total + (total === 1 ? ' song' : ' songs') + ' \u00b7 ' + (state.shuffle ? 'shuffle on' : 'in order');
      if (!this._orderOpen || !els.orderList) return;
      const key = state.queue.join('|') + '#' + MediaLibrary.infoRev;
      if (!force && key === this._orderKey && els.orderList.childElementCount) {
        this._markOrder();      // the same list: only move the "playing" mark
        return;
      }
      this._orderKey = key;
      this._orderIds = PlaybackQueue.playingOrder();
      els.orderList.innerHTML = '';
      this._orderDrawn = 0;
      // enough rows to reach the song playing now, then a screenful beyond it
      const upto = Math.max(this._ORDER_CHUNK, state.queueIndex + this._ORDER_CHUNK);
      while (this._orderDrawn < Math.min(upto, this._orderIds.length)) this._drawMoreOrder();
      this._markOrder();
      const now = els.orderList.querySelector ? els.orderList.querySelector('.po-row.now') : null;
      if (now && now.scrollIntoView && state.queueIndex > 2) { try { now.scrollIntoView({ block: 'center' }); } catch (e) { /* non-fatal */ } }
    },
    _drawMoreOrder() {
      if (!els.orderList || this._orderDrawn >= this._orderIds.length) return;
      const end = Math.min(this._orderIds.length, this._orderDrawn + this._ORDER_CHUNK);
      for (let i = this._orderDrawn; i < end; i++) {
        const t = MediaLibrary.getTrack(this._orderIds[i]);
        if (!t) continue;
        const row = document.createElement('div');
        row.className = 'pe-row po-row';
        row.setAttribute('data-order-id', t.id);
        row.setAttribute('data-order-index', String(i));
        const num = document.createElement('div');
        num.className = 'po-num';
        num.textContent = String(i + 1);
        row.appendChild(num);
        const tile = document.createElement('div');
        tile.className = 'pe-art';
        const NS = 'http://www.w3.org/2000/svg';
        const svg = document.createElementNS(NS, 'svg');
        svg.setAttribute('class', 'ico');
        svg.setAttribute('aria-hidden', 'true');
        const use = document.createElementNS(NS, 'use');
        use.setAttribute('href', '#i-moon-music');
        svg.appendChild(use);
        tile.appendChild(svg);
        row.appendChild(tile);
        const text = document.createElement('div');
        text.className = 'pe-text';
        const name = document.createElement('div');
        name.className = 'pe-name';
        name.textContent = t.title || 'Unknown song';
        text.appendChild(name);
        if (t.artist) {
          const artist = document.createElement('div');
          artist.className = 'pe-artist';
          artist.textContent = t.artist;
          text.appendChild(artist);
        }
        row.appendChild(text);
        const grip = document.createElement('button');
        grip.type = 'button';
        grip.className = 'pe-grip';
        grip.setAttribute('aria-label', 'Drag to move: ' + (t.title || 'song'));
        const gsvg = document.createElementNS(NS, 'svg');
        gsvg.setAttribute('class', 'ico');
        gsvg.setAttribute('aria-hidden', 'true');
        const guse = document.createElementNS(NS, 'use');
        guse.setAttribute('href', '#i-menu');
        gsvg.appendChild(guse);
        grip.appendChild(gsvg);
        row.appendChild(grip);
        els.orderList.appendChild(row);
        // the picture comes from the same loader the playlist editor uses (one per animation frame)
        try { if (window.PlaylistEditor && window.PlaylistEditor.art) window.PlaylistEditor.art(tile, t); } catch (e) { /* the icon stays */ }
      }
      this._orderDrawn = end;
      this._markOrder();
    },
    /* ---- dragging a row: like the playlist editor, rows have a fixed height (72px, CSS .pe-row), so the
       position under the finger is plain arithmetic. The DOM row moves in whole rows, the transform covers the rest. ---- */
    _orderDrag: null,
    _ORDER_ROW_H: 72,
    _startOrderDrag(row, e, grip) {
      if (this._orderDrag || !els.orderList) return;
      if (e.preventDefault) e.preventDefault();
      const list = els.orderList;
      const rows = Array.prototype.slice.call(list.children);
      const idx = rows.indexOf(row);
      if (idx < 0) return;
      try { if (grip && grip.setPointerCapture && e.pointerId !== undefined) grip.setPointerCapture(e.pointerId); } catch (err) { /* the document listeners below still work */ }
      const d = { row: row, startIdx: idx, curIdx: idx, startY: e.clientY, startScroll: list.scrollTop, lastY: e.clientY, raf: 0 };
      this._orderDrag = d;
      row.classList.add('dragging');
      d.move = (ev) => { d.lastY = ev.clientY; AudioUI._followOrder(); };
      d.up = () => AudioUI._endOrderDrag();
      document.addEventListener('pointermove', d.move);
      document.addEventListener('pointerup', d.up);
      document.addEventListener('pointercancel', d.up);
      this._autoScrollOrder();
    },
    _followOrder() {
      const d = this._orderDrag;
      if (!d) return;
      const list = els.orderList;
      const H = this._ORDER_ROW_H;
      const dy = (d.lastY - d.startY) + (list.scrollTop - d.startScroll);
      const count = list.children.length;
      const want = Math.max(0, Math.min(count - 1, d.startIdx + Math.round(dy / H)));
      if (want !== d.curIdx) {
        const rows = Array.prototype.slice.call(list.children);
        list.insertBefore(d.row, want > d.curIdx ? (rows[want + 1] || null) : rows[want]);
        d.curIdx = want;
      }
      d.row.style.transform = 'translateY(' + (dy - (d.curIdx - d.startIdx) * H) + 'px)';
    },
    _autoScrollOrder() {
      const d = this._orderDrag;
      if (!d) return;
      const list = els.orderList;
      if (list.getBoundingClientRect) {
        const r = list.getBoundingClientRect();
        if (d.lastY < r.top + 60) list.scrollTop -= 14;
        else if (d.lastY > r.bottom - 60) list.scrollTop += 14;
        this._followOrder();
      }
      d.raf = typeof requestAnimationFrame === 'function' ? requestAnimationFrame(() => AudioUI._autoScrollOrder()) : 0;
    },
    _endOrderDrag() {
      const d = this._orderDrag;
      if (!d) return;
      this._orderDrag = null;
      document.removeEventListener('pointermove', d.move);
      document.removeEventListener('pointerup', d.up);
      document.removeEventListener('pointercancel', d.up);
      if (d.raf && typeof cancelAnimationFrame === 'function') cancelAnimationFrame(d.raf);
      d.row.classList.remove('dragging');
      d.row.style.transform = '';
      if (d.curIdx === d.startIdx) return;
      // New queue = the rows as they are now, then the rows not drawn yet (the tail never moves), then any song without a row.
      const rows = Array.prototype.slice.call(els.orderList.children);
      const ids = rows.map((r) => r.getAttribute('data-order-id'));
      const tail = this._orderIds.slice(this._orderDrawn);
      const known = new Set(ids.concat(tail));
      const missing = this._orderIds.filter((id) => !known.has(id));
      if (!PlaybackQueue.setQueueOrder(ids.concat(tail, missing))) { this._orderKey = ''; this._renderOrder(true); return; }
      this._orderIds = PlaybackQueue.playingOrder();
      rows.forEach((r, i) => {
        r.setAttribute('data-order-index', String(i));
        const n = r.querySelector ? r.querySelector('.po-num') : null;
        if (n) n.textContent = String(i + 1);
      });
      this._orderKey = state.queue.join('|') + '#' + MediaLibrary.infoRev;   // already drawn: render() must not rebuild it
      this._markOrder();
      AudioUI.render();
    },
    // "now" = the song playing, "done" = songs before it in this order (already played in the round).
    _markOrder() {
      if (!els.orderList || !els.orderList.children) return;
      const cur = state.queueIndex;
      Array.prototype.forEach.call(els.orderList.children, (row) => {
        const i = parseInt(row.getAttribute('data-order-index'), 10);
        row.classList.toggle('now', i === cur);
        row.classList.toggle('done', i < cur);
      });
    },

    _createList() {
      const name = els.newInput.value.trim();
      if (!name) { els.newInput.focus(); return; }
      const addCurrent = AudioUI._newListAddsCurrent && state.currentTrackId;
      const api = window.NovelAudio;
      const made = api && api.createPlaylist ? api.createPlaylist(name, '') : { ok: false, error: 'save' };
      if (!made.ok) {
        AudioUI.setNote(made.error === 'taken' ? 'A playlist called \u201c' + name.slice(0, 60) + '\u201d already exists.' : 'Could not create the playlist.');
        els.newInput.focus();
        return;
      }
      els.newRow.classList.add('hidden');
      els.newInput.blur();
      if (addCurrent) {
        api.addSongToPlaylist(made.key, state.currentTrackId);
        AudioUI.setNote('Added to \u201c' + name.slice(0, 60) + '\u201d.');
      } else {
        AudioUI.selectPlaylist(made.key.indexOf('list:') === 0 ? '@list:' + made.key.slice(5) : made.name);
      }
      AudioUI._updatePlaylistSelectionUI();
    },

    /* Two sleep modes: a wall-clock deadline in minutes, or -1 meaning
     * "stop at the end of whatever track is currently playing". Stored
     * as an absolute timestamp (sleepTimerDeadline), not a countdown, so
     * it stays correct across backgrounding — each engine checks it on
     * every progress tick and fades/stops when it's reached. */
    setSleepTimer(minutes) {
      state.sleepTimerMinutes = minutes;
      state.sleepTimerDeadline = minutes > 0 ? Date.now() + minutes * 60000 : null;
      if (els.sleep) els.sleep.value = String(minutes);
      this.render();
    },

    setNote(text) {
      if (els.note) els.note.textContent = text;
    },

    // "Off" or "6 s" — the text next to the Crossfade slider.
    crossfadeLabel() {
      const sec = state.features.crossfade.seconds;
      return sec > 0 ? sec + ' s' : 'Off';
    },

    /* Cheap update used on every progress tick (~2-4x/sec) — touches
     * only the seek bar and the two time labels, not the whole panel.
     * Skips the work entirely while the user has their finger on the
     * seek bar, so their drag isn't fought by the playback position. */
    updateProgressOnly() {
      if (!els.panel || document.activeElement === els.seek) return;
      els.elapsed.textContent = formatTime(state.positionSec);
      els.duration.textContent = formatTime(state.durationSec);
      els.seek.value = state.durationSec
        ? String(Math.round((state.positionSec / state.durationSec) * 1000))
        : '0';
      syncSliderFill(els.seek);
    },

    isBlacklistDialogOpen() {
      const layer = typeof document !== 'undefined' && document.getElementById('blacklist-dialog-layer');
      return !!(layer && !layer.classList.contains('hidden'));
    },

    closeBlacklistDialog() {
      const layer = typeof document !== 'undefined' && document.getElementById('blacklist-dialog-layer');
      if (layer) layer.classList.add('hidden');
      this.updateBlacklistStatus();
    },

    getBlacklistStatusText() {
      const keys = (AudioFeatures.autoplayBlacklist && AudioFeatures.autoplayBlacklist.getBlacklist()) || [];
      if (!keys.length) return 'No playlists blacklisted';
      return keys.length === 1 ? '1 playlist blacklisted' : keys.length + ' playlists blacklisted';
    },

    updateBlacklistStatus() {
      const el = typeof document !== 'undefined' && document.getElementById('autoplay-blacklist-status');
      if (el) el.textContent = this.getBlacklistStatusText();
    },

    openBlacklistDialog() {
      const layer = typeof document !== 'undefined' && document.getElementById('blacklist-dialog-layer');
      if (!layer) return;
      this.renderBlacklistDialog();
      layer.classList.remove('hidden');
    },

    renderBlacklistDialog() {
      const listEl = typeof document !== 'undefined' && document.getElementById('blacklist-dialog-list');
      if (!listEl) return;
      listEl.innerHTML = '';

      const bl = AudioFeatures.autoplayBlacklist;
      const names = AudioUI._playlistNames().filter(n => n !== 'all');

      if (!names.length) {
        const empty = document.createElement('div');
        empty.className = 'bl-empty';
        empty.textContent = 'No playlists found';
        listEl.appendChild(empty);
        return;
      }

      names.forEach((name) => {
        const item = document.createElement('div');
        item.className = 'bl-item';

        const info = document.createElement('div');
        info.className = 'bl-item-info';

        const nameSpan = document.createElement('span');
        nameSpan.className = 'bl-item-name';
        nameSpan.textContent = playlistLabel(name);

        const countSpan = document.createElement('span');
        countSpan.className = 'bl-item-count';
        const cnt = AudioUI._playlistCount(name);
        countSpan.textContent = cnt === 1 ? '1 song' : cnt + ' songs';

        info.appendChild(nameSpan);
        info.appendChild(countSpan);

        const check = document.createElement('div');
        check.className = 'bl-checkbox' + (bl.isBlacklisted(name) ? ' checked' : '');

        item.appendChild(info);
        item.appendChild(check);

        item.addEventListener('click', () => {
          bl.toggle(name);
          check.classList.toggle('checked', bl.isBlacklisted(name));
          this.updateBlacklistStatus();
        });

        listEl.appendChild(item);
      });
    },

    render() {
      if (!els.panel) return;

      const track = state.currentTrackId ? MediaLibrary.getTrack(state.currentTrackId) : null;

      els.npTitle.textContent = track ? track.title : (state.scanning ? 'Scanning…' : 'The sky is quiet');
      els.npArtist.textContent = track ? (track.artist || 'Unknown artist') : (state.scanning ? 'Looking through your music folder' : 'Pick a star below');
      updateArtwork(track);
      updatePodcastControls(track);
      els.playBtn.classList.toggle('is-playing', !!state.playing);
      // Top-bar music shortcut: shown once a track is loaded or playing
      // (the sidebar's own button steps aside while it is visible).
      if (els.topBtn) {
        const active = !!(state.currentTrackId || state.playing);
        els.topBtn.style.display = active ? '' : 'none';
        els.topBtn.classList.toggle('playing', !!state.playing);
        if (els.sideBtn) els.sideBtn.style.display = active ? 'none' : '';
      }
      els.playBtn.title = state.playing ? 'Pause' : 'Play';

      els.elapsed.textContent = formatTime(state.positionSec);
      els.duration.textContent = formatTime(state.durationSec);
      els.seek.disabled = !track;
      els.seek.value = state.durationSec
        ? String(Math.round((state.positionSec / state.durationSec) * 1000))
        : '0';
      syncSliderFill(els.seek);

      els.shuffleBtn.classList.toggle('active', state.shuffle);
      els.repeatBtn.classList.toggle('active', state.repeat !== 'off');
      els.repeatBtn.classList.toggle('is-one', state.repeat === 'one');
      els.repeatBtn.title = state.repeat === 'one' ? 'Repeat one' : (state.repeat === 'all' ? 'Repeat all' : 'Repeat');

      els.volume.value = String(Math.round(state.volume * 100));
      syncSliderFill(els.volume);
      els.volumeValue.textContent = Math.round(state.volume * 100) + '%';

      // Volume normalisation: mode selector + what it is doing to this track.
      if (els.rgMode) {
        els.rgMode.value = state.features.replayGain.mode;
        const d = AudioFeatures.replayGain.describe(track);
        els.rgValue.textContent = !d ? '' : (!d.tagged ? 'no tag'
          : (d.db > 0 ? '+' : d.db < 0 ? '\u2212' : '') + Math.abs(d.db).toFixed(1) + ' dB');
      }

      // Crossfade length.
      if (els.xf) {
        els.xf.value = String(state.features.crossfade.seconds);
        syncSliderFill(els.xf);
        els.xfValue.textContent = AudioUI.crossfadeLabel();
      }

      els.prevBtn.disabled = !state.queue.length;
      els.nextBtn.disabled = !state.queue.length;
      els.playBtn.disabled = !state.queue.length;

      // Like / add-to / A-B state.
      if (els.likeBtn) {
        const liked = !!track && AudioFeatures.likes.isLiked();
        els.likeBtn.classList.toggle('liked', liked);
        els.likeBtn.setAttribute('aria-pressed', String(liked));
        els.likeBtn.title = liked ? 'Remove from Liked' : 'Like';
        els.likeBtn.disabled = !track;
        els.addtoBtn.disabled = !track;
      }
      if (els.abA) {
        const ab = AudioFeatures.abRepeat.get();
        els.abA.disabled = !track;
        els.abB.disabled = !track || ab.a === null;
        els.abA.classList.toggle('active', ab.a !== null);
        els.abB.classList.toggle('active', ab.b !== null);
        els.abClear.classList.toggle('hidden', ab.a === null);
        els.abRow.classList.toggle('looping', ab.a !== null && ab.b !== null);
        els.abReadout.textContent = ab.a === null
          ? 'A\u2013B repeat'
          : (ab.b === null
            ? 'A ' + formatTime(ab.a) + ' \u00b7 now tap B'
            : 'Looping ' + formatTime(ab.a) + ' \u2013 ' + formatTime(ab.b));
      }

      // Queue list. When viewing "All songs" with more than one playlist
      // in the library, each row also shows which playlist it belongs to
      // (or nothing, for an ungrouped track) — otherwise there's no way
      // to tell them apart once they're merged into one list. Not shown
      // while a specific playlist is selected, since every visible row
      // already belongs to it.
      const showPlaylistTags = state.activePlaylist === 'all' && MediaLibrary.getPlaylists().length > 0;
      // The song list keeps the playlist's own order, also while shuffle is on (see PlaybackQueue.displayOrder).
      const listOrder = PlaybackQueue.displayOrder();
      AudioUI._renderOrder();       // the "Playing order" drop-down (cheap while it is closed)
      // infoRev changes when a song's title / artist is edited, so the rows are redrawn with the new names.
      const queueKey = showPlaylistTags + '|' + MediaLibrary.infoRev + '|' + listOrder.map(id => {
        const t = MediaLibrary.getTrack(id);
        return id + ':' + (t ? t.durationSec + (t.playlist || '') : '');
      }).join(',');
      if (listOrder.length > 0 && queueKey === queueRenderKey && els.queue.childElementCount === listOrder.length) {
        // Same list as last time: just move the "playing" highlight
        // instead of tearing down and rebuilding every row.
        Array.prototype.forEach.call(els.queue.children, li => {
          li.classList.toggle('playing', li.dataset.trackId === String(state.currentTrackId));
        });
        return;
      }
      queueRenderKey = queueKey;
      els.queue.innerHTML = '';
      listOrder.forEach(id => {
        const t = MediaLibrary.getTrack(id);
        if (!t) return;
        const li = document.createElement('li');
        li.dataset.trackId = id;
        if (id === state.currentTrackId) li.classList.add('playing');

        const label = document.createElement('span');
        label.className = 'audio-track-label';
        // Two lines (title over artist) for the Spotify-kit song rows.
        const lt = document.createElement('span');
        lt.className = 'sp-t';
        lt.textContent = t.title;
        label.appendChild(lt);
        if (t.artist) {
          const la = document.createElement('span');
          la.className = 'sp-a';
          la.textContent = t.artist;
          label.appendChild(la);
        }

        li.appendChild(label);

        if (showPlaylistTags && t.playlist) {
          const tag = document.createElement('span');
          tag.className = 'audio-track-playlist';
          tag.textContent = t.playlist;
          li.appendChild(tag);
        }

        const dur = document.createElement('span');
        dur.className = 'audio-track-duration';
        dur.textContent = formatTime(t.durationSec);
        li.appendChild(dur);

        // The "..." at the right edge of the row is drawn by CSS (li::after) and its tap is handled by
        // song-menu.js: a big library has thousands of rows, and an extra element per row made the list slower.


        els.queue.appendChild(li);
      });

      const hasTracks = state.queue.length > 0;
      els.empty.style.display = hasTracks ? 'none' : '';
      els.queue.style.display = hasTracks ? '' : 'none';
      if (!hasTracks) {
        els.empty.innerHTML = state.tracks.length === 0
          ? 'No audio files yet. Put music in <code>/storage/emulated/0/Novel/Audio</code>, then tap Scan the sky.'
          : 'This playlist has no songs.';
      }
    },
  };

  /* ---- Music that starts by itself ---------------------------------------------
     When the app is opened with a Bluetooth audio device connected (headphones, speaker, car),
     the music starts on its own: the remembered song if there is one, otherwise the first in
     the queue. Once per launch, never on a later rescan or when the app is merely brought back
     to the front. It waits for both the library scan and the native player, because the
     native player is the one that keeps playing with the screen off. */
  const StartupPlayback = {
    done: false,
    libraryReady: false,
    nativeReady: false,

    libraryScanned(hasTracks) {
      if (this.done) return;
      if (!hasTracks) { this.done = true; return; }
      this.libraryReady = true;
      this._tryStart();
    },

    nativePlayerReady() {
      this.nativeReady = true;
      this._tryStart();
    },

    _tryStart() {
      if (this.done || !this.libraryReady || !this.nativeReady) return;
      this.done = true;
      if (state.features.appSettings.btAutoStart === false) return;   // switched off in Settings
      const bridge = window.AndroidBridge;
      if (!bridge || !bridge.isBluetoothAudioConnected || state.playing) return;
      let connected = false;
      try { connected = !!bridge.isBluetoothAudioConnected(); } catch (e) { /* treat as not connected */ }
      const id = state.currentTrackId || PlaybackQueue.current();
      if (!connected || !id) return;

      const bl = AudioFeatures.autoplayBlacklist;
      if (bl && bl.isBlacklisted) {
        if (bl.isBlacklisted(state.activePlaylist)) return;
        if (state.activePlaylist === 'all') {
          const t = MediaLibrary.getTrack(id);
          if (t) {
            const names = MediaLibrary._namesOf(t);
            if (names.length > 0 && names.every(n => bl.isBlacklisted(n))) {
              return;
            }
          }
        }
      }

      AudioEngine.play(id);
    },
  };

  /* =======================================================================
     9. PUBLIC API
     ======================================================================= */

  return {
    /* Settings menu: the app-wide on/off choices (see the "App settings" module). */
    getSetting(name) {
      const settings = state.features.appSettings;
      return settings && Object.prototype.hasOwnProperty.call(settings, name) ? settings[name] : undefined;
    },
    setSetting(name, value) {
      const settings = state.features.appSettings;
      if (!settings || !Object.prototype.hasOwnProperty.call(settings, name) || typeof value !== typeof settings[name]) return false;
      settings[name] = value;
      Prefs.save();
      return true;
    },

    /* Podcasts (podcasts.js). registerPodcastTracks: the downloaded episodes, [{ path, title, artist, channelId }], newest
       first; they are playable but not part of the library. playPodcast: plays one of them with the channel's other
       downloaded episodes as the queue. isPodcastTrack: for the pages that must not treat it as a song. */
    registerPodcastTracks(list) {
      PodcastTracks.set(list);
      if (String(state.activePlaylist).indexOf('@podcast:') === 0 && !AudioFeatures.selectionFor(state.activePlaylist)) {
        AudioUI.selectPlaylist('all');          // the channel was removed or its episodes were deleted
      }
      return PodcastTracks.byId.size;
    },
    playPodcast(path) {
      const track = PodcastTracks.byId.get(path);
      if (!track) return false;
      AudioUI.selectPlaylist('@podcast:' + track.podcastChannel);
      AudioEngine.play(track.id);
      return true;
    },
    isPodcastTrack(id) { return PodcastTracks.byId.has(id); },
    /* The podcast that is playing, for podcasts.js (saving the position, the end): null when the current track is a song. */
    getPodcastPlayback() {
      const t = currentPodcast();
      return t ? { path: t.path, channelId: t.podcastChannel, positionSec: state.positionSec, durationSec: state.durationSec, playing: !!state.playing } : null;
    },
    notePodcastPosition(path, sec) {
      const t = PodcastTracks.byId.get(path);
      if (t) t.resumeSec = Number(sec) > 0 ? Number(sec) : 0;
    },
    podcastSkip, setPodcastSpeed, cyclePodcastSpeed,
    getCurrentPodcastPath() { const t = MediaLibrary.getTrack(state.currentTrackId); return t && t.podcast ? t.path : ''; },

    /* Search tab and song memory (song-search.js, song-memory.js). */
    getTracks() { return state.tracks; },
    isScanning() { return !!state.scanning; },
    // Changes whenever a song's info or playlists were edited, so caches built from them (Search) know to refresh.
    getInfoRev() { return MediaLibrary.infoRev; },
    getCurrentTrackId() { return state.currentTrackId; },
    getTrackInfo(id) {
      const t = MediaLibrary.getTrack(id);
      return t ? { id: t.id, title: t.title || '', artist: t.artist || '', album: t.album || '', playlist: t.playlist || '', durationSec: t.durationSec || 0 } : null;
    },
    getLikedIds() { return AudioFeatures.likes.getIds().slice(); },
    isLiked(id) { return AudioFeatures.likes.isLiked(id); },
    toggleLike(id) {
      if (!id) return false;
      const now = AudioFeatures.likes.toggle(id);
      AudioUI.render();
      return now;
    },
    /* ---- Song options (the "..." menu, song-menu.js) ---------------------------------------------
       A playlist is addressed by a key: 'list:<id>' for a hand-picked list kept in the app, 'name:<name>' for a
       playlist file / old folder playlist. */
    getTrackRecord(id) { return MediaLibrary.getTrack(id) || null; },

    // Copies of the same song (see MediaLibrary.removeDuplicates). Runs by itself after every scan; this runs it now.
    removeDuplicates(opts) { return MediaLibrary.removeDuplicates(opts); },
    findDuplicates() { return MediaLibrary.findDuplicates(state.tracks).map(g => ({ keep: g.keep.id, drop: g.drop.map(d => d.id) })); },
    isDuplicateDialogOpen() { return MediaLibrary.isDuplicateDialogOpen(); },
    openPlayingOrder() { return AudioUI.openOrder(); },
    closePlayingOrder() { AudioUI.closeOrder(); },
    isPlayingOrderOpen() { return !!AudioUI._orderOpen; },
    closeDuplicateDialog() { return MediaLibrary.dismissDuplicateDialog(); },       // used by Back: counts as "keep the rest"
    getDuplicateQueue() { return MediaLibrary._dupeQueue ? MediaLibrary._dupeQueue.slice() : []; },
    isDuplicateIgnored(a, b) { return MediaLibrary.isDuplicateIgnored(a, b); },
    ignoreDuplicatePair(a, b) { MediaLibrary.ignoreDuplicatePair(a, b); },
    ignoreRemainingDuplicates() { MediaLibrary.ignoreRemainingDuplicates(); },
    clearIgnoredDuplicates() { MediaLibrary.clearIgnoredDuplicates(); },
    isBlacklistDialogOpen() { return AudioUI.isBlacklistDialogOpen(); },
    closeBlacklistDialog() { AudioUI.closeBlacklistDialog(); },
    openBlacklistDialog() { AudioUI.openBlacklistDialog(); },
    getBlacklistStatusText() { return AudioUI.getBlacklistStatusText(); },
    updateBlacklistStatus() { AudioUI.updateBlacklistStatus(); },
    isPlaylistAutoplayBlacklisted(k) { return AudioFeatures.autoplayBlacklist.isBlacklisted(k); },
    toggleAutoplayBlacklist(k) {
      AudioFeatures.autoplayBlacklist.toggle(k);
      AudioUI.updateBlacklistStatus();
    },
    getAutoplayBlacklist() { return AudioFeatures.autoplayBlacklist.getBlacklist(); },
    getIgnoredDuplicates() {
      const st = state.features.duplicates;
      return (st && Array.isArray(st.ignoredPairs)) ? st.ignoredPairs.slice() : [];
    },

    // The key of the playlist now shown in the Songs list, or '' for All songs / Liked / Recent (not editable).
    getActivePlaylistKey() {
      const sel = state.activePlaylist || 'all';
      if (sel.indexOf('@list:') === 0) return 'list:' + sel.slice(6);
      if (sel === 'all' || sel.charAt(0) === '@') return '';
      return 'name:' + sel;
    },

    getPlaylistTargets() {
      const out = [];
      AudioFeatures.customPlaylists.list().forEach(p => out.push({ key: 'list:' + p.id, name: p.name, count: p.count }));
      const names = new Set(MediaLibrary.getPlaylists());
      MediaLibrary.playlistFiles().forEach(m => { if (m && m.source !== 'curated' && m.name) names.add(m.name); });
      Array.from(names).sort((a, b) => a.localeCompare(b))
        .forEach(n => out.push({ key: 'name:' + n, name: n, count: MediaLibrary.tracksInPlaylist(n).length }));
      return out;
    },

    // Keys of the playlists that hold this song.
    getSongPlaylists(id) {
      const keys = [];
      AudioFeatures.customPlaylists.list().forEach(p => {
        const ids = AudioFeatures.customPlaylists.getIds(p.id) || [];
        if (ids.indexOf(id) !== -1) keys.push('list:' + p.id);
      });
      const t = MediaLibrary.getTrack(id);
      if (t) MediaLibrary._namesOf(t).forEach(n => keys.push('name:' + n));
      return keys;
    },

    /* ---- Playlist records: info, create, edit, reorder, delete -------------------------------------------
       A playlist is addressed by its key: 'name:<name>' (a playlist FILE: made in the app, or following an old
       folder) or 'list:<id>' (an older hand-picked list kept in the prefs). Nothing here moves or deletes a
       music file: only the record (name, description, ordered song references) changes. */
    _keyName(key) {
      if (typeof key !== 'string') return '';
      return key.indexOf('list:') === 0 ? '@list:' + key.slice(5) : key.indexOf('name:') === 0 ? key.slice(5) : '';
    },

    _nameTaken(name, exceptKey) {
      const k = MediaLibrary.normalize(name);
      const taken = [];
      AudioFeatures.customPlaylists.list().forEach(p => taken.push({ key: 'list:' + p.id, name: p.name }));
      MediaLibrary.getPlaylists().forEach(n => taken.push({ key: 'name:' + n, name: n }));
      MediaLibrary.playlistFiles().forEach(m => { if (m && m.source !== 'curated' && m.name) taken.push({ key: 'name:' + m.name, name: m.name }); });
      return taken.some(x => x.key !== exceptKey && MediaLibrary.normalize(x.name) === k);
    },

    // What the edit sheet needs, or null. canRename/canDelete are false for a playlist that follows a folder.
    getPlaylistInfo(key) {
      if (typeof key !== 'string') return null;
      if (key.indexOf('list:') === 0) {
        const p = AudioFeatures.customPlaylists.info(key.slice(5));
        return p ? { key: key, name: p.name, description: p.description || '', kind: 'list', canEdit: true, canRename: true,
          canDelete: true, maxDescription: 120, count: p.ids.length } : null;
      }
      if (key.indexOf('name:') !== 0) return null;
      const name = key.slice(5);
      const rec = MediaLibrary.playlistRecord(name);
      if (!rec) {
        const count = MediaLibrary.tracksInPlaylist(name).length;
        return count ? { key: key, name: name, description: '', kind: 'folder', canEdit: false, canRename: false,
          canDelete: false, maxDescription: 500, count: count } : null;      // no record and no songs: there is no such playlist
      }
      const user = rec.source === 'user';
      return { key: key, name: name, description: rec.description || '', kind: user ? 'file' : 'folder', canEdit: true,
        canRename: user, canDelete: user, maxDescription: 500, count: MediaLibrary.tracksInPlaylist(name).length,
        canPrivacy: true, privacy: rec.privacy === 'public' ? 'public' : 'private' };
    },

    // Cheap look for the Songs-tab header (runs on every redraw): can it be edited, and what is its description.
    getPlaylistSummary(key) {
      if (typeof key !== 'string') return { canEdit: false, description: '' };
      if (key.indexOf('list:') === 0) {
        const p = AudioFeatures.customPlaylists.info(key.slice(5));
        return { canEdit: !!p, description: p ? p.description : '' };
      }
      const rec = key.indexOf('name:') === 0 ? MediaLibrary.playlistRecord(key.slice(5)) : null;
      return { canEdit: !!rec, description: rec ? String(rec.description || '') : '' };
    },

    // The songs of that playlist in its saved order: [{ id, title, artist }].
    getPlaylistOrder(key) {
      return this.getPlaylistTracks(this._keyName(key)).map(t => ({ id: t.id, title: t.title, artist: t.artist }));
    },

    // A new, empty playlist. Never overwrites: a taken name answers { ok:false, error:'taken' }.
    createPlaylist(name, description) {
      const clean = String(name || '').trim().slice(0, 60);
      if (!clean) return { ok: false, error: 'name' };
      if (this._nameTaken(clean, '')) return { ok: false, error: 'taken' };
      const b = window.AndroidBridge;
      let key = null;
      if (b && b.playlistCreate) {
        let ok = false;
        try { ok = !!b.playlistCreate(clean, String(description || '').trim().slice(0, 500)); } catch (e) { ok = false; }
        if (!ok) return { ok: false, error: 'save' };
        MediaLibrary.playlistFilesChanged();
        key = 'name:' + clean;
      } else {
        const id = AudioFeatures.customPlaylists.create(clean, []);
        if (id === null) return { ok: false, error: 'save' };
        AudioFeatures.customPlaylists.update(id, { description: String(description || '').trim().slice(0, 120) });
        key = 'list:' + id;
      }
      this._playlistsChanged();
      MediaLibrary.scan();                    // a new playlist: "Scan the sky" runs by itself so the library is up to date
      return { ok: true, key: key, name: clean };
    },

    // Rename and/or change the description. A taken name never overwrites another playlist.
    editPlaylist(key, patch) {
      const info = this.getPlaylistInfo(key);
      if (!info || !info.canEdit) return { ok: false, error: 'locked' };
      const name = patch && patch.name !== undefined ? String(patch.name).trim().slice(0, 60) : info.name;
      const desc = patch && patch.description !== undefined ? String(patch.description).trim().slice(0, info.maxDescription) : info.description;
      if (!name) return { ok: false, error: 'name' };
      const renamed = name !== info.name;
      if (renamed && !info.canRename) return { ok: false, error: 'locked' };
      if (renamed && this._nameTaken(name, key)) return { ok: false, error: 'taken' };
      let newKey = key;
      const privacy = patch && (patch.privacy === 'public' || patch.privacy === 'private') && info.canPrivacy ? patch.privacy : null;
      if (key.indexOf('list:') === 0) {
        if (!AudioFeatures.customPlaylists.update(key.slice(5), { name: name, description: desc })) return { ok: false, error: 'save' };
      } else {
        const rec = MediaLibrary.playlistRecord(info.name);
        const next = Object.assign({}, rec, { name: name, description: desc });
        if (privacy) next.privacy = privacy;
        if (!this._saveRecord(next)) return { ok: false, error: 'save' };
        if (renamed) {
          this._carryCover(info.name, name);
          state.tracks.forEach(t => {
            if (Array.isArray(t.playlists)) t.playlists = t.playlists.map(n => (n === info.name ? name : n));
            if (t.playlist === info.name) t.playlist = name;
          });
          if (state.activePlaylist === info.name) state.activePlaylist = name;
          newKey = 'name:' + name;
        }
      }
      this._playlistsChanged();
      return { ok: true, key: newKey, name: name };
    },

    // Moves one song a place up (delta < 0) or down in the playlist's SAVED order. The music file stays where it is.
    movePlaylistSong(key, id, delta) {
      const step = delta < 0 ? -1 : 1;
      if (typeof key === 'string' && key.indexOf('list:') === 0) {
        const shown = this.getPlaylistOrder(key);
        const at = shown.findIndex(x => x.id === id), to = at + step;
        if (at < 0 || to < 0 || to >= shown.length) return false;
        if (!AudioFeatures.customPlaylists.swap(key.slice(5), id, shown[to].id)) return false;
        this._playlistsChanged();
        return true;
      }
      const name = this._keyName(key);
      const rec = name ? MediaLibrary.playlistRecord(name) : null;
      if (!rec) return false;
      const visible = MediaLibrary.tracksInPlaylist(name);
      const i = visible.findIndex(t => t.id === id), j = i + step;
      if (i < 0 || j < 0 || j >= visible.length || !visible[i].ref || !visible[j].ref) return false;
      // The saved list, plus the songs that so far belong by folder only (they follow, in the order shown).
      const full = (rec.songs || []).map(sg => ({ ref: sg.ref, title: sg.title, size: sg.size }));
      const has = new Set(full.map(sg => sg.ref));
      visible.forEach(t => { if (t.ref && !has.has(t.ref)) { full.push({ ref: t.ref, title: t.title, size: t.size }); has.add(t.ref); } });
      const a = full.findIndex(sg => sg.ref === visible[i].ref), c = full.findIndex(sg => sg.ref === visible[j].ref);
      if (a < 0 || c < 0) return false;
      const keep = full[a]; full[a] = full[c]; full[c] = keep;
      if (!this._saveRecord(Object.assign({}, rec, { songs: full }))) return false;
      this._playlistsChanged();
      return true;
    },

    // Deletes the playlist RECORD (a file playlist's file goes to playlists/.deleted). The songs stay on the phone.
    deletePlaylist(key) {
      const info = this.getPlaylistInfo(key);
      if (!info || !info.canDelete) return { ok: false, error: 'locked' };
      if (key.indexOf('list:') === 0) {
        if (!AudioFeatures.customPlaylists.remove(key.slice(5))) return { ok: false, error: 'save' };
      } else {
        const b = window.AndroidBridge;
        let ok = false;
        try { ok = !!(b && b.playlistDelete && b.playlistDelete(info.name)); } catch (e) { ok = false; }
        if (!ok) return { ok: false, error: 'save' };
        MediaLibrary.playlistFilesChanged();
        state.tracks.forEach(t => {
          if (Array.isArray(t.playlists)) t.playlists = t.playlists.filter(n => n !== info.name);
          if (t.playlist === info.name) t.playlist = t.playlists && t.playlists[0] ? t.playlists[0] : null;
        });
        if (state.activePlaylist === info.name) state.activePlaylist = 'all';
      }
      if (key.indexOf('list:') === 0 && state.activePlaylist === '@list:' + key.slice(5)) state.activePlaylist = 'all';
      try { const b = window.AndroidBridge; if (b && b.playlistCoverClear) b.playlistCoverClear(this._keyName(key)); } catch (e) { /* no cover to drop */ }
      this._playlistsChanged();
      MediaLibrary.scan();                    // a deleted playlist: "Scan the sky" runs by itself so the library is up to date
      return { ok: true };
    },

    // Writes a playlist file back (the native side checks and cleans it) and drops the page's cached copy.
    _saveRecord(rec) {
      const b = window.AndroidBridge;
      let ok = false;
      try { ok = !!(b && b.savePlaylist && b.savePlaylist(JSON.stringify(rec), true)); } catch (e) { ok = false; }
      if (ok) MediaLibrary.playlistFilesChanged();
      return ok;
    },

    // A renamed playlist keeps the cover chosen for it (covers are stored under the playlist's name).
    _carryCover(from, to) {
      const b = window.AndroidBridge;
      if (!b || !b.playlistCoverGet) return;
      try {
        const uri = b.playlistCoverGet(from) || '';
        if (uri && b.playlistCoverSave && b.playlistCoverSave(to, uri) && b.playlistCoverClear) b.playlistCoverClear(from);
      } catch (e) { /* the cover simply goes back to automatic */ }
      const ui = window.SpotifyUI;
      if (ui && ui.coverChanged) { ui.coverChanged(from); ui.coverChanged(to); }
    },

    // Makes a new hand-picked playlist holding this song; returns its key, or null.
    createPlaylistWith(name, id) {
      const made = this.createPlaylist(name, '');      // a playlist file (never overwrites a name that is taken)
      if (!made.ok) return null;
      if (id) this.addSongToPlaylist(made.key, id);
      return made.key;
    },

    // `quiet` = do not redraw the playlist now (the add-songs picker adds many; it calls refreshPlaylists() once when it closes).
    addSongToPlaylist(key, id, quiet) {
      const track = MediaLibrary.getTrack(id);
      if (!track || typeof key !== 'string') return false;
      if (key.indexOf('list:') === 0) {
        if (!AudioFeatures.customPlaylists.addTracks(key.slice(5), [id])) return false;
      } else if (key.indexOf('name:') === 0) {
        const name = key.slice(5);
        if (MediaLibrary._namesOf(track).indexOf(name) !== -1) return true;      // already in it (by file or by folder): never twice
        const b = window.AndroidBridge;
        let ok = false;
        try { ok = !!(b && b.playlistAddSong && b.playlistAddSong(name, track.path)); } catch (e) { ok = false; }
        if (!ok) return false;
        const names = MediaLibrary._namesOf(track).slice();
        if (names.indexOf(name) === -1) names.push(name);
        track.playlists = names;
        if (!track.playlist) track.playlist = name;
      } else { return false; }
      if (quiet) { MediaLibrary.infoRev++; MediaLibrary.playlistFilesChanged(); return true; }
      this._playlistsChanged();
      return true;
    },

    // Redraws the lists after several quiet adds.
    refreshPlaylists() { this._playlistsChanged(); },

    removeSongFromPlaylist(key, id, quiet) {
      const track = MediaLibrary.getTrack(id);
      if (!track || typeof key !== 'string') return false;
      if (key.indexOf('list:') === 0) {
        if (!AudioFeatures.customPlaylists.removeTrack(key.slice(5), id)) return false;
      } else if (key.indexOf('name:') === 0) {
        const name = key.slice(5);
        const b = window.AndroidBridge;
        let ok = false;
        try { ok = !!(b && b.playlistRemoveSong && b.playlistRemoveSong(name, track.path)); } catch (e) { ok = false; }
        if (!ok) return false;
        track.playlists = MediaLibrary._namesOf(track).filter(n => n !== name);
        if (track.playlist === name) track.playlist = track.playlists[0] || null;
      } else { return false; }
      if (quiet) { MediaLibrary.infoRev++; MediaLibrary.playlistFilesChanged(); return true; }
      this._playlistsChanged();
      this.deleteIfEmptied(key);
      return true;
    },

    // A playlist whose last song was just taken out is deleted. Only call this after a removal: a playlist that
    // was only now created is empty too, and must stay. Entries whose file is missing still count as songs, and
    // folder playlists cannot be deleted (deletePlaylist refuses them).
    deleteIfEmptied(key) {
      MediaLibrary.playlistFilesChanged();
      const info = this.getPlaylistInfo(key);
      if (!info || !info.canDelete || info.count) return false;
      if (info.kind !== 'list') {
        const rec = MediaLibrary.playlistRecord(info.name);
        if (!rec || (rec.songs || []).length) return false;
      }
      return this.deletePlaylist(key).ok;
    },

    // The "Edit playlist" screen saves once: `order` = the song ids in the wanted order, `removed` = the ids taken
    // out. Removals go through the same path as "Remove from this playlist" (a folder playlist remembers the
    // exclusion), then the saved order is written in ONE file write and the lists redraw once.
    applyPlaylistEdit(key, order, removed) {
      const name = this._keyName(key);
      if (!name || !Array.isArray(order)) return { ok: false, error: 'locked' };
      const gone = Array.isArray(removed) ? removed : [];
      let done = 0;
      for (let i = 0; i < gone.length; i++) {
        if (!this.removeSongFromPlaylist(key, gone[i], true)) { if (done) this._playlistsChanged(); return { ok: false, error: 'save' }; }
        done++;
      }
      if (key.indexOf('list:') === 0) {
        const info = AudioFeatures.customPlaylists.info(key.slice(5));
        if (!info) return { ok: false, error: 'missing' };
        const mine = new Set(info.ids), seen = new Set(), next = [];
        order.forEach(id => { if (mine.has(id) && !seen.has(id)) { seen.add(id); next.push(id); } });
        info.ids.forEach(id => { if (!seen.has(id)) next.push(id); });          // songs that are gone from the phone keep their place at the end
        if (next.join('\n') !== info.ids.join('\n') && !AudioFeatures.customPlaylists.setOrder(key.slice(5), next)) return { ok: false, error: 'save' };
      } else {
        const rec = MediaLibrary.playlistRecord(name);
        if (!rec) return { ok: false, error: 'missing' };
        const old = new Map();
        (rec.songs || []).forEach(sg => { if (sg && sg.ref && !old.has(sg.ref)) old.set(sg.ref, sg); });
        const seen = new Set(), full = [];
        order.forEach(id => {
          const t = MediaLibrary.getTrack(id);
          if (!t || !t.ref || seen.has(t.ref)) return;
          seen.add(t.ref);
          const was = old.get(t.ref);
          full.push({ ref: t.ref, title: was ? was.title : t.title, size: was ? was.size : t.size });
        });
        (rec.songs || []).forEach(sg => { if (sg && sg.ref && !seen.has(sg.ref)) { seen.add(sg.ref); full.push({ ref: sg.ref, title: sg.title, size: sg.size }); } });
        const before = (rec.songs || []).map(sg => sg.ref).join('\n');
        if (full.map(sg => sg.ref).join('\n') !== before && !this._saveRecord(Object.assign({}, rec, { songs: full }))) {
          if (done) this._playlistsChanged();
          return { ok: false, error: 'save' };
        }
      }
      this._playlistsChanged();
      if (done) this.deleteIfEmptied(key);
      return { ok: true, removed: done };
    },

    /* ---- Share a playlist's source links as a text file ----------------------------------------------------
       One link per line (the page each song was downloaded from, see Id3Tag.kt), notes start with #, so the same
       file can be read back by an import later. Songs without a source link are only counted. */
    getPlaylistLinksText(uiName, title) {
      let raw = String(uiName || 'all');
      let cleanKey = raw;
      if (cleanKey.indexOf('name:') === 0) cleanKey = cleanKey.slice(5);
      else if (cleanKey.indexOf('list:') === 0) cleanKey = '@list:' + cleanKey.slice(5);
      const tracks = this.getPlaylistTracks(cleanKey);
      const clean = (x) => String(x || '').replace(/\s+/g, ' ').trim();
      const seen = new Set(), body = [];
      let withLink = 0;
      tracks.forEach(t => {
        const link = clean(t.source);
        if (!/^https?:\/\/\S+$/.test(link)) return;
        withLink++;
        if (seen.has(link)) return;                       // the same link twice is one download
        seen.add(link);
        const label = clean(t.title) + (t.artist ? ' - ' + clean(t.artist) : '');
        body.push('# ' + label, link, '');
      });
      const name = clean(title) || (cleanKey !== 'all' ? cleanKey.replace(/^@list:/, 'Playlist ') : 'Playlist');
      const head = ['# Moonlight playlist links', '# name: ' + name];
      const infoKey = cleanKey && cleanKey !== 'all' ? (cleanKey.indexOf('@list:') === 0 ? 'list:' + cleanKey.slice(6) : (cleanKey.indexOf('@') === 0 ? null : 'name:' + cleanKey)) : null;
      const info = infoKey ? this.getPlaylistInfo(infoKey) : null;
      if (info && info.description) head.push('# description: ' + clean(info.description));
      head.push('# songs: ' + tracks.length + ' (' + seen.size + ' with a source link)', '# One link per line. Lines that start with # are notes.', '');
      return { text: head.concat(body).join('\n'), count: seen.size, total: tracks.length, name: name };
    },

    // Opens the phone's share sheet with that text file. { ok, count, total } or { ok: false, error }.
    sharePlaylistLinks(uiName, title) {
      const made = this.getPlaylistLinksText(uiName, title);
      if (!made.count) return { ok: false, error: 'none', total: made.total };
      const b = window.AndroidBridge;
      let ok = false;
      try { ok = !!(b && b.playlistShareLinks && b.playlistShareLinks(made.name + ' links', made.text)); } catch (e) { ok = false; }
      return ok ? { ok: true, count: made.count, total: made.total } : { ok: false, error: 'share', total: made.total };
    },

    // After a playlist changed: refresh what the Songs list shows (the queue keeps the song that is playing).
    _playlistsChanged() {
      MediaLibrary.infoRev++;
      MediaLibrary.playlistFilesChanged();
      AudioFeatures.emit('libraryChanged');
      AudioUI.selectPlaylist(state.activePlaylist);
    },

    addToQueue(id) { return PlaybackQueue.addNext(id); },

    // "Go to Queue": shows the song in the Songs list (opening the playlist it belongs to when it is not in the
    // list now), scrolled to it and flashed. The caller has already switched to the Songs tab.
    revealSong(id) {
      if (state.queue.indexOf(id) === -1) {
        const t = MediaLibrary.getTrack(id);
        if (!t) return false;
        AudioUI.selectPlaylist(t.playlist || 'all');
      }
      if (!els.queue) return false;
      const li = Array.prototype.find.call(els.queue.children, n => n.dataset && n.dataset.trackId === id);
      if (!li) return false;
      if (li.scrollIntoView) li.scrollIntoView({ block: 'center', behavior: 'smooth' });
      li.classList.remove('reveal');
      void li.offsetWidth;                       // lets the flash start over when used twice in a row
      li.classList.add('reveal');
      setTimeout(() => { li.classList.remove('reveal'); }, 1800);
      return true;
    },

    // "Play on loop": plays the song and turns repeat-one on; again to turn it off.
    isLoopingSong(id) { return state.repeat === 'one' && state.currentTrackId === id; },
    loopSong(id) {
      if (this.isLoopingSong(id)) { state.repeat = 'off'; Prefs.save(); AudioUI.render(); return false; }
      if (state.currentTrackId !== id && !this.playTrack(id)) return false;
      state.repeat = 'one';
      Prefs.save();
      AudioUI.render();
      return true;
    },

    // Deletes the song file from the phone for good, then forgets it everywhere. The caller asks the user first.
    // False when it could not be deleted (not in the Android app, no storage access, file in use).
    deleteSong(id) {
      const track = MediaLibrary.getTrack(id);
      const b = window.AndroidBridge;
      if (!track || !b || typeof b.songDelete !== 'function') return false;
      const wasCurrent = state.currentTrackId === id;
      const heldIn = this.getSongPlaylists(id);
      if (wasCurrent) AudioEngine.pause();                      // let go of the file first
      let ok = false;
      try { ok = !!b.songDelete(track.path); } catch (e) { ok = false; }
      if (!ok) return false;
      MediaLibrary.forget(id, wasCurrent);
      heldIn.forEach(key => this.deleteIfEmptied(key));
      return true;
    },

    // Opens Android's share sheet with the song's file itself (the mp3), so it can be sent through messaging apps,
    // Bluetooth, Drive, mail... Playback is not touched. False when it could not be opened (not in the Android app,
    // no storage access, the file is gone).
    shareSong(id) {
      const track = MediaLibrary.getTrack(id);
      const b = window.AndroidBridge;
      if (!track || !b || typeof b.songShare !== 'function') return false;
      try { return !!b.songShare(track.path); } catch (e) { return false; }
    },

    // Edit what the app shows for a song (title / artist / album). The music file is not changed.
    // Returns the new info, or null when it could not be saved (not in the Android app, no storage access).
    editSong(id, fields) {
      const track = MediaLibrary.getTrack(id);
      const b = window.AndroidBridge;
      if (!track || !b || !b.songEditSave) return null;
      let info = null;
      try { info = JSON.parse(b.songEditSave(track.path, fields.title || '', fields.artist || '', fields.album || '') || 'null'); } catch (e) { info = null; }
      return info ? this._songInfoChanged(track, info) : null;
    },
    resetSongEdit(id) {
      const track = MediaLibrary.getTrack(id);
      const b = window.AndroidBridge;
      if (!track || !b || !b.songEditReset) return null;
      let info = null;
      try { info = JSON.parse(b.songEditReset(track.path) || 'null'); } catch (e) { info = null; }
      return info ? this._songInfoChanged(track, info) : null;
    },
    _songInfoChanged(track, info) {
      MediaLibrary.applyInfo(track, info);
      AudioFeatures.emit('libraryChanged');
      Prefs.save();                    // song-memory.js rewrites favorites.txt / recents.txt with the new names
      AudioUI.render();
      return info;
    },

    getHistoryIds() { return AudioFeatures.history.getIds().slice(); },
    // Recently played songs for Home: newest first, each { id, title, artist, track, available }.
    getHistoryEntries(limit) { return AudioFeatures.history.getEntries(limit); },
    setLikedIds(ids) {
      if (!Array.isArray(ids)) return false;
      state.features.likes.ids = ids.filter((x) => typeof x === 'string');
      Prefs.save();
      AudioUI.render();
      return true;
    },
    setHistoryIds(ids) {
      if (!Array.isArray(ids)) return false;
      AudioFeatures.history.setIds(ids);
      Prefs.save();
      AudioUI.render();
      return true;
    },
    // Play one song from the Search tab: in its own playlist (or All songs), like tapping it there.
    playTrack(id) {
      const track = MediaLibrary.getTrack(id);
      if (!track) return false;
      AudioUI.selectPlaylist(track.playlist || 'all');
      AudioEngine.play(track.id);
      return true;
    },

    init() {
      AudioUI.cacheElements();
      if (!els.panel) return; // panel absent — nothing to do
      Prefs.load();
      syncVolumeFromSystem();
      LocalAudioEngine.init();
      NativeAudioEngine.init();
      AudioUI.bindEvents();
      AudioUI.render();
      // Scan for music as soon as the app opens, rather than waiting for
      // the user to open the music panel and tap Rescan — the whole
      // point of a library is that it's there when you look for it.
      MediaLibrary.scan(true);
    },

    // Called by MainActivity's inactivity timer so the app never closes
    // itself while music is playing on either engine (native or WebView).
    isPlaying() {
      return !!state.playing;
    },

    // For song-download.js: the playlist (folder) names found by the last scan, and a way to
    // scan again once new songs have been downloaded.
    getPlaylists() {
      return MediaLibrary.getPlaylists();
    },
    rescan() {
      MediaLibrary.scan();
    },

    // For the Download tab: a song was just moved into the library. Rescans, then starts playing
    // that song inside its playlist (the folder name; "" for a song directly in Audio/), so the
    // queue is that playlist. The song may not show up in a scan that was already running, so it
    // looks up to three times. Resolves true when the song was found and started, false if not.
    playAfterRescan(path, playlist) {
      const once = () => new Promise((resolve) => {
        MediaLibrary._waiters.push(resolve);
        MediaLibrary.scan();
      });
      const attempt = (n) => once().then(() => {
        const track = state.tracks.find((t) => t.id === path);
        if (!track) return n < 3 ? new Promise((r) => setTimeout(r, 700)).then(() => attempt(n + 1)) : false;
        AudioUI.selectPlaylist(track.playlist || 'all');
        AudioEngine.play(track.id);
        return true;
      });
      return attempt(1);
    },

    // For the big Play button inside a playlist (spotify-ui.js). Is the song that is loaded part
    // of the playlist being shown? True too when nothing is loaded yet.
    currentSongInSelection() {
      const id = state.currentTrackId;
      return !id || MediaLibrary.currentSelectionIds().includes(id);
    },

    // The songs of any playlist by the name used in the UI ('all', '@list:3', '@liked', 'Lo-fi'): the Songs-list order.
    getPlaylistTracks(name) {
      if (!name || name === 'all') return state.tracks.slice();
      let key = String(name || '');
      if (key.indexOf('name:') === 0) key = key.slice(5);
      else if (key.indexOf('list:') === 0) key = '@list:' + key.slice(5);
      const virtual = AudioFeatures.selectionFor(key);
      if (virtual) return virtual.map(id => MediaLibrary.getTrack(id)).filter(Boolean);
      return MediaLibrary.tracksInPlaylist(key);
    },

    // The shuffle button: a NEW shuffle of the playlist now shown, played from the first song of that shuffle.
    // Every tap shuffles again; holding the button turns shuffle off (shuffleOff).
    startNewShuffle() { return PlaybackQueue.startNewShuffle(); },
    shuffleOff() { PlaybackQueue.setShuffle(false); Prefs.save(); },

    // The Play button inside a playlist: when the loaded song is NOT in that playlist, drop it and
    // start the playlist from its top song instead of carrying on with the other song. Returns
    // true when it did that; false means "nothing special to do" (the song is in the playlist, or
    // nothing is loaded, or the playlist is empty) and the caller uses the normal play/pause.
    // With shuffle on, the "top" song is the first of the shuffled queue.
    playSelectionFromTop() {
      const id = state.currentTrackId;
      const ids = MediaLibrary.currentSelectionIds();
      if (!id || !ids.length || ids.includes(id) || !MediaLibrary.getTrack(ids[0])) return false;
      // Forget the old song first: the shuffle would otherwise pin it to the front of the new queue.
      state.currentTrackId = null;
      PlaybackQueue.buildFrom(ids);
      AudioEngine.play(PlaybackQueue.current());
      return true;
    },

    // For reader.js's double-tap: is there a current song to like?
    hasCurrentTrack() {
      return !!state.currentTrackId;
    },

    // Adds the current song to Liked. Unlike the heart button it never removes it, so a stray
    // double tap can't undo a like. Returns false when there is no current song.
    likeCurrent() {
      if (!state.currentTrackId) return false;
      if (!AudioFeatures.likes.isLiked()) AudioFeatures.likes.toggle();
      AudioUI.render();
      return true;
    },

    // Called by MainActivity after a hardware volume key changes the media
    // volume, so the slider/percentage in the open panel follow along.
    syncVolume() {
      syncVolumeFromSystem();
      MuteGuard.check();
      AudioUI.render();
    },

    // Called by reader.js each time the panel is opened.
    onPanelOpened() {
      syncVolumeFromSystem();
      MuteGuard.check();
      AudioUI.render();
    },

    /* Called once MainActivity has a live MediaController connected to
     * PlaybackService (window.onNativeAudioReady, at the bottom of this
     * file). Hands off whatever is currently playing to the native
     * engine at the same position, rather than restarting it — the
     * switch should be inaudible if playback was already under way. */
    _switchToNative() {
      if (AudioEngine === NativeAudioEngine) return; // duplicate ready callback — ignore
      const wasPlaying = state.playing;
      const currentId = state.currentTrackId;
      const positionSec = state.positionSec;

      if (wasPlaying) LocalAudioEngine.pause();
      // Only a song that is really playing is handed over mid-way. A song that is just shown (the one remembered from the
      // last launch, with its saved position) is resumed through state.resumeSeek when it is played, and only that song.
      if (currentId && positionSec && wasPlaying) state.handoffPositionSec = positionSec;

      AudioEngine = NativeAudioEngine;
      AudioFeatures.emit('engineChanged', NativeAudioEngine);

      if (currentId && wasPlaying) {
        AudioEngine.play(currentId);
      } else {
        AudioUI.render();
      }
      StartupPlayback.nativePlayerReady();
    },

    // window.onNativeAudio* callbacks, defined at the bottom of this
    // file, all funnel through here so NativeAudioEngine never has to be
    // referenced directly from outside this closure.
    _nativeOnLoaded(durationSec) { NativeAudioEngine.onLoaded(durationSec); },
    _nativeOnStateChanged(playing) { NativeAudioEngine.onStateChanged(playing); },
    _nativeOnProgress(positionSec, durationSec, path) { NativeAudioEngine.onProgress(positionSec, durationSec, path); },
    _nativeOnEnded() { NativeAudioEngine.onTrackEnded(); },
    _nativeOnError(message) { NativeAudioEngine.onError(message); },
    _nativeOnSkipNext() { NativeAudioEngine.onSkipNext(); },
    _nativeOnSkipPrevious() { NativeAudioEngine.onSkipPrevious(); },
    _nativeOnActive(data) {
      if (!data || !data.active) return;
      // A song is already loaded in the background player (the app was swiped away or reopened while it played or
      // was paused): it keeps going, and the start-up auto play must never replace it with another song.
      StartupPlayback.done = true;
      // Returning to the app also reports the running song. Right after this page itself loaded or crossfaded to a song, the
      // player may still report the previous one for a moment: that must not put the old song back on the screen.
      if (AudioEngine === NativeAudioEngine && NativeAudioEngine._loadedTrackId && Date.now() - NativeAudioEngine._lastLoadAt < 3000) return;
      if (state.tracks && state.tracks.length > 0) {
        MediaLibrary._syncActiveTrack(data);
      } else {
        state.pendingActivePlayback = data;
      }
    },

    /* Called by the reading-session timer when a break overlay appears.
     * Pauses playback and remembers that it was *we* who paused, so
     * resumeAfterBreak() doesn't start music the user had already
     * stopped themselves. */
    pauseForBreak() {
      if (state.playing) {
        state.duckedForBreak = true;
        AudioEngine.pause();
      }
    },

    resumeAfterBreak() {
      if (state.duckedForBreak) {
        state.duckedForBreak = false;
        AudioEngine.toggle();
      }
    },

    // Local search over the indexed song records, and the playlist files (read-only here).
    searchTracks(query) { return MediaLibrary.search(query); },
    getPlaylistFiles() { return MediaLibrary.playlistFiles(); },
    setUserName(raw, rng) {
      let name = String(raw == null ? '' : raw).replace(/\s+/g, ' ').trim().slice(0, 16);
      const roll = typeof rng === 'function' ? rng() : Math.random();
      if (name && roll < 0.1) {
        if (/^johnny\s*doe$/i.test(name)) name = 'Guru';
        else if (/^niranjan$/i.test(name)) name = 'Knight Toe';
      }
      this.setSetting('userName', name);
      return name;
    },

    // Native bridge callback — see MediaLibrary.scan() for the contract.
    onAudioListed(tracks) {
      MediaLibrary.onScanned(tracks);
    },

    // Optional-feature registry and modules: NovelAudio.features.abRepeat,
    // .replayGain, .history, .likes, .customPlaylists, .describe()...
    features: AudioFeatures,

    // Exposed for debugging and for the tests. `AudioEngine` is exposed
    // as a getter since the underlying binding is reassigned by
    // _switchToNative() — a plain property here would freeze at
    // whichever engine was active the moment _modules was built.
    _state: state,
    _modules: {
      MediaLibrary, PlaybackQueue, LocalAudioEngine, NativeAudioEngine, AudioUI, Prefs, AudioFeatures,
      get AudioEngine() { return AudioEngine; },
    },
  };
})();

/* Native → JS callback bridge. Each of these mirrors the existing
   window.onAudioListed / window.onNovelsListed pattern: the Kotlin side
   calls webView.evaluateJavascript("window.onXyz(...)"), and the
   function here does the minimal parsing needed before handing off to
   NovelAudio. See MainActivity.kt / PlaybackService.kt for the Kotlin
   side of each of these. */

window.onAudioListed = function (tracksJson) {
  try {
    const tracks = typeof tracksJson === 'string' ? JSON.parse(tracksJson) : tracksJson;
    window.NovelAudio.onAudioListed(tracks);
  } catch (e) {
    console.error('Failed to parse audio list', e);
  }
};

// Fired when the native engine reports an already-active background playback session.
window.onNativeAudioActive = function (json) {
  try {
    const data = typeof json === 'string' ? JSON.parse(json) : json;
    window.NovelAudio._nativeOnActive(data);
  } catch (e) {
    console.error('Failed to parse native active audio', e);
  }
};

// Fired once MainActivity has successfully connected a MediaController
// to PlaybackService — see MainActivity.kt's connectNativePlayer().
window.onNativeAudioReady = function () {
  window.NovelAudio._switchToNative();
};

// Fired when the native player reaches Player.STATE_READY for the
// currently loaded item — this engine's equivalent of 'loadedmetadata'.
window.onNativeAudioLoaded = function (durationSec) {
  window.NovelAudio._nativeOnLoaded(durationSec);
};

// Fired on every Player.Listener#onIsPlayingChanged — covers both our
// own play()/pause() calls AND ones we didn't initiate (notification
// button, headset button, audio focus loss to another app).
window.onNativeAudioState = function (json) {
  try {
    const data = typeof json === 'string' ? JSON.parse(json) : json;
    window.NovelAudio._nativeOnStateChanged(!!data.playing);
  } catch (e) {
    console.error('Failed to parse native audio state', e);
  }
};

// Fired roughly every 500ms while playing (see MainActivity.kt's
// startProgressUpdates()).
window.onNativeAudioProgress = function (positionSec, durationSec, path) {
  window.NovelAudio._nativeOnProgress(positionSec, durationSec, path);
};

window.onNativeAudioEnded = function () {
  window.NovelAudio._nativeOnEnded();
};

window.onNativeAudioError = function (message) {
  window.NovelAudio._nativeOnError(message);
};

// The system notification's Next/Previous buttons land here — see
// PlaybackService.kt's QueueAwarePlayer for why these need a dedicated
// path instead of going through the normal seekToNext()/seekToPrevious().
window.onNativeAudioSkipNext = function () {
  window.NovelAudio._nativeOnSkipNext();
};
window.onNativeAudioSkipPrevious = function () {
  window.NovelAudio._nativeOnSkipPrevious();
};
