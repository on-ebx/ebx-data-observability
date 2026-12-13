/* Fleet status: advice, polling, warnings and KPI tiles. */
import { $, ago, api, dur, esc, grip, hider, ic, learnNames, state, store } from './core.js';
import { moving, patch } from './layout.js';
import { renderEnvs, renderGlance } from './glance.js';
import { fillInstanceSelects, renderDetail } from './detail.js';
import { refreshViews } from './views.js';

// ------------------------------------------------------------------ advice: why is it not OK, and what to do
function adviceFor(s, comp) {
  return (s.advice || []).filter(function (a) { return a.component === comp || (comp === 'data' && a.component.indexOf('data:') === 0); });
}
export function why(s, comp) {
  var list = adviceFor(s, comp);
  if (!list.length) return '';
  var lvl = list.some(function (a) { return a.level === 'ERROR'; }) ? 'crit' : list.some(function (a) { return a.level === 'WARNING'; }) ? '' : 'info';
  return ' <span class="why ' + lvl + '" data-why="' + esc(s.id) + '|' + esc(comp) + '" title="' + esc(list[0].reason) + '">' + ic(lvl === 'info' ? 'info' : 'alert', 'sm') + '</span>';
}
export function statusChip(status, s, comp) {
  var list = adviceFor(s, comp);
  return '<span class="chip ' + esc(status) + '"' + (list.length ? ' title="' + esc(list[0].reason + (list[0].fix ? '\nFix: ' + list[0].fix : '')) + '"' : '') + '>' + esc(status) + '</span>' + why(s, comp);
}
// ------------------------------------------------------------------ fleet
// The product name follows the edition: EBX Observability (lite) or EBX Data Observability (full). The last one
// seen is remembered, so the header is right from the first paint instead of after the first refresh.
function brand(edition) {
  var full = edition === 'full', name = full ? 'EBX Data Observability' : 'EBX Observability';
  if (document.title !== name) document.title = name;
  if ($('appName').textContent !== name) $('appName').textContent = name;
  $('edition').textContent = full ? 'Data' : 'Platform';
  store('obs.edition', full ? 'full' : 'lite');
}
export function loadFleet() {
  return api('GET', 'api/v1/fleet').then(function (f) {
    state.fleet = f;
    brand(f.edition);
    document.querySelectorAll('.full-only').forEach(function (el) { el.classList.toggle('hidden', f.edition !== 'full'); });
    document.querySelectorAll('.lite-only').forEach(function (el) { el.classList.toggle('hidden', f.edition === 'full'); });
    var stale = !f.lastCycle || (Date.now() - new Date(f.lastCycle).getTime()) > Math.max(30000, (f.interval || 5) * 3000);
    $('live').classList.toggle('stale', stale);
    $('liveText').textContent = stale ? 'Waiting for checks' : 'Live · every ' + f.interval + ' s' + (f.edition === 'full' ? ' · data every ' + dur(f.dataInterval) : '');
    $('cycle').textContent = f.lastCycle ? 'Checked ' + ago(f.lastCycle) : '';
    renderWarnings(f.warnings || []);
    if (state.tab === 'overview' && !moving()) {
      learnNames(f.instances);
      renderKpis(f);
      renderGlance(f);
      renderEnvs(f.instances || []);
      if (state.selected) renderDetail(state.selected, false);
    }
    learnNames(f.instances);
    fillInstanceSelects(f.instances || []);
    refreshViews();
    schedule((f.interval || 5) * 1000);
  }).catch(function (e) { $('liveText').textContent = 'Dashboard unavailable: ' + e.message; $('live').classList.add('stale'); schedule(10000); });
}
// a hidden browser tab does not poll: nobody looks at it, and many open tabs would load the server for nothing.
// It refreshes at once when it is shown again.
function schedule(ms) {
  clearTimeout(state.timer);
  state.timer = setTimeout(function () { if (document.hidden) { state.paused = true; return; } loadFleet(); }, Math.max(3000, ms));
}
export function renderWarnings(ws) {
  var important = ws.filter(function (w) { return w.level !== 'INFO'; });
  if (!important.length) { $('warnings').innerHTML = ''; return; }
  var lvl = important.some(function (w) { return w.level === 'ERROR'; }) ? 'ERROR' : 'WARNING';
  $('warnings').innerHTML = '<details class="banner ' + lvl + '"' + (lvl === 'ERROR' ? ' open' : '') + '><summary>' + ic('warn', 'sm') + ' Configuration needs attention (' + important.length + ')</summary><ul>' +
    important.map(function (w) { return '<li><code>' + esc(w.key) + '</code> ' + esc(w.message) + '</li>'; }).join('') + '</ul></details>';
}
export function renderKpis(f) {
  var inst = (f.instances || []).filter(function (s) { return s.overall !== 'DISABLED'; });
  var up = inst.filter(function (s) { return s.health && s.health.status === 'UP'; }).length;
  // a DR environment waiting in standby is expected: neither up nor down, so it is left out of the count
  var sb = inst.filter(function (s) { return s.health && s.health.status === 'STANDBY'; }).length, act = inst.length - sb;
  // an EBX that is starting is neither up nor down: counted apart
  var go = inst.filter(function (s) { return s.health && s.health.status === 'STARTING'; }).length, down = act - up - go;
  var crit = 0, warn = 0;
  // environments whose alerts an administrator switched off: their problems are not counted here
  var muted = inst.filter(function (s) { return s.alertsOff; }).length;
  (f.openAlerts || []).forEach(function (a) { if (a.severity === 'CRITICAL') crit++; else warn++; });
  var tiles = [
    { icon: 'server', tone: up === act && inst.length ? 'ok' : down === 0 ? 'info' : (up === 0 ? 'crit' : 'warn'), v: up + ' / ' + act, l: 'EBX environments up',
      s: (down ? down + ' not answering' : go ? '' : 'all answering') + (go ? (down ? ' · ' : '') + go + ' starting' : '') + (sb ? ' · ' + sb + ' DR on standby' : ''), go: '#overview' },
    { icon: 'siren', tone: crit ? 'crit' : 'ok', v: crit, l: 'Critical alerts', s: (crit ? 'action needed now' : 'none open') + (muted ? ' · alerts off for ' + muted : ''), go: '#alerts' },
    { icon: 'warn', tone: warn ? 'warn' : 'ok', v: warn, l: 'Warnings', s: warn ? 'worth a look' : 'none open', go: '#alerts' }
  ];
  if (f.edition === 'full') {
    var t = 0, ok = 0;
    inst.forEach(function (s) { (s.checks || []).forEach(function (c) { t++; if (c.status === 'OK') ok++; }); });
    tiles.push({ icon: 'shield', tone: !t ? 'off' : ok === t ? 'ok' : 'warn', v: t ? ok + ' / ' + t : '-', l: 'Business data health', s: t ? (t - ok ? (t - ok) + ' data sets need attention' : 'all as expected') : 'no data chosen yet', go: '#config' });
  } else {
    var jmx = inst.filter(function (s) { return s.jvm && s.jvm.status === 'OK'; }).length;
    tiles.push({ icon: 'cpu', tone: jmx === inst.length && inst.length ? 'main' : 'off', v: jmx + ' / ' + inst.length, l: 'JVMs monitored', s: 'heap, GC, threads over JMX', go: '#overview' });
  }
  patch($('kpis'), tiles.map(function (k) {
    return '<div class="kpi tone-' + k.tone + '" data-key="' + k.icon + '" data-go="' + k.go + '">' + grip() + hider(k.l) + '<div class="badge">' + ic(k.icon, 'lg') + '</div><div><div class="v">' + esc(k.v) + '</div><div class="l">' + esc(k.l) + '</div><div class="s">' + esc(k.s) + '</div></div></div>';
  }).join(''), function (el) { el.onclick = function (e) { if (!e.target.closest('.grip') && !e.target.closest('.rsz')) location.hash = el.dataset.go; }; });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  document.addEventListener('click', function (e) {
    var el = e.target.closest('[data-why]');
    var pop = $('pop');
    if (!el) { if (!e.target.closest('#pop')) pop.classList.add('hidden'); return; }
    e.stopPropagation();
    var parts = el.dataset.why.split('|');
    var s = (state.fleet.instances || []).filter(function (x) { return x.id === parts[0]; })[0];
    if (!s) return;
    var list = adviceFor(s, parts[1]);
    pop.innerHTML = list.map(function (a) {
      return '<div class="t">' + ic(a.level === 'INFO' ? 'info' : 'alert', 'sm') + esc(a.level === 'ERROR' ? 'Problem' : a.level === 'WARNING' ? 'Needs attention' : 'For information') + '</div><div>' + esc(a.reason) + '</div>' +
        (a.fix ? '<div class="fix"><b>Suggested fix</b>' + esc(a.fix) + '</div>' : '');
    }).join('<hr style="border:none;border-top:1px solid #eee;margin:10px 0">');
    var r = el.getBoundingClientRect();
    pop.classList.remove('hidden');
    pop.style.left = Math.min(window.innerWidth - 440, r.left) + 'px';
    pop.style.top = (r.bottom + 6) + 'px';
  }, true);
  if (store('obs.edition')) brand(store('obs.edition'));
  else { $('appName').textContent = ''; $('edition').textContent = ''; } // first visit: no name until the edition is known
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden && state.paused) { state.paused = false; loadFleet(); }
  });
}
