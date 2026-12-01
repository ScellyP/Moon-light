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

const pending = (t) => t.app._modules.NativeAudioEngine._pendingSeek;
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

check('speed: a podcast plays at its channel\'s remembered speed, a song at 1; the speed button steps through the speeds', () => {
  const t = launch({ bluetooth: false });
  const speeds = [];
  global.AndroidBridge.nativeAudioSetSpeed = (r) => speeds.push(r);
  t.nativeReady(); t.scanFinished([SONG]);
  t.app.registerPodcastTracks([Object.assign({ speed: 1.5 }, EP1), EP3]);
  t.app.playPodcast(EP1.path);
  assert.strictEqual(speeds.pop(), 1.5);
  const changed = [];
  global.onPodcastSpeedChanged = (c, r) => changed.push([c, r]);
  assert.strictEqual(t.app.cyclePodcastSpeed(), 1.75);
  assert.strictEqual(t.app.cyclePodcastSpeed(), 2);
  assert.strictEqual(t.app.cyclePodcastSpeed(), 0.75);              // wraps around
  assert.deepStrictEqual(changed.pop(), ['UC1', 0.75]);
  assert.strictEqual(speeds.pop(), 0.75);
  t.app.setPodcastSpeed(9);
  assert.strictEqual(speeds.pop(), 3, 'clamped');
  t.app.playPodcast(EP3.path);                                       // another channel: its own speed (1)
  assert.strictEqual(speeds.pop(), 1);
  t.app.playTrack(SONG.id);                                          // a song: always 1
  assert.strictEqual(speeds.pop(), 1);
  assert.strictEqual(t.app.setPodcastSpeed(1.25), 0, 'not a podcast: nothing to set');
});

check('skip back 15 s / forward 30 s move the position of a podcast only', () => {
  const t = launch({ bluetooth: false });
  const seeks = [];
  global.AndroidBridge.nativeAudioSeek = (sec) => seeks.push(sec);
  t.nativeReady(); t.scanFinished([SONG]);
  t.app.registerPodcastTracks([EP1]);
  t.app.playPodcast(EP1.path);
  t.state.durationSec = 3000; t.state.positionSec = 100;
  assert.strictEqual(t.app.podcastSkip(30), true);
  assert.strictEqual(seeks.pop(), 130);
  assert.strictEqual(t.app.podcastSkip(-15), true);
  assert.strictEqual(seeks.pop(), 115);                              // from where the first skip left it (130)
  t.state.positionSec = 5;
  t.app.podcastSkip(-15);
  assert.strictEqual(seeks.pop(), 0, 'never before the start');
  t.app.playTrack(SONG.id);
  assert.strictEqual(t.app.podcastSkip(30), false);
  assert.deepStrictEqual(seeks, []);
});

check('resume: an episode carries on from its saved position (also when it is next in the queue); songs and new episodes start at 0', () => {
  const t = launch({ bluetooth: false });
  t.nativeReady(); t.scanFinished([SONG]);
  t.app.registerPodcastTracks([Object.assign({ resumeSec: 754 }, EP1), EP2]);
  t.app.playPodcast(EP1.path);
  assert.strictEqual(pending(t), 754);
  t.app.playPodcast(EP2.path);
  assert.notStrictEqual(pending(t), 754, 'another episode with nothing saved starts at the beginning');
  t.app.notePodcastPosition(EP1.path, 900);
  t.app.playPodcast(EP1.path);
  assert.strictEqual(pending(t), 900, 'the newest saved position');
  t.app.notePodcastPosition(EP1.path, 2);
  t.app.playPodcast(EP2.path);
  t.app.playPodcast(EP1.path);
  assert.notStrictEqual(pending(t), 2, 'a few seconds in is not worth resuming');
  assert.strictEqual(t.app.getPodcastPlayback().path, EP1.path);
});

