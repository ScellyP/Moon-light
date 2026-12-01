/* =========================================================================
   Moonlight — Search (a Spotify-style search over your own library)

   Type in the box and the results appear as you type: a "Top result", then Songs, Playlists and
   Artists, with the letters you typed highlighted. Filter chips (All / Songs / Playlists / Artists)
   narrow it down. With nothing typed it shows your recent searches, a "Browse all" grid of your
   playlists and, under it, a "From your library" rail of your biggest albums and genres.

   The matching works on every word you type: a song must match ALL of them, in its title, any credited
   artist (also the ones only in the "artist; artist" tag and the album artist), album, genre or playlist name (accents and capitals do not matter; a small typo is forgiven). Matches at
   the start of a word beat matches in the middle; the title counts most.

   The first half is pure (the tests run it); the second half builds the tab.
   ========================================================================= */
(function (root) {
  'use strict';

  const Pure = (typeof require === 'function' && typeof module !== 'undefined')
    ? require('./song-memory.js')
    : root.SongMemoryPure;
  if (!Pure) return;
  const normalizeText = Pure.normalizeText;
  const levenshtein = Pure.levenshtein;

  /* ======================================================================
     Pure search
     ====================================================================== */

  // What a match in each field is worth: at the start of a word / inside a word / a typo.
  const W_TITLE = { start: 100, contain: 60, fuzzy: 35 };
  const W_ARTIST = { start: 70, contain: 45, fuzzy: 25 };
  const W_ALBUM = { start: 50, contain: 30, fuzzy: 15 };
  const W_LIST = { start: 40, contain: 25, fuzzy: 10 };
  const W_GENRE = { start: 40, contain: 25, fuzzy: 10 };

  function field(text) {
    const n = normalizeText(text);
    // c: the same without spaces, so "lofi" finds "Lo-fi" and "hiphop" finds "Hip Hop".
    return { n: n, words: n ? n.split(' ') : [], c: n.replace(/ /g, '') };
  }

  function typoLimit(len) { return len >= 8 ? 2 : len >= 4 ? 1 : 0; }

  function fieldScore(token, f, w) {
    if (!f.n) return 0;
    let best = 0;
    for (let i = 0; i < f.words.length; i++) {
      const word = f.words[i];
      if (word === token) { best = Math.max(best, w.start + 10); }
      else if (word.indexOf(token) === 0) { best = Math.max(best, w.start); }
    }
    if (!best && f.n.indexOf(token) !== -1) best = w.contain;
    if (!best && token.length >= 4 && f.c.indexOf(token) !== -1) best = w.contain - 5;
    if (!best) {
      const limit = typoLimit(token.length);
      if (limit) {
        for (let i = 0; i < f.words.length; i++) {
          const word = f.words[i];
          if (Math.abs(word.length - token.length) > limit) continue;
          if (levenshtein(token, word) <= limit) { best = w.fuzzy; break; }
        }
      }
    }
    return best;
  }

  // One entry per track, worked out once (normalising thousands of names on every key press would lag).
  // Every artist a song credits, one entry per distinct person: the artists list the scan builds (it splits
  // "A; B" and adds the album artist), else the artist tag as written. Shown spelling = the first one seen.
  function creditedArtists(t) {
    const seen = new Map();
    const add = (name) => {
      const shown = String(name || '').trim();
      const key = normalizeText(shown);
      if (key && !seen.has(key)) seen.set(key, shown);
    };
    if (Array.isArray(t.artists) && t.artists.length) t.artists.forEach(add);
    else add(t.artist);
    add(t.albumArtist);
    return Array.from(seen.values());
  }

  function indexTracks(tracks) {
    return (tracks || []).map((t) => {
      const names = creditedArtists(t);
      return {
        track: t, title: field(t.title), artist: field(t.artist), album: field(t.album), list: field(t.playlist),
        genre: field(t.genre),
        // all credited artists in one field, so a search for any of them finds the song
        artistAll: field(names.join(' ') + ' ' + (t.artist || '')),
        names: names.map((n) => ({ shown: n, f: field(n) })),
      };
    });
  }

  /* Searches the library.
       query      what was typed
       tracks     [{ id, title, artist, album, playlist }]
       opts.playlists  [{ name, title, count }]   (folders, your own lists, Liked ...)
       opts.liked      ids of liked songs (a tiny boost)
       opts.index      a result of indexTracks(tracks), to reuse between key presses
     Returns { tokens, songs: [{ track, score }], playlists: [{ row, score }],
               artists: [{ name, count, score }], top: { type, item } | null } */
  function searchLibrary(query, tracks, opts) {
    const o = opts || {};
    const q = normalizeText(query);
    const tokens = q ? q.split(' ') : [];
    const result = { tokens: tokens, songs: [], playlists: [], artists: [], albums: [], genres: [], top: null };
    if (!tokens.length) return result;

    const liked = new Set(o.liked || []);
    const index = o.index || indexTracks(tracks);

    index.forEach((e) => {
      let total = 0;
      for (let i = 0; i < tokens.length; i++) {
        const s = Math.max(
          fieldScore(tokens[i], e.title, W_TITLE), fieldScore(tokens[i], e.artist, W_ARTIST),
          fieldScore(tokens[i], e.artistAll, W_ARTIST), fieldScore(tokens[i], e.genre, W_GENRE),
          fieldScore(tokens[i], e.album, W_ALBUM), fieldScore(tokens[i], e.list, W_LIST));
        if (!s) return;                      // every word must match somewhere
        total += s;
      }
      if (e.title.n === q) total += 300;
      else if (e.title.n.indexOf(q) === 0) total += 150;
      else if (e.title.n.indexOf(q) !== -1) total += 70;
      if (e.artist.n && e.artist.n === q) total += 120;
      if (liked.has(e.track.id)) total += 6;
      result.songs.push({ track: e.track, score: total });
    });
    result.songs.sort((a, b) => (b.score - a.score) || String(a.track.title).localeCompare(String(b.track.title)));

    (o.playlists || []).forEach((row) => {
      const f = field(row.title || row.name);
      let total = 0;
      for (let i = 0; i < tokens.length; i++) {
        const s = fieldScore(tokens[i], f, W_TITLE);
        if (!s) return;
        total += s;
      }
      if (f.n === q) total += 250;
      result.playlists.push({ row: row, score: total });
    });
    result.playlists.sort((a, b) => b.score - a.score);

    // Artists: one entry per distinct person (the spelling most songs use). A song credited to "A; B" counts
    // for both, so searching either name lists them.
    const byArtist = new Map();
    index.forEach((e) => {
      e.names.forEach((nm) => {
        if (!nm.f.n) return;
        let a = byArtist.get(nm.f.n);
        if (!a) { a = { f: nm.f, names: new Map(), count: 0 }; byArtist.set(nm.f.n, a); }
        a.count++;
        a.names.set(nm.shown, (a.names.get(nm.shown) || 0) + 1);
      });
    });
    byArtist.forEach((a) => {
      let total = 0;
      for (let i = 0; i < tokens.length; i++) {
        const s = fieldScore(tokens[i], a.f, W_TITLE);
        if (!s) return;
        total += s;
      }
      if (a.f.n === q) total += 250;
      let name = '', best = 0;
      a.names.forEach((n, shown) => { if (n > best) { best = n; name = shown; } });
      result.artists.push({ name: name, count: a.count, score: total });
    });
    result.artists.sort((a, b) => (b.score - a.score) || (b.count - a.count));

    // Albums and genres of your own library, matched on their name.
    collections(index).albums.forEach((al) => {
      let total = 0;
      for (let i = 0; i < tokens.length; i++) {
        const s = fieldScore(tokens[i], al.f, W_TITLE);
        if (!s) return;
        total += s;
      }
      if (al.f.n === q) total += 250;
      result.albums.push({ name: al.name, artist: al.artist, count: al.count, first: al.first, score: total });
    });
    result.albums.sort((a, b) => (b.score - a.score) || (b.count - a.count));
    collections(index).genres.forEach((g) => {
      let total = 0;
      for (let i = 0; i < tokens.length; i++) {
        const s = fieldScore(tokens[i], g.f, W_TITLE);
        if (!s) return;
        total += s;
      }
      if (g.f.n === q) total += 250;
      result.genres.push({ name: g.name, count: g.count, score: total });
    });
    result.genres.sort((a, b) => (b.score - a.score) || (b.count - a.count));

    // The top result: the best match of any kind. A playlist or artist named exactly as typed wins.
    const best = [];
    if (result.songs[0]) best.push({ type: 'song', item: result.songs[0].track, score: result.songs[0].score });
    if (result.playlists[0]) best.push({ type: 'playlist', item: result.playlists[0].row, score: result.playlists[0].score });
    if (result.artists[0]) best.push({ type: 'artist', item: result.artists[0], score: result.artists[0].score });
    best.sort((a, b) => b.score - a.score);
    result.top = best[0] ? { type: best[0].type, item: best[0].item } : null;
    return result;
  }

  /* The albums and genres of the library, grouped from an index (worked out once per index).
       albums: [{ name, artist, count, first (a track of it), f }]   genres: [{ name, count, f }]
     A song with no album tag is in no album, one with no genre in no genre: nothing is made up. */
  const collectionsCache = new WeakMap();
  function collections(index) {
    let c = collectionsCache.get(index);
    if (c) return c;
    const albums = new Map();
    const genres = new Map();
    index.forEach((e) => {
      const t = e.track;
      if (e.album.n) {
        let a = albums.get(e.album.n);
        if (!a) {
          a = { name: String(t.album).trim(), artist: String(t.albumArtist || t.artist || '').trim(), count: 0, first: t, f: e.album };
          albums.set(e.album.n, a);
        }
        a.count++;
      }
      if (e.genre.n) {
        let g = genres.get(e.genre.n);
        if (!g) { g = { name: String(t.genre).trim(), count: 0, f: e.genre }; genres.set(e.genre.n, g); }
        g.count++;
      }
    });
    c = { albums: Array.from(albums.values()), genres: Array.from(genres.values()) };
    collectionsCache.set(index, c);
    return c;
  }

  // The songs of one album / genre (by name, ignoring capitals and accents), in the order of the library.
  function collectionTracks(index, kind, name) {
    const key = normalizeText(name);
    return index.filter((e) => (kind === 'genre' ? e.genre.n : e.album.n) === key).map((e) => e.track);
  }

  // Every artist of the library with the number of songs: [{ name, count }], most songs first.
  function allArtists(index) {
    const by = new Map();
    index.forEach((e) => e.names.forEach((nm) => {
      if (!nm.f.n) return;
      let a = by.get(nm.f.n);
      if (!a) { a = { name: nm.shown, count: 0 }; by.set(nm.f.n, a); }
      a.count++;
    }));
    return Array.from(by.values()).sort((a, b) => (b.count - a.count) || a.name.localeCompare(b.name));
  }

  /* [text] cut into pieces, each { text, hit }, where hit marks the letters that match the typed words
     (ignoring capitals and accents). Used to highlight what was typed. */
  function highlight(text, tokens) {
    const chars = Array.from(String(text == null ? '' : text));
    let folded = '';
    const map = [];
    chars.forEach((ch, i) => {
      const f = ch.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
      for (let k = 0; k < f.length; k++) { folded += f[k]; map.push(i); }
    });
    const mark = new Array(chars.length).fill(false);
    (tokens || []).forEach((tok) => {
      if (!tok) return;
      let from = 0;
      for (;;) {
        const at = folded.indexOf(tok, from);
        if (at < 0) break;
        for (let k = at; k < at + tok.length; k++) mark[map[k]] = true;
        from = at + tok.length;
      }
    });
    const pieces = [];
    chars.forEach((ch, i) => {
      const last = pieces[pieces.length - 1];
      if (last && last.hit === mark[i]) last.text += ch;
      else pieces.push({ text: ch, hit: mark[i] });
    });
    return pieces;
  }

  const RECENT_MAX = 3;

  // The recent searches list: newest first, no repeats (ignoring case), at most [max].
  function addRecentSearch(list, text, max) {
    const t = String(text == null ? '' : text).replace(/\s+/g, ' ').trim();
    if (!t) return list.slice();
    const key = normalizeText(t);
    return [t].concat(list.filter((x) => normalizeText(x) !== key)).slice(0, max || RECENT_MAX);
  }

  const api = { searchLibrary: searchLibrary, indexTracks: indexTracks, highlight: highlight, addRecentSearch: addRecentSearch,
    collections: collections, collectionTracks: collectionTracks, allArtists: allArtists, creditedArtists: creditedArtists };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  if (typeof document === 'undefined' || !document.getElementById) return;

  /* ======================================================================
     The Search tab
     ====================================================================== */

  const $ = (id) => document.getElementById(id);
  const view = $('sp-view-search');
  const input = $('srch-input');
  const body = $('srch-body');
  if (!view || !input || !body) return;
  const panel = $('audio-panel');
  const clearBtn = $('srch-clear');
  const chipsEl = $('srch-chips');

  const RECENT_KEY = 'moonlight_recentSearches';
  const SONGS_IN_ALL = 5;
  const SONGS_MAX = 100;

  let filter = 'all';
  let browse = null;          // a category page opened from the landing tiles: { kind: 'artists'|'albums'|'genres'|'liked'|'songs'|'album'|'genre', name }
  let scanTimer = 0;
  let scanPolls = 0;
  let timer = 0;
  let index = null;
  let indexFor = null;
  let indexLen = -1;
  let indexRev = -1;
  let recent = [];
  try { recent = JSON.parse(root.localStorage.getItem(RECENT_KEY) || '[]').filter((x) => typeof x === 'string').slice(0, RECENT_MAX); } catch (e) { recent = []; }

  const audio = () => root.NovelAudio || null;
  const ui = () => root.SpotifyUI || null;

  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text != null) node.textContent = text;
    return node;
  }

  function icon(name, extra) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', 'ico' + (extra ? ' ' + extra : ''));
    const use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
    use.setAttribute('href', '#' + name);
    svg.appendChild(use);
    return svg;
  }

  function saveRecent() { try { root.localStorage.setItem(RECENT_KEY, JSON.stringify(recent)); } catch (e) { /* non-fatal */ } }
  function rememberQuery(text) { recent = addRecentSearch(recent, text, RECENT_MAX); saveRecent(); }

  function tracks() {
    const a = audio();
    return a && a.getTracks ? a.getTracks() : [];
  }

  function currentIndex() {
    const t = tracks();
    const a = audio();
    const rev = a && a.getInfoRev ? a.getInfoRev() : 0;      // an edited title / artist / playlist rebuilds the index
    if (!index || indexFor !== t || indexLen !== t.length || indexRev !== rev) { index = indexTracks(t); indexFor = t; indexLen = t.length; indexRev = rev; }
    return index;
  }

  function playlistRows() {
    const u = ui();
    try { return u && u.getPlaylistRows ? u.getPlaylistRows() : []; } catch (e) { return []; }
  }

  function cover(url, tone, iconName, className) {
    const c = el('span', 'sp-cover' + (className ? ' ' + className : ''));
    c.setAttribute('data-tone', String(tone % 4));
    c.appendChild(icon(iconName || 'i-moon-music'));
    if (url) { c.style.setProperty('--sp-cover', 'url("' + url + '")'); c.setAttribute('data-sp-cover', '1'); }
    return c;
  }

  /* ---- cover art for song rows ----------------------------------------------------------------
     A song row used to be built with no image at all, so every result showed the placeholder moon-and-note
     tile. The art is now asked from the app (AndroidBridge.getArtwork, which keeps its own disk cache) and
     painted into the row's tile a few at a time, so a long result list never blocks typing. Results are
     remembered for the session: a data: URI, or '' for a song without art. */
  const artCache = {};
  const artQueue = [];
  let artTimer = 0;

  function paintCover(tile, uri) {
    tile.style.setProperty('--sp-cover', 'url("' + uri + '")');
    tile.setAttribute('data-sp-cover', '1');
  }

  function artFor(track) {
    if (Object.prototype.hasOwnProperty.call(artCache, track.path)) return artCache[track.path];
    const b = root.AndroidBridge;
    let uri = '';
    try { uri = b && typeof b.getArtwork === 'function' ? (b.getArtwork(track.path) || '') : ''; } catch (e) { uri = ''; }
    artCache[track.path] = uri;
    return uri;
  }

  function drainArt() {
    artTimer = 0;
    for (let n = 0; n < 4 && artQueue.length; n++) {
      const job = artQueue.shift();
      if (job.tile.isConnected === false) continue;          // the results were redrawn meanwhile
      const uri = artFor(job.track);
      if (uri) paintCover(job.tile, uri);
    }
    if (artQueue.length) artTimer = root.setTimeout(drainArt, 0);
  }

  function queueArt(tile, track) {
    artQueue.push({ tile: tile, track: track });
    if (!artTimer) artTimer = root.setTimeout(drainArt, 0);
  }

  function highlighted(text, tokens, className) {
    const node = el('span', className);
    highlight(text, tokens).forEach((p) => {
      if (p.hit) node.appendChild(el('mark', 'srch-hit', p.text));
      else node.appendChild(document.createTextNode(p.text));
    });
    return node;
  }

  function songsText(n) { return n + (n === 1 ? ' song' : ' songs'); }

  function onActivate(node, handler) {
    node.addEventListener('click', handler);
    node.addEventListener('keydown', (e) => {
      if ((e.key === 'Enter' || e.key === ' ') && e.target === node) { e.preventDefault(); handler(e); }
    });
  }

  /* ---- actions ---- */

  function playSong(track) {
    const a = audio();
    rememberQuery(input.value);
    if (a && a.playTrack) a.playTrack(track.id);
  }

  function openPlaylist(row) {
    rememberQuery(input.value);
    const u = ui();
    if (u && u.openPlaylist) u.openPlaylist(row.name);
  }

  function openArtist(artist) {
    rememberQuery(artist.name);
    input.value = artist.name;
    filter = 'songs';
    run();
  }

  /* ---- result rows ---- */

  function songRow(track, tokens, tone) {
    const a = audio();
    const row = el('div', 'srch-row');
    row.setAttribute('role', 'button');
    row.tabIndex = 0;
    row.setAttribute('data-id', track.id);
    if (a && a.getCurrentTrackId && a.getCurrentTrackId() === track.id) row.classList.add('playing');
    const thumb = cover('', tone, 'i-moon-music', 'srch-thumb');
    row.appendChild(thumb);
    if (track.path) {
      if (Object.prototype.hasOwnProperty.call(artCache, track.path)) { if (artCache[track.path]) paintCover(thumb, artCache[track.path]); }
      else queueArt(thumb, track);
    }
    const text = el('span', 'srch-text');
    text.appendChild(highlighted(track.title || '', tokens, 'srch-title'));
    const sub = [track.artist, track.playlist].filter(Boolean).join(' • ');
    text.appendChild(highlighted(sub || 'Song', tokens, 'srch-sub'));
    row.appendChild(text);

    const heart = el('button', 'srch-heart');
    heart.type = 'button';
    const liked = !!(a && a.isLiked && a.isLiked(track.id));
    heart.setAttribute('aria-label', liked ? 'Remove from liked songs' : 'Add to liked songs');
    heart.setAttribute('aria-pressed', liked ? 'true' : 'false');
    heart.appendChild(icon('i-heart', liked ? 'fill' : ''));
    heart.addEventListener('click', (e) => {
      e.stopPropagation();
      if (!a || !a.toggleLike) return;
      const now = a.toggleLike(track.id);
      heart.setAttribute('aria-pressed', now ? 'true' : 'false');
      heart.setAttribute('aria-label', now ? 'Remove from liked songs' : 'Add to liked songs');
      heart.replaceChildren(icon('i-heart', now ? 'fill' : ''));
    });
    row.appendChild(heart);
    const more = el('button', 'srch-more');
    more.type = 'button';
    more.setAttribute('data-song-more', track.id);
    more.setAttribute('aria-label', 'Song options for ' + (track.title || 'this song'));
    more.appendChild(icon('sp-more', ''));
    row.appendChild(more);
    onActivate(row, () => playSong(track));
    return row;
  }

  function playlistRow(row, tokens, tone) {
    const n = el('div', 'srch-row');
    n.setAttribute('role', 'button');
    n.tabIndex = 0;
    const u = ui();
    const url = u && u.getCover ? u.getCover(row.name) : '';
    n.appendChild(cover(url, tone, 'i-moon-music', 'srch-thumb'));
    const text = el('span', 'srch-text');
    text.appendChild(highlighted(row.title || row.name, tokens, 'srch-title'));
    text.appendChild(el('span', 'srch-sub', 'Playlist' + (row.count ? ' • ' + row.count : '')));
    n.appendChild(text);
    onActivate(n, () => openPlaylist(row));
    return n;
  }

  function artistRow(artist, tokens, tone) {
    const n = el('div', 'srch-row');
    n.setAttribute('role', 'button');
    n.tabIndex = 0;
    const av = el('span', 'srch-avatar', (Array.from(artist.name)[0] || '?').toUpperCase());
    av.setAttribute('data-tone', String(tone % 4));
    n.appendChild(av);
    const text = el('span', 'srch-text');
    text.appendChild(highlighted(artist.name, tokens, 'srch-title'));
    text.appendChild(el('span', 'srch-sub', 'Artist • ' + songsText(artist.count)));
    n.appendChild(text);
    onActivate(n, () => openArtist(artist));
    return n;
  }

  function albumRow(album, tokens, tone) {
    const n = el('div', 'srch-row');
    n.setAttribute('role', 'button');
    n.tabIndex = 0;
    const thumb = cover('', tone, 'i-moon-music', 'srch-thumb');
    n.appendChild(thumb);
    if (album.first && album.first.path) {
      if (Object.prototype.hasOwnProperty.call(artCache, album.first.path)) { if (artCache[album.first.path]) paintCover(thumb, artCache[album.first.path]); }
      else queueArt(thumb, album.first);
    }
    const text = el('span', 'srch-text');
    text.appendChild(highlighted(album.name, tokens, 'srch-title'));
    text.appendChild(el('span', 'srch-sub', 'Album' + (album.artist ? ' \u2022 ' + album.artist : '') + ' \u2022 ' + songsText(album.count)));
    n.appendChild(text);
    onActivate(n, () => openCollection('album', album.name));
    return n;
  }

  function genreRow(genre, tokens, tone) {
    const n = el('div', 'srch-row');
    n.setAttribute('role', 'button');
    n.tabIndex = 0;
    const av = el('span', 'srch-avatar', '#');
    av.setAttribute('data-tone', String(tone % 4));
    n.appendChild(av);
    const text = el('span', 'srch-text');
    text.appendChild(highlighted(genre.name, tokens, 'srch-title'));
    text.appendChild(el('span', 'srch-sub', 'Genre \u2022 ' + songsText(genre.count)));
    n.appendChild(text);
    onActivate(n, () => openCollection('genre', genre.name));
    return n;
  }

  // An album or a genre of your library as a page of its songs (so a tap shows exactly those songs).
  function openCollection(kind, name) {
    rememberQuery(name);
    browse = { kind: kind, name: name };
    input.value = '';
    filter = 'all';
    run();
  }

  function topCard(top, tokens) {
    const card = el('div', 'srch-top');
    card.setAttribute('role', 'button');
    card.tabIndex = 0;
    const u = ui();
    let title = '', label = '', handler = null;
    if (top.type === 'song') {
      title = top.item.title || '';
      label = 'Song' + (top.item.artist ? ' • ' + top.item.artist : '');
      const thumb = cover('', 0, 'i-moon-music', 'srch-top-cover');
      card.appendChild(thumb);
      if (top.item.path) {
        if (Object.prototype.hasOwnProperty.call(artCache, top.item.path)) { if (artCache[top.item.path]) paintCover(thumb, artCache[top.item.path]); }
        else queueArt(thumb, top.item);
      }
      handler = () => playSong(top.item);
    } else if (top.type === 'playlist') {
      title = top.item.title || top.item.name;
      label = 'Playlist' + (top.item.count ? ' • ' + top.item.count : '');
      card.appendChild(cover(u && u.getCover ? u.getCover(top.item.name) : '', 1, 'i-moon-music', 'srch-top-cover'));
      handler = () => openPlaylist(top.item);
    } else {
      title = top.item.name;
      label = 'Artist • ' + songsText(top.item.count);
      const av = el('span', 'srch-avatar srch-top-cover', (Array.from(title)[0] || '?').toUpperCase());
      av.setAttribute('data-tone', '2');
      card.appendChild(av);
      handler = () => openArtist(top.item);
    }
    card.appendChild(highlighted(title, tokens, 'srch-top-title'));
    card.appendChild(el('span', 'srch-top-sub', label));
    onActivate(card, handler);
    return card;
  }

  function section(title, action) {
    const s = el('section', 'srch-section');
    const head = el('div', 'srch-head');
    head.appendChild(el('h2', null, title));
    if (action) {
      const b = el('button', 'srch-link', action.label);
      b.type = 'button';
      b.addEventListener('click', action.onClick);
      head.appendChild(b);
    }
    s.appendChild(head);
    return s;
  }

  /* ---- the two states of the tab ---- */

  // The library is still being read: say so instead of an empty page.
  function indexingNote() {
    const a = audio();
    const yes = !!(a && a.isScanning && a.isScanning() && !tracks().length);
    if (!yes) scanPolls = 0;
    return yes;
  }

  function loadingState() {
    const box = el('div', 'srch-none');
    box.setAttribute('role', 'status');
    box.appendChild(el('h2', null, 'Indexing your library\u2026'));
    box.appendChild(el('p', null, 'Search is ready as soon as your music has been read.'));
    return box;
  }

  // Look again until the scan is finished (gives up after ~3.5 min). Called AFTER the box is on the page.
  function pollScan() {
    clearTimeout(scanTimer);
    if (++scanPolls < 300) scanTimer = setTimeout(run, 700);
  }

  // Back from a category page (or an album / genre / YTM artist page) to the previous view. True when something was open.
  function back() {
    if (!browse) return false;
    if (browse.kind === 'ytm-artist') {
      if (browse.album) {
        browse.album = null;
        const sec = browse.activeSection;
        const cached = sec && browse.sectionCache ? browse.sectionCache.get(sectionKey(sec)) : null;
        if (cached) {
          browse.tracks = cached.tracks.slice();
          browse.albums = cached.albums.slice();
          browse.continuation = cached.continuation;
          browse.selected.clear();
          browse.loading = false;
          browse.continuationLoading = false;
          renderYtmArtistPage();
        } else if (sec) {
          loadSectionTracks(sec.id, null, sec.params);
        }
        return true;
      }
      activeYtmJobId = null;
      browse = null;
      if (body && body.classList) body.classList.remove('srch-selecting');
      run();
      return true;
    }
    browse = null;
    run();
    return true;
  }

  function pageHead(title, sub) {
    const head = el('div', 'srch-page-head');
    const b = el('button', 'srch-back');
    b.type = 'button';
    b.setAttribute('aria-label', 'Back');
    b.appendChild(icon('i-chev-left'));
    b.addEventListener('click', back);
    head.appendChild(b);
    const text = el('div', 'srch-page-text');
    text.appendChild(el('h2', null, title));
    if (sub) text.appendChild(el('p', null, sub));
    head.appendChild(text);
    return head;
  }

  const BROWSE_SONGS_MAX = 300;

  function renderBrowse() {
    const a = audio();
    const idx = currentIndex();
    const col = collections(idx);
    body.replaceChildren();
    body.setAttribute('data-state', 'browse');
    let title = '';
    let sub = '';
    let list = [];
    if (browse.kind === 'artists') {
      const artists = allArtists(idx);
      title = 'Artists'; sub = artists.length + (artists.length === 1 ? ' artist' : ' artists');
      body.appendChild(pageHead(title, sub));
      artists.forEach((x, i) => body.appendChild(artistRow(x, [], i)));
      return;
    }
    if (browse.kind === 'albums') {
      const albums = col.albums.slice().sort((x, y) => x.name.localeCompare(y.name));
      title = 'Albums'; sub = albums.length + (albums.length === 1 ? ' album' : ' albums');
      body.appendChild(pageHead(title, sub));
      albums.forEach((x, i) => body.appendChild(albumRow(x, [], i)));
      return;
    }
    if (browse.kind === 'genres') {
      const genres = col.genres.slice().sort((x, y) => (y.count - x.count) || x.name.localeCompare(y.name));
      title = 'Genres'; sub = genres.length + (genres.length === 1 ? ' genre' : ' genres');
      body.appendChild(pageHead(title, sub));
      genres.forEach((x, i) => body.appendChild(genreRow(x, [], i)));
      return;
    }
    if (browse.kind === 'liked') {
      const ids = new Set(a && a.getLikedIds ? a.getLikedIds() : []);
      list = tracks().filter((t) => ids.has(t.id));
      title = 'Liked Songs';
    } else if (browse.kind === 'album' || browse.kind === 'genre') {
      list = collectionTracks(idx, browse.kind, browse.name);
      title = browse.name;
      sub = (browse.kind === 'album' ? 'Album' : 'Genre') + ' \u2022 ' + songsText(list.length);
    } else {
      list = tracks().slice().sort((x, y) => String(x.title).localeCompare(String(y.title)));
      title = 'All songs';
    }
    if (!sub) sub = songsText(list.length);
    body.appendChild(pageHead(title, sub));
    if (!list.length) { body.appendChild(el('p', 'srch-empty', 'Nothing here yet.')); return; }
    list.slice(0, BROWSE_SONGS_MAX).forEach((t, i) => body.appendChild(songRow(t, [], i)));
    if (list.length > BROWSE_SONGS_MAX) body.appendChild(el('p', 'srch-empty', 'Showing the first ' + BROWSE_SONGS_MAX + '. Type in the search box to find the rest.'));
  }

  // "From your library": your biggest albums and genres as cards (nothing here comes from outside the phone).
  function discoverRail() {
    const idx = currentIndex();
    const col = collections(idx);
    const albums = col.albums.slice().sort((x, y) => (y.count - x.count) || x.name.localeCompare(y.name)).slice(0, 8);
    const genres = col.genres.slice().sort((x, y) => (y.count - x.count) || x.name.localeCompare(y.name)).slice(0, 6);
    if (albums.length + genres.length < 2) return null;
    const s = section('From your library');
    const rail = el('div', 'srch-rail');
    albums.forEach((al, i) => {
      const card = el('button', 'srch-card');
      card.type = 'button';
      card.setAttribute('data-tone', String(i % 6));
      if (al.first && al.first.path) {
        if (Object.prototype.hasOwnProperty.call(artCache, al.first.path)) { if (artCache[al.first.path]) paintCover(card, artCache[al.first.path]); }
        else queueArt(card, al.first);
      }
      card.appendChild(el('span', 'srch-card-name', al.name));
      card.appendChild(el('span', 'srch-card-sub', songsText(al.count)));
      card.addEventListener('click', () => openCollection('album', al.name));
      rail.appendChild(card);
    });
    genres.forEach((g, i) => {
      const card = el('button', 'srch-card srch-card-tag');
      card.type = 'button';
      card.setAttribute('data-tone', String((i + 3) % 6));
      card.appendChild(el('span', 'srch-card-name', '#' + g.name.toLowerCase().replace(/\s+/g, '')));
      card.appendChild(el('span', 'srch-card-sub', songsText(g.count)));
      card.addEventListener('click', () => openCollection('genre', g.name));
      rail.appendChild(card);
    });
    s.appendChild(rail);
    return s;
  }

  function renderEmpty() {
    if (browse) { renderBrowse(); return; }
    body.replaceChildren();
    body.setAttribute('data-state', 'empty');
    if (indexingNote()) { body.appendChild(loadingState()); pollScan(); return; }
    if (recent.length) {
      const s = section('Recent searches', {
        label: 'Clear all',
        onClick: () => { recent = []; saveRecent(); renderEmpty(); },
      });
      recent.forEach((text) => {
        const row = el('div', 'srch-row srch-recent');
        row.setAttribute('role', 'button');
        row.tabIndex = 0;
        row.appendChild(el('span', 'srch-recent-ico')).appendChild(icon('i-history'));
        row.appendChild(el('span', 'srch-title', text));
        const x = el('button', 'srch-x');
        x.type = 'button';
        x.setAttribute('aria-label', 'Remove “' + text + '” from recent searches');
        x.appendChild(icon('i-close'));
        x.addEventListener('click', (e) => {
          e.stopPropagation();
          recent = recent.filter((r) => r !== text);
          saveRecent();
          renderEmpty();
        });
        row.appendChild(x);
        onActivate(row, () => { browse = null; input.value = text; filter = 'all'; run(); });
        s.appendChild(row);
      });
      body.appendChild(s);
    }

    const rows = playlistRows();
    if (rows.length) {
      const s = section('Browse all');
      const grid = el('div', 'srch-grid');
      const u = ui();
      rows.forEach((row, i) => {
        const tile = el('button', 'srch-tile');
        tile.type = 'button';
        tile.setAttribute('data-tone', String(i % 6));
        const url = u && u.getCover ? u.getCover(row.name) : '';
        if (url) { tile.style.setProperty('--sp-cover', 'url("' + url + '")'); tile.setAttribute('data-sp-cover', '1'); }
        tile.appendChild(el('span', 'srch-tile-name', row.title || row.name));
        if (row.count) tile.appendChild(el('span', 'srch-tile-sub', row.count));
        tile.addEventListener('click', () => openPlaylist(row));
        grid.appendChild(tile);
      });
      s.appendChild(grid);
      body.appendChild(s);
    }

    // "From your library" comes after the playlists: your biggest albums and genres as cards.
    const rail = discoverRail();
    if (rail) body.appendChild(rail);

    if (!recent.length && !rows.length && !rail) {
      body.appendChild(el('p', 'srch-empty', 'Search your songs, artists and playlists. Add some music first, then tap Scan the sky on Home.'));
    }
  }

  function noResults(q) {
    const box = el('div', 'srch-none');
    box.appendChild(el('h2', null, 'No results for “' + q + '”'));
    box.appendChild(el('p', null, 'Check the spelling, or try fewer or different words.'));
    return box;
  }

  function renderResults(q) {
    const a = audio();
    const found = searchLibrary(q, tracks(), { playlists: playlistRows(), liked: a && a.getLikedIds ? a.getLikedIds() : [], index: currentIndex() });
    body.replaceChildren();
    body.setAttribute('data-state', 'results');
    const tokens = found.tokens;
    const total = found.songs.length + found.playlists.length + found.artists.length + found.albums.length + found.genres.length;
    const status = el('div', 'srch-status', total ? total + (total === 1 ? ' result' : ' results') : 'No results');
    status.setAttribute('role', 'status');
    body.appendChild(status);
    if (!total) {
      if (indexingNote()) { body.appendChild(loadingState()); pollScan(); } else body.appendChild(noResults(q));
      return;
    }

    if (filter === 'all' && found.top) {
      const s = section('Top result');
      s.appendChild(topCard(found.top, tokens));
      body.appendChild(s);
    }
    if ((filter === 'all' || filter === 'songs') && found.songs.length) {
      const limit = filter === 'all' ? SONGS_IN_ALL : SONGS_MAX;
      const more = filter === 'all' && found.songs.length > SONGS_IN_ALL
        ? { label: 'Show all ' + found.songs.length, onClick: () => { filter = 'songs'; syncChips(); renderResults(q); } } : null;
      const s = section('Songs', more);
      found.songs.slice(0, limit).forEach((r, i) => s.appendChild(songRow(r.track, tokens, i)));
      body.appendChild(s);
    }
    if ((filter === 'all' || filter === 'playlists') && found.playlists.length) {
      const s = section('Playlists');
      found.playlists.slice(0, filter === 'all' ? 3 : 50).forEach((r, i) => s.appendChild(playlistRow(r.row, tokens, i)));
      body.appendChild(s);
    }
    if ((filter === 'all' || filter === 'artists') && found.artists.length) {
      const s = section('Artists');
      found.artists.slice(0, filter === 'all' ? 3 : 50).forEach((r, i) => s.appendChild(artistRow(r, tokens, i)));
      body.appendChild(s);
    }
    if ((filter === 'all' || filter === 'albums') && found.albums.length) {
      const s = section('Albums');
      found.albums.slice(0, filter === 'all' ? 3 : 50).forEach((r, i) => s.appendChild(albumRow(r, tokens, i)));
      body.appendChild(s);
    }
    if ((filter === 'all' || filter === 'genres') && found.genres.length) {
      const s = section('Genres');
      found.genres.slice(0, filter === 'all' ? 3 : 50).forEach((r, i) => s.appendChild(genreRow(r, tokens, i)));
      body.appendChild(s);
    }
    // A chosen filter with nothing in it.
    if (filter !== 'all' && body.children.length === 1) body.appendChild(noResults(q));
  }

  /* ======================================================================
     YouTube Music Online Search & Artist Browse (@xxx)
     ====================================================================== */

  const ytmCache = new Map();
  let ytmSeq = 0;
  let activeYtmJobId = null;
  let activeYtmQuery = '';
  let activeYtmTerm = '';

  function nextJobId(prefix) { return prefix + '_' + Date.now() + '_' + (++ytmSeq); }
  function sectionKey(sec) { return sec ? (sec.id + '|' + (sec.params || '')) : ''; }

  function showToast(msg) {
    if (root.SongMenu && root.SongMenu.toast) root.SongMenu.toast(msg);
    else if (root.toast) root.toast(msg);
  }

  function showSessionExpired(msg) {
    body.replaceChildren();
    body.setAttribute('data-state', 'ytm-session-expired');
    if (body.classList) body.classList.remove('srch-selecting');
    const box = el('div', 'srch-none');
    box.appendChild(el('h2', null, 'YouTube Sign-In Required'));
    box.appendChild(el('p', null, msg || 'Your YouTube session is missing or expired. Sign in through Settings to enable YouTube Music browse.'));
    const btn = el('button', 'srch-load-more', 'Open Settings');
    btn.type = 'button';
    btn.style.maxWidth = '240px';
    btn.style.margin = '16px auto 0';
    btn.addEventListener('click', () => {
      if (root.SettingsMenu && root.SettingsMenu.open) root.SettingsMenu.open();
    });
    box.appendChild(btn);
    body.appendChild(box);
  }

  function showYtmError(msg) {
    body.replaceChildren();
    body.setAttribute('data-state', 'ytm-error');
    if (body.classList) body.classList.remove('srch-selecting');
    const box = el('div', 'srch-none');
    box.appendChild(el('h2', null, 'Search Failed'));
    box.appendChild(el('p', null, msg || 'Could not connect to YouTube Music. Check your connection or try again.'));
    const btn = el('button', 'srch-load-more', 'Retry');
    btn.type = 'button';
    btn.style.maxWidth = '200px';
    btn.style.margin = '16px auto 0';
    btn.addEventListener('click', () => {
      if (browse && browse.kind === 'ytm-artist') {
        if (browse.album) loadSectionTracks(browse.album.id, null, browse.album.params);
        else if (browse.activeSection) loadSectionTracks(browse.activeSection.id, null, browse.activeSection.params);
        else openYtmArtist(browse.artist);
      } else {
        activeYtmQuery = '';
        run();
      }
    });
    box.appendChild(btn);
    body.appendChild(box);
  }

  function renderYtmEmpty() {
    activeYtmJobId = null;
    activeYtmQuery = '';
    activeYtmTerm = '';
    body.replaceChildren();
    body.setAttribute('data-state', 'ytm-empty');
    if (chipsEl) chipsEl.hidden = true;

    const box = el('div', 'srch-none');
    box.appendChild(el('h2', null, 'Search YouTube Music'));
    box.appendChild(el('p', null, 'Type @artist to browse an artist’s discography & songs, or type @song to find and download songs online.'));

    const suggestions = el('div', 'srch-chips-row');
    suggestions.style.justifyContent = 'center';
    suggestions.style.marginTop = '16px';
    ['@Taylor Swift', '@Queen', '@The Beatles', '@Billie Eilish'].forEach((name) => {
      const btn = el('button', 'srch-chip-btn', name);
      btn.type = 'button';
      btn.addEventListener('click', () => {
        input.value = name;
        run();
      });
      suggestions.appendChild(btn);
    });
    box.appendChild(suggestions);
    body.appendChild(box);
  }

  function renderYtmResults(term) {
    if (chipsEl) chipsEl.hidden = true;
    activeYtmQuery = term;
    activeYtmTerm = term;

    const cached = ytmCache.get(term.toLowerCase());
    if (cached) {
      activeYtmJobId = null;
      displayYtmData(term, cached);
      return;
    }

    body.replaceChildren();
    body.setAttribute('data-state', 'ytm-loading');
    const box = el('div', 'srch-none');
    box.appendChild(el('h2', null, 'Searching YouTube Music\u2026'));
    box.appendChild(el('p', null, 'Looking for “' + term + '” online.'));
    body.appendChild(box);

    const bridge = root.AndroidBridge || (root.window && root.window.AndroidBridge);
    const jobId = nextJobId('ytm');
    activeYtmJobId = jobId;
    if (bridge && bridge.ytmSearch) {
      bridge.ytmSearch(term, jobId);
    } else {
      setTimeout(() => {
        if (root.onYtmSearch) {
          root.onYtmSearch(jobId, 'OK', JSON.stringify({
            artists: [{ name: term, id: 'UC_mock_' + term, avatarUrl: '' }],
            tracks: [{ title: term + ' Track', artist: term, album: 'Online Album', duration: '3:45', videoId: 'mock_' + term, coverUrl: '' }],
            didYouMean: null
          }));
        }
      }, 50);
    }
  }

  function displayYtmData(term, data) {
    body.replaceChildren();
    body.setAttribute('data-state', 'ytm-results');

    // 1. Did You Mean spelling correction banner
    if (data.didYouMean) {
      const dym = el('div', 'srch-dym');
      dym.appendChild(icon('i-info', ''));
      dym.appendChild(el('span', null, 'Did you mean: '));
      const dymBtn = el('button', 'srch-dym-btn', '@' + data.didYouMean);
      dymBtn.type = 'button';
      dymBtn.addEventListener('click', () => {
        input.value = '@' + data.didYouMean;
        run();
      });
      dym.appendChild(dymBtn);
      dym.appendChild(el('span', null, '?'));
      body.appendChild(dym);
    }

    const artists = data.artists || [];
    const tracks = data.tracks || [];

    if (!artists.length && !tracks.length) {
      const box = el('div', 'srch-none');
      box.appendChild(el('h2', null, 'No online results for “' + term + '”'));
      box.appendChild(el('p', null, 'Check the spelling, or try searching for another artist or song name.'));
      body.appendChild(box);
      return;
    }

    // 2. Artists section
    if (artists.length) {
      const s = section('Artists (' + artists.length + ')');
      artists.forEach((art, i) => {
        const row = el('div', 'srch-row');
        row.setAttribute('role', 'button');
        row.tabIndex = 0;

        if (art.avatarUrl) {
          const img = el('img', 'srch-avatar');
          img.src = art.avatarUrl;
          img.alt = art.name;
          row.appendChild(img);
        } else {
          const av = el('span', 'srch-avatar', (Array.from(art.name)[0] || '?').toUpperCase());
          av.setAttribute('data-tone', String(i % 4));
          row.appendChild(av);
        }

        const text = el('span', 'srch-text');
        const titleEl = el('span', 'srch-title', art.name);
        titleEl.appendChild(el('span', 'srch-online-badge', 'YouTube Music'));
        text.appendChild(titleEl);
        text.appendChild(el('span', 'srch-sub', 'Artist • Tap to browse discography & songs'));
        row.appendChild(text);

        row.appendChild(icon('i-chev-right', 'srch-more'));
        onActivate(row, () => openYtmArtist(art));
        s.appendChild(row);
      });
      body.appendChild(s);
    }

    // 3. Songs section
    if (tracks.length) {
      const s = section('Songs (' + tracks.length + ')');
      tracks.forEach((tr, i) => {
        s.appendChild(ytmTrackRow(tr, i, false));
      });
      body.appendChild(s);
    }
  }

  function ytmTrackRow(tr, i, selectable) {
    const row = el('div', 'srch-row');
    row.setAttribute('role', 'button');
    row.tabIndex = 0;
    row.setAttribute('data-video-id', tr.videoId);

    if (selectable) {
      const check = el('span', 'srch-check-box');
      check.appendChild(icon('i-check', ''));
      row.appendChild(check);
      if (browse && browse.selected && browse.selected.has(tr.videoId)) {
        row.classList.add('picked');
      }
    }

    if (tr.coverUrl) {
      const img = el('img', 'srch-thumb');
      img.src = tr.coverUrl;
      img.alt = tr.title;
      row.appendChild(img);
    } else {
      row.appendChild(cover('', i, 'i-moon-music', 'srch-thumb'));
    }

    const text = el('span', 'srch-text');
    text.appendChild(el('span', 'srch-title', tr.title));
    const subParts = [tr.artist, tr.album, tr.duration].filter(Boolean);
    text.appendChild(el('span', 'srch-sub', subParts.join(' • ') || 'Song'));
    row.appendChild(text);

    if (!selectable) {
      const dlBtn = el('button', 'srch-dl-btn');
      dlBtn.type = 'button';
      dlBtn.setAttribute('aria-label', 'Download ' + tr.title);
      dlBtn.appendChild(icon('i-download', ''));
      dlBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        downloadSingleTrack(tr);
      });
      row.appendChild(dlBtn);
    }

    onActivate(row, () => {
      if (selectable && browse && browse.selected) {
        if (browse.selected.has(tr.videoId)) {
          browse.selected.delete(tr.videoId);
          row.classList.remove('picked');
        } else {
          browse.selected.add(tr.videoId);
          row.classList.add('picked');
        }
        updateStickyBar();
      } else {
        downloadSingleTrack(tr);
      }
    });

    return row;
  }

  function startBulk(targets, folder, okMsg) {
    const bridge = root.AndroidBridge || (root.window && root.window.AndroidBridge);
    if (bridge && bridge.ytmBulkDownload) {
      const jobId = nextJobId('bulk');
      const ok = bridge.ytmBulkDownload(JSON.stringify(targets), folder, jobId);
      if (ok === false) {
        showToast('Could not start download');
        return false;
      }
      showToast(okMsg);
      return true;
    }
    showToast(okMsg);
    return false;
  }

  function downloadSingleTrack(tr) {
    const folder = tr.artist && tr.artist !== 'Unknown' ? tr.artist : 'Songs';
    startBulk([tr], folder, 'Downloading “' + tr.title + '” to Unsorted (see the Download tab)');
  }

  function openYtmArtist(artist) {
    browse = {
      kind: 'ytm-artist',
      artist: artist,
      sections: [],
      activeSection: null,
      album: null,
      tracks: [],
      albums: [],
      continuation: null,
      sectionCache: new Map(),
      selected: new Set(),
      loading: true,
      continuationLoading: false
    };
    renderYtmArtistPage();

    const bridge = root.AndroidBridge || (root.window && root.window.AndroidBridge);
    const jobId = nextJobId('sec');
    activeYtmJobId = jobId;
    if (bridge && bridge.ytmArtistSections) {
      bridge.ytmArtistSections(artist.id, jobId);
    } else {
      setTimeout(() => {
        if (root.onYtmArtistSections) {
          root.onYtmArtistSections(jobId, 'OK', JSON.stringify([
            { title: 'Songs', id: 'VL_songs_' + artist.id, type: 'songs' },
            { title: 'Albums', id: 'VL_albums_' + artist.id, type: 'albums' }
          ]));
        }
      }, 50);
    }
  }

  function loadSectionTracks(sectionId, continuation, params) {
    const bridge = root.AndroidBridge || (root.window && root.window.AndroidBridge);
    const jobId = nextJobId('trk');
    activeYtmJobId = jobId;
    if (continuation) {
      browse.continuationLoading = true;
    } else {
      browse.loading = true;
      browse.tracks = [];
      browse.albums = [];
      browse.continuation = null;
      browse.selected.clear();
    }
    renderYtmArtistPage(!!continuation);

    if (params && bridge && bridge.ytmSectionTracksParams) {
      bridge.ytmSectionTracksParams(sectionId, params, continuation || '', jobId);
    } else if (bridge && bridge.ytmSectionTracks) {
      bridge.ytmSectionTracks(sectionId, continuation || '', jobId);
    } else {
      setTimeout(() => {
        if (root.onYtmSectionTracks) {
          root.onYtmSectionTracks(jobId, 'OK', JSON.stringify({
            tracks: [
              { title: 'Track 1', artist: browse.artist.name, album: 'Album', duration: '3:50', videoId: 'm1_' + Date.now(), coverUrl: '' },
              { title: 'Track 2', artist: browse.artist.name, album: 'Album', duration: '4:10', videoId: 'm2_' + Date.now(), coverUrl: '' }
            ],
            albums: [],
            continuation: null
          }));
        }
      }, 50);
    }
  }

  let stickyBarEl = null;

  function updateStickyBar() {
    if (!stickyBarEl || !browse || browse.kind !== 'ytm-artist') return;
    const count = browse.selected ? browse.selected.size : 0;
    const total = browse.tracks ? browse.tracks.length : 0;
    let dlBtn = stickyBarEl.querySelector ? stickyBarEl.querySelector('[data-srch-act="download"]') : null;
    let selectAllBtn = stickyBarEl.querySelector ? stickyBarEl.querySelector('[data-srch-act="select-all"]') : null;
    if (!dlBtn && stickyBarEl.children && stickyBarEl.children.length >= 2) {
      selectAllBtn = stickyBarEl.children[0];
      dlBtn = stickyBarEl.children[1];
    }
    if (dlBtn) {
      dlBtn.textContent = count > 0 ? 'Download (' + count + ')' : 'Download All (' + total + ')';
    }
    if (selectAllBtn) {
      selectAllBtn.textContent = (count === total && total > 0) ? 'Deselect all' : 'Select all';
    }
  }

  function renderYtmArtistPage(preserveScroll) {
    if (!browse || browse.kind !== 'ytm-artist') return;
    const prevScroll = preserveScroll && view ? view.scrollTop : 0;
    body.replaceChildren();
    body.setAttribute('data-state', 'ytm-artist');

    const artist = browse.artist;
    if (browse.album) {
      body.appendChild(pageHead(browse.album.title, artist.name + (browse.album.subtitle ? ' • ' + browse.album.subtitle : '')));
    } else {
      body.appendChild(pageHead(artist.name, 'YouTube Music Discography'));
    }

    if (!browse.album && browse.sections && browse.sections.length > 1) {
      const row = el('div', 'srch-chips-row');
      const activeKey = sectionKey(browse.activeSection);
      browse.sections.forEach((sec) => {
        const key = sectionKey(sec);
        const btn = el('button', 'srch-chip-btn' + (activeKey === key ? ' active' : ''), sec.title);
        btn.type = 'button';
        btn.addEventListener('click', () => {
          if (sectionKey(browse.activeSection) === key) return;
          browse.activeSection = sec;
          const cached = browse.sectionCache && browse.sectionCache.get(key);
          if (cached) {
            browse.tracks = cached.tracks.slice();
            browse.albums = cached.albums.slice();
            browse.continuation = cached.continuation;
            browse.selected.clear();
            browse.loading = false;
            browse.continuationLoading = false;
            renderYtmArtistPage();
          } else {
            loadSectionTracks(sec.id, null, sec.params);
          }
        });
        row.appendChild(btn);
      });
      body.appendChild(row);
    }

    if (browse.loading) {
      if (body.classList) body.classList.remove('srch-selecting');
      const box = el('div', 'srch-none');
      box.appendChild(el('h2', null, browse.album ? 'Loading album\u2026' : 'Loading tracks\u2026'));
      box.appendChild(el('p', null, 'Fetching catalog for ' + (browse.album ? browse.album.title : artist.name) + '.'));
      body.appendChild(box);
      return;
    }

    const hasTracks = browse.tracks && browse.tracks.length > 0;
    const hasAlbums = !browse.album && browse.albums && browse.albums.length > 0;

    if (!hasTracks && !hasAlbums) {
      if (body.classList) body.classList.remove('srch-selecting');
      const box = el('div', 'srch-none');
      box.appendChild(el('h2', null, 'Nothing found'));
      box.appendChild(el('p', null, 'This section does not have any items available.'));
      body.appendChild(box);
      return;
    }

    if (hasAlbums && !hasTracks) {
      if (body.classList) body.classList.remove('srch-selecting');
      const grid = el('div', 'srch-album-grid');
      browse.albums.forEach((al, i) => {
        const card = el('button', 'srch-album-card');
        card.type = 'button';
        if (al.coverUrl) {
          const img = el('img', 'srch-album-cover');
          img.src = al.coverUrl;
          img.alt = al.title;
          card.appendChild(img);
        } else {
          card.appendChild(cover('', i, 'i-moon-music', 'srch-album-cover'));
        }
        card.appendChild(el('span', 'srch-album-title', al.title));
        if (al.subtitle) card.appendChild(el('span', 'srch-album-sub', al.subtitle));
        card.addEventListener('click', () => {
          browse.album = al;
          loadSectionTracks(al.id, null, al.params);
        });
        grid.appendChild(card);
      });
      body.appendChild(grid);

      if (browse.continuation) {
        const loadMoreBtn = el('button', 'srch-load-more', browse.continuationLoading ? 'Loading more\u2026' : 'Load more');
        loadMoreBtn.type = 'button';
        loadMoreBtn.disabled = browse.continuationLoading;
        loadMoreBtn.addEventListener('click', () => {
          loadSectionTracks(browse.activeSection.id, browse.continuation, browse.activeSection.params);
        });
        body.appendChild(loadMoreBtn);
      }
      if (preserveScroll && view) view.scrollTop = prevScroll;
      return;
    }

    if (body.classList) body.classList.add('srch-selecting');
    const tracksContainer = el('div', 'srch-tracks-list');
    browse.tracks.forEach((tr, i) => {
      tracksContainer.appendChild(ytmTrackRow(tr, i, true));
    });
    body.appendChild(tracksContainer);

    if (browse.continuation) {
      const loadMoreBtn = el('button', 'srch-load-more', browse.continuationLoading ? 'Loading more\u2026' : 'Load more songs');
      loadMoreBtn.type = 'button';
      loadMoreBtn.disabled = browse.continuationLoading;
      loadMoreBtn.addEventListener('click', () => {
        const target = browse.album || browse.activeSection;
        loadSectionTracks(target.id, browse.continuation, target.params);
      });
      body.appendChild(loadMoreBtn);
    }

    stickyBarEl = el('div', 'srch-sticky-bar');
    const selectAllBtn = el('button', 'srch-pill srch-select-all', 'Select all');
    selectAllBtn.type = 'button';
    selectAllBtn.setAttribute('data-srch-act', 'select-all');
    selectAllBtn.addEventListener('click', () => {
      const total = browse.tracks.length;
      if (browse.selected.size === total) {
        browse.selected.clear();
      } else {
        browse.tracks.forEach((t) => browse.selected.add(t.videoId));
      }
      const rows = tracksContainer.children || [];
      rows.forEach((r) => {
        const vid = r.getAttribute ? r.getAttribute('data-video-id') : null;
        if (vid && r.classList) r.classList.toggle('picked', browse.selected.has(vid));
      });
      updateStickyBar();
    });
    stickyBarEl.appendChild(selectAllBtn);

    const dlBtn = el('button', 'srch-pill primary srch-dl-action', 'Download');
    dlBtn.type = 'button';
    dlBtn.setAttribute('data-srch-act', 'download');
    dlBtn.addEventListener('click', () => {
      const targets = browse.selected.size > 0
        ? browse.tracks.filter((t) => browse.selected.has(t.videoId))
        : browse.tracks;
      if (!targets.length) return;
      const folder = (browse.album && browse.album.title) || artist.name || 'Songs';
      const noun = targets.length === 1 ? '1 song' : targets.length + ' songs';
      startBulk(targets, folder, 'Downloading ' + noun + ' to Unsorted (see the Download tab)');
    });
    stickyBarEl.appendChild(dlBtn);
    body.appendChild(stickyBarEl);
    updateStickyBar();
    if (preserveScroll && view) view.scrollTop = prevScroll;
  }

  /* ---- Page callbacks invoked by MainActivity / native ---- */

  root.onYtmSearch = function (jobId, status, payload) {
    if (jobId !== activeYtmJobId) return;
    activeYtmJobId = null;
    if (status === 'SESSION_EXPIRED') {
      showSessionExpired(payload);
      return;
    }
    if (status === 'ERROR') {
      showYtmError(payload);
      return;
    }
    try {
      const data = typeof payload === 'string' ? JSON.parse(payload) : payload;
      const term = activeYtmTerm || input.value.trim().slice(1).trim();
      if (term) ytmCache.set(term.toLowerCase(), data);
      displayYtmData(term, data);
    } catch (e) {
      showYtmError('Failed to parse search results: ' + e.message);
    }
  };

  root.onYtmSearchArtist = function (jobId, status, payload) {
    if (jobId !== activeYtmJobId) return;
  };

  root.onYtmSearchSongs = function (jobId, status, payload) {
    if (jobId !== activeYtmJobId) return;
  };

  root.onYtmArtistSections = function (jobId, status, payload) {
    if (jobId !== activeYtmJobId) return;
    if (!browse || browse.kind !== 'ytm-artist') return;
    if (status === 'SESSION_EXPIRED') {
      activeYtmJobId = null;
      showSessionExpired(payload);
      return;
    }
    if (status !== 'OK') {
      activeYtmJobId = null;
      showYtmError('Failed to load artist sections');
      return;
    }
    try {
      const sections = typeof payload === 'string' ? JSON.parse(payload) : payload;
      browse.sections = sections;
      if (sections.length) {
        browse.activeSection = sections[0];
        loadSectionTracks(sections[0].id, null, sections[0].params);
      } else {
        activeYtmJobId = null;
        browse.loading = false;
        renderYtmArtistPage();
      }
    } catch (e) {
      activeYtmJobId = null;
      showYtmError('Error loading sections');
    }
  };

  root.onYtmSectionTracks = function (jobId, status, payload) {
    if (jobId !== activeYtmJobId) return;
    if (!browse || browse.kind !== 'ytm-artist') return;
    activeYtmJobId = null;
    if (status === 'SESSION_EXPIRED') {
      showSessionExpired(payload);
      return;
    }
    if (status !== 'OK') {
      showYtmError('Failed to load tracks');
      return;
    }
    try {
      const page = typeof payload === 'string' ? JSON.parse(payload) : payload;
      const wasContinuation = !!browse.continuationLoading;
      if (wasContinuation) {
        browse.tracks = browse.tracks.concat(page.tracks || []);
        browse.albums = (browse.albums || []).concat(page.albums || []);
        browse.continuationLoading = false;
      } else {
        browse.tracks = page.tracks || [];
        browse.albums = page.albums || [];
      }
      browse.continuation = page.continuation || null;
      browse.loading = false;
      if (!browse.album && browse.activeSection && browse.sectionCache) {
        browse.sectionCache.set(sectionKey(browse.activeSection), {
          tracks: browse.tracks.slice(),
          albums: browse.albums.slice(),
          continuation: browse.continuation
        });
      }
      renderYtmArtistPage(wasContinuation);
    } catch (e) {
      showYtmError('Error parsing tracks');
    }
  };

  root.onYtmBulkProgress = function (jobId, progressJson) {
    try {
      const prog = typeof progressJson === 'string' ? JSON.parse(progressJson) : progressJson;
      if (prog.status === 'downloading') {
        const text = 'Downloading (' + (prog.completed + prog.skipped) + ' / ' + prog.total + '): ' + (prog.currentTrack || '');
        showToast(text);
      } else if (prog.status === 'done') {
        showToast('Download complete: ' + prog.completed + ' downloaded, ' + prog.skipped + ' skipped, ' + prog.failed + ' failed.');
      } else if (prog.status === 'cancelled') {
        showToast('Bulk download cancelled.');
      }
      // New files: rescan so they show up in the library straight away.
      if ((prog.status === 'done' || prog.status === 'cancelled') && prog.completed > 0 && root.NovelAudio && root.NovelAudio.rescan) root.NovelAudio.rescan();
    } catch (_) {}
  };

  function syncChips() {
    if (!chipsEl) return;
    chipsEl.querySelectorAll('[data-srch-filter]').forEach((b) => {
      const on = b.getAttribute('data-srch-filter') === filter;
      b.classList.toggle('active', on);
      b.setAttribute('aria-pressed', on ? 'true' : 'false');
    });
  }

  function run() {
    const rawVal = input.value;
    const q = rawVal.trim();
    if (clearBtn) clearBtn.hidden = !rawVal;
    if (chipsEl) chipsEl.hidden = !q;
    syncChips();

    if (q.startsWith('@')) {
      if (chipsEl) chipsEl.hidden = true;
      if (browse && browse.kind === 'ytm-artist') {
        renderYtmArtistPage();
        return;
      }
      const term = q.slice(1).trim();
      if (!term) {
        renderYtmEmpty();
      } else {
        renderYtmResults(term);
      }
      return;
    }

    activeYtmJobId = null;
    activeYtmQuery = '';
    activeYtmTerm = '';

    if (browse && browse.kind === 'ytm-artist') {
      browse = null;
      if (body && body.classList) body.classList.remove('srch-selecting');
    } else if (q) {
      browse = null; // typing leaves a category page
    }

    if (!q) { filter = 'all'; syncChips(); renderEmpty(); return; }
    renderResults(q);
  }

  // Re-opening or peeking at the Search tab refreshes local results, without blowing away an active @ online search.
  function refreshOnShow() {
    const q = input.value.trim();
    if (q.startsWith('@')) {
      const state = body.getAttribute('data-state') || '';
      if (browse && browse.kind === 'ytm-artist') return;
      const term = q.slice(1).trim();
      if (term && activeYtmQuery === term && (state === 'ytm-results' || state === 'ytm-loading' || state === 'ytm-error' || state === 'ytm-session-expired')) {
        return;
      }
    }
    run();
  }

  input.addEventListener('input', () => {
    clearTimeout(timer);
    const q = input.value.trim();
    const delay = (q.startsWith('@') && q.length > 1) ? 420 : 90;
    timer = setTimeout(run, delay);
  });
  input.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      clearTimeout(timer);
      run();
      if (input.value.trim()) rememberQuery(input.value);
      input.blur();            // hides the keyboard, like Spotify
    }
  });
  if (clearBtn) {
    clearBtn.addEventListener('click', () => { clearTimeout(timer); browse = null; input.value = ''; filter = 'all'; run(); input.focus(); });
  }
  if (chipsEl) {
    chipsEl.addEventListener('click', (e) => {
      const b = e.target.closest ? e.target.closest('[data-srch-filter]') : null;
      if (!b) return;
      filter = b.getAttribute('data-srch-filter');
      run();
    });
  }

  // Each time the tab is opened (or swiped into view), refresh it (new playlists, new recent searches, liked hearts).
  if (panel && typeof MutationObserver === 'function') {
    new MutationObserver(() => { if (panel.getAttribute('data-view') === 'search') refreshOnShow(); })
      .observe(panel, { attributes: true, attributeFilter: ['data-view'] });
  }
  if (panel && panel.addEventListener) {
    panel.addEventListener('sp-view-peek', (e) => {
      if (e && e.detail && e.detail.view === 'search') refreshOnShow();
    });
  }
  run();

  // back(): leaves a category / album / genre page; true when it did (the Back button asks first).
  root.SongSearch = { run: run, back: back, setQuery: (text) => { browse = null; input.value = text; filter = 'all'; run(); } };
})(typeof window !== 'undefined' ? window : this);
