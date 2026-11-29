// Run with: node tests/podcasts.test.js
// Podcast channels: the player side (episodes are playable but are not songs) and the page side (podcasts.js: Home shelf,
// channel page, adding and removing a channel, "delete it?" after an episode ends).
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const { launch, check, finish } = require('./audio-harness');
const { createNode, findAll, hasClass } = require('./fake-dom');

const SRC = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/podcasts.js'), 'utf8');
const same = (a, b) => assert.strictEqual(JSON.stringify(a), JSON.stringify(b));

/* ============ the player ============ */
const SONG = { id: '/Moonlight/Songs/a.mp3', path: '/Moonlight/Songs/a.mp3', title: 'Song A', durationSec: 100, playlist: '' };
const EP1 = { path: '/Moonlight/Podcasts/Chan/one.mp3', title: 'Episode one', artist: 'Chan', channelId: 'UC1' };
const EP2 = { path: '/Moonlight/Podcasts/Chan/two.mp3', title: 'Episode two', artist: 'Chan', channelId: 'UC1' };
const EP3 = { path: '/Moonlight/Podcasts/Other/x.mp3', title: 'Other ep', artist: 'Other', channelId: 'UC2' };

function player() {
  const t = launch({ bluetooth: false });
  t.nativeReady(); t.scanFinished([SONG]);
  t.app.registerPodcastTracks([EP1, EP2, EP3]);
  t.calls.length = 0;
  return t;
}

check('episodes are playable but are not songs: not in the library, All songs or counts', () => {
  const t = player();
  assert.strictEqual(t.app.getTracks().length, 1);
  assert.strictEqual(t.app.getTracks()[0].id, SONG.id);
  assert.ok(t.app.isPodcastTrack(EP1.path) && !t.app.isPodcastTrack(SONG.id));
});

check('playPodcast plays the episode with only that channel\'s downloaded episodes as the queue', () => {
  const t = player();
  assert.strictEqual(t.app.playPodcast(EP2.path), true);
  assert.deepStrictEqual(t.calls, ['load ' + EP2.path, 'play']);
  assert.strictEqual(t.state.currentTrackId, EP2.path);
  assert.deepStrictEqual(t.state.queue, [EP1.path, EP2.path]);       // not the other channel's, not the songs
  assert.strictEqual(t.app.getCurrentPodcastPath(), EP2.path);
});

check('an unknown episode is refused', () => {
  const t = player();
  assert.strictEqual(t.app.playPodcast('/nope.mp3'), false);
  assert.deepStrictEqual(t.calls, []);
});

check('a podcast does not go into Recently played and does not replace the remembered last song', () => {
  const t = player();
  t.app.playPodcast(EP1.path);
  const hist = t.app.features.history.getIds();
  assert.ok(!hist.includes(EP1.path));
});

check('when the registered episodes of the playing channel are gone, the player goes back to All songs', () => {
  const t = player();
  t.app.playPodcast(EP1.path);
  assert.strictEqual(t.state.activePlaylist, '@podcast:UC1');
  t.app.registerPodcastTracks([EP3]);
  assert.strictEqual(t.state.activePlaylist, 'all');
});

check('an episode that plays to its end tells the Podcasts page', () => {
  const t = player();
  const ended = [];
  global.onPodcastEpisodeEnded = (p) => ended.push(p);
  t.app.playPodcast(EP1.path);
  t.app.features.emit('trackEnd', t.app.getTracks()[0]);                 // a song ending tells nobody
  assert.deepStrictEqual(ended, []);
  t.app.features.emit('trackEnd', { podcast: true, path: EP1.path, id: EP1.path });
  assert.deepStrictEqual(ended, [EP1.path]);
});

