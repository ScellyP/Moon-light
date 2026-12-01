// Run with: node tests/download-queue.test.js
// Tests download-queue.js: track matching with URL-encoded paths, sorting out of Unsorted,
// in-place batch status updates, and sorter lifecycle.
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const { createNode, findAll, click: bubbleClick } = require('./fake-dom');

const ASSETS = path.join(__dirname, '../app/src/main/assets');
const SRC = fs.readFileSync(path.join(ASSETS, 'download-queue.js'), 'utf8');

let n = 0;
function check(name, fn) { try { fn(); } catch (e) { console.log('FAIL -', name); throw e; } n++; console.log('ok -', name); }

function makeNode(tag) {
  const n = createNode(tag);
  const origMatches = n.matchesAttr;
  n.matchesAttr = (sel) => {
    if (!sel) return false;
    if (sel.indexOf(',') !== -1) return sel.split(',').some((part) => n.matchesAttr(part.trim()));
    if (sel[0] === '.') return n.classList.contains(sel.slice(1));
    if (sel === n.tag) return true;
    return origMatches(sel);
  };
  n.focus = n.focus || (() => {});
  n.remove = () => { if (n.parent) n.parent.removeChild(n); };
  n.cloneNode = (deep) => {
    const c = makeNode(n.tag);
    c.className = n.className;
    c._text = n._text;
    c.attrs = Object.assign({}, n.attrs);
    if (deep) n.children.forEach((ch) => c.appendChild(ch.cloneNode(true)));
    return c;
  };
  return n;
}

function makeEnv(opts) {
  const o = opts || {};
  const byId = {};
  const bodyEl = makeNode('body');
  ['audio-panel', 'sp-view-download', 'dl-queue'].forEach((id) => {
    const el = makeNode('div');
    el.attrs.id = id;
    byId[id] = el;
  });
  byId['audio-panel'].attrs['data-view'] = 'download';
  byId['audio-panel'].appendChild(byId['sp-view-download']);
  byId['sp-view-download'].appendChild(byId['dl-queue']);

  let bulkState = o.initialState || [];
  let intervalFn = null;
  let cleared = 0;
  let cancelled = [];
  const added = [];
  const removed = [];
  const created = [];
  const played = [];
  const editOpened = [];
  const toasts = [];
  let rescans = 0;
  const tracks = o.tracks || [];
  const playlists = o.playlists || [
    { key: 'name:Unsorted', name: 'Unsorted', count: 2 },
    { key: 'name:Rock', name: 'Rock', count: 3 },
    { key: 'name:Empty', name: 'Empty', count: 0 },
    { key: 'list:1', name: 'Chill', count: 2 },
  ];
  const membership = o.membership || {};

  const doc = {
    body: bodyEl,
    hidden: false,
    getElementById: (id) => byId[id] || null,
    createElement: makeNode,
    createElementNS: (ns, tag) => makeNode(tag),
    elementFromPoint: o.elementFromPoint || (() => null),
  };

  const rootListeners = {};
  const sandbox = {
    document: doc,
    innerWidth: 400,
    console,
    setTimeout: (fn) => { if (typeof fn === 'function') fn(); return 1; },
    clearTimeout() {},
    setInterval: (fn) => { intervalFn = fn; return 1; },
    clearInterval() {},
    addEventListener: (type, fn) => { (rootListeners[type] = rootListeners[type] || []).push(fn); },
    removeEventListener: (type, fn) => {
      if (rootListeners[type]) rootListeners[type] = rootListeners[type].filter((f) => f !== fn);
    },
    emitRoot: (type, ev) => { (rootListeners[type] || []).slice().forEach((fn) => fn(ev)); },
    AndroidBridge: {
      ytmBulkState: () => JSON.stringify(bulkState),
      ytmClearBulk: () => { cleared++; bulkState = bulkState.filter((b) => !b.finished); },
      ytmCancelBulkDownload: (id) => { cancelled.push(id); return true; },
    },
    NovelAudio: {
      _state: { tracks },
      getTracks: () => tracks,
      getPlaylistTargets: () => playlists,
      getSongPlaylists: (id) => membership[id] || ['name:Unsorted'],
      addSongToPlaylist: (key, id) => {
        added.push([key, id]);
        const pl = playlists.find((p) => p.key === key);
        if (pl) pl.count = (pl.count || 0) + 1;
        return true;
      },
      removeSongFromPlaylist: (key, id) => {
        removed.push([key, id]);
        const pl = playlists.find((p) => p.key === key);
        if (pl && pl.count > 0) pl.count -= 1;
        return true;
      },
      createPlaylist: (name) => {
        const trimmed = String(name || '').trim();
        if (!trimmed) return { ok: false, error: 'empty' };
        if (playlists.some((p) => p.name.toLowerCase() === trimmed.toLowerCase())) {
          return { ok: false, error: 'taken' };
        }
        const entry = { key: 'name:' + trimmed, name: trimmed, count: 0 };
        playlists.push(entry);
        created.push(entry);
        return { ok: true, key: entry.key, name: entry.name };
      },
      playTrack: (id) => { played.push(id); return true; },
      rescan: () => { rescans++; },
    },
    SpotifyUI: {
      getCover: (name) => 'cover:' + name,
    },
    SongMenu: {
      toast: (t) => toasts.push(t),
      openSongEdit: (id) => { editOpened.push(id); return true; },
    },
  };
  sandbox.window = sandbox;
  vm.runInNewContext(SRC, sandbox);

  const setState = (next) => { bulkState = next; if (sandbox.DownloadQueue) sandbox.DownloadQueue.refresh(); };
  const byClass = (root, cls) => findAll(root, (c) => c.classList.contains(cls));
  return {
    sandbox, doc, byId, setState, byClass,
    tick: () => { if (intervalFn) intervalFn(); },
    added, removed, created, played, editOpened, toasts, cancelled, playlists, tracks,
    getCleared: () => cleared,
    getRescans: () => rescans,
  };
}

