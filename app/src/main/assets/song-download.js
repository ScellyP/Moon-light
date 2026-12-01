/* =========================================================================
   Download songs tab (music panel -> bottom bar -> "Download")
   -------------------------------------------------------------------------
   A step-by-step wizard, one step on screen at a time (each new step replaces
   the one before it):

     1. paste      "Click to paste" reads the clipboard; every web link found on it
                   is one song (up to 50). Songs go through steps 2-5 one after
                   another.
     2. download   the song downloads into a staging folder (nothing shows up in
                   the library yet). While you name and place a song, the NEXT
                   song already downloads in the background. A failed download
                   offers Retry and Skip.
     3. name       the song's thumbnail and its name, editable; Save.
     4. playlist   tiles: "New playlist" first, then the playlist folders, then
                   "No playlist" (the song stays directly in Audio/).
     5. place      the song is renamed (file name and title tag), moved into the
                   chosen folder, the library is rescanned and the song starts
                   playing in that playlist. Then on to the next song.

   Leaving the tab (the ✕, another tab, closing the panel) before a song is
   placed cancels the running downloads and deletes every staged song.

   The work itself runs natively: MainActivity's AndroidBridge hands each job to
   SongDownloader.kt, which runs the yt-dlp that is bundled in the app. The contract:

     page   -> AndroidBridge.stageSong(jobId, url)
               AndroidBridge.placeSong(jobId, path, name, folder)  folder "" = none, name "" = keep
               AndroidBridge.cancelSongDownload()                   stops every job
               AndroidBridge.discardStagedSongs()                   deletes the staging folder
               AndroidBridge.readClipboard()                        the clipboard's text
               AndroidBridge.getArtwork(path)                       the thumbnail (data: URL or "")
               AndroidBridge.songStageCrop(path, x, y, size)        the square of the thumbnail to use as the cover
                                                                    (fractions; size -1 = the whole picture)
     native -> window.onSongDownloadStatus(jobId, "running"|"done"|"failed", message)
               exactly one done/failed per job; the message of a "done" is a file
               path (the staged file for stageSong, the song's new path for placeSong).
     player -> NovelAudio.playAfterRescan(path, playlist), NovelAudio.getPlaylists(),
               SpotifyUI.getCover(playlistName)

   Without the native hook a job fails at once with "Not connected to the app yet".
   Playlist and song names are cleaned here (cleanFolderName, cleanSongName) and again
   natively (SongNames.kt, which must give the same answers).

   The pure parts (parseLinks, cleanFolderName, cleanSongName, shortLink, stemOf,
   createWizard) are exported for tests/song-download.test.js.
   ========================================================================= */
