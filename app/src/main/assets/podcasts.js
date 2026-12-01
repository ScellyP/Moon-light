/* ============================================================================
   Podcast channels: the "Podcast channels" shelf on Home, a channel's page, and the questions around them
   ============================================================================
   YouTube channels followed like podcast shows. The native half is Podcasts.kt (PodcastManager), reached through
   window.AndroidBridge; this file only shows what it hands over and passes the person's choices back.

     Home shelf        one round channel icon per channel (name under it), like the playlists above it, and a dashed
                       "Add channel" circle at the end.
     Channel page      opens when a channel is tapped: the "Notify me of new videos" switch, a "check now" button, and
                       the channel's videos as full 16:9 thumbnails (nothing cropped), each with its state:
                       NEW / Download, Waiting / Downloading, Play + Delete (downloaded), or the error + Retry.
     Add a channel     a box asking for a link or @name; the answer comes back through window.onPodcastAdded.
     Finished episode  when a downloaded episode plays to its end (NovelAudio calls window.onPodcastEpisodeEnded) a
                       popup asks whether to delete it.

   Native -> page: window.onPodcastChanged(libraryChanged), onPodcastAdded(ok, message), onPodcastChecked(count).
   Downloaded episodes are registered with NovelAudio.registerPodcastTracks(): playable, but not part of the music
   library (not in All songs, Search, playlists or Recently played).

   Podcasts is a feature switched on in Settings > Podcasts (podcastsEnabled, off by default): off hides the Home shelf and
   the native side checks nothing.

   window.PodcastsUI = { refresh(), openChannel(id), closePage(), back(), setEnabled(), isEnabled() }   back() = true when it closed something.
   ========================================================================= */