check('builds playlist carousel into downloader, hides empty playlists, removes Clear button when finished so X clears, and shows failed error', () => {
  const env = makeEnv({
    initialState: [{
      id: 'b1', folder: 'Queen', finished: false, cancelled: false, percent: 50, speed: '1MiB/s', eta: 10,
      items: [
        { name: 'Queen - Bohemian Rhapsody', state: 'downloading', cover: '', error: '' },
        { name: 'Queen - Broken', state: 'failed', cover: '', error: 'Bot check failed' },
      ],
    }],
  });
  const box = env.byId['dl-queue'];
  assert.strictEqual(box.hidden, false);
  assert.strictEqual(env.byClass(box, 'dl-sp-cover-area').length, 0, 'legacy cover area removed');
  assert.strictEqual(env.sandbox.DownloadQueue.isSorterOpen(), true, 'carousel is built into downloader');

  const sorter = env.byClass(box, 'dlq-sorter')[0];
  assert.ok(sorter, 'carousel mounted inside #dl-queue');
  const keys = env.byClass(sorter, 'dlq-card').map((c) => c.getAttribute('data-key'));
  assert.ok(keys.includes('name:Rock'), 'populated playlist included');
  assert.ok(keys.includes('list:1'), 'populated custom playlist included');
  assert.ok(keys.includes('__new__'), 'New playlist option included');
  assert.ok(!keys.includes('name:Unsorted'), 'Unsorted excluded');
  assert.ok(!keys.includes('name:Empty'), 'zero-song playlist excluded');

  const firstRow = env.byClass(box, 'dl-sp-song-row')[0];
  const btn = env.byClass(box, 'dl-sp-act-btn')[0];
  assert.strictEqual(btn.textContent, 'Cancel');
  assert.ok(/Bot check failed/.test(box.textContent));

  // Finish batch: DOM row identity is preserved and Clear button is removed (top X clears instead)
  env.setState([{
    id: 'b1', folder: 'Queen', finished: true, cancelled: false, percent: -1, speed: '', eta: -1,
    items: [
      { name: 'Queen - Bohemian Rhapsody', state: 'done', cover: '', error: '' },
      { name: 'Queen - Broken', state: 'failed', cover: '', error: 'Bot check failed' },
    ],
  }]);
  assert.strictEqual(env.byClass(box, 'dl-sp-song-row')[0], firstRow, 'existing row DOM kept in place');
  assert.strictEqual(env.byClass(box, 'dl-sp-act-btn').length, 0, 'no Clear button shown once finished');

  assert.strictEqual(env.sandbox.DownloadQueue.clearFinished(), true);
  assert.strictEqual(env.getCleared(), 1);
  assert.strictEqual(box.hidden, true);
  assert.strictEqual(env.sandbox.DownloadQueue.isSorterOpen(), false);
  assert.strictEqual(env.sandbox.DownloadQueue.clearFinished(), false);
});

