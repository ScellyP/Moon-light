/* ============================================================================
   Add songs to a playlist ("Add to this playlist")
   ============================================================================
   A full-screen picker that lists EVERY song on the phone (the one shared Songs library) with its artwork,
   title and artist, a search box at the bottom and a + button on each row. The playlist it adds to is fixed
   for as long as the picker is open (nothing here changes which playlist is shown behind it).

     window.PlaylistPicker.open(key, title)   key: 'name:<playlist>' or 'list:<id>' (see NovelAudio.getPlaylistInfo)
     window.PlaylistPicker.close() / .isOpen()

   A + only ADDS A REFERENCE to the playlist's record (at the end, in the order tapped): the music file is never
   copied, moved or deleted. A song already in the playlist shows a check instead, so it cannot be added twice.
   Long libraries are drawn 60 rows at a time while scrolling; artwork is asked a few songs at a time so typing
   and scrolling never wait for it. The playlist behind the picker is redrawn once, when the picker closes.
   Needs window.NovelAudio (audio-player.js); messages use SongMenu.toast when it exists.
   ========================================================================= */
(function (root) {
  'use strict';

  const doc = root.document;
  if (!doc) return;

  const CHUNK = 60;
  let layer = null, list = null, input = null, subNode = null;
  let selectBar = null, pill = null, cancelPill = null, selectAllPill = null, addPill = null;
  let chipsBar = null, allChip = null, likedChip = null;
  let ctx = null;            // { key, title, inList: Set, was: Set, written: Set, wanted: Map, query, shown: [tracks], drawn, selected: Set, selecting: boolean, filter: string }
  let searchTimer = 0;

  const audio = () => root.NovelAudio || null;
  let worker = 0;
  const buttons = new Map();     // song id -> { btn, track, row } (only for rows that are drawn)

  function el(tag, cls, text) {
    const n = doc.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined) n.textContent = text;
    return n;
  }

  function icon(id, extra) {
    const NS = 'http://www.w3.org/2000/svg';
    const svg = doc.createElementNS(NS, 'svg');
    svg.setAttribute('class', 'ico' + (extra ? ' ' + extra : ''));
    svg.setAttribute('aria-hidden', 'true');
    const use = doc.createElementNS(NS, 'use');
    use.setAttribute('href', '#' + id);
    svg.appendChild(use);
    return svg;
  }

  function button(cls, label) {
    const b = el('button', cls);
    b.type = 'button';
    if (label) b.setAttribute('aria-label', label);
    return b;
  }

  function toast(message) {
    if (root.SongMenu && root.SongMenu.toast) root.SongMenu.toast(message);
  }

  /* ---- artwork, a few songs at a time (the app keeps its own disk cache) ---- */
  const artCache = {};
  const artQueue = [];
  let artTimer = 0;
  let seen = null;                // IntersectionObserver: artwork is only asked for rows that are (nearly) on screen
  const rowJobs = new WeakMap();  // row element -> { tile, track }
  const nextFrame = (f) => (typeof root.requestAnimationFrame === 'function' ? root.requestAnimationFrame(f) : root.setTimeout(f, 16));

  function artFor(track) {
    if (Object.prototype.hasOwnProperty.call(artCache, track.path)) return artCache[track.path];
    const b = root.AndroidBridge;
    let uri = '';
    try { uri = b && typeof b.getArtwork === 'function' ? (b.getArtwork(track.path) || '') : ''; } catch (e) { uri = ''; }
    artCache[track.path] = uri;
    return uri;
  }

  // One picture per animation frame, so scrolling and typing never wait for a batch of them.
  function drainArt() {
    artTimer = 0;
    while (artQueue.length) {
      const job = artQueue.shift();
      if (job.tile.isConnected === false) continue;       // the list was redrawn meanwhile
      const uri = artFor(job.track);
      if (uri) { job.tile.style.setProperty('--pp-cover', 'url("' + uri + '")'); job.tile.setAttribute('data-pp-cover', '1'); }
      break;
    }
    if (artQueue.length) scheduleArt();
  }

  function scheduleArt() {
    if (artTimer) return;
    artTimer = -1;                                  // (a timer that fires at once must not be overwritten below)
    const id = nextFrame(drainArt);
    if (artTimer === -1) artTimer = id;
  }

  function queueArt(tile, track) {
    artQueue.push({ tile: tile, track: track });
    scheduleArt();
  }

  function onSeen(entries) {
    entries.forEach((e) => {
      if (!e.isIntersecting) return;
      const job = rowJobs.get(e.target);
      if (seen) seen.unobserve(e.target);
      if (job) queueArt(job.tile, job.track);
    });
  }

  /* ---- filter & multi-select helpers ---- */
  function setFilter(type) {
    if (!ctx) return;
    const filter = type === 'liked' ? 'liked' : 'all';
    if (ctx.filter === filter) return;
    ctx.filter = filter;
    if (allChip) allChip.classList.toggle('active', filter === 'all');
    if (likedChip) likedChip.classList.toggle('active', filter === 'liked');
    ctx.shown = sourceTracks(ctx.query);
    renderList();
    list.scrollTop = 0;
    if (ctx.selecting) updateSelectLabel();
  }

  function getSelectableShown() {
    if (!ctx) return [];
    return ctx.shown.filter((track) => !ctx.inList.has(track.id));
  }

  function setSelecting(on) {
    if (!ctx) return;
    ctx.selecting = !!on;
    ctx.selected.clear();
    layer.classList.toggle('selecting', ctx.selecting);
    if (list) {
      Array.prototype.forEach.call(list.children, (row) => row.classList.remove('picked'));
    }
    if (pill) pill.classList.toggle('hidden', ctx.selecting);
    if (selectAllPill) selectAllPill.classList.toggle('hidden', !ctx.selecting);
    if (addPill) addPill.classList.toggle('hidden', !ctx.selecting);
    if (cancelPill) cancelPill.classList.toggle('hidden', !ctx.selecting);
    updateSelectLabel();
  }

  function updateSelectLabel() {
    if (!ctx || !addPill || !selectAllPill) return;
    const n = ctx.selected.size;
    addPill.textContent = n ? 'Add (' + n + ')' : 'Add songs';
    addPill.disabled = n === 0;
    const selectable = getSelectableShown();
    const allSelected = selectable.length > 0 && selectable.every((t) => ctx.selected.has(t.id));
    selectAllPill.textContent = allSelected ? 'Deselect all' : 'Select all';
  }

  function toggleSelectAll() {
    if (!ctx) return;
    const selectable = getSelectableShown();
    if (!selectable.length) return;
    const allSelected = selectable.every((t) => ctx.selected.has(t.id));
    if (allSelected) {
      selectable.forEach((t) => ctx.selected.delete(t.id));
    } else {
      selectable.forEach((t) => ctx.selected.add(t.id));
    }
    if (list) {
      Array.prototype.forEach.call(list.children, (row) => {
        const id = row.getAttribute('data-id');
        if (id && !ctx.inList.has(id)) {
          row.classList.toggle('picked', ctx.selected.has(id));
        }
      });
    }
    updateSelectLabel();
  }

  function togglePicked(row, trackId) {
    if (!ctx || !ctx.selecting) return;
    if (ctx.inList.has(trackId)) {
      toast('Already in this playlist');
      return;
    }
    if (ctx.selected.has(trackId)) {
      ctx.selected.delete(trackId);
      row.classList.remove('picked');
    } else {
      ctx.selected.add(trackId);
      row.classList.add('picked');
    }
    updateSelectLabel();
  }

  function addSelectedBatch() {
    if (!ctx || !ctx.selected.size) return;
    const ids = Array.from(ctx.selected);
    let count = 0;
    ids.forEach((id) => {
      if (!ctx.inList.has(id)) {
        ctx.inList.add(id);
        ctx.wanted.set(id, true);
        count++;
        const item = buttons.get(id);
        if (item) {
          markAdded(item.btn, item.track, true);
          if (item.row) item.row.classList.add('in-list');
        }
      }
    });
    kick();
    setSelecting(false);
    if (count > 0) {
      toast('Added ' + count + (count === 1 ? ' song' : ' songs') + ' to \u201c' + ctx.title + '\u201d');
      ids.forEach((id) => ctx.was.add(id));
      const a = audio();
      if (a && a.refreshPlaylists) a.refreshPlaylists();
    }
  }

  /* ---- the screen ---- */
  function build() {
    if (layer) return;
    layer = el('div', 'dyn-colours hidden');
    layer.id = 'pp-layer';
    layer.setAttribute('role', 'dialog');
    layer.setAttribute('aria-label', 'Add to this playlist');

    const bar = el('div', 'pp-bar');
    const back = button('pp-back', 'Back');
    back.appendChild(icon('i-chev-left'));
    back.addEventListener('click', () => {
      if (ctx && ctx.selecting) setSelecting(false);
      else close();
    });
    const head = el('div', 'pp-head');
    head.appendChild(el('div', 'pp-title', 'Add to this playlist'));
    subNode = el('div', 'pp-sub');
    head.appendChild(subNode);
    const done = button('pp-done', 'Done');
    done.textContent = 'Done';
    done.addEventListener('click', close);
    bar.appendChild(back);
    bar.appendChild(head);
    bar.appendChild(done);
    layer.appendChild(bar);

    chipsBar = el('div', 'pp-chips');
    allChip = button('pp-chip active', 'Show all songs');
    allChip.textContent = 'All songs';
    allChip.addEventListener('click', () => setFilter('all'));
    likedChip = button('pp-chip', 'Show liked songs');
    likedChip.textContent = 'Liked songs';
    likedChip.addEventListener('click', () => setFilter('liked'));
    chipsBar.appendChild(allChip);
    chipsBar.appendChild(likedChip);
    layer.appendChild(chipsBar);

    selectBar = el('div', 'pp-selectbar');
    pill = button('pp-pill', 'Select songs');
    pill.textContent = 'Select';
    pill.addEventListener('click', () => setSelecting(true));
    selectAllPill = button('pp-pill hidden', 'Select all songs');
    selectAllPill.textContent = 'Select all';
    selectAllPill.addEventListener('click', toggleSelectAll);
    addPill = button('pp-pill primary hidden', 'Add the selected songs');
    addPill.textContent = 'Add songs';
    addPill.disabled = true;
    addPill.addEventListener('click', addSelectedBatch);
    cancelPill = button('pp-pill hidden', 'Cancel selection');
    cancelPill.textContent = 'Cancel';
    cancelPill.addEventListener('click', () => setSelecting(false));
    selectBar.appendChild(pill);
    selectBar.appendChild(selectAllPill);
    selectBar.appendChild(addPill);
    selectBar.appendChild(cancelPill);
    layer.appendChild(selectBar);

    list = el('div', 'pp-list');
    if (typeof root.IntersectionObserver === 'function') {
      try { seen = new root.IntersectionObserver(onSeen, { root: list, rootMargin: '240px 0px' }); } catch (e) { seen = null; }
    }
    list.addEventListener('scroll', () => {
      if (ctx && ctx.drawn < ctx.shown.length && list.scrollTop + list.clientHeight >= list.scrollHeight - 800) drawMore();
    });
    layer.appendChild(list);

    const search = el('div', 'pp-search');
    search.appendChild(icon('i-search'));
    input = el('input', 'pp-input');
    input.type = 'search';
    input.placeholder = 'What would you like to add?';
    input.setAttribute('aria-label', 'Search your songs');
    input.setAttribute('enterkeyhint', 'search');
    input.setAttribute('autocomplete', 'off');
    input.addEventListener('input', () => {
      if (searchTimer) root.clearTimeout(searchTimer);
      searchTimer = root.setTimeout(() => { searchTimer = 0; runSearch(); }, 200);
    });
    input.addEventListener('keydown', (e) => { if (e.key === 'Enter' && input.blur) input.blur(); });
    search.appendChild(input);
    layer.appendChild(search);
    doc.body.appendChild(layer);
    if (root.SpotifyUI && root.SpotifyUI.syncTint) root.SpotifyUI.syncTint();      // the song colours, if a song is loaded
  }

  function sourceTracks(query) {
    const a = audio();
    if (!a) return [];
    let tracks = String(query || '').trim() ? (a.searchTracks ? a.searchTracks(query) : []) : (a.getTracks ? a.getTracks() : []);
    if (ctx && ctx.filter === 'liked') {
      const isLiked = (id) => (a.isLiked ? a.isLiked(id) : false);
      tracks = tracks.filter((t) => isLiked(t.id));
    }
    return tracks;
  }

  function runSearch() {
    if (!ctx) return;
    ctx.query = input.value;
    ctx.shown = sourceTracks(ctx.query);
    renderList();
    list.scrollTop = 0;
  }

  function renderList() {
    list.replaceChildren();
    artQueue.length = 0;
    buttons.clear();
    if (seen) seen.disconnect();
    ctx.drawn = 0;
    if (!ctx.shown.length) {
      if (ctx.filter === 'liked') {
        list.appendChild(el('div', 'pp-empty', 'No liked songs found. Heart some songs first!'));
        return;
      }
      const total = (audio() && audio().getTracks ? audio().getTracks().length : 0);
      list.appendChild(el('div', 'pp-empty', total
        ? 'No songs match \u201c' + String(ctx.query).trim().slice(0, 40) + '\u201d.'
        : 'No songs on this phone yet. Download some from the Download tab, then come back.'));
      return;
    }
    drawMore();
  }

  function drawMore() {
    const end = Math.min(ctx.shown.length, ctx.drawn + CHUNK);
    for (let i = ctx.drawn; i < end; i++) list.appendChild(makeRow(ctx.shown[i]));
    ctx.drawn = end;
  }

  function markAdded(btn, track, pop) {
    btn.className = 'pp-add done' + (pop ? ' pop' : '');
    btn.replaceChildren(icon('i-check'));
    btn.setAttribute('aria-label', 'In the playlist, tap to take out: ' + (track.title || 'song'));
    btn.setAttribute('aria-pressed', 'true');
  }

  // Writes the wanted changes to the playlist one song per task, so taps and scrolling stay smooth in between.
  function kick() {
    if (worker) return;
    worker = -1;                                    // (a timer that fires at once must not be overwritten below)
    const id = root.setTimeout(step, 0);
    if (worker === -1) worker = id;
  }

  function writeOne() {
    const next = ctx.wanted.entries().next();
    if (next.done) return false;
    const id = next.value[0], want = next.value[1];
    ctx.wanted.delete(id);
    if (ctx.written.has(id) === want) return true;              // already in that state on the phone (a tap and an undo)
    const a = audio();
    const ok = a && (want ? a.addSongToPlaylist(ctx.key, id, true) : (a.removeSongFromPlaylist && a.removeSongFromPlaylist(ctx.key, id, true)));
    if (ok) {
      if (want) ctx.written.add(id); else ctx.written.delete(id);
      return true;
    }
    // It did not work: the button goes back to what is really in the playlist, and says so.
    if (want) ctx.inList.delete(id); else ctx.inList.add(id);
    const item = buttons.get(id);
    if (item) {
      if (want) markAddable(item.btn, item.track, true); else markAdded(item.btn, item.track, true);
      if (item.row) item.row.classList.toggle('in-list', !want);
    }
    toast(want ? 'Could not add the song' : 'Could not take the song out');
    return true;
  }

  function step() {
    worker = 0;
    if (!ctx) return;
    writeOne();
    if (ctx.wanted.size) kick();
  }

  function markAddable(btn, track, pop) {
    btn.className = 'pp-add' + (pop ? ' pop' : '');
    btn.replaceChildren(icon('i-circle-plus'));
    btn.setAttribute('aria-label', 'Add to playlist: ' + (track.title || 'song'));
    btn.setAttribute('aria-pressed', 'false');
  }

  function makeRow(track) {
    const row = el('div', 'pp-row');
    row.setAttribute('data-id', track.id);
    if (ctx.selected && ctx.selected.has(track.id)) row.classList.add('picked');
    if (ctx.inList.has(track.id)) row.classList.add('in-list');

    const check = el('div', 'pp-check-box');
    check.appendChild(icon('i-check'));
    row.appendChild(check);

    const tile = el('div', 'pp-art');
    tile.appendChild(icon('i-moon-music'));
    row.appendChild(tile);

    const text = el('div', 'pp-text');
    text.appendChild(el('div', 'pp-name', track.title || 'Unknown song'));
    if (track.artist) text.appendChild(el('div', 'pp-artist', track.artist));
    row.appendChild(text);

    const add = button('pp-add', 'Add to playlist: ' + (track.title || 'song'));
    add.appendChild(icon('i-circle-plus'));
    if (ctx.inList.has(track.id)) markAdded(add, track);

    buttons.set(track.id, { btn: add, track: track, row: row });

    add.addEventListener('click', (e) => {
      if (e && e.stopPropagation) e.stopPropagation();
      if (ctx && ctx.selecting) {
        togglePicked(row, track.id);
        return;
      }
      if (!ctx) return;
      const want = !ctx.inList.has(track.id);
      if (want) {
        ctx.inList.add(track.id);
        row.classList.add('in-list');
      } else {
        ctx.inList.delete(track.id);
        row.classList.remove('in-list');
      }
      if (want) markAdded(add, track, true); else markAddable(add, track, true);
      ctx.wanted.set(track.id, want);
      kick();
    });
    row.appendChild(add);

    row.addEventListener('click', () => {
      if (ctx && ctx.selecting) togglePicked(row, track.id);
    });

    if (seen) { rowJobs.set(row, { tile: tile, track: track }); seen.observe(row); }
    else queueArt(tile, track);
    return row;
  }

  /* ---- public ---- */
  function open(key, title) {
    const a = audio();
    if (!a || !a.addSongToPlaylist || !a.getPlaylistInfo || !a.getPlaylistInfo(String(key || ''))) return false;
    build();
    const order = a.getPlaylistOrder ? a.getPlaylistOrder(key) : [];
    const was = new Set(order.map((s) => s.id));
    ctx = {
      key: String(key),
      title: title || '',
      inList: new Set(was),
      was: was,
      written: new Set(was),
      wanted: new Map(),
      query: '',
      shown: [],
      drawn: 0,
      selected: new Set(),
      selecting: false,
      filter: 'all'
    };
    subNode.textContent = ctx.title;
    input.value = '';
    if (allChip) allChip.classList.add('active');
    if (likedChip) likedChip.classList.remove('active');
    setSelecting(false);
    ctx.shown = sourceTracks('');
    layer.classList.remove('hidden');
    renderList();
    list.scrollTop = 0;
    return true;
  }

  function close() {
    if (!layer || layer.classList.contains('hidden')) return;
    if (ctx && ctx.selecting) setSelecting(false);
    layer.classList.add('hidden');
    if (searchTimer) { root.clearTimeout(searchTimer); searchTimer = 0; }
    while (ctx && ctx.wanted.size) writeOne();                  // nothing tapped is left unwritten when the screen closes
    const done = ctx;
    ctx = null;
    artQueue.length = 0;
    buttons.clear();
    if (seen) seen.disconnect();
    list.replaceChildren();
    if (done) {
      // What changed by the end (a song added and then taken out again changes nothing).
      let added = 0, removed = 0;
      done.inList.forEach((id) => { if (!done.was.has(id)) added++; });
      done.was.forEach((id) => { if (!done.inList.has(id)) removed++; });
      if (added || removed) {
        const a = audio();
        if (a && a.refreshPlaylists) a.refreshPlaylists();     // the playlist behind redraws once
        if (removed && a && a.deleteIfEmptied) a.deleteIfEmptied(done.key);   // only now: unticking and re-ticking is fine
        const n = (k) => (k === 1 ? '1 song' : k + ' songs');
        const q = '\u201c' + done.title + '\u201d';
        toast(added && removed ? 'Added ' + n(added) + ' and took out ' + n(removed) + ' (' + q + ')'
          : added ? 'Added ' + n(added) + ' to ' + q : 'Took out ' + n(removed) + ' from ' + q);
      }
    }
  }

  function isOpen() { return !!(layer && !layer.classList.contains('hidden')); }

  root.PlaylistPicker = {
    open: open,
    close: close,
    isOpen: isOpen,
    setSelecting: setSelecting,
    isSelecting: () => !!(ctx && ctx.selecting),
    toggleSelectAll: toggleSelectAll,
    addSelectedBatch: addSelectedBatch,
    setFilter: setFilter
  };
})(typeof window !== 'undefined' ? window : this);
