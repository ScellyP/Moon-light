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
    if (sel && sel[0] === '.') return n.classList.contains(sel.slice(1));
    return origMatches(sel);
  };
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
  const toasts = [];
  let rescans = 0;
  const tracks = o.tracks || [];
  const playlists = o.playlists || [{ key: 'name:Unsorted', name: 'Unsorted' }, { key: 'name:Rock', name: 'Rock' }, { key: 'list:1', name: 'Chill' }];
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
      addSongToPlaylist: (key, id) => { added.push([key, id]); return true; },
      removeSongFromPlaylist: (key, id) => { removed.push([key, id]); return true; },
      rescan: () => { rescans++; },
    },
    SpotifyUI: {
      getCover: (name) => 'cover:' + name,
    },
    SongMenu: {
      toast: (t) => toasts.push(t),
    },
  };
  sandbox.window = sandbox;
  vm.runInNewContext(SRC, sandbox);

  const setState = (next) => { bulkState = next; if (sandbox.DownloadQueue) sandbox.DownloadQueue.refresh(); };
  const byClass = (root, cls) => findAll(root, (c) => c.classList.contains(cls));
  return {
    sandbox, doc, byId, setState, byClass,
    tick: () => { if (intervalFn) intervalFn(); },
    added, removed, toasts, cancelled,
    getCleared: () => cleared,
    getRescans: () => rescans,
  };
}

check('renders batches, updates Cancel to Clear in-place without rebuilding DOM, and shows failed error', () => {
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
  const firstRow = env.byClass(box, 'dl-sp-song-row')[0];
  const btn = env.byClass(box, 'dl-sp-act-btn')[0];
  assert.strictEqual(btn.textContent, 'Cancel');
  assert.ok(/Bot check failed/.test(box.textContent));

  // Finish batch: DOM row identity is preserved and button updates to Clear
  env.setState([{
    id: 'b1', folder: 'Queen', finished: true, cancelled: false, percent: -1, speed: '', eta: -1,
    items: [
      { name: 'Queen - Bohemian Rhapsody', state: 'done', cover: '', error: '' },
      { name: 'Queen - Broken', state: 'failed', cover: '', error: 'Bot check failed' },
    ],
  }]);
  assert.strictEqual(env.byClass(box, 'dl-sp-song-row')[0], firstRow, 'existing row DOM kept in place');
  assert.strictEqual(btn.textContent, 'Clear');

  bubbleClick(btn);
  assert.strictEqual(env.getCleared(), 1);
  assert.strictEqual(box.hidden, true);
});

check('trackFor matches URL-encoded file:// paths and dragging sorts out of Unsorted', () => {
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
  const cover = env.byClass(box, 'dl-sp-cover')[0];
  // Double-tap cover to open sorter
  bubbleClick(cover);
  bubbleClick(cover);
  assert.strictEqual(env.sandbox.DownloadQueue.isSorterOpen(), true);
  assert.ok(env.byId['sp-view-download'].classList.contains('dlq-sorting-view'));

  const sorter = env.byClass(env.byId['audio-panel'], 'dlq-sorter')[0];
  const rockCard = env.byClass(sorter, 'dlq-card').find((c) => c.getAttribute('data-key') === 'name:Rock');
  assert.ok(rockCard, 'Rock playlist card rendered');
  dropTarget = rockCard;

  const row = env.byClass(box, 'dl-sp-song-row')[0];
  // Simulate hold + pickUp + drop
  (row.listeners.pointerdown || []).forEach((fn) => fn({ clientX: 50, clientY: 300, pointerId: 7 }));
  env.sandbox.emitRoot('pointerup', { clientX: 150, clientY: 120, pointerId: 7 });
  // Verify drop moved song to Rock and removed from Unsorted
  assert.ok(env.added.some((a) => a[0] === 'name:Rock' && a[1] === trackId), 'added to Rock');
  assert.ok(env.removed.some((r) => r[0] === 'name:Unsorted' && r[1] === trackId), 'removed from Unsorted');
  assert.strictEqual(row.getAttribute('data-sorted'), 'Rock');
  assert.ok(env.toasts.some((t) => t === 'Moved to Rock'));

  env.sandbox.DownloadQueue.closeSorter();
  assert.strictEqual(env.sandbox.DownloadQueue.isSorterOpen(), false);
  assert.ok(!env.byId['sp-view-download'].classList.contains('dlq-sorting-view'));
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
  const cover = env.byClass(box, 'dl-sp-cover')[0];
  bubbleClick(cover);
  bubbleClick(cover);

  const sorter = env.byClass(env.byId['audio-panel'], 'dlq-sorter')[0];
  const chillCard = env.byClass(sorter, 'dlq-card').find((c) => c.getAttribute('data-key') === 'list:1');
  dropTarget = chillCard;

  const row = env.byClass(box, 'dl-sp-song-row')[0];
  (row.listeners.pointerdown || []).forEach((fn) => fn({ clientX: 50, clientY: 300, pointerId: 9 }));
  env.sandbox.emitRoot('pointerup', { clientX: 150, clientY: 120, pointerId: 9 });

  assert.ok(env.added.some((a) => a[0] === 'list:1' && a[1] === trackId));
  assert.strictEqual(env.removed.length, 0, 'did not touch Unsorted when song was not in Unsorted');
});

console.log(n + ' checks passed');