check('trackFor matches URL-encoded file:// paths, sorts out of Unsorted without white popups, and auto-clears once moved', () => {
  const trackId = '/storage/emulated/0/Moonlight/Songs/Queen - Bohemian Rhapsody.mp3';
  let dropTarget = null;
  const env = makeEnv({
    tracks: [{
      id: trackId,
      path: 'file:///storage/emulated/0/Moonlight/Songs/Queen%20-%20Bohemian%20Rhapsody.mp3',
      ref: 'Songs/Queen - Bohemian Rhapsody.mp3',
      title: 'Bohemian Rhapsody',
    }],
    elementFromPoint: () => dropTarget,
    initialState: [{
      id: 'b1', folder: 'Queen', finished: true, cancelled: false, percent: -1, speed: '', eta: -1,
      items: [{ name: 'Queen - Bohemian Rhapsody', state: 'done', cover: '', error: '' }],
    }],
  });

  const box = env.byId['dl-queue'];
  const sorter = env.byClass(box, 'dlq-sorter')[0];
  const rockCard = env.byClass(sorter, 'dlq-card').find((c) => c.getAttribute('data-key') === 'name:Rock');
  assert.ok(rockCard, 'Rock playlist card rendered directly in downloader');
  dropTarget = rockCard;

  const row = env.byClass(box, 'dl-sp-song-row')[0];
  // Simulate hold + pickUp + drop
  (row.listeners.pointerdown || []).forEach((fn) => fn({ clientX: 50, clientY: 300, pointerId: 7 }));
  env.sandbox.emitRoot('pointerup', { clientX: 150, clientY: 120, pointerId: 7 });
  // Verify drop moved song to Rock, removed from Unsorted, showed no white toast, and auto-cleared
  assert.ok(env.added.some((a) => a[0] === 'name:Rock' && a[1] === trackId), 'added to Rock');
  assert.ok(env.removed.some((r) => r[0] === 'name:Unsorted' && r[1] === trackId), 'removed from Unsorted');
  assert.strictEqual(row.getAttribute('data-sorted'), 'Rock');
  assert.strictEqual(env.toasts.length, 0, 'no white SongMenu toast shown');
  assert.strictEqual(env.getCleared(), 1, 'auto-cleared once all songs moved');
  assert.strictEqual(box.hidden, true);
  assert.strictEqual(env.sandbox.DownloadQueue.isSorterOpen(), false);
});