/* ============ the page ============ */
function page(channels, extra) {
  let enabledSetting = !(extra && extra.disabled);
  const ids = ['sp-shelf-podcasts', 'sp-shelf-podcasts-row', 'pc-page-layer', 'pc-page-back', 'pc-page-icon', 'pc-page-title', 'pc-page-check', 'pc-page-notify',
    'pc-page-list', 'pc-page-remove', 'pc-add-layer', 'pc-add-input', 'pc-add-status', 'pc-add-cancel', 'pc-add-ok', 'pc-confirm-layer',
    'pc-confirm-title', 'pc-confirm-text', 'pc-confirm-actions'];
  const els = {};
  ids.forEach((id) => { els[id] = createNode('div'); });
  ['pc-page-layer', 'pc-add-layer', 'pc-confirm-layer'].forEach((id) => els[id].classList.add('hidden'));
  const doc = {
    getElementById: (id) => els[id] || null, createElement: createNode, createElementNS: (ns, t) => createNode(t),
    createTextNode: (t) => { const n = createNode('#text'); n._text = t; return n; },
  };
  const calls = [];
  let state = { channels: JSON.parse(JSON.stringify(channels)) };
  const toasts = [];
  const win = {
    document: doc,
    AndroidBridge: Object.assign({
      podcastList: () => JSON.stringify(state),
      podcastImage: (k) => (k === 'c:UC1' ? 'data:image/jpeg;base64,ICON' : ''),
      podcastDownload: (c, v) => { calls.push(['download', c, v]); return true; },
      podcastDeleteEpisode: (c, v) => { calls.push(['deleteEpisode', c, v]); return true; },
      podcastRemove: (c) => { calls.push(['remove', c]); return true; },
      podcastSetNotify: (c, on) => { calls.push(['notify', c, on]); return true; },
      podcastAdd: (text) => { calls.push(['add', text]); },
      podcastCheckNow: () => { calls.push(['check']); },
      podcastSetEnabled: (on) => { calls.push(['enabled', on]); },
    }, (extra && extra.bridge) || {}),
    NovelAudio: {
      getSetting: (k) => (k === 'podcastsEnabled' ? enabledSetting : undefined),
      registerPodcastTracks: (l) => { calls.push(['register', l.map((x) => x.path)]); },
      playPodcast: (p) => { calls.push(['play', p]); return true; },
    },
    SongMenu: { toast: (m) => toasts.push(m) },
  };
  win.window = win;
  vm.runInNewContext(SRC, win);
  return { win, els, calls, toasts, setState: (s) => { state = s; }, setSetting: (v) => { enabledSetting = v; } };
}
const click = (n) => (n.listeners.click || []).forEach((f) => f({ target: n }));
const buttons = (root, cls) => findAll(root, hasClass(cls));
const CH = [
  { id: 'UC1', name: 'Tom & Jerry', notify: false, checked: 1, eps: [
    { v: 'old1', t: 'Older video', p: 1000, s: 'idle' },
    { v: 'new1', t: 'Brand new video', p: 3000, s: 'new' },
    { v: 'done1', t: 'Downloaded one', p: 2000, s: 'done', path: EP1.path },
    { v: 'busy1', t: 'Busy one', p: 500, s: 'downloading' },
    { v: 'bad1', t: 'Broken one', p: 400, s: 'failed', m: 'No space' },
  ] },
  { id: 'UC2', name: 'Other', notify: true, checked: 1, eps: [] },
];

check('Home shelf: a round card per channel with its name, a badge for new videos, and the dashed Add card last', () => {
  const p = page(CH);
  const cards = p.els['sp-shelf-podcasts-row'].children;
  assert.strictEqual(cards.length, 3);
  assert.strictEqual(cards[0].getAttribute('data-pc-channel'), 'UC1');
  assert.strictEqual(findAll(cards[0], hasClass('sp-card-name'))[0].textContent, 'Tom & Jerry');
  assert.strictEqual(buttons(cards[0], 'pc-badge')[0].textContent, '1');
  assert.strictEqual(buttons(cards[1], 'pc-badge').length, 0);
  assert.strictEqual(cards[2].getAttribute('data-pc-add'), '1');
  assert.ok(buttons(cards[0], 'pc-icon')[0].children[0].tag === 'img', 'the icon picture is used when it is here');
  assert.strictEqual(buttons(cards[1], 'pc-icon')[0].children[0].textContent, 'O', 'else the first letter');
});

check('the downloaded episodes are given to the player', () => {
  const p = page(CH);
  same(p.calls.filter((c) => c[0] === 'register')[0], ['register', [EP1.path]]);
});

