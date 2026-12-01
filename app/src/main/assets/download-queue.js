/* =========================================================================
   Moonlight — the list of downloads started from online search, at the top of the Download tab.
   The native side keeps the state (AndroidBridge.ytmBulkState); this only draws it.
   ========================================================================= */
(function (root) {
  'use strict';

  var box = document.getElementById('dl-queue');
  var bridge = root.AndroidBridge;
  if (!box || !bridge || !bridge.ytmBulkState) return;

  var LABELS = { waiting: 'Waiting', done: 'Saved', skipped: 'Already there', failed: 'Failed', cancelled: 'Cancelled' };
  var last = '';
  var shape = '';
  var rows = [];     // per batch: { title, items: [{ row, status }] }

  function node(tag, cls, text) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text) n.textContent = text;
    return n;
  }

  function build(batches) {
    box.replaceChildren();
    rows = batches.map(function (batch) {
      var head = node('div', 'dlq-head');
      var title = node('span');
      var button = node('button', '', batch.finished ? 'Clear' : 'Cancel');
      button.type = 'button';
      button.addEventListener('click', function () {
        if (batch.finished) bridge.ytmClearBulk();
        else bridge.ytmCancelBulkDownload(batch.id);
        refresh();
      });
      head.appendChild(title);
      head.appendChild(button);
      box.appendChild(head);
      var items = batch.items.map(function (item) {
        var row = node('div', 'dlq-row');
        var status = node('span');
        row.appendChild(node('span', '', item.name));
        row.appendChild(status);
        box.appendChild(row);
        return { row: row, status: status };
      });
      return { title: title, items: items };
    });
  }

  // Rows are updated in place, so the list keeps its scroll position while it changes.
  function draw(batches) {
    var next = batches.map(function (b) { return b.id + ':' + b.finished; }).join('|');
    if (next !== shape) { shape = next; build(batches); }
    batches.forEach(function (batch, i) {
      var done = batch.items.filter(function (x) { return x.state !== 'waiting' && x.state !== 'downloading' && x.state !== 'cancelled'; }).length;
      var word = batch.cancelled ? 'Cancelled' : batch.finished ? 'Finished' : 'Downloading';
      rows[i].title.textContent = word + ' \u201c' + batch.folder + '\u201d ' + done + ' / ' + batch.items.length;
      batch.items.forEach(function (item, j) {
        var view = rows[i].items[j];
        view.row.setAttribute('data-state', item.state);
        view.status.textContent = item.state === 'downloading'
          ? (batch.percent >= 0 ? batch.percent + '%' : 'Starting\u2026')
          : LABELS[item.state] || item.state;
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
