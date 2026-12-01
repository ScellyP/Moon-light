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
  var drag = null;         // { name, row, ghost, over, id, x, y }
  var pending = [];        // drops waiting for the library to know the new file: { name, key, title, tries }

  function toast(text) {
    var ui = root.SongMenu;
    if (ui && ui.toast) { ui.toast(text); return; }
    var n = node('div', 'dlq-toast', text);
    document.body.appendChild(n);
    root.setTimeout(function () { n.remove(); }, 2200);
  }

  function decodePath(p) {
    try { return decodeURIComponent(p); } catch (_) { return p; }
  }

  function trackFor(name) {
    var audio = root.NovelAudio;
    var tracks = (audio && (audio.getTracks ? audio.getTracks() : (audio._state && audio._state.tracks))) || [];
    var file = name + '.mp3';
    var lower = file.toLowerCase();
    var match = null;
    for (var i = 0; i < tracks.length; i++) {
      var t = tracks[i];
      if (!t) continue;
      var candidates = [t.id, t.ref, decodePath(String(t.path || ''))];
      for (var k = 0; k < candidates.length; k++) {
        var p = String(candidates[k] || '');
        if (!p) continue;
        if (p === file || p.slice(-file.length - 1) === '/' + file) return t;
        var pl = p.toLowerCase();
        if (!match && (pl === lower || pl.slice(-lower.length - 1) === '/' + lower)) match = t;
      }
    }
    return match;
  }

  function markSortedRows(name, title) {
    views.forEach(function (v) {
      v.rows.forEach(function (r) {
        if (r.name === name) {
          r.sortedTo = title;
          r.row.setAttribute('data-sorted', title);
          if (r.state === 'done' || r.state === 'skipped') {
            var meta = r.detail.querySelector('.dl-sp-meta-status');
            if (meta) meta.textContent = 'Moved to ' + title;
          }
        }
      });
    });
  }

  // Into the chosen playlist and out of Unsorted. False while the library does not list the file yet.
  function place(job) {
    var track = trackFor(job.name);
    if (!track) return false;
    var audio = root.NovelAudio;
    if (!audio.addSongToPlaylist(job.key, track.id)) { toast('Could not add to ' + job.title); return true; }
    if (job.key !== UNSORTED) {
      var inUnsorted = !audio.getSongPlaylists || audio.getSongPlaylists(track.id).indexOf(UNSORTED) !== -1;
      if (inUnsorted) audio.removeSongFromPlaylist(UNSORTED, track.id);
    }
    markSortedRows(job.name, job.title);
    toast('Moved to ' + job.title);
    return true;
  }

  function assign(name, key, title) {
    var job = { name: name, key: key, title: title, tries: 30 };
    if (place(job)) return;
    pending = pending.filter(function (p) { return p.name !== name; });
    pending.push(job);
    toast('Will move to ' + title + ' in a moment');
    if (root.NovelAudio && root.NovelAudio.rescan) root.NovelAudio.rescan();
  }

  function retryPending() {
    if (!pending.length) return;
    pending = pending.filter(function (job) {
      if (place(job)) return false;
      if (--job.tries > 0) return true;
      toast('Could not move “' + job.name + '”');
      return false;
    });
  }

  function dlViewEl() {
    return (box.closest && box.closest('.sp-view')) || document.getElementById('sp-view-download');
  }

  function closeSorter() {
    endDrag();
    if (!sorter) return;
    root.clearTimeout(settle);
    sorter.remove();
    sorter = null;
    box.classList.remove('dlq-sorting');
    box.style.paddingTop = '';
    var dv = dlViewEl();
    if (dv && dv.classList) dv.classList.remove('dlq-sorting-view');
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
      var coverName = t.key.indexOf('list:') === 0 ? '@list:' + t.key.slice(5) : t.name;
      var cover = root.SpotifyUI && root.SpotifyUI.getCover ? root.SpotifyUI.getCover(coverName) : '';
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
    var dv = dlViewEl();
    if (dv && dv.classList) dv.classList.add('dlq-sorting-view');
    if (sorter.getBoundingClientRect && box.parentElement && box.parentElement.getBoundingClientRect) {
      var sRect = sorter.getBoundingClientRect();
      var pRect = box.parentElement.getBoundingClientRect();
      var clear = Math.max(0, Math.round(sRect.bottom - pRect.top + 8));
      if (clear > 0) box.style.paddingTop = clear + 'px';
    }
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
    if (!sorter || total < 2 || drag) return;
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

  function cardAt(x, y) {
    if (!document.elementFromPoint) return null;
    var points = [[x, y], [x, y - 44]];
    for (var i = 0; i < points.length; i++) {
      var hit = document.elementFromPoint(points[i][0], points[i][1]);
      var card = hit && hit.closest ? hit.closest('.dlq-card') : null;
      if (card) return card;
    }
    return null;
  }

  function updateDragPos(x, y) {
    if (!drag) return;
    drag.ghost.style.left = x + 'px';
    drag.ghost.style.top = y + 'px';
    var card = cardAt(x, y);
    if (drag.over && drag.over !== card) drag.over.classList.remove('over');
    if (card) card.classList.add('over');
    drag.over = card;
    drag.x = x;
    drag.y = y;
  }

  function moveDrag(e) {
    if (!drag || e.pointerId !== drag.id) return;
    if (e.preventDefault) e.preventDefault();
    updateDragPos(e.clientX, e.clientY);
  }

  // A dragged song held near the left or right edge turns the carousel one playlist at a time.
  function edgeStep() {
    if (!drag || !sorter || drag.x === undefined) return;
    if (drag.x < 56) show(current - 1);
    else if (drag.x > root.innerWidth - 56) show(current + 1);
  }

  function endDrag() {
    if (!drag) return;
    if (drag.row && drag.row.classList) drag.row.classList.remove('dlq-picked');
    drag.ghost.remove();
    root.clearInterval(drag.timer);
    if (drag.over) drag.over.classList.remove('over');
    drag = null;
    root.removeEventListener('pointermove', moveDrag);
    root.removeEventListener('pointerup', drop);
    root.removeEventListener('pointercancel', onPointerCancel);
  }

  function onPointerCancel(e) {
    if (!drag || e.pointerId !== drag.id) return;
    endDrag();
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
    row.addEventListener('touchmove', function (e) {
      if (!drag) return;
      e.preventDefault();
      e.stopPropagation();
      if (e.touches && e.touches[0]) updateDragPos(e.touches[0].clientX, e.touches[0].clientY);
    }, { passive: false });
    row.addEventListener('touchend', function (e) {
      release();
      if (!drag || drag.row !== row) return;
      var t = e.changedTouches && e.changedTouches[0];
      if (t) updateDragPos(t.clientX, t.clientY);
      var dragName = drag.name, card = drag.over;
      endDrag();
      if (card) assign(dragName, card.getAttribute('data-key'), card.getAttribute('data-title'));
    });
    row.addEventListener('touchcancel', release);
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
    try { if (row.setPointerCapture && start.id !== undefined) row.setPointerCapture(start.id); } catch (_) {}
    var ghost = row.cloneNode(true);
    ghost.className = 'dl-sp-song-row dlq-ghost';
    ghost.style.width = (row.getBoundingClientRect ? row.getBoundingClientRect().width : 300) + 'px';
    ghost.style.left = start.x + 'px';
    ghost.style.top = start.y + 'px';
    document.body.appendChild(ghost);
    if (row.classList) row.classList.add('dlq-picked');
    drag = { name: name, row: row, ghost: ghost, over: null, id: start.id, x: start.x, y: start.y };
    drag.timer = root.setInterval(edgeStep, 650);
    root.addEventListener('pointermove', moveDrag, { passive: false });
    root.addEventListener('pointerup', drop);
    root.addEventListener('pointercancel', onPointerCancel);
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
      var firstCover = batch.items.filter(function (x) { return x.cover; })[0];
      var coverArt = artwork('dl-sp-cover', firstCover && firstCover.cover);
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
      var viewObj = {
        id: batch.id,
        finished: !!batch.finished,
        cancelled: !!batch.cancelled,
        lastDone: 0,
        subtitle: subtitle,
        fill: barFill,
        button: button,
        rows: []
      };
      button.addEventListener('click', function () {
        if (viewObj.finished) bridge.ytmClearBulk();
        else bridge.ytmCancelBulkDownload(batch.id);
        refresh();
      });
      actions.appendChild(button);
      page.appendChild(actions);

      var list = node('div', 'dl-sp-song-list');
      viewObj.rows = batch.items.map(function (item) {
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
        return { name: item.name, row: row, detail: detail, status: status, state: '', error: '', sortedTo: '' };
      });
      page.appendChild(list);
      box.appendChild(page);
      return viewObj;
    });
  }

  // A row is redrawn only when its state or error changes (so the spinner keeps turning).
  function setRow(view, state, errorMsg) {
    var err = errorMsg || '';
    if (view.state === state && view.error === err) return;
    view.state = state;
    view.error = err;
    view.row.setAttribute('data-state', state);
    view.detail.replaceChildren();
    view.status.replaceChildren();
    view.status.className = 'dl-sp-status';
    function line(text) {
      var meta = node('div', 'dl-sp-item-meta');
      meta.appendChild(node('span', 'dl-sp-meta-status', text));
      view.detail.appendChild(meta);
    }
    function markIcon(cls, name) {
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
      line(view.sortedTo ? 'Moved to ' + view.sortedTo : 'Completed');
      markIcon('dl-sp-st-done', 'i-check');
    } else if (state === 'skipped') {
      line(view.sortedTo ? 'Moved to ' + view.sortedTo : 'Already on device');
      markIcon('dl-sp-st-skip', 'i-bookmark');
    } else if (state === 'failed') {
      line('Failed');
      if (err) view.detail.appendChild(node('div', 'dl-sp-song-err', err));
      markIcon('dl-sp-st-fail', 'i-close');
    } else if (state === 'cancelled') {
      line('Cancelled');
      markIcon('dl-sp-st-skip', 'i-close');
    } else {
      line('Queued');
      markIcon('dl-sp-st-queued', 'i-hourglass');
    }
  }

  function draw(batches) {
    var next = batches.map(function (b) { return b.id; }).join('|');
    if (next !== shape) { shape = next; build(batches); }
    var needsRescan = false;
    batches.forEach(function (batch, i) {
      var view = views[i];
      view.finished = !!batch.finished;
      view.cancelled = !!batch.cancelled;
      if (view.button) {
        view.button.textContent = batch.finished ? 'Clear' : (batch.cancelled ? 'Cancelling\u2026' : 'Cancel');
        view.button.disabled = !batch.finished && !!batch.cancelled;
      }
      function count(state) { return batch.items.filter(function (x) { return x.state === state; }).length; }
      var done = count('done'), skipped = count('skipped'), failed = count('failed');
      var parts = [done + '\u2009/\u2009' + batch.items.length + ' downloaded'];
      if (skipped) parts.push(skipped + '\u2009already on device');
      if (failed) parts.push(failed + '\u2009failed');
      if (batch.cancelled) parts.push('cancelled');
      view.subtitle.textContent = parts.join('\u2009·\u2009');
      var activeFrac = (!batch.finished && batch.percent >= 0) ? (batch.percent / 100) : 0;
      view.fill.style.width = Math.min(100, Math.round((done + skipped + failed + activeFrac) / batch.items.length * 100)) + '%';

      if (done > view.lastDone) {
        view.lastDone = done;
        for (var k = 0; k < batch.items.length; k++) {
          if (batch.items[k].state === 'done' && !trackFor(batch.items[k].name)) {
            needsRescan = true;
            break;
          }
        }
      }

      batch.items.forEach(function (item, j) {
        var row = view.rows[j];
        setRow(row, item.state, item.error);
        if (item.state !== 'downloading') return;
        var pct = batch.percent >= 0 ? batch.percent : 0;
        row.fill.style.width = pct + '%';
        row.meta.replaceChildren(node('span', 'dl-sp-meta-pct', batch.percent >= 0 ? pct + '%' : 'Downloading…'));
        if (batch.speed) row.meta.appendChild(node('span', 'dl-sp-meta-speed', '· ' + batch.speed));
        if (batch.eta > 0) row.meta.appendChild(node('span', 'dl-sp-meta-eta', '· ETA ' + Math.floor(batch.eta / 60) + ':' + ('0' + (batch.eta % 60)).slice(-2)));
      });
    });
    if (needsRescan && root.NovelAudio && root.NovelAudio.rescan) root.NovelAudio.rescan();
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

  var panel = document.getElementById('audio-panel');
  if (panel && typeof MutationObserver === 'function') {
    new MutationObserver(function () {
      if (panel.getAttribute('data-view') !== 'download') closeSorter();
      else refresh();
    }).observe(panel, { attributes: true, attributeFilter: ['data-view'] });
  }

  refresh();
  setInterval(function () {
    if (document.hidden) return;
    refresh();
    retryPending();
    // Another tab was opened: the carousel belongs to the Download tab only.
    if (sorter && box.getBoundingClientRect) {
      var area = box.getBoundingClientRect();
      if (!area.width || area.right <= 1 || area.left >= root.innerWidth - 1) closeSorter();
    }
  }, 1000);

  root.DownloadQueue = {
    refresh: refresh,
    closeSorter: closeSorter,
    isSorterOpen: function () { return !!sorter; }
  };
})(window);