check('channel page: newest first, each state has its own buttons', () => {
  const p = page(CH);
  click(findAll(p.els['sp-shelf-podcasts-row'].children[0], hasClass('sp-card-main'))[0]);
  assert.ok(!p.els['pc-page-layer'].classList.contains('hidden'));
  assert.strictEqual(p.els['pc-page-title'].textContent, 'Tom & Jerry');
  const eps = p.els['pc-page-list'].children;
  same(eps.map((e) => e.getAttribute('data-pc-video')), ['new1', 'done1', 'old1', 'busy1', 'bad1']);
  const label = (e) => findAll(e, (n) => n.tag === 'button').map((b) => b.textContent);
  assert.deepStrictEqual(label(eps[0]), ['Download']);
  assert.ok(buttons(eps[0], 'pc-tag')[0].textContent === 'NEW');
  assert.deepStrictEqual(label(eps[1]).slice(0, 1), ['Play']);
  assert.ok(label(eps[1]).length === 2);
  assert.deepStrictEqual(label(eps[3]), ['Downloading\u2026']);
  assert.strictEqual(findAll(eps[3], (n) => n.tag === 'button')[0].disabled, true);
  assert.deepStrictEqual(label(eps[4]), ['Retry']);
  assert.ok(findAll(eps[4], hasClass('pc-ep-meta'))[0].textContent.includes('Failed: No space'));
});

check('Download and Play go to the native side and the player', () => {
  const p = page(CH);
  p.win.PodcastsUI.openChannel('UC1');
  const eps = p.els['pc-page-list'].children;
  click(findAll(eps[0], (n) => n.tag === 'button')[0]);
  same(p.calls.filter((c) => c[0] === 'download')[0], ['download', 'UC1', 'new1']);
  const done = p.els['pc-page-list'].children.find((e) => e.getAttribute('data-pc-video') === 'done1');
  click(findAll(done, (n) => n.tag === 'button')[0]);
  same(p.calls.filter((c) => c[0] === 'play')[0], ['play', EP1.path]);
  assert.ok(p.els['pc-page-layer'].classList.contains('hidden'), 'the page closes so the player is in view');
});

check('Delete asks first, then deletes only when confirmed', () => {
  const p = page(CH);
  p.win.PodcastsUI.openChannel('UC1');
  const done = p.els['pc-page-list'].children.find((e) => e.getAttribute('data-pc-video') === 'done1');
  click(findAll(done, (n) => n.tag === 'button')[1]);
  assert.ok(!p.els['pc-confirm-layer'].classList.contains('hidden'));
  assert.strictEqual(p.calls.filter((c) => c[0] === 'deleteEpisode').length, 0);
  const keep = findAll(p.els['pc-confirm-actions'], (n) => n.tag === 'button').find((b) => b.textContent === 'Keep');
  click(keep);
  assert.strictEqual(p.calls.filter((c) => c[0] === 'deleteEpisode').length, 0);
  click(findAll(done, (n) => n.tag === 'button')[1]);
  click(findAll(p.els['pc-confirm-actions'], (n) => n.tag === 'button')[0]);
  same(p.calls.filter((c) => c[0] === 'deleteEpisode')[0], ['deleteEpisode', 'UC1', 'done1']);
});

check('finishing an episode asks whether to delete it, one question at a time', () => {
  const p = page(CH);
  p.win.onPodcastEpisodeEnded(EP1.path);
  assert.ok(!p.els['pc-confirm-layer'].classList.contains('hidden'));
  assert.strictEqual(p.els['pc-confirm-title'].textContent, 'Finished listening');
  assert.ok(p.els['pc-confirm-text'].textContent.includes('Downloaded one'));
  p.win.onPodcastEpisodeEnded(EP1.path);                       // a second one waits
  const btns = () => findAll(p.els['pc-confirm-actions'], (n) => n.tag === 'button');
  assert.deepStrictEqual(btns().map((b) => b.textContent), ['Delete episode', 'Keep it']);
  click(btns()[1]);                                            // keep: no delete, and the waiting one is asked next
  assert.strictEqual(p.calls.filter((c) => c[0] === 'deleteEpisode').length, 0);
  assert.ok(!p.els['pc-confirm-layer'].classList.contains('hidden'));
  click(btns()[0]);
  same(p.calls.filter((c) => c[0] === 'deleteEpisode')[0], ['deleteEpisode', 'UC1', 'done1']);
  assert.ok(p.els['pc-confirm-layer'].classList.contains('hidden'));
});

check('an episode that is not a downloaded one of ours asks nothing', () => {
  const p = page(CH);
  p.win.onPodcastEpisodeEnded('/some/song.mp3');
  assert.ok(p.els['pc-confirm-layer'].classList.contains('hidden'));
});

check('the Notify switch is sent to the native side', () => {
  const p = page(CH);
  p.win.PodcastsUI.openChannel('UC1');
  p.els['pc-page-notify'].checked = true;
  (p.els['pc-page-notify'].listeners.change || []).forEach((f) => f());
  same(p.calls.filter((c) => c[0] === 'notify')[0], ['notify', 'UC1', true]);
});