(function (root) {
  'use strict';

  const doc = root.document;
  if (!doc) return;
  const shelf = doc.getElementById('sp-shelf-podcasts-row');
  const section = doc.getElementById('sp-shelf-podcasts');
  if (!shelf) return;

  const $ = (id) => doc.getElementById(id);
  const bridge = () => root.AndroidBridge || null;
  const audio = () => root.NovelAudio || null;

  let data = { channels: [] };
  let openId = null;                 // the channel whose page is open
  let checking = false;
  let confirmDone = null;            // closes the question box (called with nothing: counts as "no")
  const images = new Map();          // "c:<channel id>" / "v:<video id>" -> data: URI (only pictures that arrived)
  const endedQueue = [];             // finished episodes waiting for their "delete it?" question

  function el(tag, cls, text) {
    const n = doc.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined) n.textContent = text;
    return n;
  }
  function button(cls, label, text) {
    const b = el('button', cls, text);
    b.type = 'button';
    if (label) b.setAttribute('aria-label', label);
    return b;
  }
  function icon(id) {
    const svg = doc.createElementNS ? doc.createElementNS('http://www.w3.org/2000/svg', 'svg') : el('svg');
    svg.setAttribute('class', 'ico');
    const use = doc.createElementNS ? doc.createElementNS('http://www.w3.org/2000/svg', 'use') : el('use');
    use.setAttribute('href', '#' + id);
    svg.appendChild(use);
    return svg;
  }
  function toast(message) {
    if (root.SongMenu && root.SongMenu.toast) root.SongMenu.toast(message);
  }

  /* ---- pure helpers (the tests run these) ---- */
  const channelOf = (id) => data.channels.find((c) => c.id === id) || null;
  const episodes = (ch) => (Array.isArray(ch && ch.eps) ? ch.eps.slice().sort((a, b) => (b.p || 0) - (a.p || 0)) : []);
  const newCount = (ch) => episodes(ch).filter((e) => e.s === 'new').length;
  const initialOf = (name) => (String(name || '').trim().charAt(0) || '?').toUpperCase();

  function formatLength(seconds) {
    const d = Math.round(Number(seconds) || 0);
    if (d <= 0) return '';
    if (d >= 3600) return Math.floor(d / 3600) + ' h ' + String(Math.round((d % 3600) / 60)).padStart(2, '0') + ' min';
    return Math.max(1, Math.round(d / 60)) + ' min';
  }
  function clock(seconds) {
    const t = Math.max(0, Math.floor(Number(seconds) || 0));
    const h = Math.floor(t / 3600), m = Math.floor((t % 3600) / 60), sec = t % 60;
    return (h ? h + ':' + String(m).padStart(2, '0') : String(m)) + ':' + String(sec).padStart(2, '0');
  }
  function formatBytes(bytes) {
    const b = Number(bytes) || 0;
    if (b >= 1024 * 1024 * 1024) return (b / (1024 * 1024 * 1024)).toFixed(1) + ' GB';
    if (b >= 1024 * 1024) return Math.round(b / (1024 * 1024)) + ' MB';
    return Math.max(0, Math.round(b / 1024)) + ' KB';
  }
  const resumable = (ep) => ep.s === 'done' && !ep.f && Number(ep.pos) > 10;

  function metaText(ep) {
    const when = ep.p ? new Date(ep.p).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' }) : '';
    const done = ep.f ? 'Finished' : resumable(ep) ? 'Downloaded \u00b7 at ' + clock(ep.pos) : 'Downloaded';
    const state = { queued: 'Waiting\u2026', downloading: 'Downloading\u2026', done: done, failed: ep.m ? 'Failed: ' + ep.m : 'Failed' }[ep.s] || '';
    return [when, formatLength(ep.d), state].filter(Boolean).join(' \u00b7 ');
  }

  /* ---- reading what the native side has ---- */
  function read() {
    try {
      const b = bridge();
      if (b && b.podcastList) data = JSON.parse(b.podcastList()) || { channels: [] };
    } catch (e) { /* keep what is shown */ }
    if (!data || !Array.isArray(data.channels)) data = { channels: [] };
  }
  function image(key) {
    if (images.has(key)) return images.get(key);
    let uri = '';
    try { const b = bridge(); if (b && b.podcastImage) uri = b.podcastImage(key) || ''; } catch (e) { uri = ''; }
    if (uri) images.set(key, uri);
    return uri;
  }

  // The downloaded episodes can be played: tell the player about them (channel by channel, newest first).
  function register() {
    const a = audio();
    if (!a || !a.registerPodcastTracks) return;
    const list = [];
    data.channels.forEach((ch) => {
      episodes(ch).forEach((ep) => {
        if (ep.s === 'done' && ep.path) {
          list.push({ path: ep.path, title: ep.t, artist: ch.name, channelId: ch.id, speed: ch.speed, resumeSec: ep.f ? 0 : ep.pos, durationSec: ep.d });
        }
      });
    });
    try { a.registerPodcastTracks(list); } catch (e) { /* the player is not ready yet */ }
  }

  /* ---- the Home shelf ---- */
  function makeIcon(ch, cls) {
    const box = el('div', cls || 'pc-icon');
    const uri = image('c:' + ch.id);
    if (uri) {
      const img = el('img');
      img.src = uri;
      img.alt = '';
      box.appendChild(img);
    } else {
      box.appendChild(el('span', 'pc-initial', initialOf(ch.name)));
    }
    return box;
  }

  function renderShelf() {
    shelf.textContent = '';
    data.channels.forEach((ch) => {
      const card = el('div', 'sp-card pc-card');
      card.setAttribute('data-pc-channel', ch.id);
      const main = button('sp-card-main', ch.name);
      const iconBox = makeIcon(ch);
      const count = newCount(ch);
      if (count > 0) iconBox.appendChild(el('span', 'pc-badge', String(count)));
      main.appendChild(iconBox);
      main.appendChild(el('span', 'sp-card-name', ch.name));
      main.addEventListener('click', () => openChannel(ch.id));
      card.appendChild(main);
      shelf.appendChild(card);
    });
    const add = el('div', 'sp-card pc-card pc-card-new');
    add.setAttribute('data-pc-add', '1');
    const main = button('sp-card-main', 'Add channel');
    const circle = el('div', 'pc-icon');
    circle.appendChild(icon('i-plus'));
    main.appendChild(circle);
    main.appendChild(el('span', 'sp-card-name', 'Add channel'));
    main.addEventListener('click', openAdd);
    add.appendChild(main);
    shelf.appendChild(add);
  }

  /* ---- a channel's page ---- */
  function episodeCard(ch, ep) {
    const card = el('div', 'pc-ep ' + (ep.s || 'idle'));
    card.setAttribute('data-pc-video', ep.v);
    const thumb = el('div', 'pc-thumb');
    const uri = image('v:' + ep.v);
    if (uri) {
      const img = el('img');
      img.src = uri;
      img.alt = '';
      thumb.appendChild(img);
    }
    if (ep.s === 'new') thumb.appendChild(el('span', 'pc-tag', 'NEW'));
    if (ep.s === 'done') thumb.addEventListener('click', () => play(ep));
    card.appendChild(thumb);
    card.appendChild(el('div', 'pc-ep-title', ep.t));
    card.appendChild(el('div', 'pc-ep-meta' + (ep.s === 'failed' ? ' failed' : ''), metaText(ep)));

    const actions = el('div', 'pc-ep-actions');
    if (ep.s === 'done') {
      const playBtn = button('pc-btn-main', resumable(ep) ? 'Resume' : 'Play', resumable(ep) ? 'Resume' : 'Play');
      playBtn.addEventListener('click', () => play(ep));
      const del = button('pc-btn-ghost', 'Delete this episode');
      del.appendChild(icon('i-trash'));
      del.appendChild(doc.createTextNode('Delete'));
      del.addEventListener('click', () => askDelete(ch, ep));
      actions.appendChild(playBtn);
      actions.appendChild(del);
    } else if (ep.s === 'queued' || ep.s === 'downloading') {
      const busy = button('pc-btn-main', ep.s === 'queued' ? 'Waiting to download' : 'Downloading', ep.s === 'queued' ? 'Waiting\u2026' : 'Downloading\u2026');
      busy.disabled = true;
      actions.appendChild(busy);
    } else {
      const get = button('pc-btn-main', 'Download', ep.s === 'failed' ? 'Retry' : 'Download');
      get.addEventListener('click', () => download(ch, ep));
      actions.appendChild(get);
    }
    card.appendChild(actions);
    return card;
  }

  function renderPage() {
    const ch = openId ? channelOf(openId) : null;
    if (!ch) return closePage();
    const top = $('pc-page-icon');
    top.textContent = '';
    const uri = image('c:' + ch.id);
    if (uri) {
      const img = el('img');
      img.src = uri;
      img.alt = '';
      top.appendChild(img);
    } else {
      top.appendChild(el('span', 'pc-initial', initialOf(ch.name)));
    }
    $('pc-page-title').textContent = ch.name;
    const menuTitle = $('pc-menu-title');
    if (menuTitle) menuTitle.textContent = ch.name;
    const menuIcon = $('pc-menu-icon');
    if (menuIcon) {
      menuIcon.textContent = '';
      if (uri) {
        const img = el('img');
        img.src = uri;
        img.alt = '';
        menuIcon.appendChild(img);
      } else {
        menuIcon.appendChild(el('span', 'pc-initial', initialOf(ch.name)));
      }
    }
    if ($('pc-page-notify')) $('pc-page-notify').checked = !!ch.notify;
    if ($('pc-page-auto')) $('pc-page-auto').checked = !!ch.auto;
    if ($('pc-page-wifi')) $('pc-page-wifi').checked = ch.wifi !== false;
    if ($('pc-page-wifi-row')) $('pc-page-wifi-row').hidden = !ch.auto;
    if ($('pc-page-keep')) $('pc-page-keep').value = String(ch.keep || 0);
    const count = Number(ch.downloaded) || 0;
    if ($('pc-page-storage')) $('pc-page-storage').textContent = count ? count + (count === 1 ? ' episode' : ' episodes') + ' downloaded \u00b7 ' + formatBytes(ch.bytes) : 'No downloads';
    if ($('pc-page-delall')) $('pc-page-delall').hidden = !count;
    const list = $('pc-page-list');
    list.textContent = '';
    const eps = episodes(ch);
    if (!eps.length) list.appendChild(el('div', 'pc-empty', 'No videos yet. New uploads will show up here.'));
    eps.forEach((ep) => list.appendChild(episodeCard(ch, ep)));
  }

  function render() {
    renderShelf();
    if (openId) renderPage();
  }

  // The feature is switched on in Settings (podcastsEnabled, off by default). Off: the Home shelf is hidden, no episode is
  // playable, and the native side stops checking (it is told on every launch and on every change).
  function enabled() {
    const a = audio();
    return !!(a && a.getSetting && a.getSetting('podcastsEnabled') === true);
  }
  function syncEnabled() {
    const on = enabled();
    if (section) section.hidden = !on;
    try { const b = bridge(); if (b && b.podcastSetEnabled) b.podcastSetEnabled(on); } catch (e) { /* the next launch tells it */ }
    return on;
  }
  function setEnabled() {
    const on = syncEnabled();
    if (!on) { closeAll(); registerNone(); } else { refresh(); }
  }
  function registerNone() {
    const a = audio();
    try { if (a && a.registerPodcastTracks) a.registerPodcastTracks([]); } catch (e) { /* the player is not ready */ }
  }
  function closeAll() {
    ['pc-confirm-layer', 'pc-help-layer', 'pc-menu-layer', 'pc-add-layer', 'pc-page-layer'].forEach((id) => { const l = $(id); if (l) l.classList.add('hidden'); });
    openId = null;
    endedQueue.length = 0;
  }

  /* ---- podcast options menu & help descriptions ---- */
  const FEATURE_DESCRIPTIONS = {
    check: {
      title: 'Check for new videos',
      desc: 'Checks YouTube now to see if this channel has uploaded any new videos since the last check.'
    },
    notify: {
      title: 'Notify me of new videos',
      desc: 'Get an Android notification with a Download button when this channel uploads. Nothing downloads by itself.'
    },
    auto: {
      title: 'Download new videos automatically',
      desc: 'New uploads from this channel are automatically downloaded in the background as MP3 audio files.'
    },
    wifi: {
      title: 'Only on Wi-Fi',
      desc: 'When automatic downloads are enabled, new videos wait for a Wi-Fi connection to download so you save mobile data.'
    },
    keep: {
      title: 'Keep the latest episodes',
      desc: 'Finished episodes beyond this number are automatically deleted from your phone. Episodes you have not finished are never deleted.'
    },
    delall: {
      title: 'Delete all downloads',
      desc: 'Deletes all downloaded audio files for this channel from your phone to free up space. They stay listed and can be downloaded again.'
    },
    remove: {
      title: 'Remove channel',
      desc: 'Removes this channel from your podcasts, cancels active downloads, and deletes its downloaded episodes from your phone.'
    }
  };

  function openMenu() {
    const ch = openId ? channelOf(openId) : null;
    if (!ch) return false;
    const layer = $('pc-menu-layer');
    if (!layer) return false;
    renderPage();
    layer.classList.remove('hidden');
    if (root.SpotifyUI && root.SpotifyUI.syncTint) root.SpotifyUI.syncTint();
    return true;
  }

  function closeMenu() {
    const layer = $('pc-menu-layer');
    if (layer) layer.classList.add('hidden');
    return true;
  }

  const menuOpen = () => {
    const l = $('pc-menu-layer');
    return !!(l && !l.classList.contains('hidden'));
  };

  function showHelp(key) {
    const info = FEATURE_DESCRIPTIONS[key];
    if (!info) return;
    const layer = $('pc-help-layer');
    if (!layer) return;
    const t = $('pc-help-title');
    if (t) t.textContent = info.title;
    const d = $('pc-help-desc');
    if (d) d.textContent = info.desc;
    layer.classList.remove('hidden');
  }

  function closeHelp() {
    const layer = $('pc-help-layer');
    if (layer) layer.classList.add('hidden');
    return true;
  }

  const helpOpen = () => {
    const l = $('pc-help-layer');
    return !!(l && !l.classList.contains('hidden'));
  };

  function wireLongPress(element, key) {
    if (!element || !element.addEventListener) return;
    let timer = null;
    let startX = 0, startY = 0;
    let didHold = false;

    function start(e) {
      didHold = false;
      const pt = (e.touches && e.touches[0]) ? e.touches[0] : e;
      startX = pt.clientX || 0;
      startY = pt.clientY || 0;
      if (timer) clearTimeout(timer);
      timer = setTimeout(() => {
        didHold = true;
        showHelp(key);
      }, 500);
    }

    function move(e) {
      if (!timer) return;
      const pt = (e.touches && e.touches[0]) ? e.touches[0] : e;
      const cx = pt.clientX || 0;
      const cy = pt.clientY || 0;
      if (Math.hypot(cx - startX, cy - startY) > 10) {
        clearTimeout(timer);
        timer = null;
      }
    }

    function cancel() {
      if (timer) {
        clearTimeout(timer);
        timer = null;
      }
    }

    element.addEventListener('touchstart', start, { passive: true });
    element.addEventListener('touchmove', move, { passive: true });
    element.addEventListener('touchend', cancel, { passive: true });
    element.addEventListener('touchcancel', cancel, { passive: true });
    element.addEventListener('mousedown', start);
    element.addEventListener('mousemove', move);
    element.addEventListener('mouseup', cancel);
    element.addEventListener('mouseleave', cancel);

    element.addEventListener('click', (e) => {
      if (didHold) {
        e.preventDefault();
        e.stopPropagation();
        didHold = false;
      }
    }, true);
  }

  function refresh() {
    if (!enabled()) return;
    read();
    register();
    render();
  }

  function openChannel(id) {
    if (!channelOf(id)) return false;
    openId = id;
    renderPage();
    $('pc-page-layer').classList.remove('hidden');
    return true;
  }
  function closePage() {
    closeMenu();
    closeHelp();
    openId = null;
    const layer = $('pc-page-layer');
    if (layer) layer.classList.add('hidden');
    return true;
  }

  /* ---- actions ---- */
  function download(ch, ep) {
    const b = bridge();
    if (!b || !b.podcastDownload) return toast('Downloading only works in the installed app.');
    let ok = false;
    try { ok = b.podcastDownload(ch.id, ep.v); } catch (e) { ok = false; }
    if (!ok) toast('That episode is already downloading or downloaded.');
    read();
    render();
  }

  function play(ep) {
    const a = audio();
    if (!a || !a.playPodcast) return;
    if (a.playPodcast(ep.path)) {
      closePage();
    } else {
      toast('Could not play that episode.');
    }
  }

  function removeEpisodeFile(ch, ep) {
    const b = bridge();
    try { if (b && b.podcastDeleteEpisode) b.podcastDeleteEpisode(ch.id, ep.v); } catch (e) { /* shown again as downloaded */ }
    read();
    register();
    render();
  }

  function askDelete(ch, ep) {
    ask('Delete this episode?', ep.t + '\n\nIt is deleted from your phone. You can download it again later.', [
      { label: 'Delete', cls: 'pc-btn-danger', run: () => removeEpisodeFile(ch, ep) },
      { label: 'Keep', cls: 'pc-btn-ghost' },
    ]);
  }

  /* ---- the question box ---- */
  function ask(title, text, buttons) {
    const layer = $('pc-confirm-layer');
    const actions = $('pc-confirm-actions');
    if (!layer || !actions) return false;
    $('pc-confirm-title').textContent = title;
    $('pc-confirm-text').textContent = text;
    actions.textContent = '';
    const finish = (run) => {
      layer.classList.add('hidden');
      confirmDone = null;
      if (typeof run === 'function') run();
      showNextEnded();
    };
    confirmDone = () => finish(null);
    buttons.forEach((b) => {
      const btn = button(b.cls || 'pc-btn-ghost', b.label, b.label);
      btn.addEventListener('click', () => finish(b.run));
      actions.appendChild(btn);
    });
    layer.classList.remove('hidden');
    return true;
  }
  const questionOpen = () => { const l = $('pc-confirm-layer'); return !!(l && !l.classList.contains('hidden')); };

  // A downloaded episode played to its end: ask whether to delete it (one question at a time).
  function onEnded(path) {
    const b = bridge();
    try { if (b && b.podcastMarkFinished) b.podcastMarkFinished(path); } catch (e) { /* asked anyway */ }
    const a = audio();
    if (a && a.notePodcastPosition) a.notePodcastPosition(path, 0);
    read();                                    // "keep the latest N" may have removed it already: then nothing is left to ask about
    register();
    render();
    for (const ch of data.channels) {
      const ep = (ch.eps || []).find((e) => e.path === path && e.s === 'done');
      if (ep) { endedQueue.push({ ch: ch, ep: ep }); break; }
    }
    showNextEnded();
  }
  function showNextEnded() {
    if (questionOpen() || !endedQueue.length) return;
    const item = endedQueue.shift();
    ask('Finished listening', '\u201c' + item.ep.t + '\u201d\n\nDelete this episode to free up space?', [
      { label: 'Delete episode', cls: 'pc-btn-danger', run: () => removeEpisodeFile(item.ch, item.ep) },
      { label: 'Keep it', cls: 'pc-btn-ghost' },
    ]);
  }

  function askDeleteAll(ch) {
    const count = Number(ch.downloaded) || 0;
    ask('Delete all downloads?', count + (count === 1 ? ' episode' : ' episodes') + ' of ' + ch.name + ' (' + formatBytes(ch.bytes) + ') will be deleted from your phone. They stay listed and can be downloaded again.', [
      { label: 'Delete all', cls: 'pc-btn-danger', run: () => {
        const b = bridge();
        try { if (b && b.podcastDeleteAll) b.podcastDeleteAll(ch.id); } catch (e) { /* still downloaded */ }
        read(); register(); render();
      } },
      { label: 'Cancel', cls: 'pc-btn-ghost' },
    ]);
  }

  // Removing a channel stops its downloads and deletes its downloaded episodes (done by the native side).
  function askRemoveChannel(ch) {
    const hasFiles = episodes(ch).some((e) => e.s === 'done');
    const busy = episodes(ch).some((e) => e.s === 'queued' || e.s === 'downloading');
    const effects = [];
    if (busy) effects.push('Downloads in progress are stopped.');
    if (hasFiles) effects.push('Downloaded episodes are deleted from your phone.');
    ask('Remove ' + ch.name + '?', effects.length ? effects.join(' ') : 'You can add it again at any time.', [
      { label: 'Remove channel', cls: 'pc-btn-danger', run: () => removeChannel(ch) },
      { label: 'Cancel', cls: 'pc-btn-ghost' },
    ]);
  }
  function removeChannel(ch) {
    const b = bridge();
    try { if (b && b.podcastRemove) b.podcastRemove(ch.id); } catch (e) { /* still listed */ }
    closePage();
    read();
    register();
    render();
  }

  /* ---- adding a channel ---- */
  const addOpen = () => { const l = $('pc-add-layer'); return !!(l && !l.classList.contains('hidden')); };
  function setStatus(message, isError) {
    const status = $('pc-add-status');
    if (!status) return;
    status.textContent = message || '';
    status.className = 'pc-dialog-status' + (isError ? ' error' : '');
  }
  function openAdd() {
    const input = $('pc-add-input');
    if (input) input.value = '';
    setStatus('', false);
    const ok = $('pc-add-ok');
    if (ok) ok.disabled = false;
    $('pc-add-layer').classList.remove('hidden');
    if (input && input.focus) input.focus();
  }
  function closeAdd() { $('pc-add-layer').classList.add('hidden'); }
  function submitAdd() {
    const input = $('pc-add-input');
    const text = input ? input.value.trim() : '';
    if (!text) return setStatus('Paste a YouTube channel link or an @name.', true);
    const b = bridge();
    if (!b || !b.podcastAdd) return setStatus('Adding channels only works in the installed app.', true);
    $('pc-add-ok').disabled = true;
    setStatus('Looking for the channel\u2026', false);
    try { b.podcastAdd(text); } catch (e) {
      $('pc-add-ok').disabled = false;
      setStatus('Could not add that channel.', true);
    }
  }

  function checkNow() {
    const b = bridge();
    if (checking || !b || !b.podcastCheckNow) return;
    checking = true;
    $('pc-page-check').disabled = true;
    try { b.podcastCheckNow(); } catch (e) { checking = false; $('pc-page-check').disabled = false; }
  }

  /* ---- wiring ---- */
  function bind() {
    if ($('pc-page-back')) $('pc-page-back').addEventListener('click', closePage);
    if ($('pc-page-more')) $('pc-page-more').addEventListener('click', openMenu);
    if ($('pc-menu-close')) $('pc-menu-close').addEventListener('click', closeMenu);
    if ($('pc-menu-scrim')) $('pc-menu-scrim').addEventListener('click', closeMenu);
    if ($('pc-menu-layer')) {
      $('pc-menu-layer').addEventListener('click', (e) => {
        if (e.target === $('pc-menu-layer') || e.target === $('pc-menu-scrim')) closeMenu();
      });
    }
    if ($('pc-help-ok')) $('pc-help-ok').addEventListener('click', closeHelp);
    if ($('pc-help-layer')) {
      $('pc-help-layer').addEventListener('click', (e) => {
        if (e.target === $('pc-help-layer')) closeHelp();
      });
    }

    if ($('pc-page-check')) $('pc-page-check').addEventListener('click', checkNow);
    if ($('pc-page-notify')) $('pc-page-notify').addEventListener('change', () => {
      const ch = channelOf(openId);
      if (!ch) return;
      const on = $('pc-page-notify').checked;
      try { const b = bridge(); if (b && b.podcastSetNotify) b.podcastSetNotify(ch.id, on); } catch (e) { /* unchanged */ }
      ch.notify = on;
      toast(on ? 'You will be notified of new videos.' : 'Notifications for this channel are off.');
    });
    if ($('pc-page-auto')) $('pc-page-auto').addEventListener('change', () => {
      const ch = channelOf(openId);
      if (!ch) return;
      ch.auto = $('pc-page-auto').checked;
      if ($('pc-page-wifi-row')) $('pc-page-wifi-row').hidden = !ch.auto;
      try { const b = bridge(); if (b && b.podcastSetAuto) b.podcastSetAuto(ch.id, ch.auto); } catch (e) { /* unchanged */ }
      toast(ch.auto ? 'New videos will download by themselves.' : 'Automatic downloads are off.');
    });
    if ($('pc-page-wifi')) $('pc-page-wifi').addEventListener('change', () => {
      const ch = channelOf(openId);
      if (!ch) return;
      ch.wifi = $('pc-page-wifi').checked;
      try { const b = bridge(); if (b && b.podcastSetWifiOnly) b.podcastSetWifiOnly(ch.id, ch.wifi); } catch (e) { /* unchanged */ }
    });
    if ($('pc-page-keep')) $('pc-page-keep').addEventListener('change', () => {
      const ch = channelOf(openId);
      if (!ch) return;
      ch.keep = parseInt($('pc-page-keep').value, 10) || 0;
      try { const b = bridge(); if (b && b.podcastSetKeep) b.podcastSetKeep(ch.id, ch.keep); } catch (e) { /* unchanged */ }
      if (ch.keep) toast('Finished episodes beyond the latest ' + ch.keep + ' will be deleted.');
    });
    if ($('pc-page-delall')) $('pc-page-delall').addEventListener('click', () => { const ch = channelOf(openId); if (ch) askDeleteAll(ch); });
    if ($('pc-page-remove')) $('pc-page-remove').addEventListener('click', () => { const ch = channelOf(openId); if (ch) askRemoveChannel(ch); });
    if ($('pc-add-cancel')) $('pc-add-cancel').addEventListener('click', closeAdd);
    if ($('pc-add-ok')) $('pc-add-ok').addEventListener('click', submitAdd);
    if ($('pc-add-input')) $('pc-add-input').addEventListener('keydown', (e) => { if (e.key === 'Enter') submitAdd(); });
    if ($('pc-add-layer')) $('pc-add-layer').addEventListener('click', (e) => { if (e.target === $('pc-add-layer')) closeAdd(); });
    if ($('pc-confirm-layer')) $('pc-confirm-layer').addEventListener('click', (e) => { if (e.target === $('pc-confirm-layer') && confirmDone) confirmDone(); });

    // Wire long-press handlers on each option row
    ['check', 'notify', 'auto', 'wifi', 'keep', 'delall', 'remove'].forEach((key) => {
      let target = null;
      if (key === 'check') target = $('pc-page-check');
      else if (key === 'notify') target = $('pc-page-notify') ? $('pc-page-notify').parentElement : null;
      else if (key === 'auto') target = $('pc-page-auto') ? $('pc-page-auto').parentElement : null;
      else if (key === 'wifi') target = $('pc-page-wifi-row');
      else if (key === 'keep') target = $('pc-page-keep') ? $('pc-page-keep').parentElement : null;
      else if (key === 'delall') target = $('pc-page-storage-row') || $('pc-page-delall');
      else if (key === 'remove') target = $('pc-page-remove');
      if (target) wireLongPress(target, key);
    });
    if (doc.querySelectorAll) {
      try {
        const list = doc.querySelectorAll('[data-pc-opt]');
        for (let i = 0; i < list.length; i++) {
          const k = list[i].getAttribute('data-pc-opt');
          if (k) wireLongPress(list[i], k);
        }
      } catch (e) { /* ignore */ }
    }
    if (doc.addEventListener) {
      doc.addEventListener('keydown', (e) => {
        if (e.key === 'Escape') {
          if (helpOpen()) { closeHelp(); return; }
          if (menuOpen()) { closeMenu(); return; }
        }
      });
    }
  }

  function back() {
    if (questionOpen()) { if (confirmDone) confirmDone(); return true; }
    if (helpOpen()) { closeHelp(); return true; }
    if (menuOpen()) { closeMenu(); return true; }
    if (addOpen()) { closeAdd(); return true; }
    const layer = $('pc-page-layer');
    if (layer && !layer.classList.contains('hidden')) { closePage(); return true; }
    return false;
  }

  /* ---- resume position: saved while an episode plays (about every 5 s) and when it is paused ---- */
  const savedAt = new Map();
  let wasPlaying = false;
  function saveProgress() {
    const a = audio();
    const b = bridge();
    const pb = a && a.getPodcastPlayback ? a.getPodcastPlayback() : null;
    if (!pb || !b || !b.podcastSaveProgress) { wasPlaying = false; return; }
    const worthSaving = pb.playing || wasPlaying;
    wasPlaying = !!pb.playing;
    if (!worthSaving || !(pb.positionSec > 0)) return;
    if (Math.abs(pb.positionSec - (savedAt.get(pb.path) || 0)) < 2) return;
    savedAt.set(pb.path, pb.positionSec);
    try { b.podcastSaveProgress(pb.path, pb.positionSec, pb.durationSec || 0); } catch (e) { /* next time */ }
    if (a.notePodcastPosition) a.notePodcastPosition(pb.path, pb.positionSec);
  }
  if (typeof root.setInterval === 'function') root.setInterval(() => { if (enabled()) saveProgress(); }, 5000);

  /* ---- native -> page ---- */
  root.onPodcastChanged = function () { refresh(); };
  root.onPodcastAdded = function (ok, message) {
    const addButton = $('pc-add-ok');
    if (addButton) addButton.disabled = false;
    if (!ok) return setStatus(message || 'Could not add that channel.', true);
    closeAdd();
    refresh();
    toast('Channel added.');
  };
  root.onPodcastChecked = function (count) {
    checking = false;
    const check = $('pc-page-check');
    if (check) check.disabled = false;
    refresh();
    toast(count < 0 ? 'Could not check right now.' : count === 0 ? 'No new videos.' : count === 1 ? '1 new video.' : count + ' new videos.');
  };
  root.onPodcastEpisodeEnded = onEnded;
  root.onPodcastSpeedChanged = function (channelId, rate) {
    const ch = channelOf(channelId);
    if (ch) ch.speed = rate;
    try { const b = bridge(); if (b && b.podcastSetSpeed) b.podcastSetSpeed(channelId, rate); } catch (e) { /* not remembered */ }
  };

  if ($('pc-page-layer') && $('pc-add-layer') && $('pc-confirm-layer')) bind();
  syncEnabled();
  refresh();

  root.PodcastsUI = { saveProgress: saveProgress, formatLength: formatLength, formatBytes: formatBytes, refresh: refresh, openChannel: openChannel, closePage: closePage, openMenu: openMenu, closeMenu: closeMenu, isMenuOpen: menuOpen, showHelp: showHelp, closeHelp: closeHelp, isHelpOpen: helpOpen, back: back, metaText: metaText, setEnabled: setEnabled, isEnabled: enabled };
  if (typeof module !== 'undefined' && module.exports) module.exports = root.PodcastsUI;
})(typeof window !== 'undefined' ? window : this);
