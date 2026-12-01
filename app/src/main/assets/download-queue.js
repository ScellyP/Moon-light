/* =========================================================================
   Moonlight — downloads started from online search, shown in the Download tab like a playlist download.
   The native side keeps the state (AndroidBridge.ytmBulkState); this only draws it.
   ========================================================================= */
(function (root) {
  'use strict';

  var box = document.getElementById('dl-queue');
  var bridge = root.AndroidBridge;
  if (!box || !bridge || !bridge.ytmBulkState) return;

  var last = '';
  var shape = '';
  var views = [];     // per batch: the parts of its page that change

  /* ---- Sorting: double tap a batch's cover, then hold a song and drag it onto a playlist ------- */

  var UNSORTED = 'name:Unsorted';
  var sorter = null;       // the playlist carousel while it is open
  var drag = null;         // { name, ghost, over, id }
  var pending = [];        // drops waiting for the library to know the new file: { name, key, title, tries }

  function toast(text) {
    var ui = root.SongMenu;
    if (ui && ui.toast) { ui.toast(text); return; }
    var n = node('div', 'dlq-toast', text);
    document.body.appendChild(n);
    root.setTimeout(function () { n.remove(); }, 2200);
  }

  function trackFor(name) {
    var audio = root.NovelAudio;
    var tracks = (audio && audio._state && audio._state.tracks) || [];
    var file = name + '.mp3';
    return tracks.filter(function (t) { var p = String(t.path || ''); return p === file || p.slice(-file.length - 1) === '/' + file; })[0];
  }

  // Into the chosen playlist and out of Unsorted. False while the library does not list the file yet.
  function place(job) {
    var track = trackFor(job.name);
    if (!track) return false;
    var audio = root.NovelAudio;
    if (!audio.addSongToPlaylist(job.key, track.id)) { toast('Could not add to ' + job.title); return true; }
    if (job.key !== UNSORTED) audio.removeSongFromPlaylist(UNSORTED, track.id);
    toast('Moved to ' + job.title);
    return true;
  }

  function assign(name, key, title) {
    var job = { name: name, key: key, title: title, tries: 30 };
    if (place(job)) return;
    pending.push(job);
    toast('Will move to ' + title + ' in a moment');
    if (root.NovelAudio && root.NovelAudio.rescan) root.NovelAudio.rescan();
  }

  function retryPending() {
    pending = pending.filter(function (job) {
      if (place(job)) return false;
      if (--job.tries > 0) return true;
      toast('Could not move “' + job.name + '”');
      return false;
    });
  }

  function closeSorter() {
    endDrag();
    if (!sorter) return;
    root.clearTimeout(settle);
    sorter.remove();
    sorter = null;
    box.classList.remove('dlq-sorting');
  }

  function openSorter() {
    closeSorter();
    var audio = root.NovelAudio;
    if (!audio || !audio.getPlaylistTargets) return;
    var targets = audio.getPlaylistTargets().filter(function (t) { return t.key !== UNSORTED; });
    sorter = node('div', 'dlq-sorter');
    var head = node('div', 'dlq-sorter-head');
    head.appendChild(node('span', '', targets.length ? 'Swipe for playlists. Hold a song, then drag it onto one' : 'No playlists yet. Create one first.'));
    var done = node('button', 'dlq-sorter-done', 'Done');
    done.type = 'button';
    done.addEventListener('click', closeSorter);
    head.appendChild(done);
    sorter.appendChild(head);
    var strip = node('div', 'dlq-strip');
    total = targets.length;
    var copies = total > 1 ? 2 * Math.max(2, Math.ceil(6 / total)) + 1 : 1;
    first = total * Math.floor(copies / 2);            // where the middle copy starts
    var looped = [];
    for (var c = 0; c < copies; c++) looped = looped.concat(targets);
    looped.forEach(function (t, position) {
      var card = node('div', 'dlq-card');
      card.setAttribute('data-key', t.key);
      card.setAttribute('data-title', t.name);
      var cover = root.SpotifyUI && root.SpotifyUI.getCover ? root.SpotifyUI.getCover(t.name) : '';
      var art = node('div', 'dlq-card-art');
      if (cover) art.style.backgroundImage = 'url("' + cover + '")';
      else art.appendChild(icon('i-moon-music'));
      card.appendChild(art);
      card.appendChild(node('span', 'dlq-card-name', t.name));
      card.addEventListener('click', function () { show(position); });            // a side card: bring it to the middle
      strip.appendChild(card);
    });
    sorter.appendChild(strip);
    strip.addEventListener('scroll', function () {
      mark(Math.round(strip.scrollLeft / STEP));
      root.clearTimeout(settle);
      settle = root.setTimeout(recentre, 160);
    }, { passive: true });
    // Inside the player panel, so it has the same theme and cover colours as the page. A swipe here turns the
    // carousel only: it must not reach the panel's tab swipe.
    ['touchstart', 'touchmove', 'pointerdown'].forEach(function (type) {
      sorter.addEventListener(type, function (e) { e.stopPropagation(); }, { passive: true });
    });
    (document.getElementById('audio-panel') || document.body).appendChild(sorter);
    box.classList.add('dlq-sorting');
    jump(first);
  }

  var STEP = 216;          // card width + gap (index.html .dlq-card / .dlq-strip)
  var current = 0;
  var total = 0;           // how many playlists there are (the strip repeats them)
  var first = 0;
  var settle = 0;

  // Moves without any animation.
  function jump(index) {
    var strip = sorter.querySelector('.dlq-strip');
    sorter.classList.add('jump');
    mark(index);
    strip.style.scrollBehavior = 'auto';
    strip.scrollLeft = current * STEP;
    void strip.offsetWidth;
    strip.style.scrollBehavior = '';
    sorter.classList.remove('jump');
  }

  // Once the carousel rests outside the middle copy, step back into it: the same playlists are on screen.
  function recentre() {
    if (!sorter || total < 2) return;
    if (current < first || current >= first + total) jump(first + (current % total));
  }

  // The middle card faces front, the ones beside it are turned away.
  function mark(index) {
    if (!sorter) return;
    var cards = sorter.querySelectorAll('.dlq-card');
    if (!cards.length) return;
    current = Math.max(0, Math.min(cards.length - 1, index));
    Array.prototype.forEach.call(cards, function (card, i) {
      card.setAttribute('data-side', i < current ? 'left' : i > current ? 'right' : 'middle');
    });
  }

  function show(index) {
    mark(index);
    sorter.querySelector('.dlq-strip').scrollLeft = current * STEP;
  }

  function moveDrag(e) {
    if (!drag || e.pointerId !== drag.id) return;
    e.preventDefault();
    drag.ghost.style.left = e.clientX + 'px';
    drag.ghost.style.top = e.clientY + 'px';
    var hit = document.elementFromPoint(e.clientX, e.clientY);
    var card = hit && hit.closest ? hit.closest('.dlq-card') : null;
    if (drag.over && drag.over !== card) drag.over.classList.remove('over');
    if (card) card.classList.add('over');
    drag.over = card;
    drag.x = e.clientX;
  }

  // A dragged song held near the left or right edge turns the carousel one playlist at a time.
  function edgeStep() {
    if (!drag || !sorter || drag.x === undefined) return;
    if (drag.x < 56) show(current - 1);
    else if (drag.x > root.innerWidth - 56) show(current + 1);
  }

  function endDrag() {
    if (!drag) return;
    drag.ghost.remove();
    root.clearInterval(drag.timer);
    if (drag.over) drag.over.classList.remove('over');
    drag = null;
    root.removeEventListener('pointermove', moveDrag);
    root.removeEventListener('pointerup', drop);
    root.removeEventListener('pointercancel', endDrag);
  }

  function drop(e) {
    if (!drag || e.pointerId !== drag.id) return;
    moveDrag(e);
    var name = drag.name, card = drag.over;
    endDrag();
    if (card) assign(name, card.getAttribute('data-key'), card.getAttribute('data-title'));
  }

  // The whole row is the handle. A short hold picks it up, so an ordinary swipe still scrolls the list.
  var HOLD_MS = 250;

  function makeDraggable(row, name) {
    var hold = null;       // { timer, x, y, id } while a finger rests on the row
    function release() {
      if (!hold) return;
      root.clearTimeout(hold.timer);
      hold = null;
    }
    // The tab swipe must not start on a row while sorting; once picked up, the page must not scroll.
    row.addEventListener('touchstart', function (e) { if (sorter) e.stopPropagation(); }, { passive: true });
    row.addEventListener('touchmove', function (e) { if (drag) e.preventDefault(); }, { passive: false });
    row.addEventListener('contextmenu', function (e) { if (sorter) e.preventDefault(); });
    row.addEventListener('pointerdown', function (e) {
      var state = row.getAttribute('data-state');
      release();
      if (!sorter || (state !== 'done' && state !== 'skipped')) return;
      hold = { x: e.clientX, y: e.clientY, id: e.pointerId };
      hold.timer = root.setTimeout(function () {
        var start = hold;
        hold = null;
        pickUp(row, name, start);
      }, HOLD_MS);
    });
    row.addEventListener('pointermove', function (e) {
      if (hold && Math.abs(e.clientX - hold.x) + Math.abs(e.clientY - hold.y) > 12) release();   // a scroll, not a hold
    });
    row.addEventListener('pointerup', release);
    row.addEventListener('pointercancel', release);
  }

  // A copy of the row (picture and name) follows the finger.
  function pickUp(row, name, start) {
    endDrag();
    if (!sorter) return;
    var ghost = row.cloneNode(true);
    ghost.className = 'dl-sp-song-row dlq-ghost';
    ghost.style.width = row.getBoundingClientRect().width + 'px';
    ghost.style.left = start.x + 'px';
    ghost.style.top = start.y + 'px';
    document.body.appendChild(ghost);
    drag = { name: name, ghost: ghost, over: null, id: start.id };
    drag.timer = root.setInterval(edgeStep, 650);
    root.addEventListener('pointermove', moveDrag, { passive: false });
    root.addEventListener('pointerup', drop);
    root.addEventListener('pointercancel', endDrag);
  }

  function onDoubleTap(element, action) {
    var lastTap = 0;
    element.addEventListener('click', function () {
      var now = Date.now();
      if (now - lastTap < 400) { lastTap = 0; action(); } else lastTap = now;
    });
  }

  function node(tag, cls, text) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text) n.textContent = text;
    return n;
  }

  function icon(name, cls) {
    var svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('class', cls || 'ico');
    var use = document.createElementNS('http://www.w3.org/2000/svg', 'use');
    use.setAttribute('href', '#' + name);
    svg.appendChild(use);
    return svg;
  }

  function artwork(cls, url) {
    var art = node('div', cls);
    if (/^https:\/\/[^"\\\s]+$/.test(url || '')) art.style.backgroundImage = 'url("' + url + '")';
    else art.appendChild(icon('i-moon-music'));
    return art;
  }

  // The same page as a playlist download (buildPlDownloading in song-download.js).
  function build(batches) {
    box.replaceChildren();
    views = batches.map(function (batch) {
      var page = node('div', 'dl-sp-page');

      var coverArea = node('div', 'dl-sp-cover-area');
      var first = batch.items.filter(function (x) { return x.cover; })[0];
      var coverArt = artwork('dl-sp-cover', first && first.cover);
      onDoubleTap(coverArt, openSorter);
      coverArea.appendChild(coverArt);
      page.appendChild(coverArea);

      var meta = node('div', 'dl-sp-meta');
      var heading = node('h2', 'dl-sp-title', batch.folder);
      meta.appendChild(heading);
      meta.appendChild(node('div', 'dlq-hint', 'Double tap the cover to sort into playlists'));
      var subtitle = node('div', 'dl-sp-subtitle');
      meta.appendChild(subtitle);
      page.appendChild(meta);

      var barWrap = node('div', 'dl-sp-bar-wrap');
      var barFill = node('div', 'dl-sp-bar-fill');
      barWrap.appendChild(barFill);
      page.appendChild(barWrap);

      var actions = node('div', 'dl-sp-action-bar');
      var button = node('button', 'dl-secondary dl-sp-act-btn', batch.finished ? 'Clear' : 'Cancel');
      button.type = 'button';
      button.addEventListener('click', function () {
        if (batch.finished) bridge.ytmClearBulk();
        else bridge.ytmCancelBulkDownload(batch.id);
        refresh();
      });
      actions.appendChild(button);
      page.appendChild(actions);

      var list = node('div', 'dl-sp-song-list');
      var rows = batch.items.map(function (item) {
        var row = node('div', 'dl-sp-song-row');
        var thumb = artwork('dl-sp-thumb', item.cover);
        makeDraggable(row, item.name);
        row.appendChild(thumb);
        var text = node('div', 'dl-sp-song-text');
        text.appendChild(node('div', 'dl-sp-song-name', item.name));
        var detail = node('div');
        text.appendChild(detail);
        row.appendChild(text);
        var status = node('span', 'dl-sp-status');
        row.appendChild(status);
        list.appendChild(row);
        return { row: row, detail: detail, status: status, state: '' };
      });
      page.appendChild(list);
      box.appendChild(page);
      return { subtitle: subtitle, fill: barFill, rows: rows };
    });
  }

  // A row is redrawn only when its state changes (so the spinner keeps turning).
  function setRow(view, state) {
    if (view.state === state) return;
    view.state = state;
    view.row.setAttribute('data-state', state);
    view.detail.replaceChildren();
    view.status.replaceChildren();
    view.status.className = 'dl-sp-status';
    function line(text) {
      var meta = node('div', 'dl-sp-item-meta');
      meta.appendChild(node('span', 'dl-sp-meta-status', text));
      view.detail.appendChild(meta);
    }
    function mark(cls, name) {
      view.status.classList.add(cls);
      view.status.appendChild(icon(name, 'ico dl-sp-st-ico'));
    }
    if (state === 'downloading') {
      var bar = node('div', 'dl-sp-item-bar');
      view.fill = node('div', 'dl-sp-item-bar-fill');
      bar.appendChild(view.fill);
      view.detail.appendChild(bar);
      view.meta = node('div', 'dl-sp-item-meta');
      view.detail.appendChild(view.meta);
      view.status.classList.add('dl-sp-st-loading');
      view.status.appendChild(node('span', 'dl-sp-spin'));
    } else if (state === 'done') {
      line('Completed');
      mark('dl-sp-st-done', 'i-check');
    } else if (state === 'skipped') {
      line('Already on device');
      mark('dl-sp-st-skip', 'i-bookmark');
    } else if (state === 'failed') {
      line('Failed');
      mark('dl-sp-st-fail', 'i-close');
    } else if (state === 'cancelled') {
      line('Cancelled');
      mark('dl-sp-st-skip', 'i-close');
    } else {
      line('Queued');
      mark('dl-sp-st-queued', 'i-hourglass');
    }
  }

  function draw(batches) {
    var next = batches.map(function (b) { return b.id + ':' + b.finished; }).join('|');
    if (next !== shape) { shape = next; build(batches); }
    batches.forEach(function (batch, i) {
      var view = views[i];
      function count(state) { return batch.items.filter(function (x) { return x.state === state; }).length; }
      var done = count('done'), skipped = count('skipped'), failed = count('failed');
      var parts = [done + ' / ' + batch.items.length + ' downloaded'];
      if (skipped) parts.push(skipped + ' already on device');
      if (failed) parts.push(failed + ' failed');
      if (batch.cancelled) parts.push('cancelled');
      view.subtitle.textContent = parts.join(' · ');
      view.fill.style.width = Math.round((done + skipped + failed) / batch.items.length * 100) + '%';

      batch.items.forEach(function (item, j) {
        var row = view.rows[j];
        setRow(row, item.state);
        if (item.state !== 'downloading') return;
        var pct = batch.percent >= 0 ? batch.percent : 0;
        row.fill.style.width = pct + '%';
        row.meta.replaceChildren(node('span', 'dl-sp-meta-pct', batch.percent >= 0 ? pct + '%' : 'Downloading…'));
        if (batch.speed) row.meta.appendChild(node('span', 'dl-sp-meta-speed', '· ' + batch.speed));
        if (batch.eta > 0) row.meta.appendChild(node('span', 'dl-sp-meta-eta', '· ETA ' + Math.floor(batch.eta / 60) + ':' + ('0' + (batch.eta % 60)).slice(-2)));
      });
    });
    box.hidden = !batches.length;
    if (!batches.length) closeSorter();
  }

  function refresh() {
    try {
      var text = bridge.ytmBulkState();
      if (text === last) return;
      draw(JSON.parse(text));
      last = text;
    } catch (e) { console.error('download list failed', e); }
  }

  refresh();
  setInterval(function () {
    if (document.hidden) return;
    refresh();
    retryPending();
    // Another tab was opened: the carousel belongs to the Download tab only.
    if (sorter) {
      var area = box.getBoundingClientRect();
      if (!area.width || area.right <= 1 || area.left >= root.innerWidth - 1) closeSorter();
    }
  }, 1000);
})(window);
