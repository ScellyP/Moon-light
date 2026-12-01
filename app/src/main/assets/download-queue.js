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
      coverArea.appendChild(artwork('dl-sp-cover', first && first.cover));
      page.appendChild(coverArea);

      var meta = node('div', 'dl-sp-meta');
      meta.appendChild(node('h2', 'dl-sp-title', batch.folder));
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
        row.appendChild(artwork('dl-sp-thumb', item.cover));
        var text = node('div', 'dl-sp-song-text');
        text.appendChild(node('div', 'dl-sp-song-name', item.name));
        var detail = node('div');
        text.appendChild(detail);
        row.appendChild(text);
        var status = node('span', 'dl-sp-status');
        row.appendChild(status);
        list.appendChild(row);
        return { detail: detail, status: status, state: '' };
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
  setInterval(function () { if (!document.hidden) refresh(); }, 1000);
})(window);