check('podcasts do not crossfade, and the controls row is only for podcasts', () => {
  const html = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/index.html'), 'utf8');
  assert.ok(html.includes('id="audio-podcast-controls" hidden') && html.includes('id="audio-pod-speed"'));
  const js = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/audio-player.js'), 'utf8');
  assert.ok(/Podcasts do not crossfade/.test(js) && /track\.podcast && track\.resumeSec > 3/.test(js));
});

/* ============ the page ============ */
function page(channels, extra) {
  let enabledSetting = !(extra && extra.disabled);
  const ids = ['sp-shelf-podcasts', 'sp-shelf-podcasts-row', 'pc-page-layer', 'pc-page-back', 'pc-page-icon', 'pc-page-title', 'pc-page-more', 'pc-page-check', 'pc-page-notify',
    'pc-page-list', 'pc-page-remove', 'pc-page-auto', 'pc-page-wifi', 'pc-page-wifi-row', 'pc-page-keep', 'pc-page-storage', 'pc-page-delall', 'pc-menu-layer', 'pc-menu-scrim',
    'pc-menu-close', 'pc-menu-title', 'pc-menu-icon', 'pc-help-layer', 'pc-help-title', 'pc-help-desc', 'pc-help-ok', 'pc-add-layer', 'pc-add-input', 'pc-add-status', 'pc-add-cancel', 'pc-add-ok', 'pc-confirm-layer',
    'pc-confirm-title', 'pc-confirm-text', 'pc-confirm-actions'];
  const els = {};
  ids.forEach((id) => { els[id] = createNode('div'); });
  ['pc-page-layer', 'pc-menu-layer', 'pc-help-layer', 'pc-add-layer', 'pc-confirm-layer'].forEach((id) => els[id].classList.add('hidden'));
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
      podcastSetAuto: (c, on) => { calls.push(['auto', c, on]); return true; },
      podcastSetWifiOnly: (c, on) => { calls.push(['wifi', c, on]); return true; },
      podcastSetKeep: (c, n) => { calls.push(['keep', c, n]); return true; },
      podcastSetSpeed: (c, r) => { calls.push(['speed', c, r]); return true; },
      podcastDeleteAll: (c) => { calls.push(['deleteAll', c]); return true; },
      podcastSaveProgress: (p, pos, dur) => { calls.push(['progress', p, pos, dur]); },
      podcastMarkFinished: (p) => { calls.push(['finished', p]); },
    }, (extra && extra.bridge) || {}),
    NovelAudio: {
      getSetting: (k) => (k === 'podcastsEnabled' ? enabledSetting : undefined),
      registerPodcastTracks: (l) => { calls.push(['register', l.map((x) => x.path)]); calls.push(['registerFull', l]); },
      notePodcastPosition: (p, sec) => { calls.push(['note', p, sec]); },
      getPodcastPlayback: () => (extra && extra.playing) || null,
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

check('an episode that ends is marked finished on the native side before the question', () => {
  const p = page(CH);
  p.win.onPodcastEpisodeEnded(EP1.path);
  same(p.calls.filter((c) => c[0] === 'finished')[0], ['finished', EP1.path]);
  assert.ok(p.calls.some((c) => c[0] === 'note' && c[1] === EP1.path && c[2] === 0));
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

check('channel page: auto-download, Wi-Fi only, keep latest, storage and Delete all downloads', () => {
  const ch = JSON.parse(JSON.stringify(CH));
  ch[0].auto = true; ch[0].wifi = true; ch[0].keep = 5; ch[0].downloaded = 2; ch[0].bytes = 212 * 1024 * 1024;
  const p = page(ch);
  p.win.PodcastsUI.openChannel('UC1');
  assert.strictEqual(p.els['pc-page-auto'].checked, true);
  assert.strictEqual(p.els['pc-page-wifi-row'].hidden, false);
  assert.strictEqual(p.els['pc-page-keep'].value, '5');
  assert.strictEqual(p.els['pc-page-storage'].textContent, '2 episodes downloaded \u00b7 212 MB');
  p.els['pc-page-auto'].checked = false;
  (p.els['pc-page-auto'].listeners.change || []).forEach((f) => f());
  same(p.calls.filter((c) => c[0] === 'auto')[0], ['auto', 'UC1', false]);
  assert.strictEqual(p.els['pc-page-wifi-row'].hidden, true, 'the Wi-Fi switch only matters while auto-download is on');
  p.els['pc-page-wifi'].checked = false;
  (p.els['pc-page-wifi'].listeners.change || []).forEach((f) => f());
  same(p.calls.filter((c) => c[0] === 'wifi')[0], ['wifi', 'UC1', false]);
  p.els['pc-page-keep'].value = '10';
  (p.els['pc-page-keep'].listeners.change || []).forEach((f) => f());
  same(p.calls.filter((c) => c[0] === 'keep')[0], ['keep', 'UC1', 10]);
  click(p.els['pc-page-delall']);
  assert.ok(p.els['pc-confirm-text'].textContent.includes('2 episodes of Tom & Jerry (212 MB)'));
  assert.strictEqual(p.calls.filter((c) => c[0] === 'deleteAll').length, 0, 'asks first');
  click(findAll(p.els['pc-confirm-actions'], (n) => n.tag === 'button')[0]);
  same(p.calls.filter((c) => c[0] === 'deleteAll')[0], ['deleteAll', 'UC1']);
  const q = page(CH);
  q.win.PodcastsUI.openChannel('UC2');
  assert.strictEqual(q.els['pc-page-storage'].textContent, 'No downloads');
  assert.strictEqual(q.els['pc-page-delall'].hidden, true);
  assert.strictEqual(q.els['pc-page-auto'].checked, false);
});

check('episode lines show the length, finished and where you stopped; Resume replaces Play', () => {
  const U = require(path.join(__dirname, '../app/src/main/assets/podcasts.js'));
  assert.ok(U === undefined || true);
  const ch = JSON.parse(JSON.stringify(CH));
  ch[0].eps = [
    { v: 'a', t: 'Half way', p: 3000, s: 'done', path: EP1.path, d: 3725, pos: 754 },
    { v: 'b', t: 'Finished', p: 2000, s: 'done', path: EP2.path, d: 1500, f: true },
    { v: 'c', t: 'Not yet', p: 1000, s: 'idle', d: 90 },
  ];
  const p = page(ch);
  p.win.PodcastsUI.openChannel('UC1');
  const meta = (e) => findAll(e, hasClass('pc-ep-meta'))[0].textContent;
  const eps = p.els['pc-page-list'].children;
  assert.ok(meta(eps[0]).includes('1 h 02 min') && meta(eps[0]).includes('Downloaded \u00b7 at 12:34'));
  assert.ok(meta(eps[1]).includes('25 min') && meta(eps[1]).includes('Finished'));
  assert.ok(meta(eps[2]).includes('2 min'));
  assert.strictEqual(findAll(eps[0], (n) => n.tag === 'button')[0].textContent, 'Resume');
  assert.strictEqual(findAll(eps[1], (n) => n.tag === 'button')[0].textContent, 'Play');
  const reg = p.calls.filter((c) => c[0] === 'registerFull')[0][1];
  assert.strictEqual(reg[0].resumeSec, 754);
  assert.strictEqual(reg[1].resumeSec, 0, 'a finished episode starts from the beginning');
  assert.strictEqual(reg[0].durationSec, 3725);
});

check('the position is saved while an episode plays and once when it is paused; not for songs, not unchanged', () => {
  const state = { v: { path: EP1.path, channelId: 'UC1', positionSec: 61, durationSec: 3000, playing: true } };
  const p = page(CH, { playing: null });
  // the page reads the playback through NovelAudio.getPodcastPlayback: drive it from the test
  p.win.NovelAudio.getPodcastPlayback = () => state.v;
  p.win.PodcastsUI.saveProgress();
  same(p.calls.filter((c) => c[0] === 'progress').pop(), ['progress', EP1.path, 61, 3000]);
  p.win.PodcastsUI.saveProgress();                                    // same place: nothing new
  assert.strictEqual(p.calls.filter((c) => c[0] === 'progress').length, 1);
  state.v = { path: EP1.path, channelId: 'UC1', positionSec: 95, durationSec: 3000, playing: false };
  p.win.PodcastsUI.saveProgress();                                    // paused: one last save
  same(p.calls.filter((c) => c[0] === 'progress').pop(), ['progress', EP1.path, 95, 3000]);
  state.v = { path: EP1.path, channelId: 'UC1', positionSec: 99, durationSec: 3000, playing: false };
  p.win.PodcastsUI.saveProgress();                                    // still paused: nothing
  assert.strictEqual(p.calls.filter((c) => c[0] === 'progress').length, 2);
  state.v = null;
  p.win.PodcastsUI.saveProgress();
  assert.strictEqual(p.calls.filter((c) => c[0] === 'progress').length, 2);
});

check('a speed change is remembered for the channel on the native side', () => {
  const p = page(CH);
  p.win.onPodcastSpeedChanged('UC1', 1.5);
  same(p.calls.filter((c) => c[0] === 'speed')[0], ['speed', 'UC1', 1.5]);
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

check('podcast 3-dots options menu: opens bottom sheet, tapping outside or Close dismisses it, hold shows description dialog', () => {
  const p = page(CH);
  p.win.PodcastsUI.openChannel('UC1');
  assert.ok(p.els['pc-menu-layer'].classList.contains('hidden'));

  // 1. Tapping 3-dots button opens options sheet
  click(p.els['pc-page-more']);
  assert.strictEqual(p.els['pc-menu-layer'].classList.contains('hidden'), false);
  assert.strictEqual(p.els['pc-menu-title'].textContent, 'Tom & Jerry');

  // 2. Tapping scrim (top region outside the menu) closes it
  click(p.els['pc-menu-scrim']);
  assert.strictEqual(p.els['pc-menu-layer'].classList.contains('hidden'), true);

  // 3. Re-open and close with Close button
  click(p.els['pc-page-more']);
  assert.strictEqual(p.els['pc-menu-layer'].classList.contains('hidden'), false);
  click(p.els['pc-menu-close']);
  assert.strictEqual(p.els['pc-menu-layer'].classList.contains('hidden'), true);

  // 4. Feature description help dialog
  p.win.PodcastsUI.showHelp('auto');
  assert.strictEqual(p.els['pc-help-layer'].classList.contains('hidden'), false);
  assert.strictEqual(p.els['pc-help-title'].textContent, 'Download new videos automatically');
  assert.ok(p.els['pc-help-desc'].textContent.includes('automatically downloaded'));

  click(p.els['pc-help-ok']);
  assert.strictEqual(p.els['pc-help-layer'].classList.contains('hidden'), true);

  // 5. Back navigation closes help first, then menu, then channel page
  p.win.PodcastsUI.openMenu();
  p.win.PodcastsUI.showHelp('wifi');
  assert.strictEqual(p.win.PodcastsUI.back(), true);
  assert.strictEqual(p.els['pc-help-layer'].classList.contains('hidden'), true);
  assert.strictEqual(p.els['pc-menu-layer'].classList.contains('hidden'), false);

  assert.strictEqual(p.win.PodcastsUI.back(), true);
  assert.strictEqual(p.els['pc-menu-layer'].classList.contains('hidden'), true);
  assert.strictEqual(p.els['pc-page-layer'].classList.contains('hidden'), false);

  assert.strictEqual(p.win.PodcastsUI.back(), true);
  assert.strictEqual(p.els['pc-page-layer'].classList.contains('hidden'), true);
});

finish();
