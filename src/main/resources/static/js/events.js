/* Events view: paging, filters, selection and deletion. */
import { $, api, chip, esc, nm, state, store, time, toast } from './core.js';

// ------------------------------------------------------------------ events
// events: one page at a time (10, 50 or 100 rows); administrators can delete selected, similar or all matching events
var ev = { page: 1, size: Number(store('obs.evSize')) || 50, pages: 1, total: 0, rows: [], selected: {} };
function evFilter() {
  return { q: $('evQ').value, instance: $('evInstance').value, level: $('evLevel').value, hours: Number($('evHours').value), includeIgnored: $('evIgnored').checked };
}
function evSelectedIds() { return Object.keys(ev.selected).map(Number); }
function evSelBar() {
  var n = evSelectedIds().length;
  $('evSelBar').classList.toggle('hidden', !n);
  $('evSelCount').textContent = n === 1 ? '1 selected' : n + ' selected';
  var boxes = document.querySelectorAll('#evRows input[data-ev]');
  var on = Array.prototype.filter.call(boxes, function (b) { return b.checked; }).length;
  $('evAll').checked = boxes.length > 0 && on === boxes.length;
  $('evAll').indeterminate = on > 0 && on < boxes.length;
}
export function loadEvents(page) {
  if (page) ev.page = page;
  var f = evFilter();
  var p = new URLSearchParams({ q: f.q, instance: f.instance, level: f.level, hours: f.hours, includeIgnored: f.includeIgnored, page: ev.page, size: ev.size });
  api('GET', 'api/v1/events/page?' + p.toString()).then(function (r) {
    ev.rows = r.rows || []; ev.total = r.total || 0; ev.page = r.page || 1; ev.pages = Math.max(1, Math.ceil(ev.total / (r.size || ev.size)));
    var admin = state.me.admin;
    $('evRows').innerHTML = ev.rows.length ? ev.rows.map(function (e) {
      return '<tr' + (ev.selected[e.id] ? ' class="sel"' : '') + '>' + (admin ? '<td class="evck"><input type="checkbox" data-ev="' + esc(e.id) + '"' + (ev.selected[e.id] ? ' checked' : '') + '></td>' : '') +
        '<td style="white-space:nowrap">' + time(e.ts) + '</td><td translate="no">' + esc(nm(e.instance)) + '</td><td>' + chip(e.level) + (e.ignoredBy ? '<div class="hint">known ' + esc(e.ignoredBy) + '</div>' : '') + '</td>' +
        '<td>' + esc(e.source) + '<div class="hint">' + esc(e.category) + '</div></td><td class="msg">' + esc(e.message) + '</td>' +
        '<td>' + (admin && !e.ignoredBy ? '<button class="secondary small" data-known="' + esc(e.id) + '">Known issue</button>' : '') + '</td></tr>';
    }).join('') : '<tr><td colspan="7" class="empty">No events in this window</td></tr>';
    var from = ev.total ? (ev.page - 1) * ev.size + 1 : 0, to = Math.min(ev.total, ev.page * ev.size);
    $('evTotal').textContent = ev.total ? from + '–' + to + ' of ' + ev.total + ' events' : '';
    $('evPageInfo').textContent = 'Page ' + ev.page + ' of ' + ev.pages;
    $('evFirst').disabled = $('evPrev').disabled = ev.page <= 1;
    $('evNext').disabled = $('evLast').disabled = ev.page >= ev.pages;
    $('evDelAll').disabled = !ev.total;
    document.querySelectorAll('#evRows input[data-ev]').forEach(function (b) {
      b.onchange = function () {
        if (b.checked) ev.selected[b.dataset.ev] = true; else delete ev.selected[b.dataset.ev];
        b.closest('tr').classList.toggle('sel', b.checked);
        evSelBar();
      };
    });
    evSelBar();
    document.querySelectorAll('[data-known]').forEach(function (b) {
      b.onclick = function () {
        var e = ev.rows.filter(function (r) { return String(r.id) === b.dataset.known; })[0];
        var first = (e.message || '').split('\n')[0];
        $('kText').value = first.length > 120 ? first.substring(0, 120) : first;
        $('kSource').value = e.source || '';
        $('kScope').value = e.instance || '*';
        location.hash = '#known';
      };
    });
  }).catch(function (e) { toast(e.message, true); });
}
function evDelete(body, what) {
  var dry = Object.assign({}, body, { dryRun: true });
  api('POST', 'api/v1/admin/events/delete', dry).then(function (r) {
    if (!r.count) { toast('Nothing to delete'); return; }
    if (!confirm('Delete ' + r.count + (r.count === 1 ? ' event' : ' events') + ' (' + what + ')? This cannot be undone.')) return;
    return api('POST', 'api/v1/admin/events/delete', body).then(function (d) {
      toast(d.deleted + (d.deleted === 1 ? ' event deleted' : ' events deleted'));
      ev.selected = {};
      loadEvents();
    });
  }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  if ([10, 50, 100].indexOf(ev.size) < 0) ev.size = 50;
  $('evSize').value = String(ev.size);
  $('evAll').onchange = function () {
    var on = $('evAll').checked;
    document.querySelectorAll('#evRows input[data-ev]').forEach(function (b) {
      b.checked = on;
      if (on) ev.selected[b.dataset.ev] = true; else delete ev.selected[b.dataset.ev];
      b.closest('tr').classList.toggle('sel', on);
    });
    evSelBar();
  };
  $('evDelSel').onclick = function () { evDelete({ ids: evSelectedIds(), similar: false }, 'the selected ones'); };
  $('evDelSim').onclick = function () { evDelete({ ids: evSelectedIds(), similar: true }, 'the selected ones and all similar events: same environment, source and level, same message apart from numbers'); };
  $('evDelAll').onclick = function () { evDelete(Object.assign({ matching: true }, evFilter()), 'all events matching this search'); };
  $('evSize').onchange = function () { ev.size = Number($('evSize').value); store('obs.evSize', String(ev.size)); loadEvents(1); };
  $('evFirst').onclick = function () { loadEvents(1); };
  $('evPrev').onclick = function () { loadEvents(Math.max(1, ev.page - 1)); };
  $('evNext').onclick = function () { loadEvents(Math.min(ev.pages, ev.page + 1)); };
  $('evLast').onclick = function () { loadEvents(ev.pages); };
  $('evSearch').onclick = function () { ev.selected = {}; loadEvents(1); };
  $('evQ').addEventListener('keydown', function (e) { if (e.key === 'Enter') { ev.selected = {}; loadEvents(1); } });
}