check('New playlist card creates playlist, keeps queue open while songs remain, and auto-clears when last song moves', () => {
  const track1 = '/storage/emulated/0/Moonlight/Songs/Queen - Killer Queen.mp3';
  const track2 = '/storage/emulated/0/Moonlight/Songs/Queen - We Will Rock You.mp3';
  let dropTarget = null;
  const env = makeEnv({
    tracks: [
      { id: track1, path: 'file://' + encodeURI(track1), ref: 'Songs/Queen - Killer Queen.mp3', title: 'Killer Queen' },
      { id: track2, path: 'file://' + encodeURI(track2), ref: 'Songs/Queen - We Will Rock You.mp3', title: 'We Will Rock You' },
    ],
    elementFromPoint: () => dropTarget,
    initialState: [{
      id: 'b3', folder: 'Queen', finished: true, cancelled: false, percent: -1, speed: '', eta: -1,
      items: [
        { name: 'Queen - Killer Queen', state: 'done', cover: '', error: '' },
        { name: 'Queen - We Will Rock You', state: 'done', cover: '', error: '' },
      ],
    }],
  });

  const box = env.byId['dl-queue'];
  const sorter = env.byClass(box, 'dlq-sorter')[0];
  const newCard = env.byClass(sorter, 'dlq-card').find((c) => c.getAttribute('data-key') === '__new__');
  assert.ok(newCard, 'New playlist card rendered');
  dropTarget = newCard;

  const rows = env.byClass(box, 'dl-sp-song-row');
  (rows[0].listeners.pointerdown || []).forEach((fn) => fn({ clientX: 50, clientY: 300, pointerId: 11 }));
  env.sandbox.emitRoot('pointerup', { clientX: 150, clientY: 120, pointerId: 11 });

  const layer = env.byClass(env.doc.body, 'pc-dialog-layer')[0];
  assert.ok(layer && !layer.classList.contains('hidden'), 'New playlist modal opened for dropped song');

  const input = findAll(layer, (c) => c.tag === 'input')[0];
  const createBtn = env.byClass(layer, 'pc-btn-main')[0];
  const statusEl = env.byClass(layer, 'pc-dialog-status')[0];

  // Empty name shows validation message
  input.value = '   ';
  bubbleClick(createBtn);
  assert.ok(/Enter a playlist name/.test(statusEl.textContent));

  // Valid name creates playlist, assigns song 1, stays open while song 2 remains unmoved
  input.value = 'Workout';
  bubbleClick(createBtn);
  assert.ok(layer.classList.contains('hidden'), 'modal closed after create');
  assert.ok(env.created.some((p) => p.name === 'Workout'));
  assert.ok(env.added.some((a) => a[0] === 'name:Workout' && a[1] === track1));
  assert.ok(env.removed.some((r) => r[0] === 'name:Unsorted' && r[1] === track1));
  assert.strictEqual(rows[0].getAttribute('data-sorted'), 'Workout');
  assert.strictEqual(env.getCleared(), 0, 'does not auto-clear until all songs are moved');
  assert.strictEqual(box.hidden, false);

  const updatedCards = env.byClass(env.byClass(box, 'dlq-sorter')[0], 'dlq-card');
  const workoutCard = updatedCards.find((c) => c.getAttribute('data-key') === 'name:Workout');
  assert.ok(workoutCard, 'new playlist appears in carousel');
  assert.strictEqual(env.toasts.length, 0);

  // Tapping New playlist card opens dialog cleanly and closeNewPlaylist dismisses it
  const latestNewCard = updatedCards.find((c) => c.getAttribute('data-key') === '__new__');
  bubbleClick(latestNewCard);
  assert.strictEqual(layer.classList.contains('hidden'), false);
  assert.strictEqual(env.sandbox.DownloadQueue.closeNewPlaylist(), true);
  assert.strictEqual(layer.classList.contains('hidden'), true);

  // Moving the second (last) song triggers auto-clear
  dropTarget = workoutCard;
  (rows[1].listeners.pointerdown || []).forEach((fn) => fn({ clientX: 50, clientY: 360, pointerId: 12 }));
  env.sandbox.emitRoot('pointerup', { clientX: 150, clientY: 120, pointerId: 12 });
  assert.ok(env.added.some((a) => a[0] === 'name:Workout' && a[1] === track2));
  assert.strictEqual(env.getCleared(), 1, 'auto-cleared once all songs moved');
  assert.strictEqual(box.hidden, true);
  assert.strictEqual(env.sandbox.DownloadQueue.isSorterOpen(), false);
});