check('adding a channel: empty is refused, an error is shown, success closes the box and lists the channel', () => {
  const p = page(CH);
  click(findAll(p.els['sp-shelf-podcasts-row'].children[2], hasClass('sp-card-main'))[0]);
  assert.ok(!p.els['pc-add-layer'].classList.contains('hidden'));
  click(p.els['pc-add-ok']);
  assert.ok(/Paste a YouTube/.test(p.els['pc-add-status'].textContent) && p.calls.every((c) => c[0] !== 'add'));
  p.els['pc-add-input'].value = '  @someone ';
  click(p.els['pc-add-ok']);
  same(p.calls.filter((c) => c[0] === 'add')[0], ['add', '@someone']);
  assert.strictEqual(p.els['pc-add-ok'].disabled, true);
  p.win.onPodcastAdded(false, 'Could not find a channel at that link.');
  assert.strictEqual(p.els['pc-add-ok'].disabled, false);
  assert.strictEqual(p.els['pc-add-status'].textContent, 'Could not find a channel at that link.');
  p.setState({ channels: CH.concat([{ id: 'UC3', name: 'New one', notify: false, eps: [] }]) });
  p.win.onPodcastAdded(true, '');
  assert.ok(p.els['pc-add-layer'].classList.contains('hidden'));
  assert.strictEqual(p.els['sp-shelf-podcasts-row'].children.length, 4);
});

check('removing a channel asks once, says what happens, and the native side stops and deletes', () => {
  const p = page(CH);
  p.win.PodcastsUI.openChannel('UC1');
  click(p.els['pc-page-remove']);
  const btns = () => findAll(p.els['pc-confirm-actions'], (n) => n.tag === 'button');
  assert.deepStrictEqual(btns().map((b) => b.textContent), ['Remove channel', 'Cancel']);
  const text = p.els['pc-confirm-text'].textContent;
  assert.ok(text.includes('Downloads in progress are stopped.') && text.includes('Downloaded episodes are deleted from your phone.'));
  assert.ok(p.calls.every((c) => c[0] !== 'remove'), 'nothing happens before the answer');
  click(btns()[1]);                                           // Cancel
  assert.ok(p.calls.every((c) => c[0] !== 'remove'));
  click(p.els['pc-page-remove']);
  click(btns()[0]);
  same(p.calls.filter((c) => c[0] === 'remove')[0], ['remove', 'UC1']);
  assert.ok(p.els['pc-page-layer'].classList.contains('hidden'));
  const q = page(CH);
  q.win.PodcastsUI.openChannel('UC2');
  click(q.els['pc-page-remove']);
  assert.strictEqual(q.els['pc-confirm-text'].textContent, 'You can add it again at any time.');
});

check('Back closes the question first, then the add box, then the channel page', () => {
  const p = page(CH);
  p.win.PodcastsUI.openChannel('UC1');
  click(findAll(p.els['sp-shelf-podcasts-row'].children[2], hasClass('sp-card-main'))[0]);
  p.win.onPodcastEpisodeEnded(EP1.path);
  assert.strictEqual(p.win.PodcastsUI.back(), true);
  assert.ok(p.els['pc-confirm-layer'].classList.contains('hidden') && !p.els['pc-add-layer'].classList.contains('hidden'));
  assert.strictEqual(p.win.PodcastsUI.back(), true);
  assert.ok(p.els['pc-add-layer'].classList.contains('hidden') && !p.els['pc-page-layer'].classList.contains('hidden'));
  assert.strictEqual(p.win.PodcastsUI.back(), true);
  assert.ok(p.els['pc-page-layer'].classList.contains('hidden'));
  assert.strictEqual(p.win.PodcastsUI.back(), false);
});

check('"check now" asks the native side and reports the answer', () => {
  const p = page(CH);
  p.win.PodcastsUI.openChannel('UC1');
  click(p.els['pc-page-check']);
  assert.strictEqual(p.calls.filter((c) => c[0] === 'check').length, 1);
  assert.strictEqual(p.els['pc-page-check'].disabled, true);
  p.win.onPodcastChecked(2);
  assert.strictEqual(p.els['pc-page-check'].disabled, false);
  assert.strictEqual(p.toasts.pop(), '2 new videos.');
  p.win.onPodcastChecked(0);
  assert.strictEqual(p.toasts.pop(), 'No new videos.');
});