(function (root) {
  'use strict';

  const MAX_LINKS = 50;

  /* =======================================================================
     Pure helpers (tested)
     ======================================================================= */

  // Letters, digits, space and _ - ( ) . & ' , only. Same rule as SongNames.cleanFolder in SongNames.kt.
  // Leading/trailing dots go so ".." can never climb out of the Audio folder.
  function cleanFolderName(name) {
    return String(name == null ? '' : name)
      .replace(/[^A-Za-z0-9 _\-().&',]/g, '')
      .replace(/\s+/g, ' ')
      .trim()
      .replace(/^\.+|\.+$/g, '')
      .trim()
      .slice(0, 60);
  }

  // A song's file name: any language is fine, but not the characters a file name cannot hold
  // (/ \ : * ? " < > |); tabs, line breaks and other control characters become spaces. At most
  // 120 characters. Same rule as SongNames.cleanSongName in SongNames.kt.
  function cleanSongName(name) {
    const tidy = String(name == null ? '' : name)
      .replace(/[\u0000-\u001f\u007f]/g, ' ')
      .replace(/[\\/:*?"<>|]/g, '')
      .replace(/\s+/g, ' ')
      .trim()
      .replace(/^\.+|\.+$/g, '')
      .trim();
    return Array.from(tidy).slice(0, 120).join('');
  }

  // Splits pasted text into web links: pieces separated by spaces, commas or line breaks, anything
  // that is not an http(s) link ignored, duplicates dropped. Share texts such as "Song name
  // https://…" therefore work. Returns { links, skipped }: skipped counts the pieces that were
  // not links.
  function parseLinks(text) {
    const links = [];
    const seen = new Set();
    let skipped = 0;
    String(text == null ? '' : text).split(/[\s,]+/).forEach((piece) => {
      if (!piece) return;
      if (!/^https?:\/\/\S+$/i.test(piece)) { skipped++; return; }
      if (seen.has(piece)) return;
      seen.add(piece);
      links.push(piece);
    });
    return { links: links.slice(0, MAX_LINKS), skipped: skipped + Math.max(0, links.length - MAX_LINKS) };
  }

  // Parses a playlist links text file or pasted text (created by getPlaylistLinksText or similar).
  // Expects header metadata like:
  //   # Moonlight playlist links
  //   # name: <Playlist Name>
  //   # description: <Description>
  // Lines starting with # are comments or metadata; lines with http(s) links are track URLs.
  function parsePlaylistLinksText(text, fallbackTitle) {
    if (!text) return null;
    const lines = String(text).split(/\r?\n/);
    let title = '';
    let description = '';
    const links = [];
    const seen = new Set();

    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (!line) continue;
      if (line.startsWith('#')) {
        const nameMatch = line.match(/^#\s*name\s*:\s*(.+)$/i);
        if (nameMatch && !title) {
          title = cleanFolderName(nameMatch[1].trim());
          continue;
        }
        const descMatch = line.match(/^#\s*description\s*:\s*(.+)$/i);
        if (descMatch && !description) {
          description = descMatch[1].trim();
          continue;
        }
        continue;
      }
      const match = line.match(/https?:\/\/\S+/i);
      if (match) {
        const u = match[0].replace(/[)\]>,.]+$/, '');
        if (!seen.has(u)) {
          seen.add(u);
          links.push(u);
        }
      }
    }

    if (!title) title = cleanFolderName(fallbackTitle || 'Playlist');
    return { title: title || 'Playlist', description, links: links.slice(0, MAX_LINKS) };
  }

  // A short title for a link: host + path, without the scheme or tracking query.
  function shortLink(url) {
    const bare = String(url).replace(/^https?:\/\/(www\.)?/i, '').split(/[?#]/)[0].replace(/\/$/, '');
    return bare.length > 48 ? bare.slice(0, 47) + '…' : bare;
  }

  // "/a/b/Some Song.mp3" -> "Some Song"
  function stemOf(path) {
    return String(path == null ? '' : path).split(/[\\/]/).pop().replace(/\.[^.]*$/, '');
  }

  function formatEta(seconds) {
    const s = Math.round(Number(seconds) || 0);
    if (s <= 0) return '00:00';
    const m = Math.floor(s / 60);
    const rem = s % 60;
    if (m >= 60) {
      const h = Math.floor(m / 60);
      const remM = m % 60;
      return h + ':' + (remM < 10 ? '0' : '') + remM + ':' + (rem < 10 ? '0' : '') + rem;
    }
    return (m < 10 ? '0' : '') + m + ':' + (rem < 10 ? '0' : '') + rem;
  }

  /* -----------------------------------------------------------------------
     The wizard's state machine.
       stage(jobId, url)                        starts a download; return false (or throw) if it cannot start
       place(jobId, path, name, folder)         starts a placement; same
       cancel()                                 stops every running job
       discard()                                deletes every staged song
       play(path, folder)                       a song was placed: start playing it
       onChange(state)                          after any change
     state = { step, items, index, message, error, folder }
       step    paste | download | name | playlist | newplaylist | placing | placefail | done
       items   [{ id, url, state, path, name, error }]
               state: waiting | downloading | ready | failed | placed | skipped
       index   which item the screen is about
     ----------------------------------------------------------------------- */
  function createWizard({ stage, place, cancel, discard, discardOne, play, onPlaced, onChange, onPersist } = {}) {
    const w = { step: 'paste', items: [], index: 0, message: '', error: '', folder: '' };
    const jobs = {};            // jobId -> { kind: 'stage' | 'place', item }
    let seq = 0;                // job ids never repeat within a session, so a late answer can't be mistaken

    function snapshot() {
      return {
        step: w.step,
        index: w.index,
        folder: w.folder,
        message: w.message,
        error: w.error,
        seq,
        items: w.items.map((it) => ({
          id: it.id,
          url: it.url,
          state: it.state,
          path: it.path || '',
          name: it.name || '',
          crop: it.crop ? { x: it.crop.x, y: it.crop.y, size: it.crop.size } : null,
          error: it.error || '',
          jobId: it.jobId || '',
        })),
      };
    }

    const persist = () => { if (onPersist) onPersist(snapshot()); };
    const emit = () => { persist(); if (onChange) onChange(w); };
    const current = () => w.items[w.index] || null;
    const stageRunning = () => Object.keys(jobs).some((id) => jobs[id].kind === 'stage');

    function reset() {
      w.step = 'paste'; w.items = []; w.index = 0; w.message = ''; w.error = ''; w.folder = '';
    }

    function startStage(item) {
      const id = 's' + (++seq);
      jobs[id] = { kind: 'stage', item };
      item.jobId = id;
      item.state = 'downloading';
      item.error = '';
      let ok = false;
      let why = '';
      try { ok = !!stage && stage(id, item.url) !== false; } catch (e) { why = e && e.message ? e.message : ''; }
      if (!ok) { delete jobs[id]; item.jobId = ''; stageFailed(item, why || 'Could not start the download'); }
      else { persist(); }
    }

    // One download at a time. The song on screen comes first; once it is downloaded, the next one
    // downloads in the background. A failed song holds everything back until the user decides.
    function pump() {
      if (stageRunning()) return;
      const cur = current();
      if (!cur) return;
      if (cur.state === 'waiting') return startStage(cur);
      if (cur.state === 'ready') {
        const next = w.items[w.index + 1];
        if (next && next.state === 'waiting') startStage(next);
      }
    }

    function stageDone(item, path) {
      if (!path) return stageFailed(item, 'The download left no file behind.');
      item.jobId = '';
      item.path = path;
      item.name = cleanSongName(stemOf(path));
      item.state = 'ready';
      item.percent = 100;
      item.eta = 0;
      item.speed = '';
      if (item === current() && w.step === 'download') w.step = 'name';
      emit();
      pump();
    }

    function stageFailed(item, message) {
      item.jobId = '';
      item.state = 'failed';
      item.error = message || 'The download failed.';
      item.percent = -1;
      item.eta = -1;
      item.speed = '';
      emit();
    }

    function startPlace(item) {
      const id = 'p' + (++seq);
      jobs[id] = { kind: 'place', item };
      item.jobId = id;
      w.step = 'placing';
      w.error = '';
      let ok = false;
      let why = '';
      try { ok = !!place && place(id, item.path, item.name, w.folder) !== false; } catch (e) { why = e && e.message ? e.message : ''; }
      if (!ok) { delete jobs[id]; item.jobId = ''; placeFailed(why || 'Could not start moving the song'); return; }
      emit();
    }

    function placeFailed(message) {
      const cur = current();
      if (cur) cur.jobId = '';
      w.step = 'placefail';
      w.error = message || 'The song could not be added.';
      emit();
    }

    function placeDone(item, finalPath) {
      item.jobId = '';
      item.state = 'placed';
      item.finalPath = finalPath || '';
      // Remember the link and the name it was saved under (downloads.txt), before anything else can go wrong.
      try { if (onPlaced) onPlaced(item, finalPath || '', w.folder); } catch (e) { /* the song is placed either way */ }
      try { if (play && finalPath) play(finalPath, w.folder); } catch (e) { /* the song is placed either way */ }
      advance();
    }

    // On to the next song (the one on screen is placed or skipped).
    function advance() {
      w.index++;
      w.message = '';
      w.error = '';
      w.folder = '';
      const next = current();
      if (!next) w.step = 'done';
      else w.step = next.state === 'ready' ? 'name' : 'download';
      emit();
      pump();
    }

    return {
      state: w,
      // Step 1 -> 2: the links found on the clipboard. Returns false when a run is already going.
      start(urls) {
        if (w.step !== 'paste' || !urls || !urls.length) return false;
        try { if (discard) discard(); } catch (e) { /* nothing staged */ }
        w.items = urls.map((url, i) => ({
          id: i + 1, url, state: 'waiting', path: '', name: '', error: '',
          percent: -1, eta: -1, speed: '', downloaded: '', total: ''
        }));
        w.index = 0;
        w.message = '';
        w.step = 'download';
        emit();
        pump();
        return true;
      },
      // A message on the first step (nothing usable on the clipboard, ...).
      setMessage(text) {
        if (w.step !== 'paste') return;
        w.message = text || '';
        emit();
      },
      // Real-time progress updates from the download stream.
      progress(id, data) {
        const job = jobs[id];
        if (!job || !job.item) return null;
        const d = typeof data === 'string' ? JSON.parse(data) : (data || {});
        if (typeof d.percent === 'number' && d.percent >= 0) {
          job.item.percent = Math.max(job.item.percent >= 0 ? job.item.percent : 0, d.percent);
        }
        if (typeof d.eta === 'number' && d.eta >= 0) job.item.eta = d.eta;
        if (d.speed != null && d.speed !== '') job.item.speed = String(d.speed);
        if (d.downloaded != null && d.downloaded !== '') job.item.downloaded = String(d.downloaded);
        if (d.total != null && d.total !== '') job.item.total = String(d.total);
        return job.item;
      },
      // The native side answers here.
      report(id, status, message) {
        const job = jobs[id];
        if (!job || status === 'running') return;
        delete jobs[id];
        const ok = status === 'done';
        if (job.kind === 'stage') return ok ? stageDone(job.item, message) : stageFailed(job.item, message);
        if (job.item !== current()) return;
        return ok ? placeDone(job.item, message) : placeFailed(message);
      },
      retryDownload() {
        const cur = current();
        if (w.step !== 'download' || !cur || cur.state !== 'failed') return;
        cur.state = 'waiting';
        cur.error = '';
        cur.percent = -1;
        cur.eta = -1;
        cur.speed = '';
        emit();
        pump();
      },
      // Give up on this song and move on to the next. (Nothing was downloaded, so nothing to delete.)
      skip() {
        const cur = current();
        if (w.step !== 'download' || !cur || cur.state !== 'failed') return;
        cur.state = 'skipped';
        advance();
      },
      // "Don't keep this one" (it turned out to be a duplicate): deletes just this downloaded song, not
      // the next one that is downloading in the background, and moves on.
      dropCurrent() {
        const cur = current();
        if (!cur || cur.state !== 'ready' || (w.step !== 'name' && w.step !== 'playlist' && w.step !== 'newplaylist')) return false;
        try { if (discardOne && cur.path) discardOne(cur.path); } catch (e) { /* nothing to delete */ }
        cur.state = 'dropped';
        advance();
        return true;
      },
      // The name being typed (no redraw: the user is typing in the field).
      rename(text) {
        const cur = current();
        if (w.step === 'name' && cur) {
          cur.name = String(text == null ? '' : text);
          persist();
        }
      },
      // Step 3 -> 4. An emptied name keeps the song's own.
      save() {
        const cur = current();
        if (w.step !== 'name' || !cur) return;
        cur.name = cleanSongName(cur.name) || cleanSongName(stemOf(cur.path));
        w.step = 'playlist';
        emit();
      },
      // The "New playlist" tile.
      chooseNew() {
        if (w.step !== 'playlist') return;
        w.step = 'newplaylist';
        emit();
      },
      // Back from "New playlist" to the tiles.
      backToPlaylists() {
        if (w.step !== 'newplaylist') return;
        w.step = 'playlist';
        emit();
      },
      // Step 4 -> 5. [folder] "" = no playlist. A name that cleans to nothing is refused.
      choose(folder) {
        const cur = current();
        if (!cur || cur.state !== 'ready' || (w.step !== 'playlist' && w.step !== 'newplaylist')) return false;
        const cleaned = cleanFolderName(folder);
        if (String(folder == null ? '' : folder).trim() !== '' && !cleaned) return false;
        w.folder = cleaned;
        startPlace(cur);
        return true;
      },
      // A failed placement: try the same again, or go back and change the name.
      retryPlace() {
        const cur = current();
        if (w.step === 'placefail' && cur) startPlace(cur);
      },
      backToName() {
        if (w.step !== 'placefail') return;
        w.step = 'name';
        emit();
      },
      // The ✕, another tab or closing the panel: stop everything and delete what was staged.
      leave() {
        const active = w.step !== 'paste' && w.step !== 'done';
        Object.keys(jobs).forEach((id) => { delete jobs[id]; });
        if (active) {
          try { if (cancel) cancel(); } catch (e) { /* the jobs end by themselves */ }
          try { if (discard) discard(); } catch (e) { /* nothing to delete */ }
        }
        reset();
        emit();
      },
      // After "All done": back to the first step.
      again() {
        if (w.step !== 'done') return;
        reset();
        emit();
      },
      snapshot,
      restore(saved, { isStaged, activeJobs, bufferedResults, onCrop } = {}) {
        if (!saved || !saved.step || saved.step === 'paste' || !Array.isArray(saved.items) || !saved.items.length) {
          return false;
        }
        const activeSet = new Set(Array.isArray(activeJobs) ? activeJobs : []);
        const buffered = bufferedResults && typeof bufferedResults === 'object' ? bufferedResults : {};
        Object.keys(jobs).forEach((id) => { delete jobs[id]; });

        w.step = String(saved.step);
        w.items = saved.items.map((it, i) => ({
          id: it.id != null ? it.id : i + 1,
          url: String(it.url || ''),
          state: String(it.state || 'waiting'),
          path: String(it.path || ''),
          name: String(it.name || ''),
          crop: it.crop && typeof it.crop === 'object' ? { x: Number(it.crop.x) || 0, y: Number(it.crop.y) || 0, size: Number(it.crop.size) || 1 } : null,
          error: String(it.error || ''),
          jobId: String(it.jobId || ''),
          percent: it.state === 'ready' ? 100 : -1,
          eta: -1,
          speed: '',
          downloaded: '',
          total: '',
        }));
        w.index = Math.max(0, Math.min(Number(saved.index) || 0, w.step === 'done' ? w.items.length : w.items.length - 1));
        w.folder = String(saved.folder || '');
        w.message = String(saved.message || '');
        w.error = String(saved.error || '');
        seq = Math.max(seq, Number(saved.seq) || 0);

        const curIdx = w.index;
        const toReplay = [];
        w.items.forEach((item, idx) => {
          if (item.state === 'ready') {
            // If this item is currently being placed, its staged file may already have been moved
            // to Songs/ while detached; let the 'placing' reconciliation below handle it.
            if (w.step === 'placing' && idx === curIdx) {
              if (item.crop && onCrop && item.path && (!isStaged || isStaged(item.path))) {
                try { onCrop(item.path, item.crop); } catch (e) {}
              }
              return;
            }
            const ok = item.path && (!isStaged || isStaged(item.path));
            if (!ok) {
              item.state = 'waiting';
              item.path = '';
              item.crop = null;
              item.jobId = '';
            } else if (item.crop && onCrop) {
              try { onCrop(item.path, item.crop); } catch (e) {}
            }
          } else if (item.state === 'downloading') {
            const jid = item.jobId;
            if (jid && buffered[jid]) {
              jobs[jid] = { kind: 'stage', item };
              toReplay.push(jid);
            } else if (jid && activeSet.has(jid)) {
              jobs[jid] = { kind: 'stage', item };
            } else {
              item.state = 'waiting';
              item.jobId = '';
              item.error = '';
            }
          }
        });

        const cur = current();
        if (w.step === 'placing') {
          const jid = cur && cur.jobId;
          if (cur && jid && buffered[jid]) {
            jobs[jid] = { kind: 'place', item: cur };
            toReplay.push(jid);
          } else if (cur && jid && activeSet.has(jid)) {
            jobs[jid] = { kind: 'place', item: cur };
          } else if (cur) {
            cur.jobId = '';
            if (cur.path && (!isStaged || isStaged(cur.path))) {
              w.step = 'placefail';
              w.error = 'Saving was interrupted. Try again.';
            } else {
              cur.state = 'waiting';
              cur.path = '';
              w.step = 'download';
            }
          }
        }

        toReplay.forEach((jid) => {
          const res = buffered[jid];
          if (res) {
            const job = jobs[jid];
            delete jobs[jid];
            const ok = res.status === 'done';
            if (job && job.kind === 'stage') {
              if (ok) stageDone(job.item, res.message);
              else stageFailed(job.item, res.message);
            } else if (job && job.item === current()) {
              if (ok) placeDone(job.item, res.message);
              else placeFailed(res.message);
            }
          }
        });

        const nowCur = current();
        if (!nowCur && w.step !== 'done') {
          w.step = 'done';
        } else if (nowCur && (w.step === 'name' || w.step === 'playlist' || w.step === 'newplaylist') && nowCur.state !== 'ready') {
          w.step = nowCur.state === 'placed' ? 'done' : 'download';
        } else if (nowCur && w.step === 'download' && nowCur.state === 'ready') {
          w.step = 'name';
        }

        emit();
        pump();
        return true;
      },
      current,
    };
  }

  const api = { parseLinks, parsePlaylistLinksText, cleanFolderName, cleanSongName, createWizard, shortLink, stemOf, formatEta };
  // The square frame: `size` is its side as a fraction of the picture's SHORTER side (0.3..1); (cx, cy) is where
  // its centre is wanted, in picture pixels. The frame is kept inside the picture. x, y, size go to the app.
  function cropRect(iw, ih, size, cx, cy) {
    const shorter = Math.min(iw, ih);
    const frac = Math.max(0.3, Math.min(1, Number(size) || 1));
    const side = Math.max(1, shorter * frac);
    const left = Math.min(iw - side, Math.max(0, cx - side / 2));
    const top = Math.min(ih - side, Math.max(0, cy - side / 2));
    return { left: left, top: top, side: side, x: left / iw, y: top / ih, size: side / shorter };
  }
  api.cropRect = cropRect;

  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  if (typeof document === 'undefined' || !document.getElementById) return;

  /* =======================================================================
     The tab
     ======================================================================= */

  const $ = (id) => document.getElementById(id);
  const view = $('sp-view-download');
  const stageEl = $('dl-stage');
  if (!view || !stageEl) return;
  const panel = $('audio-panel');

  function icon(name) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', 'ico');
    const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
    use.setAttribute('href', '#' + name);
    svg.appendChild(use);
    return svg;
  }

  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text != null) node.textContent = text;
    return node;
  }

  function button(label, className, onClick) {
    const b = el('button', className, label);
    b.type = 'button';
    b.addEventListener('click', onClick);
    return b;
  }

  const bridge = () => root.AndroidBridge;

  function needBridge(method) {
    const b = bridge();
    if (!b || typeof b[method] !== 'function') throw new Error('Not connected to the app yet');
    return b;
  }

  const playlists = () => {
    try { return (root.NovelAudio && root.NovelAudio.getPlaylists && root.NovelAudio.getPlaylists()) || []; }
    catch (e) { return []; }
  };

  function playlistCover(name) {
    try { return (root.SpotifyUI && root.SpotifyUI.getCover && root.SpotifyUI.getCover(name)) || ''; }
    catch (e) { return ''; }
  }

  // A cover like the ones on Home: the picture when there is one, otherwise the theme-coloured mosaic.
  function coverNode(url, tone, iconName, extraClass) {
    const cover = el('span', 'sp-cover' + (extraClass ? ' ' + extraClass : ''));
    cover.setAttribute('data-tone', String(tone % 4));
    cover.appendChild(icon(iconName || 'i-moon-music'));
    if (url) {
      cover.style.setProperty('--sp-cover', 'url("' + url + '")');
      cover.setAttribute('data-sp-cover', '1');
    }
    return cover;
  }


  /* ---- Choosing which part of the thumbnail becomes the cover ------------------------------------------
     YouTube thumbnails are wide (16:9) but a cover is square. In the naming step the picture is tappable: it opens
     a window with the whole thumbnail and a square frame you drag (and zoom with the slider). On Done the page
     shows the cut-out as the preview and tells the app (AndroidBridge.songStageCrop(path, x, y, size): the
     frame's top-left corner and side as fractions of the picture); the app cuts it from the song's own embedded
     picture when the song is saved and writes it in as the cover. Cancel or Reset keeps the whole thumbnail, the
     way it was before this existed. */


  let cropLayer = null;

  function closeCrop() {
    if (!cropLayer) return false;
    if (cropLayer.parentNode) cropLayer.parentNode.removeChild(cropLayer);
    cropLayer = null;
    return true;
  }

  function openCrop(item) {
    if (!item || !item.fullArt || cropLayer) return;
    const b = bridge();
    const layer = el('div', 'dl-crop');
    layer.setAttribute('role', 'dialog');
    layer.setAttribute('aria-modal', 'true');
    layer.setAttribute('aria-label', 'Choose the cover');
    const box = el('div', 'dl-crop-box');
    box.appendChild(el('h3', null, 'Choose the cover'));
    box.appendChild(el('p', 'dl-hint', 'Drag the square to pick the part of the picture that becomes the cover.'));
    const stage = el('div', 'dl-crop-stage');
    const img = el('img');
    img.alt = '';
    img.src = item.fullArt;
    const frame = el('div', 'dl-crop-frame');
    stage.appendChild(img);
    stage.appendChild(frame);
    box.appendChild(stage);

    const zoomRow = el('label', 'dl-crop-zoom');
    zoomRow.appendChild(el('span', null, 'Zoom'));
    const zoom = el('input');
    zoom.type = 'range';
    zoom.min = '30';
    zoom.max = '100';
    zoom.value = String(Math.round(((item.crop && item.crop.size) || 1) * 100));
    zoom.setAttribute('aria-label', 'Zoom');
    zoomRow.appendChild(zoom);
    box.appendChild(zoomRow);

    let iw = 0;
    let ih = 0;
    let cx = 0;
    let cy = 0;
    const current = () => cropRect(iw, ih, Number(zoom.value) / 100, cx, cy);
    const draw = () => {
      if (!iw) return;
      const r = current();
      frame.style.left = (r.left / iw * 100) + '%';
      frame.style.top = (r.top / ih * 100) + '%';
      frame.style.width = (r.side / iw * 100) + '%';
      frame.style.height = (r.side / ih * 100) + '%';
    };
    img.addEventListener('load', () => {
      iw = img.naturalWidth || 0;
      ih = img.naturalHeight || 0;
      if (!iw || !ih) return;
      const had = item.crop;
      cx = had ? (had.x * iw + (had.size * Math.min(iw, ih)) / 2) : iw / 2;
      cy = had ? (had.y * ih + (had.size * Math.min(iw, ih)) / 2) : ih / 2;
      draw();
    });

    // Dragging: the frame follows the finger (its centre goes where you touch).
    let dragging = false;
    const move = (e) => {
      if (!iw) return;
      const rect = stage.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      cx = (e.clientX - rect.left) / rect.width * iw;
      cy = (e.clientY - rect.top) / rect.height * ih;
      draw();
    };
    stage.addEventListener('pointerdown', (e) => {
      dragging = true;
      if (stage.setPointerCapture && e.pointerId !== undefined) { try { stage.setPointerCapture(e.pointerId); } catch (err) { /* fine */ } }
      move(e);
    });
    stage.addEventListener('pointermove', (e) => { if (dragging) move(e); });
    ['pointerup', 'pointercancel'].forEach((t) => stage.addEventListener(t, () => { dragging = false; }));
    zoom.addEventListener('input', draw);

    const actions = el('div', 'dl-crop-actions');
    actions.appendChild(button('Cancel', 'dl-secondary', closeCrop));
    actions.appendChild(button('Whole picture', 'dl-secondary', () => {
      // Back to the thumbnail as downloaded (the app forgets any cut-out).
      try { if (b && b.songStageCrop) b.songStageCrop(item.path, 0, 0, -1); } catch (err) { /* nothing to undo */ }
      item.crop = null;
      item.art = item.fullArt;
      saveWizardState(wizard.snapshot());
      closeCrop();
      render();
    }));
    actions.appendChild(button('Done', 'dl-primary', () => {
      if (!iw) { closeCrop(); return; }
      const r = current();
      let ok = false;
      try { ok = !!(b && b.songStageCrop && b.songStageCrop(item.path, r.x, r.y, r.size)); } catch (err) { ok = false; }
      if (ok) {
        // The preview shown in the naming step is the cut-out itself.
        try {
          const canvas = document.createElement('canvas');
          const px = Math.max(1, Math.min(512, Math.round(r.side)));
          canvas.width = px;
          canvas.height = px;
          canvas.getContext('2d').drawImage(img, r.left, r.top, r.side, r.side, 0, 0, px, px);
          item.art = canvas.toDataURL('image/jpeg', 0.9);
        } catch (err) { /* the old preview stays; the cut-out is still applied when the song is saved */ }
        item.crop = { x: r.x, y: r.y, size: r.size };
        saveWizardState(wizard.snapshot());
      }
      closeCrop();
      render();
    }));
    box.appendChild(actions);
    layer.appendChild(box);
    layer.addEventListener('click', (e) => { if (e.target === layer) closeCrop(); });
    cropLayer = layer;
    document.body.appendChild(layer);
  }

  const WIZARD_STORAGE_KEY = 'moonlight_song_dl_wizard_v1';

  function saveWizardState(snap) {
    if (typeof localStorage === 'undefined') return;
    try {
      if (!snap || snap.step === 'paste') {
        localStorage.removeItem(WIZARD_STORAGE_KEY);
      } else {
        localStorage.setItem(WIZARD_STORAGE_KEY, JSON.stringify(snap));
      }
    } catch (e) { /* storage full or unavailable */ }
  }

  function loadWizardState() {
    if (typeof localStorage === 'undefined') return null;
    try {
      const raw = localStorage.getItem(WIZARD_STORAGE_KEY);
      return raw ? JSON.parse(raw) : null;
    } catch (e) {
      return null;
    }
  }

  const wizard = createWizard({
    stage(id, url) { return needBridge('stageSong').stageSong(id, url); },
    place(id, path, name, folder) { return needBridge('placeSong').placeSong(id, path, name, folder); },
    cancel() { const b = bridge(); if (b && typeof b.cancelSongDownload === 'function') b.cancelSongDownload(); },
    discard() { const b = bridge(); if (b && typeof b.discardStagedSongs === 'function') b.discardStagedSongs(); },
    discardOne(path) { const b = bridge(); if (b && typeof b.discardStagedSong === 'function') b.discardStagedSong(path); },
    onPlaced(item, finalPath, folder) {
      if (root.SongMemory) root.SongMemory.recordDownload({ url: item.url, name: item.name, playlist: folder, path: finalPath });
    },
    play(path, folder) {
      const audio = root.NovelAudio;
      if (audio && typeof audio.playAfterRescan === 'function') {
        const done = audio.playAfterRescan(path, folder);
        if (done && typeof done.catch === 'function') done.catch(() => {});
      }
    },
    onPersist(snap) { saveWizardState(snap); },
    onChange() { render(); },
  });

  // The native side calls this.
  root.onSongDownloadStatus = function (jobId, status, message) { wizard.report(jobId, status, message); };
  root.onSongDownloadProgress = function (jobId, data) { wizard.progress(jobId, data); };
  if (typeof window !== 'undefined') {
    window.onSongDownloadStatus = root.onSongDownloadStatus;
    window.onSongDownloadProgress = root.onSongDownloadProgress;
  }

  /* ---- step 1 ---------------------------------------------------------- */

  /* Links already downloaded before (downloads.txt, any form of the same link) are not downloaded again
     unless asked: the user sees which ones they are and what they were saved as. dupes = { fresh: [url],
     known: [{ url, entry, present, again }] } while that choice is on screen. */
  let dupes = null;

  function reviewLinks(links) {
    const memory = root.SongMemory;
    if (!memory) { wizard.start(links); return; }
    const seen = new Set();
    const fresh = [];
    const known = [];
    links.forEach((url) => {
      const key = memory.normalizeUrl(url);
      if (seen.has(key)) return;               // the same song twice in one paste
      seen.add(key);
      const entry = memory.findDownloaded(url);
      if (!entry) { fresh.push(url); return; }
      const present = memory.isPresent(entry);
      if (!present) {
        // File has been deleted — treat as a brand-new download, no dupe warning.
        fresh.push(url);
        return;
      }
      // File still exists — ask the user whether to download again.
      known.push({ url, entry, present: true, again: false });
    });
    if (!known.length) { wizard.start(fresh); return; }
    dupes = { fresh, known };
    render();
  }

  function isPlaylistUrl(url) {
    return /youtube\.com\/(playlist|watch)\?[^#]*list=/.test(url) ||
           /youtu\.be\/[^?]+\?[^#]*list=/.test(url) ||
           /open\.spotify\.com\/(playlist|album|user\/[^/]+\/playlist)\//.test(url);
  }

  function takeClipboardText(text) {
    if (text && (/#\s*name\s*:/i.test(text) || /#\s*Moonlight playlist links/i.test(text))) {
      const plText = parsePlaylistLinksText(text);
      if (plText && plText.links.length > 0) {
        startCustomPlaylistFlow(plText.title, plText.links);
        return;
      }
    }
    const parsed = parseLinks(text);
    if (!parsed.links.length) {
      wizard.setMessage('No song link on the clipboard. Copy a link, then tap again.');
      return;
    }
    if (parsed.links.length === 1 && isPlaylistUrl(parsed.links[0])) {
      startPlaylistFlow(parsed.links[0]);
      return;
    }
    reviewLinks(parsed.links);
  }

  function pasteFromClipboard() {
    const b = bridge();
    if (b && typeof b.readClipboard === 'function') {
      let text = '';
      try { text = b.readClipboard() || ''; } catch (e) { text = ''; }
      return takeClipboardText(text);
    }
    try {
      if (navigator.clipboard && navigator.clipboard.readText) {
        return navigator.clipboard.readText().then(takeClipboardText, () => wizard.setMessage('Could not read the clipboard.'));
      }
    } catch (e) { /* fall through */ }
    wizard.setMessage('This device does not let the app read the clipboard.');
  }

  /* ---- the steps ------------------------------------------------------- */

  function dupeCount(d) { return d.fresh.length + d.known.filter((k) => k.again).length; }

  function buildDupes() {
    const d = dupes;
    const box = el('div', 'dl-step dl-dupes');
    const mark = el('span', 'dl-mark dl-mark-warn');
    mark.appendChild(icon('i-info'));
    box.appendChild(mark);
    box.appendChild(el('h2', 'dl-title', d.known.length === 1 ? 'Already downloaded' : d.known.length + ' links already downloaded'));
    box.appendChild(el('p', 'dl-hint', d.fresh.length
      ? 'These were downloaded before. The ' + d.fresh.length + ' new link' + (d.fresh.length === 1 ? '' : 's') + ' will download as usual.'
      : 'These were downloaded before. Switch on any you want again.'));

    const list = el('div', 'dl-dupe-list');
    d.known.forEach((k) => {
      const item = el('div', 'dl-dupe');
      const text = el('span', 'dl-dupe-text');
      text.appendChild(el('span', 'dl-dupe-name', k.entry.name || shortLink(k.url)));
      const bits = [];
      if (k.entry.playlist) bits.push(k.entry.playlist);
      if (k.entry.t && root.SongMemoryPure) bits.push(root.SongMemoryPure.formatDate(k.entry.t).slice(0, 10));
      text.appendChild(el('span', 'dl-dupe-sub', bits.join(' • ')));
      text.appendChild(el('span', 'dl-dupe-state', 'Already on your phone'));
      item.appendChild(text);
      const label = el('label', 'dl-again');
      const box2 = el('input');
      box2.type = 'checkbox';
      box2.checked = k.again;
      box2.setAttribute('aria-label', 'Download “' + (k.entry.name || shortLink(k.url)) + '” again');
      box2.addEventListener('change', () => { k.again = box2.checked; go.textContent = goLabel(); });
      label.appendChild(box2);
      label.appendChild(el('span', null, 'Again'));
      item.appendChild(label);
      list.appendChild(item);
    });
    box.appendChild(list);

    const goLabel = () => {
      const n = dupeCount(d);
      return n ? 'Download ' + n + (n === 1 ? ' song' : ' songs') : 'Skip them all';
    };
    const row = el('div', 'dl-row dl-row-end');
    row.appendChild(button('Cancel', 'dl-secondary', () => { dupes = null; render(); }));
    const go = button(goLabel(), 'dl-primary', () => {
      const urls = d.fresh.concat(d.known.filter((k) => k.again).map((k) => k.url));
      dupes = null;
      if (urls.length) wizard.start(urls);
      else { wizard.setMessage('Nothing new to download: those songs are already there.'); render(); }
    });
    row.appendChild(go);
    box.appendChild(row);
    return box;
  }

  function buildPaste(s) {
    if (dupes) return buildDupes();
    const box = el('div', 'dl-step');
    box.appendChild(button('Click to paste', 'dl-primary dl-big', pasteFromClipboard));

    // Hidden file picker for importing playlist source links (.moonlight / .txt)
    const fileInput = el('input');
    fileInput.type = 'file';
    fileInput.accept = '.moonlight,.txt,text/plain';
    fileInput.style.display = 'none';
    fileInput.setAttribute('aria-label', 'Import playlist');
    fileInput.addEventListener('change', (e) => {
      const file = e.target.files && e.target.files[0];
      if (!file) return;
      const reader = new FileReader();
      reader.onload = function (evt) {
        const fileContent = evt.target.result;
        const fallbackTitle = (file.name || 'Playlist').replace(/\.moonlight$/i, '').replace(/\.[^.]+$/, '');
        const res = parsePlaylistLinksText(fileContent, fallbackTitle);
        if (res && res.links.length > 0) {
          startCustomPlaylistFlow(res.title, res.links);
        } else {
          wizard.setMessage('No valid download links found in ' + file.name);
          render();
        }
      };
      reader.onerror = function () {
        wizard.setMessage('Could not read the selected file.');
        render();
      };
      reader.readAsText(file);
      fileInput.value = '';
    });
    box.appendChild(fileInput);

    const importBtn = button('Import playlist', 'dl-secondary dl-big', () => fileInput.click());
    importBtn.style.marginTop = '12px';
    box.appendChild(importBtn);

    if (s.message) box.appendChild(el('p', 'dl-msg', s.message));
    return box;
  }

  function buildDownload(s) {
    const item = wizard.current();
    const box = el('div', 'dl-step');
    if (item && item.state === 'failed') {
      const mark = el('span', 'dl-mark dl-mark-bad');
      mark.appendChild(icon('i-close'));
      box.appendChild(mark);
      box.appendChild(el('h2', 'dl-title', 'Download failed'));
      box.appendChild(el('p', 'dl-msg dl-err', item.error));
      // YouTube's bot check: the way out is in Settings (YouTube sign-in), then Retry.
      if (/not a bot|sign in to confirm/i.test(String(item.error || ''))) {
        box.appendChild(button('Open Settings', 'dl-secondary', () => { if (root.SettingsMenu && root.SettingsMenu.open) root.SettingsMenu.open(); }));
      }
      const row = el('div', 'dl-row');
      row.appendChild(button('Retry', 'dl-primary', () => wizard.retryDownload()));
      row.appendChild(button('Skip', 'dl-secondary', () => wizard.skip()));
      box.appendChild(row);
      return box;
    }

    box.appendChild(el('span', 'dl-spinner'));
    const hasPct = item && typeof item.percent === 'number' && item.percent >= 0;
    const pct = hasPct ? Math.min(100, Math.max(0, Math.round(item.percent))) : null;
    box.appendChild(el('h2', 'dl-title dl-download-title', pct !== null ? 'Downloading… ' + pct + '%' : 'Downloading…'));
    const bar = el('span', 'dl-bar dl-progress-bar' + (pct !== null ? ' dl-determinate' : ''));
    const fill = el('i');
    if (pct !== null) fill.style.width = pct + '%';
    bar.appendChild(fill);
    box.appendChild(bar);

    const metaParts = [];
    if (item && item.downloaded && item.total) metaParts.push(item.downloaded + ' of ' + item.total);
    else if (item && item.downloaded) metaParts.push(item.downloaded);
    if (item && item.speed) metaParts.push(item.speed);
    if (item && typeof item.eta === 'number' && item.eta > 0) metaParts.push('ETA ' + formatEta(item.eta));
    const meta = el('p', 'dl-progress-meta', metaParts.join(' · '));
    box.appendChild(meta);

    if (item) box.appendChild(el('p', 'dl-sub', shortLink(item.url)));
    return box;
  }

  function nameHint(text) {
    const cleaned = cleanSongName(text);
    if (!cleaned) return 'Empty: the song keeps its own name.';
    if (cleaned !== String(text).trim()) return 'Will be saved as “' + cleaned + '”.';
    return '';
  }

  function buildName(s) {
    const item = wizard.current();
    const box = el('div', 'dl-step');
    if (item.art === undefined) {
      let art = '';
      try { art = (bridge() && bridge().getArtwork && bridge().getArtwork(item.path)) || ''; } catch (e) { art = ''; }
      item.art = art;
      item.fullArt = art;                      // the whole thumbnail as downloaded, kept for choosing a cover from it
    }
    const thumb = coverNode(item.art, 0, 'i-moon-music', 'dl-thumb');
    const b0 = bridge();
    const croppable = !!(item.fullArt && b0 && typeof b0.songStageCrop === 'function');
    if (croppable) {
      thumb.setAttribute('role', 'button');
      thumb.tabIndex = 0;
      thumb.setAttribute('aria-label', 'Choose which part of the picture is the cover');
      thumb.setAttribute('data-dl-crop', '1');
      thumb.addEventListener('click', () => openCrop(item));
      thumb.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); openCrop(item); } });
    }
    box.appendChild(thumb);
    if (croppable) box.appendChild(el('p', 'dl-hint', 'Tap the picture to choose which part becomes the cover.'));

    const input = el('input', 'dl-input');
    input.type = 'text';
    input.value = item.name;
    input.maxLength = 120;
    input.placeholder = 'Song name';
    input.spellcheck = false;
    input.autocomplete = 'off';
    input.setAttribute('aria-label', 'Song name');
    input.setAttribute('enterkeyhint', 'done');
    input.setAttribute('data-keep', 'name');
    const hint = el('p', 'dl-hint', nameHint(item.name));
    input.addEventListener('input', () => { wizard.rename(input.value); hint.textContent = nameHint(input.value); });
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter') { input.blur(); wizard.save(); } });
    box.appendChild(input);
    box.appendChild(hint);

    // Songs already on the phone (or downloaded before) with a similar name, updated as the name is typed.
    const similar = el('div', 'dl-similar');
    similar.setAttribute('aria-live', 'polite');
    box.appendChild(similar);
    let similarTimer = 0;
    const refreshSimilar = () => showSimilar(similar, input.value);
    input.addEventListener('input', () => { clearTimeout(similarTimer); similarTimer = setTimeout(refreshSimilar, 120); });
    refreshSimilar();

    const row = el('div', 'dl-row dl-row-end');
    row.appendChild(button('Save', 'dl-primary', () => wizard.save()));
    box.appendChild(row);
    return box;
  }

  function showSimilar(host, name) {
    host.textContent = '';
    const memory = root.SongMemory;
    if (!memory) return;
    const found = memory.similarTo(name, { limit: 4 });
    if (!found.length) return;
    const exact = found.find((f) => f.exact);
    if (exact) {
      // File was downloaded before but no longer on device — not a duplicate, no warning.
      if (exact.source === 'log') return;
      const where = exact.playlist ? 'is already in ' + exact.playlist : 'is already on your phone';
      host.appendChild(el('p', 'dl-warn', '“' + (exact.title || name) + '” ' + where + '. Saving adds another copy.'));
    } else {
      host.appendChild(el('p', 'dl-similar-title', 'Similar songs already here'));
    }
    const list = el('div', 'dl-similar-list');
    found.forEach((f) => {
      // Skip entries whose file no longer exists — they're not really duplicates.
      if (f.source === 'log') return;
      const r = el('div', 'dl-similar-row');
      const text = el('span', 'dl-similar-text');
      text.appendChild(el('span', 'dl-similar-name', f.title));
      const sub = [f.artist, f.playlist].filter(Boolean).join(' \u2022 ');
      if (sub) text.appendChild(el('span', 'dl-similar-sub', sub));
      r.appendChild(text);
      r.appendChild(el('span', 'dl-badge' + (f.exact ? ' same' : ''), f.exact ? 'Same song' : 'Similar'));
      list.appendChild(r);
    });
    host.appendChild(list);
    host.appendChild(button('Don’t keep this song', 'dl-secondary dl-drop', () => wizard.dropCurrent()));
  }

  function tile(title, sub, cover, onClick, extraClass) {
    const t = el('button', 'dl-tile' + (extraClass ? ' ' + extraClass : ''));
    t.type = 'button';
    t.appendChild(cover);
    t.appendChild(el('span', 'dl-tile-name', title));
    if (sub) t.appendChild(el('span', 'dl-tile-sub', sub));
    t.addEventListener('click', onClick);
    return t;
  }

  function buildPlaylist(s) {
    const box = el('div', 'dl-step dl-wide');
    box.appendChild(el('h2', 'dl-title dl-left', 'Choose playlist'));
    const grid = el('div', 'dl-grid');
    grid.appendChild(tile('New playlist', '', coverNode('', 0, 'i-plus', 'dl-new'), () => wizard.chooseNew(), 'dl-tile-new'));
    playlists().forEach((name, i) => {
      grid.appendChild(tile(name, '', coverNode(playlistCover(name), i, 'i-moon-music'), () => wizard.choose(name)));
    });
    grid.appendChild(tile('No playlist', 'All songs', coverNode('', playlists().length, 'i-moon-music'), () => wizard.choose('')));
    box.appendChild(grid);
    return box;
  }

  function buildNewPlaylist(s) {
    const box = el('div', 'dl-step dl-wide');
    box.appendChild(el('h2', 'dl-title dl-left', 'New playlist'));
    const input = el('input', 'dl-input');
    input.type = 'text';
    input.maxLength = 60;
    input.placeholder = 'Playlist name';
    input.spellcheck = false;
    input.autocomplete = 'off';
    input.setAttribute('aria-label', 'Playlist name');
    input.setAttribute('enterkeyhint', 'done');
    input.setAttribute('data-keep', 'newname');
    const hint = el('p', 'dl-hint', '');
    const create = button('Create', 'dl-primary', () => wizard.choose(input.value));
    create.disabled = true;
    const update = () => {
      const typed = input.value.trim();
      const cleaned = cleanFolderName(typed);
      create.disabled = !cleaned;
      if (!typed) hint.textContent = 'Letters, numbers and spaces.';
      else if (!cleaned) hint.textContent = 'Use letters, numbers and spaces.';
      else if (playlists().some((n) => n.toLowerCase() === cleaned.toLowerCase())) hint.textContent = 'That playlist already exists: the song will go in it.';
      else if (cleaned !== typed) hint.textContent = 'Will be saved as “' + cleaned + '”.';
      else hint.textContent = '';
    };
    update();
    input.addEventListener('input', update);
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter' && !create.disabled) { input.blur(); wizard.choose(input.value); } });
    box.appendChild(input);
    box.appendChild(hint);
    const row = el('div', 'dl-row dl-row-end');
    row.appendChild(button('Back', 'dl-secondary', () => wizard.backToPlaylists()));
    row.appendChild(create);
    box.appendChild(row);
    return box;
  }

  function buildPlacing(s) {
    const box = el('div', 'dl-step');
    box.appendChild(el('span', 'dl-spinner'));
    box.appendChild(el('h2', 'dl-title', 'Adding song…'));
    box.appendChild(el('p', 'dl-sub', s.folder ? 'To ' + s.folder : 'To All songs'));
    return box;
  }

  function buildPlaceFail(s) {
    const box = el('div', 'dl-step');
    const mark = el('span', 'dl-mark dl-mark-bad');
    mark.appendChild(icon('i-close'));
    box.appendChild(mark);
    box.appendChild(el('h2', 'dl-title', 'Couldn’t add the song'));
    box.appendChild(el('p', 'dl-msg dl-err', s.error));
    const row = el('div', 'dl-row');
    row.appendChild(button('Try again', 'dl-primary', () => wizard.retryPlace()));
    row.appendChild(button('Change name', 'dl-secondary', () => wizard.backToName()));
    box.appendChild(row);
    return box;
  }

  function buildDone(s) {
    const placed = s.items.filter((i) => i.state === 'placed').length;
    const box = el('div', 'dl-step');
    const mark = el('span', 'dl-mark');
    mark.appendChild(icon('i-check'));
    box.appendChild(mark);
    box.appendChild(el('h2', 'dl-title', placed ? 'All done' : 'No songs were added'));
    box.appendChild(button('Paste more', 'dl-primary', () => {
      wizard.again();
      pasteFromClipboard();
    }));
    return box;
  }

  /* =========================================================================
     Playlist download flow  (separate from the per-song wizard)
     =========================================================================
     Steps:
       pl-resolving   spinner while yt-dlp fetches the track list
       pl-confirm     show track count + title; user confirms or cancels
       pl-downloading progress bar + per-song status list; notification running
       pl-edit        all done; per-song name field + tappable cover crop
       pl-saving      placing songs one by one into the library
  ========================================================================= */

  let pl = null;   // null when no playlist flow is active

  function startPlaylistFlow(url) {
    pl = { url, step: 'pl-resolving', title: '', tracks: [], items: [], done: 0, failed: 0 };
    render();
    const jobId = 'pl-resolve-' + Date.now().toString(36);
    const b = bridge();
    if (!b || typeof b.fetchPlaylistInfo !== 'function') {
      pl = { url, step: 'pl-error', error: 'Not connected to the app yet.' };
      render(); return;
    }
    root.onPlaylistInfo = function (id, json) {
      if (id !== jobId) return;
      let data;
      try { data = typeof json === 'string' ? JSON.parse(json) : json; } catch (e) { data = { error: 'Bad response.' }; }
      if (data.error) { pl.step = 'pl-error'; pl.error = data.error; render(); return; }
      pl.title  = data.title  || 'Playlist';
      pl.tracks = Array.isArray(data.tracks) ? data.tracks : [];
      pl.step   = 'pl-confirm';
      render();
    };
    b.fetchPlaylistInfo(jobId, url);
  }

  function startCustomPlaylistFlow(title, links, autoStart) {
    if (!links || !links.length) {
      wizard.setMessage('No valid download links found.');
      render();
      return;
    }
    pl = {
      url: '',
      step: 'pl-confirm',
      title: title || 'Playlist',
      tracks: links,
      items: [],
      done: 0,
      failed: 0,
    };
    if (autoStart) {
      startPlaylistDownloads();
    } else {
      render();
    }
  }

  // Max parallel yt-dlp processes for a playlist batch. More than 3 gives no speed benefit
  // (yt-dlp is CPU + network bound) and causes the library to re-init Python per extra fork.
  const PL_CONCURRENCY = 3;

  function startPlaylistDownloads() {
    pl.step       = 'pl-downloading';
    pl.queueIndex = 0;      // next item in pl.items to kick off
    pl.skipped    = 0;      // songs skipped because a copy already exists on device
    pl.items = pl.tracks.map((url) => ({
      url, jobId: '', name: '', path: '', fullArt: '', art: '', crop: null,
      status: 'queued', error: '', percent: -1, eta: -1, speed: '', downloaded: '', total: '',
    }));
    render();
    // Start up to PL_CONCURRENCY jobs immediately; onPlSongStatus drains the queue.
    const slots = Math.min(PL_CONCURRENCY, pl.items.length);
    for (let s = 0; s < slots; s++) plStartNext();
    plNotify();
  }

  /** Kick off the next queued item (if any). */
  function plStartNext() {
    if (!pl || pl.step !== 'pl-downloading') return;
    while (pl.queueIndex < pl.items.length && pl.items[pl.queueIndex].status !== 'queued') {
      pl.queueIndex++;
    }
    const idx = pl.queueIndex;
    if (idx >= pl.items.length) return;
    pl.queueIndex++;
    const item = pl.items[idx];

    // ── Duplicate check ──────────────────────────────────────────────────
    // Two-pass check: first the download log, then the live library by source URL.
    // The log may be missing entries (e.g. the file was downloaded on another device or
    // before the log existed), so we always cross-check against the library as well.
    const memory = root.SongMemory;
    if (memory) {
      // Pass 1: download log
      const entry = memory.findDownloaded(item.url);
      if (entry && memory.isPresent(entry)) {
        item.status = 'skipped'; item.name = entry.name || item.name; item.dupeName = entry.name || '';
        pl.skipped++; plCheckDone(); plStartNext(); return;
      }

      // Pass 2: live library tracks — check the `source` field written by yt-dlp / Id3Tag
      const a = root.NovelAudio;
      if (a && a.getTracks) {
        const normUrl = memory.normalizeUrl(item.url);
        const tracks  = a.getTracks();
        for (let ti = 0; ti < tracks.length; ti++) {
          const t = tracks[ti];
          const src = t.source || '';
          if (src && memory.normalizeUrl(src) === normUrl) {
            // Found a live track in the library with this source URL.
            item.status = 'skipped'; item.name = t.title || item.name; item.dupeName = t.title || '';
            pl.skipped++; plCheckDone(); plStartNext(); return;
          }
        }
      }
      // File is gone or never recorded — download it.
    }
    // ────────────────────────────────────────────────────────────────────

    const jobId = 'pl-dl-' + idx + '-' + Date.now().toString(36);
    item.jobId = jobId;
    const b = bridge();
    if (!b || typeof b.stageSong !== 'function') {
      item.status = 'failed'; item.error = 'Not connected.'; pl.failed++;
      plCheckDone(); return;
    }
    item.status = 'dl';
    savePlState();
    b.stageSong(jobId, item.url);
  }

  function plCheckDone() {
    if (!pl || pl.step !== 'pl-downloading') return;
    plNotify(); render();
    const skipped = pl.skipped || 0;
    if (pl.done + pl.failed + skipped >= pl.items.length) { pl.step = 'pl-edit'; plNotify(); render(); }
  }

  function onPlSongStatus(jobId, status, message) {
    if (!pl || pl.step !== 'pl-downloading') return false;
    const item = pl.items.find((it) => it.jobId === jobId);
    if (!item) return false;
    if (status === 'running') return true;   // suppress from the wizard
    if (status === 'done') {
      item.path = message;
      item.status = 'done';
      item.percent = 100;
      item.eta = 0;
      item.speed = '';
      pl.done++;
      const b = bridge();
      if (b && typeof b.getArtwork === 'function') {
        try { const a = b.getArtwork(item.path); item.fullArt = a || ''; item.art = item.fullArt; } catch (e) {}
      }
      item.name = stemOf(item.path);
    } else if (status === 'failed') {
      item.status = 'failed'; item.error = message; item.percent = -1; item.eta = -1; item.speed = ''; pl.failed++;
      if (message === 'Stopped') {
        plCheckDone();
        return true;
      }
    }
    // A slot freed — start the next queued item (concurrency pump).
    plStartNext();
    plCheckDone();
    return true;
  }

  function onPlPlaceDone(jobId, ok) {
    if (!pl || pl.step !== 'pl-saving') return false;
    const item = (pl.saving || [])[pl.saveIndex];
    if (!item || item.placeJobId !== jobId) return false;
    pl.saveIndex++;
    placeSaved();
    return true;
  }

  function plNotify() {
    const b = bridge();
    if (!b || typeof b.notifyPlaylistProgress !== 'function') return;
    if (!pl) return;
    const total = pl.items ? pl.items.length : 0;
    const completed = pl.done + pl.failed + (pl.skipped || 0);
    const done = pl.step === 'pl-downloading' ? completed : total;
    try { b.notifyPlaylistProgress(pl.title || 'Playlist', done, total); } catch (e) {}
  }

  function savePlSongs() {
    // Only place items that were newly downloaded AND the user chose to keep.
    // Skipped-dupe items (status === 'skipped') already exist on device — never place them again.
    const toPlace = pl.items.filter((it) => it.status === 'done' && it.keep !== false);
    if (!toPlace.length) { pl = null; render(); return; }
    pl.saving    = toPlace;
    pl.saveIndex = 0;
    pl.step      = 'pl-saving';
    render();
    placeSaved();
  }

  function placeSaved() {
    if (!pl || pl.step !== 'pl-saving') return;
    const item = (pl.saving || [])[pl.saveIndex];
    if (!item) { pl = null; render(); return; }
    const b = bridge();
    if (!b || typeof b.placeSong !== 'function') { pl = null; render(); return; }
    const jobId = 'pl-place-' + pl.saveIndex + '-' + Date.now().toString(36);
    item.placeJobId = jobId;
    savePlState();
    b.placeSong(jobId, item.path, cleanSongName(item.name), cleanFolderName(pl.title));
  }

  // ---- BUILDERS for playlist steps ----------------------------------------

  function buildPlResolving() {
    const box = el('div', 'dl-step dl-pl-step');
    box.appendChild(el('span', 'dl-spinner'));
    box.appendChild(el('h2', 'dl-title', 'Reading playlist\u2026'));
    const bar = el('span', 'dl-bar');
    bar.appendChild(el('i'));
    box.appendChild(bar);
    box.appendChild(el('p', 'dl-sub', 'Fetching the track list. This takes a moment.'));
    return box;
  }

  function buildPlError() {
    const box = el('div', 'dl-step dl-pl-step');
    const mark = el('span', 'dl-mark dl-mark-warn'); mark.appendChild(icon('i-info')); box.appendChild(mark);
    box.appendChild(el('h2', 'dl-title', 'Could not read playlist'));
    box.appendChild(el('p', 'dl-hint', pl.error || 'Unknown error.'));
    box.appendChild(button('Back', 'dl-primary', () => { pl = null; render(); }));
    return box;
  }

  /** Shared Spotify-style playlist page hero (cover + title + meta + action bar). */
  function buildPlHero(opts) {
    // opts: { title, meta, coverArt, actions: [{label, cls, fn}] }
    const wrap = el('div', 'dl-sp-page');

    // Full-width cover art square
    const coverArea = el('div', 'dl-sp-cover-area');
    const cover = el('div', 'dl-sp-cover');
    if (opts.coverArt) {
      cover.style.backgroundImage = 'url("' + opts.coverArt + '")';
    } else {
      cover.appendChild(icon('i-moon-music'));
    }
    coverArea.appendChild(cover);
    wrap.appendChild(coverArea);

    // Title + meta below cover
    const meta = el('div', 'dl-sp-meta');
    meta.appendChild(el('h2', 'dl-sp-title', opts.title || ''));
    if (opts.meta) meta.appendChild(el('div', 'dl-sp-subtitle', opts.meta));
    wrap.appendChild(meta);

    // Action bar (Download all / Cancel etc.)
    if (opts.actions && opts.actions.length) {
      const bar = el('div', 'dl-sp-action-bar');
      opts.actions.forEach((a) => {
        bar.appendChild(button(a.label, a.cls || 'dl-secondary dl-sp-act-btn', a.fn));
      });
      wrap.appendChild(bar);
    }
    return wrap;
  }

  function buildPlConfirm() {
    const n = pl.tracks.length;
    const typeLabel = pl.url ? 'YouTube playlist' : 'Imported playlist';
    const page = buildPlHero({
      title: pl.title,
      meta: n + '\u2009song' + (n === 1 ? '' : 's') + '\u2009\u00b7\u2009' + typeLabel,
      actions: [
        { label: 'Download all', cls: 'dl-primary dl-sp-act-btn', fn: startPlaylistDownloads },
        { label: 'Cancel',       cls: 'dl-secondary dl-sp-act-btn', fn: () => { pl = null; render(); } },
      ],
    });
    return page;
  }

  function buildPlDownloading() {
    const done  = pl.done + pl.failed;
    const total = pl.items.length;
    const pct   = total ? Math.round(done / total * 100) : 0;

    const skipped = pl.skipped || 0;
    const metaParts = [done + '\u2009/\u2009' + total + ' downloaded'];
    if (skipped) metaParts.push(skipped + '\u2009already on device');

    const page = buildPlHero({
      title: pl.title,
      meta: metaParts.join('\u2009\u00b7\u2009'),
    });

    // Progress bar beneath the meta — counts skipped as "settled"
    const settled = done + skipped;
    const realPct = total ? Math.round(settled / total * 100) : 0;
    const barWrap = el('div', 'dl-sp-bar-wrap');
    const barFill = el('div', 'dl-sp-bar-fill');
    barFill.style.width = realPct + '%';
    barWrap.appendChild(barFill);
    page.appendChild(barWrap);

    // Song rows — Spotify list style
    const list = el('div', 'dl-sp-song-list');
    pl.items.forEach((item, i) => {
      const row = el('div', 'dl-sp-song-row');
      if (item.jobId) row.setAttribute('data-job', item.jobId);
      row.setAttribute('data-idx', i);

      // Cover
      const thumb = el('div', 'dl-sp-thumb');
      if (item.art) thumb.style.backgroundImage = 'url("' + item.art + '")';
      else thumb.appendChild(icon('i-moon-music'));
      row.appendChild(thumb);

      // Name + status
      const text = el('div', 'dl-sp-song-text');
      const nameEl = el('div', 'dl-sp-song-name');
      if (item.name) {
        nameEl.textContent = item.name;
      } else {
        nameEl.appendChild(el('span', 'dl-sp-skel'));
      }
      text.appendChild(nameEl);

      if (item.status === 'dl') {
        const itemBarWrap = el('div', 'dl-sp-item-bar');
        const itemBarFill = el('div', 'dl-sp-item-bar-fill');
        const itemPct = item.percent != null && item.percent >= 0 ? Math.round(item.percent) : 0;
        itemBarFill.style.width = itemPct + '%';
        itemBarWrap.appendChild(itemBarFill);
        text.appendChild(itemBarWrap);

        const metaEl = el('div', 'dl-sp-item-meta');
        metaEl.appendChild(el('span', 'dl-sp-meta-pct', (item.percent != null && item.percent >= 0 ? itemPct + '%' : 'Downloading…')));
        if (item.speed) metaEl.appendChild(el('span', 'dl-sp-meta-speed', '· ' + item.speed));
        if (item.eta && item.eta > 0) metaEl.appendChild(el('span', 'dl-sp-meta-eta', '· ETA ' + formatEta(item.eta)));
        text.appendChild(metaEl);
      } else if (item.status === 'queued') {
        const metaEl = el('div', 'dl-sp-item-meta');
        metaEl.appendChild(el('span', 'dl-sp-meta-status', 'Queued'));
        text.appendChild(metaEl);
      } else if (item.status === 'failed') {
        if (item.error) {
          text.appendChild(el('div', 'dl-sp-song-err', item.error.split('\n')[0].slice(0, 55)));
        }
        const retryBtn = el('button', 'dl-sp-retry-btn', 'Retry');
        retryBtn.type = 'button';
        retryBtn.addEventListener('click', (ev) => {
          ev.stopPropagation();
          item.status = 'queued';
          item.error = '';
          item.percent = -1;
          pl.failed = Math.max(0, pl.failed - 1);
          plStartNext();
          render();
        });
        text.appendChild(retryBtn);
      } else if (item.status === 'done') {
        const metaEl = el('div', 'dl-sp-item-meta');
        metaEl.appendChild(el('span', 'dl-sp-meta-status', 'Completed'));
        text.appendChild(metaEl);
      }
      row.appendChild(text);

      // Right status icon — SVG not emoji
      const statusWrap = el('span', 'dl-sp-status');
      if (item.status === 'done') {
        statusWrap.classList.add('dl-sp-st-done');
        statusWrap.innerHTML = '<svg class="ico dl-sp-st-ico"><use href="#i-check"/></svg>';
      } else if (item.status === 'skipped') {
        // Already on device — show a faint bookmark icon + small label
        statusWrap.classList.add('dl-sp-st-skip');
        const skipWrap = el('span', 'dl-sp-st-skip-wrap');
        skipWrap.innerHTML = '<svg class="ico dl-sp-st-ico"><use href="#i-bookmark"/></svg>';
        skipWrap.appendChild(el('span', 'dl-sp-st-skip-lbl', 'Saved'));
        statusWrap.appendChild(skipWrap);
      } else if (item.status === 'failed') {
        statusWrap.classList.add('dl-sp-st-fail');
        statusWrap.innerHTML = '<svg class="ico dl-sp-st-ico"><use href="#i-close"/></svg>';
      } else if (item.status === 'dl') {
        statusWrap.classList.add('dl-sp-st-loading');
        statusWrap.appendChild(el('span', 'dl-sp-spin'));
      } else {
        statusWrap.classList.add('dl-sp-st-queued');
        statusWrap.innerHTML = '<svg class="ico dl-sp-st-ico" style="opacity:.3"><use href="#i-hourglass"/></svg>';
      }
      row.appendChild(statusWrap);
      list.appendChild(row);
    });
    page.appendChild(list);
    return page;
  }

  function buildPlEdit() {
    const successItems = pl.items.filter((it) => it.status === 'done');
    successItems.forEach((item) => { if (item.keep === undefined) item.keep = true; });

    const keptCount = () => successItems.filter((it) => it.keep).length;
    const skipped = pl.skipped || 0;

    const metaParts = [successItems.length + '\u2009new song' + (successItems.length === 1 ? '' : 's')];
    if (skipped) metaParts.push(skipped + '\u2009already on device');
    if (pl.failed) metaParts.push(pl.failed + '\u2009failed');

    const page = buildPlHero({ title: pl.title, meta: metaParts.join('\u2009\u00b7\u2009') });

    // ── Row 1: Select all | Deselect all ─────────────────────────────────
    const selRow = el('div', 'dl-sp-action-bar');
    const selAll = el('button', 'dl-secondary dl-sp-act-btn');
    selAll.type = 'button'; selAll.textContent = 'Select all';
    const deselAll = el('button', 'dl-secondary dl-sp-act-btn');
    deselAll.type = 'button'; deselAll.textContent = 'Deselect all';
    selRow.appendChild(selAll); selRow.appendChild(deselAll);
    page.appendChild(selRow);

    // ── Row 2: Save button + always-visible Discard link below ───────────
    const ctaWrap = el('div', 'dl-sp-cta-wrap');

    // Save button — disabled (not hidden) when 0 songs selected
    const saveBtn = el('button', 'dl-primary dl-sp-save-btn');
    saveBtn.type = 'button';
    saveBtn.addEventListener('click', savePlSongs);

    // Discard link — always visible, sits below the save button
    const discardBtn = el('button', 'dl-sp-discard-btn');
    discardBtn.type = 'button';
    discardBtn.textContent = 'Discard all downloads';
    discardBtn.addEventListener('click', () => { pl = null; render(); });

    const updateCta = () => {
      const k = keptCount();
      saveBtn.disabled = k === 0;
      saveBtn.textContent = k === 0
        ? 'No songs selected'
        : 'Save\u2002' + k + '\u2009song' + (k === 1 ? '' : 's');
    };
    updateCta();

    ctaWrap.appendChild(saveBtn);
    ctaWrap.appendChild(discardBtn);
    page.appendChild(ctaWrap);

    // ── Song list ─────────────────────────────────────────────────────────
    const list = el('div', 'dl-sp-song-list');

    // updateAll: re-reads item.keep from the data, updates each row's DOM.
    // Uses data-si attribute to map row→item safely (no index drift).
    const updateAll = () => {
      list.querySelectorAll('.dl-sp-edit-row').forEach((row) => {
        const si = parseInt(row.getAttribute('data-si'), 10);
        const item = successItems[si];
        if (!item) return;
        row.classList.toggle('dl-sp-row-skip', !item.keep);
        // Update toggle button icon
        const tb = row.querySelector('.dl-sp-toggle-btn');
        if (tb) tb.innerHTML = item.keep
          ? '<svg class="ico dl-sp-act-ico dl-sp-act-keep"><use href="#i-download"/></svg>'
          : '<svg class="ico dl-sp-act-ico dl-sp-act-skip"><use href="#i-close"/></svg>';
      });
      updateCta();
    };

    selAll.addEventListener('click', () => {
      successItems.forEach((it) => { it.keep = true; }); updateAll(); savePlState();
    });
    deselAll.addEventListener('click', () => {
      successItems.forEach((it) => { it.keep = false; }); updateAll(); savePlState();
    });

    successItems.forEach((item, si) => {
      const row = el('div', 'dl-sp-song-row dl-sp-edit-row' + (item.keep !== false ? '' : ' dl-sp-row-skip'));
      row.setAttribute('data-si', si);

      // Cover — tap = re-crop
      const thumb = el('button', 'dl-sp-thumb dl-sp-thumb-btn');
      thumb.type = 'button';
      thumb.setAttribute('aria-label', 'Re-crop cover');
      if (item.art) thumb.style.backgroundImage = 'url("' + item.art + '")';
      else thumb.appendChild(icon('i-moon-music'));
      thumb.addEventListener('click', () => openCrop(item));
      row.appendChild(thumb);

      // Name — display label only; input appears on pencil tap
      const textWrap = el('div', 'dl-sp-song-text');
      const nameDisp = el('div', 'dl-sp-song-name');
      nameDisp.textContent = item.name;
      const nameInput = el('input');
      nameInput.type = 'text';
      nameInput.className = 'dl-sp-name-input';
      nameInput.value = item.name;
      nameInput.setAttribute('aria-label', 'Song name');
      nameInput.style.display = 'none';   // hidden by style, not class, to avoid specificity fights
      nameInput.addEventListener('input', () => {
        item.name = cleanSongName(nameInput.value);
        nameDisp.textContent = item.name;
      });
      nameInput.addEventListener('blur', () => {
        nameInput.style.display = 'none';
        nameDisp.style.display  = '';
      });
      textWrap.appendChild(nameDisp);
      textWrap.appendChild(nameInput);
      row.appendChild(textWrap);
      nameInput.addEventListener('input', () => { savePlState(); });

      // Right: pencil + keep/skip toggle
      const actions = el('div', 'dl-sp-row-actions');

      const pencilBtn = el('button', 'dl-sp-icon-action');
      pencilBtn.type = 'button';
      pencilBtn.setAttribute('aria-label', 'Edit song name');
      pencilBtn.innerHTML = '<svg class="ico dl-sp-act-ico"><use href="#i-pencil"/></svg>';
      pencilBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        nameDisp.style.display  = 'none';
        nameInput.style.display = '';
        nameInput.focus(); nameInput.select();
      });
      actions.appendChild(pencilBtn);

      const toggleBtn = el('button', 'dl-sp-icon-action dl-sp-toggle-btn');
      toggleBtn.type = 'button';
      toggleBtn.innerHTML = item.keep !== false
        ? '<svg class="ico dl-sp-act-ico dl-sp-act-keep"><use href="#i-download"/></svg>'
        : '<svg class="ico dl-sp-act-ico dl-sp-act-skip"><use href="#i-close"/></svg>';
      toggleBtn.setAttribute('aria-label', item.keep !== false ? 'Remove' : 'Add');
      toggleBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        item.keep = !(item.keep !== false);
        row.classList.toggle('dl-sp-row-skip', !item.keep);
        toggleBtn.innerHTML = item.keep
          ? '<svg class="ico dl-sp-act-ico dl-sp-act-keep"><use href="#i-download"/></svg>'
          : '<svg class="ico dl-sp-act-ico dl-sp-act-skip"><use href="#i-close"/></svg>';
        updateCta();
        savePlState();
      });
      actions.appendChild(toggleBtn);

      row.appendChild(actions);
      list.appendChild(row);
    });
    page.appendChild(list);
    return page;
  }

  function buildPlSaving() {
    const done  = pl.saveIndex || 0;
    const total = (pl.saving || []).length;
    const box = el('div', 'dl-step dl-pl-step');
    const mark = el('span', 'dl-mark'); mark.appendChild(icon('i-moon-music')); box.appendChild(mark);
    box.appendChild(el('h2', 'dl-title', 'Saving to \u201c' + pl.title + '\u201d\u2026'));
    box.appendChild(el('p', 'dl-hint', done + ' of ' + total + ' saved'));
    const barWrap = el('div', 'dl-pl-bar-wrap');
    const barFill = el('div', 'dl-pl-bar-fill');
    barFill.style.width = (total ? Math.round(done / total * 100) : 0) + '%';
    barWrap.appendChild(barFill); box.appendChild(barWrap);
    return box;
  }

  // Hook onSongDownloadStatus to intercept pl- jobs before the wizard sees them.
  const _prevStatus = root.onSongDownloadStatus;
  root.onSongDownloadStatus = function (jobId, status, message) {
    if (typeof jobId === 'string') {
      if (jobId.startsWith('pl-dl-')    && onPlSongStatus(jobId, status, message)) return;
      if (jobId.startsWith('pl-place-') && onPlPlaceDone(jobId, status === 'done')) return;
    }
    if (typeof _prevStatus === 'function') _prevStatus(jobId, status, message);
  };

  // Called from native side (MainActivity) when another app shares a link (e.g. YouTube "Share" button)
  root.onIncomingShareLink = function (url) {
    if (!url || typeof url !== 'string') return;
    if (root.SpotifyUI && typeof root.SpotifyUI.setView === 'function') {
      root.SpotifyUI.setView('download');
    }
    if (pl) {
      const b = bridge();
      if (b && typeof b.cancelSongDownload === 'function') {
        try { b.cancelSongDownload(); } catch (e) {}
      }
      pl = null;
    }
    if (wizard && wizard.state) {
      if (wizard.state.step === 'done') wizard.again();
      else if (wizard.state.step !== 'paste') wizard.leave();
    }
    takeClipboardText(url);
  };

  // Called from native side (MainActivity) when a .moonlight file is opened
  root.onIncomingMoonlightFile = function (content, fileName) {
    if (!content) return;
    if (root.SpotifyUI && typeof root.SpotifyUI.setView === 'function') {
      root.SpotifyUI.setView('download');
    }
    if (pl) {
      const b = bridge();
      if (b && typeof b.cancelSongDownload === 'function') {
        try { b.cancelSongDownload(); } catch (e) {}
      }
      pl = null;
    }
    if (wizard && wizard.state) {
      if (wizard.state.step === 'done') wizard.again();
      else if (wizard.state.step !== 'paste') wizard.leave();
    }
    const fallbackTitle = (fileName || 'Playlist').replace(/\.moonlight$/i, '').replace(/\.[^.]+$/, '');
    const res = parsePlaylistLinksText(content, fallbackTitle);
    if (res && res.links && res.links.length > 0) {
      startCustomPlaylistFlow(res.title || fallbackTitle, res.links, true);
    } else {
      if (wizard && typeof wizard.setMessage === 'function') {
        wizard.setMessage('No valid download links found in ' + (fileName || 'file'));
        render();
      }
    }
  };
  if (typeof window !== 'undefined') window.onIncomingMoonlightFile = root.onIncomingMoonlightFile;

  root.onSongDownloadProgress = function (jobId, data) {
    const d = typeof data === 'string' ? JSON.parse(data) : (data || {});
    // 1. If currently in playlist download step:
    if (pl && pl.step === 'pl-downloading') {
      const item = pl.items && pl.items.find((it) => it.jobId === jobId);
      if (item) {
        if (typeof d.percent === 'number') item.percent = d.percent;
        if (typeof d.eta === 'number') item.eta = d.eta;
        if (d.speed) item.speed = d.speed;
        if (d.downloaded) item.downloaded = d.downloaded;
        if (d.total) item.total = d.total;

        // Targeted DOM update
        const row = stageEl.querySelector('[data-job="' + jobId + '"]');
        if (row) {
          const fill = row.querySelector('.dl-sp-item-bar-fill');
          if (fill && item.percent >= 0) fill.style.width = Math.min(100, Math.max(0, Math.round(item.percent))) + '%';
          const pctEl = row.querySelector('.dl-sp-meta-pct');
          if (pctEl && item.percent >= 0) pctEl.textContent = Math.round(item.percent) + '%';
          const speedEl = row.querySelector('.dl-sp-meta-speed');
          if (speedEl && item.speed) speedEl.textContent = '· ' + item.speed;
          const etaEl = row.querySelector('.dl-sp-meta-eta');
          if (etaEl && item.eta > 0) etaEl.textContent = '· ETA ' + formatEta(item.eta);
        }
      }
      return;
    }

    // 2. Wizard single song download:
    if (wizard && typeof wizard.progress === 'function') {
      const item = wizard.progress(jobId, d);
      if (item) {
        const titleEl = stageEl.querySelector('.dl-download-title');
        const pct = item.percent >= 0 ? Math.min(100, Math.max(0, Math.round(item.percent))) : null;
        if (titleEl && pct !== null) {
          titleEl.textContent = 'Downloading… ' + pct + '%';
        }
        const bar = stageEl.querySelector('.dl-progress-bar');
        if (bar && pct !== null) {
          bar.classList.add('dl-determinate');
          const fill = bar.querySelector('i');
          if (fill) fill.style.width = pct + '%';
        }
        const metaEl = stageEl.querySelector('.dl-progress-meta');
        if (metaEl) {
          const metaParts = [];
          if (item.downloaded && item.total) metaParts.push(item.downloaded + ' of ' + item.total);
          else if (item.downloaded) metaParts.push(item.downloaded);
          if (item.speed) metaParts.push(item.speed);
          if (item.eta && item.eta > 0) metaParts.push('ETA ' + formatEta(item.eta));
          metaEl.textContent = metaParts.join(' · ');
        }
      }
    }
  };
  if (typeof window !== 'undefined') window.onSongDownloadProgress = root.onSongDownloadProgress;

  const BUILDERS = {
    paste: buildPaste, download: buildDownload, name: buildName, playlist: buildPlaylist,
    newplaylist: buildNewPlaylist, placing: buildPlacing, placefail: buildPlaceFail, done: buildDone,
    'pl-resolving': buildPlResolving, 'pl-error': buildPlError, 'pl-confirm': buildPlConfirm,
    'pl-downloading': buildPlDownloading, 'pl-edit': buildPlEdit, 'pl-saving': buildPlSaving,
  };

  const PL_STORAGE_KEY = 'moonlight_pl_dl_v1';

  function savePlState() {
    try {
      if (typeof localStorage === 'undefined') return;
      if (!pl || pl.step === 'pl-error') {
        localStorage.removeItem(PL_STORAGE_KEY);
        return;
      }
      const items = Array.isArray(pl.items) ? pl.items : [];
      const savingIndices = Array.isArray(pl.saving)
        ? pl.saving.map((it) => items.indexOf(it)).filter((i) => i >= 0)
        : [];
      localStorage.setItem(PL_STORAGE_KEY, JSON.stringify({
        url: String(pl.url || ''),
        step: String(pl.step || ''),
        title: String(pl.title || ''),
        tracks: Array.isArray(pl.tracks) ? pl.tracks.slice() : [],
        queueIndex: Number(pl.queueIndex) || 0,
        skipped: Number(pl.skipped) || 0,
        done: Number(pl.done) || 0,
        failed: Number(pl.failed) || 0,
        saveIndex: Number(pl.saveIndex) || 0,
        savingIndices,
        items: items.map((it) => ({
          url: String(it.url || ''),
          jobId: String(it.jobId || ''),
          name: String(it.name || ''),
          path: String(it.path || ''),
          crop: it.crop && typeof it.crop === 'object' ? { x: Number(it.crop.x) || 0, y: Number(it.crop.y) || 0, size: Number(it.crop.size) || 1 } : null,
          status: String(it.status || 'queued'),
          error: String(it.error || ''),
          keep: it.keep !== false,
          dupeName: String(it.dupeName || ''),
          placeJobId: String(it.placeJobId || ''),
        })),
      }));
    } catch (e) {}
  }

  function loadPlState() {
    try {
      if (typeof localStorage === 'undefined') return null;
      const raw = localStorage.getItem(PL_STORAGE_KEY);
      return raw ? JSON.parse(raw) : null;
    } catch (e) { return null; }
  }

  function restorePlState(saved, { isStaged, activeJobs, bufferedResults, onCrop } = {}) {
    if (!saved || !saved.step || saved.step === 'pl-error') return false;
    const b = bridge();
    if (saved.step === 'pl-resolving') {
      if (saved.url) startPlaylistFlow(saved.url);
      return !!saved.url;
    }
    const activeSet = new Set(Array.isArray(activeJobs) ? activeJobs : []);
    const buffered = bufferedResults && typeof bufferedResults === 'object' ? bufferedResults : {};
    const items = (Array.isArray(saved.items) ? saved.items : []).map((it) => ({
      url: String(it.url || ''),
      jobId: String(it.jobId || ''),
      name: String(it.name || ''),
      path: String(it.path || ''),
      fullArt: '',
      art: '',
      crop: it.crop && typeof it.crop === 'object' ? { x: Number(it.crop.x) || 0, y: Number(it.crop.y) || 0, size: Number(it.crop.size) || 1 } : null,
      status: String(it.status || 'queued'),
      error: String(it.error || ''),
      keep: it.keep !== false,
      dupeName: String(it.dupeName || ''),
      placeJobId: String(it.placeJobId || ''),
      percent: it.status === 'done' ? 100 : -1,
      eta: -1,
      speed: '',
      downloaded: '',
      total: '',
    }));

    pl = {
      url: String(saved.url || ''),
      step: String(saved.step),
      title: String(saved.title || 'Playlist'),
      tracks: Array.isArray(saved.tracks) ? saved.tracks.slice() : [],
      items,
      queueIndex: Number(saved.queueIndex) || 0,
      skipped: 0,
      done: 0,
      failed: 0,
      saveIndex: Number(saved.saveIndex) || 0,
      saving: [],
    };

    if (pl.step === 'pl-confirm') {
      savePlState();
      return true;
    }

    const savingIndices = Array.isArray(saved.savingIndices) ? saved.savingIndices : [];
    const savingSet = new Set(savingIndices);
    const toReplayDl = [];
    items.forEach((item, idx) => {
      if (item.status === 'done') {
        if (pl.step === 'pl-saving' && savingSet.has(idx)) {
          return;
        }
        const ok = item.path && (!isStaged || isStaged(item.path));
        if (!ok) {
          item.status = 'queued';
          item.path = '';
          item.jobId = '';
          item.crop = null;
        } else {
          if (item.crop && onCrop) {
            try { onCrop(item.path, item.crop); } catch (e) {}
          }
          if (b && typeof b.getArtwork === 'function') {
            try { const a = b.getArtwork(item.path); item.fullArt = a || ''; item.art = item.fullArt; } catch (e) {}
          }
        }
      } else if (item.status === 'dl') {
        if (item.jobId && buffered[item.jobId]) {
          toReplayDl.push(item.jobId);
        } else if (!item.jobId || !activeSet.has(item.jobId)) {
          item.status = 'queued';
          item.jobId = '';
          item.error = '';
        }
      }
    });

    const recount = () => {
      pl.done = items.filter((it) => it.status === 'done').length;
      pl.failed = items.filter((it) => it.status === 'failed').length;
      pl.skipped = items.filter((it) => it.status === 'skipped').length;
    };
    recount();

    if (pl.step === 'pl-downloading') {
      const firstQueued = items.findIndex((it) => it.status === 'queued');
      pl.queueIndex = firstQueued >= 0 ? firstQueued : items.length;
      toReplayDl.forEach((jid) => {
        const res = buffered[jid];
        if (res) onPlSongStatus(jid, res.status, res.message);
      });
      if (pl && pl.step === 'pl-downloading') {
        const activeCount = items.filter((it) => it.status === 'dl').length;
        const slots = Math.max(0, PL_CONCURRENCY - activeCount);
        for (let s = 0; s < slots; s++) plStartNext();
        plCheckDone();
      }
      savePlState();
      return true;
    }

    if (pl.step === 'pl-edit') {
      savePlState();
      return true;
    }

    if (pl.step === 'pl-saving') {
      pl.saving = savingIndices.map((idx) => items[idx]).filter(Boolean);
      pl.saveIndex = Math.max(0, Math.min(pl.saveIndex, pl.saving.length));
      const cur = pl.saving[pl.saveIndex];
      if (!cur) {
        pl = null;
        savePlState();
        return false;
      }
      if (cur.placeJobId && buffered[cur.placeJobId]) {
        onPlPlaceDone(cur.placeJobId, buffered[cur.placeJobId].status === 'done');
      } else if (!cur.placeJobId || !activeSet.has(cur.placeJobId)) {
        if (cur.path && (!isStaged || isStaged(cur.path))) {
          placeSaved();
        } else {
          pl.saveIndex++;
          placeSaved();
        }
      }
      savePlState();
      return true;
    }

    savePlState();
    return true;
  }

  function render() {
    savePlState();
    const s = wizard.state;
    // A step that is redrawn because something happened in the background (the next song finished
    // downloading) must not take the keyboard away from a field being typed in.
    const active = document.activeElement;
    const keep = active && active.getAttribute ? active.getAttribute('data-keep') : null;
    const selStart = keep ? active.selectionStart : 0;
    const selEnd = keep ? active.selectionEnd : 0;

    stageEl.textContent = '';
    const step = pl ? pl.step : s.step;
    stageEl.setAttribute('data-step', step);
    stageEl.appendChild((BUILDERS[step] || BUILDERS['paste'])(s));

    if (keep) {
      const again = stageEl.querySelector('[data-keep="' + keep + '"]');
      if (again) {
        again.focus();
        try { again.setSelectionRange(selStart, selEnd); } catch (e) { /* not essential */ }
      }
    }
  }

  const isShown = () => !!panel && panel.getAttribute('data-view') === 'download' && !panel.classList.contains('hidden');
  const openTab = () => {
    if (root.SpotifyUI && root.SpotifyUI.setView) root.SpotifyUI.setView('download');
    else render();
  };
  const closeTab = () => {
    if (isShown() && root.SpotifyUI && root.SpotifyUI.setView) root.SpotifyUI.setView('library');
  };

  function cancelAnyDownload() {
    let hadWork = false;
    let plTitle = '';
    const b = bridge();
    if (pl) {
      hadWork = true;
      plTitle = pl.title || 'Playlist';
      pl = null;
    }
    if (wizard) {
      if (wizard.state.step !== 'paste') {
        hadWork = true;
        wizard.leave();
      } else {
        wizard.leave();
      }
    }
    if (hadWork && b) {
      try { if (typeof b.cancelSongDownload === 'function') b.cancelSongDownload(); } catch (e) {}
      if (plTitle && typeof b.notifyPlaylistProgress === 'function') {
        try { b.notifyPlaylistProgress(plTitle, 0, 0); } catch (e) {}
      }
      try { if (typeof b.discardStagedSongs === 'function') b.discardStagedSongs(); } catch (e) {}
    }
    if (root.DownloadQueue && typeof root.DownloadQueue.clearFinished === 'function') {
      if (root.DownloadQueue.clearFinished()) hadWork = true;
    }
    render();
    if (!hadWork && root.SpotifyUI && typeof root.SpotifyUI.setView === 'function') {
      root.SpotifyUI.setView('library');
    }
  }

  root.onDownloadCancelledFromNotification = function () {
    if (pl) {
      pl = null;
    }
    if (wizard && typeof wizard.leave === 'function') {
      wizard.leave();
    }
    render();
  };
  if (typeof window !== 'undefined') window.onDownloadCancelledFromNotification = root.onDownloadCancelledFromNotification;

  const topCancelBtn = document.getElementById('dl-cancel-btn');
  if (topCancelBtn) {
    topCancelBtn.addEventListener('click', (e) => {
      e.stopPropagation();
      cancelAnyDownload();
    });
  }

  // Switching away from the Download tab keeps single-song downloads and wizard steps alive in the background.
  // The playlists and covers are re-read each time the tab comes into view.
  let wasShown = isShown();
  if (panel && typeof MutationObserver === 'function') {
    new MutationObserver(() => {
      const shown = isShown();
      if (shown && !wasShown) render();
      if (!shown && wasShown) { dupes = null; closeCrop(); }
      wasShown = shown;
    }).observe(panel, { attributes: true, attributeFilter: ['data-view', 'class'] });
  }
  if (panel && panel.addEventListener) {
    panel.addEventListener('sp-view-peek', (e) => {
      if (e && e.detail && e.detail.view === 'download') render();
    });
  }

  (function restoreDownloadsOnStartup() {
    const b = bridge();
    let sync = null;
    if (b && typeof b.getSongDownloadSyncState === 'function') {
      try { sync = JSON.parse(b.getSongDownloadSyncState() || '{}'); } catch (e) { sync = null; }
    }
    if (sync && sync.cancelled) {
      saveWizardState(null);
      try { if (typeof localStorage !== 'undefined') localStorage.removeItem(PL_STORAGE_KEY); } catch (e) {}
      return;
    }
    const bufferedResults = {};
    if (sync && Array.isArray(sync.results)) {
      sync.results.forEach((r) => { if (r && r.jobId) bufferedResults[r.jobId] = r; });
    }
    const restoreOpts = {
      isStaged: (p) => !!(b && typeof b.isStagedFile === 'function' && b.isStagedFile(p)),
      activeJobs: (sync && Array.isArray(sync.activeJobs)) ? sync.activeJobs : [],
      bufferedResults,
      onCrop: (p, crop) => {
        try { if (b && typeof b.songStageCrop === 'function' && crop) b.songStageCrop(p, crop.x, crop.y, crop.size); } catch (e) {}
      },
    };
    const saved = loadWizardState();
    if (saved) wizard.restore(saved, restoreOpts);
    const savedPl = loadPlState();
    if (savedPl) restorePlState(savedPl, restoreOpts);
  })();

  render();

  root.SongDownload = Object.assign({}, api, {
    open: openTab,
    close: closeTab,
    isOpen: isShown,
    wizard,
    closeCrop,
  });
})(typeof window !== 'undefined' ? window : this);