check('skipped song not in Unsorted is added to target playlist without removing from Unsorted', () => {
  const trackId = '/storage/emulated/0/Moonlight/Songs/Queen - Radio Ga Ga.mp3';
  let dropTarget = null;
  const env = makeEnv({
    tracks: [{
      id: trackId,
      path: 'file:///storage/emulated/0/Moonlight/Songs/Queen%20-%20Radio%20Ga%20Ga.mp3',
      ref: 'Songs/Queen - Radio Ga Ga.mp3',
    }],
    membership: { [trackId]: ['name:Rock'] },
    elementFromPoint: () => dropTarget,
    initialState: [{
      id: 'b2', folder: 'Queen', finished: true, cancelled: false, percent: -1, speed: '', eta: -1,
      items: [{ name: 'Queen - Radio Ga Ga', state: 'skipped', cover: '', error: '' }],
    }],
  });

  const box = env.byId['dl-queue'];
  const sorter = env.byClass(box, 'dlq-sorter')[0];
  const chillCard = env.byClass(sorter, 'dlq-card').find((c) => c.getAttribute('data-key') === 'list:1');
  dropTarget = chillCard;

  const row = env.byClass(box, 'dl-sp-song-row')[0];
  (row.listeners.pointerdown || []).forEach((fn) => fn({ clientX: 50, clientY: 300, pointerId: 9 }));
  env.sandbox.emitRoot('pointerup', { clientX: 150, clientY: 120, pointerId: 9 });

  assert.ok(env.added.some((a) => a[0] === 'list:1' && a[1] === trackId));
  assert.strictEqual(env.removed.length, 0, 'did not touch Unsorted when song was not in Unsorted');
  assert.strictEqual(env.getCleared(), 1);
  assert.strictEqual(box.hidden, true);
});

check('double-tap plays downloaded song to preview it and edit button opens song details and refreshes title', () => {
  const trackId = '/storage/emulated/0/Moonlight/Songs/Queen - Dont Stop Me Now.mp3';
  const track = {
    id: trackId,
    path: 'file://' + encodeURI(trackId),
    ref: 'Songs/Queen - Dont Stop Me Now.mp3',
    title: 'Dont Stop Me Now',
    artist: 'Queen',
    edited: false,
  };
  const env = makeEnv({
    tracks: [track],
    initialState: [{
      id: 'b4', folder: 'Queen', finished: false, cancelled: false, percent: 40, speed: '', eta: -1,
      items: [{ name: 'Queen - Dont Stop Me Now', state: 'downloading', cover: '', error: '' }],
    }],
  });

  const box = env.byId['dl-queue'];
  const row = env.byClass(box, 'dl-sp-song-row')[0];
  const editBtn = env.byClass(row, 'dlq-edit-btn')[0];
  assert.strictEqual(editBtn.hidden, true, 'edit button hidden while downloading');

  // Double-tapping while still downloading must not play
  bubbleClick(row);
  bubbleClick(row);
  assert.strictEqual(env.played.length, 0);

  // Finish batch
  env.setState([{
    id: 'b4', folder: 'Queen', finished: true, cancelled: false, percent: -1, speed: '', eta: -1,
    items: [{ name: 'Queen - Dont Stop Me Now', state: 'done', cover: '', error: '' }],
  }]);
  assert.strictEqual(editBtn.hidden, false, 'edit button shown once downloaded');

  // Single tap does not play; double-tap plays
  bubbleClick(row);
  assert.strictEqual(env.played.length, 0, 'single tap alone does not play');
  bubbleClick(row);
  assert.deepStrictEqual(env.played, [trackId], 'double-tap plays track');

  // Clicking edit button opens edit details and never triggers double-tap playback
  bubbleClick(editBtn);
  bubbleClick(editBtn);
  assert.deepStrictEqual(env.editOpened, [trackId, trackId]);
  assert.strictEqual(env.played.length, 1);

  // When track info is edited, DownloadQueue.syncNames updates row label
  track.title = "Don't Stop Me Now";
  track.artist = 'Queen';
  track.edited = true;
  env.sandbox.DownloadQueue.syncNames();
  const titleEl = env.byClass(row, 'dl-sp-song-name')[0];
  assert.strictEqual(titleEl.textContent, "Queen - Don't Stop Me Now");
});

console.log(n + ' checks passed');