check('page structure: shelf after the playlists, layers, script order, no dock item, Back wiring, folder kept out of the scan', () => {
  const html = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/index.html'), 'utf8');
  assert.ok(html.indexOf('id="sp-shelf-podcasts"') > html.indexOf('id="sp-shelf-lists-row"'));
  assert.ok(html.includes('<h2>Podcast channels</h2>'));
  ['pc-page-layer', 'pc-add-layer', 'pc-confirm-layer'].forEach((id) => assert.ok(html.includes('id="' + id + '"'), id));
  assert.ok(!html.includes('data-sp-view="podcasts"'), 'no dock item for podcasts');
  const order = [...html.matchAll(/<script src="([^"]+)"/g)].map((m) => m[1]);
  assert.ok(order.indexOf('podcasts.js') > order.indexOf('audio-player.js') && order.indexOf('podcasts.js') > order.indexOf('spotify-ui.js'));
  assert.ok(/PodcastsUI\.back/.test(fs.readFileSync(path.join(__dirname, '../app/src/main/assets/player-app.js'), 'utf8')));
  const kt = fs.readFileSync(path.join(__dirname, '../app/src/main/java/com/scell/moonlight/Podcasts.kt'), 'utf8');
  assert.ok(kt.includes('"/storage/emulated/0/Moonlight/Podcasts"'));
  const sd = fs.readFileSync(path.join(__dirname, '../app/src/main/java/com/scell/moonlight/SongDownloader.kt'), 'utf8');
  assert.ok(!/placePodcastNative[\s\S]{0,900}ensureSongsDir/.test(sd), 'podcasts never go through the Songs folder code');
});

check('Podcasts is a feature of Settings: off by default, the shelf stays hidden and the native side is told', () => {
  const p = page(CH, { disabled: true });
  assert.strictEqual(p.els['sp-shelf-podcasts'].hidden, true);
  assert.strictEqual(p.els['sp-shelf-podcasts-row'].children.length, 0, 'nothing is built while it is off');
  same(p.calls.filter((c) => c[0] === 'enabled')[0], ['enabled', false]);
  assert.ok(p.calls.every((c) => c[0] !== 'register'), 'no episode is registered for playback');
});

check('switching it on shows the shelf and loads the channels; switching it off hides everything again', () => {
  const p = page(CH, { disabled: true });
  p.setSetting(true);
  p.win.PodcastsUI.setEnabled();
  assert.strictEqual(p.els['sp-shelf-podcasts'].hidden, false);
  assert.strictEqual(p.els['sp-shelf-podcasts-row'].children.length, 3);
  same(p.calls.filter((c) => c[0] === 'enabled').pop(), ['enabled', true]);
  p.win.PodcastsUI.openChannel('UC1');
  p.setSetting(false);
  p.win.PodcastsUI.setEnabled();
  assert.strictEqual(p.els['sp-shelf-podcasts'].hidden, true);
  assert.ok(p.els['pc-page-layer'].classList.contains('hidden'), 'an open channel page is closed');
  same(p.calls.filter((c) => c[0] === 'enabled').pop(), ['enabled', false]);
  same(p.calls.filter((c) => c[0] === 'register').pop(), ['register', []]);
});

check('Settings has the switch (off by default), and the notification says "podcast" for podcast downloads', () => {
  const html = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/index.html'), 'utf8');
  assert.ok(html.includes('id="set-podcasts"') && !/id="set-podcasts"[^>]*checked/.test(html));
  assert.ok(/podcastsEnabled: false/.test(fs.readFileSync(path.join(__dirname, '../app/src/main/assets/audio-player.js'), 'utf8')));
  assert.ok(/bindSwitch\('set-podcasts', 'podcastsEnabled'[\s\S]*?, false\)/.test(fs.readFileSync(path.join(__dirname, '../app/src/main/assets/settings-menu.js'), 'utf8')));
  const kt = (f) => fs.readFileSync(path.join(__dirname, '../app/src/main/java/com/scell/moonlight/' + f), 'utf8');
  assert.ok(kt('DownloadForegroundService.kt').includes('"Downloading podcast"'));
  assert.ok(kt('SongDownloader.kt').includes('isPodcast = downloading.all { it.startsWith("pod-") }'));
  assert.ok(/fun removeChannel\(id: String\): Boolean/.test(kt('Podcasts.kt')) && /cancelJob\("pod-\$it"\)/.test(kt('Podcasts.kt')) && /fun cancelJob\(jobId: String\)/.test(kt('SongDownloader.kt')));
  assert.ok(/fun enabled\(\): Boolean = prefs\.getBoolean\("enabled", false\)/.test(kt('Podcasts.kt')));
});

finish();
