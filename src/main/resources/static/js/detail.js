/* Drill-down for one environment. */
import { $, RANGES, ago, api, chip, dur, envOpt, esc, gb, grip, hider, ic, level, licenseBadge, meter, nm, num, pct, safeUrl, startupText, state, time } from './core.js';
import { applyOrder, fitItems, isOff, masonry, offBarHtml, orderedKeys, patch, swap } from './layout.js';
import { loadFleet, statusChip } from './fleet.js';
import { alertingButton, alertsOffText, wireAlerting, wouldRaiseText } from './alerting.js';
import { COL, changeBar, donut, hbars, stackbar } from './minicharts.js';
import { renderEnvs } from './glance.js';
import { diagBody, wireDiag } from './diagnostics.js';
import { loadCharts, openModal } from './charts.js';
import { gcTip, tipAttr, tipFor, tipText } from './tips.js';

// ------------------------------------------------------------------ drill-down for one environment
/**
 * The start-up times EBX writes in kernel.log (only when this service reads its log folder): the last start-up (when
 * EBX had started) and the average of the last ones. The license is shown large in the bar above (licenseBadge).
 */
function ebxFacts(s) {
  var e = s.ebx;
  if (!e) return '';
  var out = '', l = e.license, st = e.startups;
  if (st) {
    out += factHtml('clock', 'Last start-up', '<span class="startup" translate="no">' + esc(startupText(st.lastSeconds)) + '</span><span class="since-dash" aria-hidden="true"> – </span><span class="since" title="' + esc(time(st.lastAt)) + '">' + esc(ago(st.lastAt)) + '</span>');
    out += factHtml('chart', 'Average start-up (last ' + st.count + ')', '<span class="startup" translate="no">' + esc(startupText(st.averageSeconds)) + '</span>');
  }
  return out;
}
/** A fact whose value is already HTML (built with esc()). */
function factHtml(icon, k, html) { return '<span class="ic">' + ic(icon, 'sm') + '</span><span class="k"' + tipAttr(k.replace(/ \(last \d+\)$/, '')) + '>' + esc(k) + '</span><span class="v">' + html + '</span>'; }
export function fact(icon, k, v) { return '<span class="ic">' + ic(icon, 'sm') + '</span><span class="k"' + tipAttr(k) + '>' + esc(k) + '</span><span class="v">' + (v === null || v === undefined || v === '' ? '<span class="muted">-</span>' : esc(v)) + '</span>'; }
function ring(p, label, sub, tip) {
  var r = 32, c = 2 * Math.PI * r, v = Math.min(100, Math.max(0, p || 0));
  var col = level(p) === 'crit' ? 'var(--crit)' : level(p) === 'warn' ? '#E3A008' : 'var(--main)';
  return '<div class="gauge"' + tipAttr(tip) + '><svg viewBox="0 0 84 84"><circle cx="42" cy="42" r="' + r + '" fill="none" stroke="#EEEEF2" stroke-width="10"/>' +
    '<circle cx="42" cy="42" r="' + r + '" fill="none" stroke="' + col + '" stroke-width="10" stroke-linecap="round" stroke-dasharray="' + (c * v / 100).toFixed(1) + ' ' + c.toFixed(1) + '" transform="rotate(-90 42 42)"/>' +
    '<text x="42" y="47" text-anchor="middle" font-size="15" font-weight="700" fill="var(--text)">' + (p === null || p === undefined ? '-' : Math.round(p) + '%') + '</text></svg>' +
    '<div><div class="gv">' + esc(label) + '</div><div class="gl">' + sub + '</div></div></div>';
}
export var CHARTS = [
  ['EBX response', 'health_latency_ms', ' ms'], ['Database response', 'db_latency_ms', ' ms'], ['Heap used', 'jvm_heap_percent', ' %'],
  ['GC time', 'jvm_gc_time_percent', ' %'], ['JVM CPU', 'jvm_cpu_percent', ' %'], ['Busy request threads', 'tomcat_busy_threads', ''],
  ['Requests per minute', 'http_requests_per_min', ''], ['HTTP 5xx per minute', 'http_5xx_per_min', ''], ['Repository heartbeat', 'db_heartbeat_ms', ' ms'],
  ['Free machine RAM', 'machine_free_ram_mb', ' MB'], ['Repository disk used', 'disk_repository_used_percent', ' %'],
  ['Repository disk read', 'disk_repository_read_ms', ' ms'], ['Repository disk write', 'disk_repository_write_ms', ' ms'],
  ['Log disk used', 'disk_logs_used_percent', ' %']
];
var DISK_NAMES = { repository: 'EBX repository folder', logs: 'EBX log folder' };
/** A disk time: 0.42 ms, 3.1 ms, 45 ms. */
function diskMs(v) { return v === null || v === undefined ? null : (v < 1 ? v.toFixed(2) : v < 10 ? v.toFixed(1) : String(Math.round(v))) + ' ms'; }
/** One disk of EBX: how full, how fast it fills, and the read and write times of the disk test. */
function diskBlock(d) {
  var head = '<div class="dkhead"><b>' + esc(DISK_NAMES[d.kind] || d.kind) + '</b>' + (d.status === 'OK' ? '' : ' ' + chip('ERROR')) + '</div>';
  if (d.status !== 'OK') return '<div class="disk">' + head + '<div class="hint tcrit">' + esc(d.error || '') + '</div></div>';
  var r = d.fillMbPerHour;
  var fill = r === null || r === undefined ? 'measured after 30 minutes' : Math.abs(r) < 1 ? 'stable' : r < 0 ? 'not filling'
    : '+' + gb(r * 24) + ' a day' + (d.freeMb ? ' · full in about ' + dur(Math.round(d.freeMb / r * 3600)) : '');
  return '<div class="disk">' + head +
    '<div class="inline">' + meter(d.usedPercent) + '<span>' + pct(d.usedPercent) + ' used · ' + gb(d.freeMb) + ' free of ' + gb(d.totalMb) + '</span></div>' +
    '<div class="facts" style="margin-top:8px">' +
    fact('chart', 'Filling', fill) +
    fact('file', 'Read time', diskMs(d.readMs)) +
    fact('zap', 'Write time', d.writeTest ? (d.writeMs === null || d.writeMs === undefined ? 'failed' : diskMs(d.writeMs)) : 'off') +
    '</div>' + (d.error ? '<div class="hint twarn" style="margin-top:6px">' + esc(d.error) + '</div>' : '') +
    (!d.writeTest ? '<div class="hint" style="margin-top:6px"><span>The disk test is off for this environment (Configuration, Environments, Edit).</span></div>' : '') +
    (d.slowInARow > 0 ? '<div class="hint twarn"><span>Slow</span> <span translate="no">' + esc(d.slowInARow) + '</span> <span>checks in a row</span></div>' : '') +
    '</div>';
}
/** Space the repository database could give back (Full edition), from its statistics; nothing is cleaned by this service. */
function reclaimBody(r) {
  if (r.status === 'OFF') return '<div class="muted">' + esc(r.error || 'Not available for this database type') + '</div>';
  if (r.status !== 'OK') return '<div class="hint tcrit">' + esc(r.error || '') + '</div>';
  var rows = (r.tables || []).map(function (t) {
    return '<tr><td translate="no">' + esc(t.table) + '</td><td class="right">' + gb(t.sizeMb) + '</td><td class="right"><b>' + gb(t.reclaimableMb) + '</b></td>' +
      '<td class="right">' + (t.deadRows === null || t.deadRows === undefined ? '-' : num(t.deadRows)) + '</td><td translate="no">' + esc(t.lastCleaned || '-') + '</td></tr>';
  }).join('');
  return '<div class="inline"><span class="big">' + gb(r.reclaimableMb) + '</span><span class="muted">' + (r.databaseMb ? ' of ' + gb(r.databaseMb) : '') + '</span></div>' +
    '<div class="hint"><span>could be given back, estimated from the database statistics.</span></div>' +
    (rows ? '<div class="scrollx" style="margin-top:8px"><table><thead><tr><th>Table</th><th class="right">Size</th><th class="right">Could give back</th><th class="right">Dead rows</th><th>Last cleaned or analysed</th></tr></thead><tbody>' + rows + '</tbody></table></div>' : '') +
    (!rows ? '<div class="hint" style="margin-top:8px"><span>No EBX table has space worth giving back.</span></div>' : '') +
    (rows && r.how ? '<div class="fix" style="margin-top:8px">' + ic('check', 'sm') + ' <span translate="no">' + esc(r.how) + '</span></div>' : '') +
    '<div class="hint" style="margin-top:6px"><span>This service only reads the statistics: it never cleans the database.</span></div>';
}
export function renderDetail(id, scroll) {
  var box = $('detail');
  var s = id && (state.fleet.instances || []).filter(function (x) { return x.id === id; })[0];
  if (!s) { box.classList.add('hidden'); box.dataset.id = ''; return; }
  box.classList.remove('hidden');
  var p = s.platform || {}, j = s.jvm || {}, t = s.tomcat || {}, d = s.jvmDetail;
  var heapMax = p.maxHeapMb || j.heapMaxMb, heapUsed = p.usedHeapMb || j.heapUsedMb;
  var ramUsedPct = p.machineRamMb && p.machineFreeRamMb !== null && p.machineFreeRamMb !== undefined ? 100 * (p.machineRamMb - p.machineFreeRamMb) / p.machineRamMb : null;
  var adv = s.advice || [];
  // the environment's name: a tile in the colour of its state, the name large (opens EBX), its chips
  var tone = s.overall === 'OK' ? 'OK' : s.overall === 'WARNING' ? 'WARNING' : s.overall === 'CRITICAL' ? 'CRITICAL' : 'OFF';
  var head = '<div class="row" style="align-items:center"><div class="envhead"><span class="envtile ' + tone + '">' + ic('monitor') + '</span><div class="envtext"><h2 class="envname">' +
    '<a href="' + safeUrl(s.ebxUrl) + '" target="_blank" rel="noopener noreferrer" title="Open EBX" translate="no">' + esc(nm(s.id)) + ic('ext', 'sm') + '</a>' +
    '<span class="envchips">' + chip(s.environment, 'envtag') + chip(s.overall) +
    (s.alertsOff ? '<span class="chip mutechip">' + ic('mute', 'sm') + 'Alerts off</span>' : '') + '</span></h2>' +
    '<div class="hint">Checked ' + ago(s.collectedAt) + ' · took ' + esc(s.cycleMs) + ' ms' + (s.dataCollectedAt ? ' · data checked ' + ago(s.dataCollectedAt) : '') +
    (s.alertsOff ? '<span> · </span><span>' + esc(alertsOffText(s.alertsOff)) + '</span><span> · </span><span>' + esc(wouldRaiseText(s.alertsOff)) + '</span>' : '') + '</div></div></div>' +
    (s.ebx && s.ebx.license ? '<div class="licslot"' + tipAttr('License') + '>' + licenseBadge(s.ebx.license) + '</div>' : '') +
    '<div class="auto">' + alertingButton(s.id, nm(s.id), !!s.alertsOff) + '</div>' +
    '<div class="auto"><button class="secondary" id="aiOne">' + ic('spark', 'sm') + 'AI summary</button></div><div class="auto"><button class="secondary" id="closeDetail">Close</button></div></div>';

  var secs = [];
  function sec(key, span, icon, title, body, extra) {
    secs.push('<section class="panel tile span-' + span + '" data-key="' + key + '"><div class="th"><h3' + tipAttr(title) + '>' + ic(icon, 'sm') + esc(title) + '</h3>' + (extra || '') + (key === 'attention' ? '' : hider(title)) + grip() + '</div>' + body + '</section>');
  }
  sec('platform', 4, 'box', 'Platform', '<div class="facts">' +
    fact('layers', 'EBX version', p.ebxVersion) + fact('globe', 'Application server', p.tomcatVersion) + fact('coffee', 'Java', p.javaVersion ? p.javaVersion + (p.javaVendor ? ' (' + p.javaVendor + ')' : '') : null) +
    fact('monitor', 'Operating system', p.os) + fact('cpu', 'Processors', p.cpus) + fact('clock', 'Running since', p.startTime ? time(p.startTime) : null) +
    fact('timer', 'Uptime', p.uptimeSeconds ? dur(p.uptimeSeconds) : null) + fact('hash', 'Process id', p.pid) + ebxFacts(s) + '</div>');
  sec('memory', 4, 'mem', 'Memory',
    ring(heapMax ? 100 * heapUsed / heapMax : null, 'Heap ' + gb(heapUsed) + ' of ' + gb(heapMax), 'Allocated max heap (-Xmx) ' + gb(heapMax) + (p.committedHeapMb ? ' · committed ' + gb(p.committedHeapMb) : ''), 'Heap') +
    ring(j.oldGenAfterGcPercent, 'After garbage collection', 'Old generation still in use after the last GC: the real memory pressure', 'After garbage collection') +
    ring(ramUsedPct, 'Machine RAM ' + gb(p.machineRamMb), p.machineFreeRamMb ? gb(p.machineFreeRamMb) + ' free' + (p.systemLoad ? ' · load ' + p.systemLoad.toFixed(2) : '') : 'not available', 'Machine RAM'));
  sec('activity', 4, 'pulse', 'Activity', '<div class="facts">' +
    fact('cpu', 'JVM CPU', pct(j.cpuPercent)) + fact('refresh', 'GC time (last interval)', pct(j.gcTimePercent)) + fact('flow', 'Threads', j.threads) +
    fact('alert', 'Deadlocked threads', j.deadlocked) + fact('server', srvName(s) + ' threads busy', j.tomcatBusyThreads !== null && j.tomcatBusyThreads !== undefined ? j.tomcatBusyThreads + (j.tomcatMaxThreads ? ' of ' + j.tomcatMaxThreads : '') : null) +
    fact('globe', 'Requests (last interval)', t.enabled ? t.requests : null) + fact('warn', 'HTTP 5xx / 4xx', t.enabled ? t.errors5xx + ' / ' + t.errors4xx : null) +
    fact('file', 'Log errors (last interval)', s.logs && s.logs.enabled ? s.logs.errors : null) + '</div>');
  sec('attention', 12, 'alert', 'What needs attention', adv.length ? adv.map(function (a) {
    return '<div class="adv"><span class="ic ' + esc(a.level) + '">' + ic(a.level === 'INFO' ? 'info' : 'alert') + '</span><div><b>' + esc(a.reason) + '</b>' + (a.fix ? '<div class="fix">' + ic('check', 'sm') + ' ' + esc(a.fix) + '</div>' : '') + '</div></div>';
  }).join('') : '<div class="allgood">' + ic('check') + ' Nothing to fix. Everything on this environment looks as expected.</div>');
  // "What needs attention" cannot be hidden: hiding the list of problems would defeat the report
  var chartsOff = offBarHtml('charts');
  // drawn in the user's order, so the refresh never moves a chart back
  var byKey = {};
  CHARTS.forEach(function (c) { byKey[c[1]] = c; });
  var shown = orderedKeys('charts', CHARTS.map(function (c) { return c[1]; })).filter(function (k) { return !isOff('charts', k); }).map(function (k) { return byKey[k]; });
  sec('trends', 12, 'chart', 'Live trends', '<div class="hint" style="margin:-4px 0 10px"><span>Moves with every check.</span> <span>Click a chart to enlarge it, drag its handle to move it, or drag its corner to resize it (double-click the corner for the default size).</span> <span>Order and sizes are saved for you.</span></div>' +
    (chartsOff ? '<div class="offbar">' + chartsOff + '</div>' : '') + '<div class="charts" data-sort="charts">' +
    shown.map(function (c) { return '<div class="chart" data-key="' + c[1] + '" data-metric="' + c[1] + '" data-title="' + esc(c[0]) + '" data-unit="' + esc(c[2]) + '"><div class="t"><span' + tipAttr(c[0]) + '>' + esc(c[0]) + '</span><span class="tv"><b id="v-' + c[1] + '">-</b>' + hider(c[0]) + grip() + '</span></div><svg id="c-' + c[1] + '"></svg></div>'; }).join('') + '</div>',
    '<div class="charttools" id="ranges">' + RANGES.map(function (r) { return '<button data-range="' + r[0] + '" class="' + (state.range === r[0] ? 'on' : '') + '">' + r[1] + '</button>'; }).join('') + '</div>');

  if (s.edition === 'full') {
    var rowsHtml = (s.checks || []).map(function (c) {
      return '<tr><td><b>' + esc(c.table.replace('/root/', '')) + '</b><div class="hint">' + esc(c.dataspace) + ' / ' + esc(c.dataset) + ' · ' + esc(c.table) + '</div></td>' +
        '<td>' + statusChip(c.status === 'OK' ? 'OK' : c.status, s, 'data:' + c.subject) + (c.error ? '<div class="hint">' + esc(c.error) + '</div>' : '') + '</td>' +
        '<td class="right">' + num(c.rows) + '</td><td>' + (c.ageSeconds === null ? '-' : dur(c.ageSeconds) + (c.ageApproximate ? ' (est.)' : '')) + (c.freshnessLimitSeconds ? ' <span class="muted">/ ' + dur(c.freshnessLimitSeconds) + '</span>' : '') + '</td>' +
        '<td class="right">' + (c.baseline ? num(Math.round(c.baseline)) : '-') + '</td><td>' + changeBar(c.rows, c.baseline) + '</td></tr>';
    }).join('');
    sec('data', 12, 'shield', 'Business data health', s.dataNote ? '<div class="muted">' + esc(s.dataNote) + '</div>' : rowsHtml ? '<div class="scrollx"><table><thead><tr><th>Data</th><th>Status</th><th class="right">Records</th><th>Last change / limit</th><th class="right">24 h average</th><th>Change</th></tr></thead><tbody>' + rowsHtml + '</tbody></table></div>'
      : '<div class="muted">No data chosen yet. <a href="#config" data-goto="data">Choose data</a>.</div>');
    if (d) {
      sec('pools', 4, 'mem', 'Memory pools', memoryPools(d.pools || []));
      var gcs = d.collectors || [];
      sec('gc', 4, 'refresh', 'Garbage collectors and classes', (gcs.length ? '<div class="mhead"><span' + tipAttr('Time spent collecting') + '>Time spent collecting</span></div>' + hbars(gcs.map(function (g) {
        return { label: g.name.replace(/^G1 /, ''), value: g.timeMs || 0, color: 'var(--blue)', tip: gcTip(g.name), note: g.name, text: num(g.timeMs) + ' ms <span class="muted">· ' + num(g.count) + ' runs</span>' };
      })) : '') + '<div class="facts" style="margin-top:12px">' +
        fact('box', 'Classes loaded', num(d.classesLoaded)) + fact('flow', 'Peak / daemon threads', (d.peakThreads || '-') + ' / ' + (d.daemonThreads || '-')) +
        fact('file', 'Open files', d.openFiles !== null ? num(d.openFiles) + (d.maxFiles ? ' of ' + num(d.maxFiles) : '') : null) + fact('server', 'Active web sessions', d.activeSessions) + '</div>');
      sec('requests', 4, 'globe', srvName(s) + ' requests and pools', tomcatPools(d.requests || [], d.connectionPools || []));
    }
  }

  if ((s.disks || []).length) sec('disks', 6, 'db', 'Disks', s.disks.map(diskBlock).join(''));
  if (s.reclaim) sec('dbspace', 6, 'layers', 'Database space', reclaimBody(s.reclaim));
  var timings = s.timings || {};
  var slowMs = (state.fleet && state.fleet.slowCheckMs) || 10000;
  var maxMs = Math.max.apply(null, Object.keys(timings).map(function (k) { return timings[k]; }).concat([1]));
  sec('timings', 4, 'timer', 'How long each check took', '<div class="timings">' + Object.keys(timings).map(function (k) {
    var ms = timings[k], slow = ms > slowMs;
    return '<span class="k"' + tipAttr(k) + '>' + (slow ? ic('warn', 'sm') + ' ' : '') + esc(k) + '</span><span class="bar' + (slow ? ' slow' : '') + '"><i style="width:' + Math.max(2, 100 * ms / maxMs).toFixed(1) + '%"></i></span><span class="v' + (slow ? ' slow' : '') + '">' + (ms >= 1000 ? (ms / 1000).toFixed(1) + ' s' : ms + ' ms') + '</span>';
  }).join('') + '</div><div class="hint" style="margin-top:8px">Every call has a time limit, so EBX is never kept busy. Anything slower than ' + Math.round(slowMs / 1000) + ' s raises a warning.</div>');

  if (state.me.admin) sec('diag', 12, 'cpu', 'Diagnostics', diagBody(s));
  if (s.logs && s.logs.lastError) sec('lasterror', 6, 'file', 'Last error in the EBX logs', '<div class="mono logline">' + esc(s.logs.lastError) + '</div>');
  // frame refresh: the panel is built once per environment; afterwards only the sections that changed are replaced,
  // and never one being worked in (a date being picked in Log files, a list open, text selected)
  var sort = 'detail-' + (s.edition === 'full' ? 'full' : 'lite');
  var grid = box.querySelector(':scope > .dgrid');
  var fresh = box.dataset.id !== s.id || !grid || grid.dataset.sort !== sort;
  if (fresh) {
    box.innerHTML = '<div class="panel"><div id="dHead"></div><div id="aiOneOut" class="ai hidden" style="margin-top:12px"></div></div>' +
      '<div class="dgrid" data-sort="' + sort + '"></div>';
    box.dataset.id = s.id;
    grid = box.querySelector(':scope > .dgrid');
    masonry(grid);
  }
  swap($('dHead'), head);
  patch(grid, secs.join(''), function (el) {
    // charts inside a section that was put in: their own order and handles
    el.querySelectorAll('[data-sort]').forEach(function (x) { applyOrder(x); });
  });
  // a section refreshed in place loses the inline sizes of its charts: put them back (no paint in between)
  grid.querySelectorAll('[data-sort="charts"]').forEach(function (x) { fitItems(x); });
  // handlers: plain assignments, so wiring again after a refresh never doubles them
  $('aiOne').onclick = function () { aiSummary(s.id, $('aiOneOut')); };
  wireAlerting(box, function () { loadFleet(); });
  if (state.me.admin) wireDiag(s);
  $('closeDetail').onclick = function () { state.selected = null; renderEnvs(state.fleet.instances); renderDetail(null); };
  box.querySelectorAll('#ranges [data-range]').forEach(function (b) { b.onclick = function () { state.range = Number(b.dataset.range); renderDetail(s.id, false); }; });
  box.querySelectorAll('.chart').forEach(function (c) { c.onclick = function (e) { if (!e.target.closest('.grip') && !e.target.closest('.rsz')) openModal(s.id, c.dataset.metric, c.dataset.title, c.dataset.unit); }; });
  box.querySelectorAll('[data-goto]').forEach(function (a) { a.onclick = function () { state.cfgPane = a.dataset.goto; }; });
  loadCharts(s.id, fresh || scroll);
  if (scroll) box.scrollIntoView({ behavior: 'smooth' });
}
// why a built-in summary was shown instead of the AI's (fallbackReason from the server)
var AI_FALLBACK = {
  off: 'Built-in summary: AI summaries are switched off.',
  'not-configured': 'Built-in summary: no AI provider is set up (Configuration > AI).',
  budget: "Built-in summary: today's AI token budget is used up.",
  error: 'Built-in summary: the AI service did not answer.'
};
/**
 * Shows an AI answer (summary or alert explanation) and, under it, where it came from or why the AI was not used. An
 * answer from the AI provider ends with a short reminder that it can be wrong (the built-in summary needs none).
 */
export function showAiAnswer(out, r) {
  out.textContent = r.summary || r.error || '';
  var foot = document.createElement('div');
  if (r.source !== 'built-in') {
    foot.className = 'hint';
    foot.textContent = '— ' + (r.source || '');
    foot.setAttribute('translate', 'no');
    var note = document.createElement('div');
    note.className = 'aidisclaimer';
    note.innerHTML = ic('info', 'sm') + '<span>The answer comes from an external AI service and can contain mistakes. Check important details before acting on them.</span>';
    foot.style.marginTop = '8px';
    out.appendChild(foot);
    out.appendChild(note);
    return;
  } else {
    var s = document.createElement('div');
    s.className = r.fallbackReason === 'error' || r.fallbackReason === 'budget' ? 'pathwarn' : 'hint';
    s.textContent = AI_FALLBACK[r.fallbackReason] || 'Built-in summary.';
    foot.appendChild(s);
    if (r.aiError) {
      var d = document.createElement('div');
      d.className = 'hint';
      d.setAttribute('translate', 'no');
      d.textContent = r.aiError;
      foot.appendChild(d);
    }
  }
  foot.style.marginTop = '8px';
  out.appendChild(foot);
}
export function aiSummary(instance, out) {
  out.classList.remove('hidden');
  out.textContent = 'Preparing summary...';
  api('POST', 'api/v1/ai/summary' + (instance ? '?instance=' + encodeURIComponent(instance) : '')).then(function (r) { showAiAnswer(out, r); })
    .catch(function (e) { out.textContent = 'Summary failed: ' + e.message; });
}
export function fillInstanceSelects(list) {
  ['alertInstance', 'evInstance'].forEach(function (sid) {
    // rebuilt only when the environments change, and not while the list is open or in use
    var sel = $(sid), cur = sel.value, html = '<option value="">All</option>' + list.map(envOpt).join('');
    if (sel._src === html || document.activeElement === sel) return;
    sel.innerHTML = html;
    sel._src = html;
    sel.value = cur;
  });
}
// ---- memory pools: heap and non-heap, each pool on one line with a bar against its limit
var POOL_ORDER = ['eden', 'survivor', 'old', 'tenured', 'metaspace', 'compressed class', 'codeheap'];
function poolRank(name) {
  var n = name.toLowerCase();
  for (var i = 0; i < POOL_ORDER.length; i++) { if (n.indexOf(POOL_ORDER[i]) >= 0) return i; }
  return POOL_ORDER.length;
}
function poolLabel(name) {
  var n = String(name || ''), l = n.toLowerCase();
  if (l.indexOf('eden') >= 0) return 'Eden (new objects)';
  if (l.indexOf('survivor') >= 0) return 'Survivor';
  if (l.indexOf('old') >= 0 || l.indexOf('tenured') >= 0) return 'Old generation';
  if (l.indexOf("'non-nmethods'") >= 0) return 'Code cache (JVM internals)';
  if (l.indexOf("'profiled nmethods'") >= 0) return 'Code cache (profiled code)';
  if (l.indexOf("'non-profiled nmethods'") >= 0) return 'Code cache (optimized code)';
  if (l.indexOf('compressed class') >= 0) return 'Class space';
  return n.replace(/^(G1|PS|ZGC|Shenandoah) /, '');
}
function memoryPools(pools) {
  if (!pools.length) return '<div class="muted">not available</div>';
  var groups = [['HEAP', 'Heap'], ['NON_HEAP', 'Non-heap']];
  return groups.map(function (g) {
    var list = pools.filter(function (m) { return (m.type || '').toUpperCase().replace('-', '_') === g[0]; })
      .sort(function (a, b) { return poolRank(a.name) - poolRank(b.name) || a.name.localeCompare(b.name); });
    if (!list.length) return '';
    var used = list.reduce(function (t, m) { return t + (m.usedMb || 0); }, 0);
    var PAL = ['var(--main)', 'var(--blue)', '#4DE1FF', '#E3A008', '#1F9D6B', '#D46C62', '#8A8A99'];
    var comp = list.map(function (m, i) { return [poolLabel(m.name), m.usedMb || 0, PAL[i % PAL.length]]; });
    return '<div class="mgroup"><div class="mhead"><span' + tipAttr(g[1]) + '>' + g[1] + '</span><b>' + gb(used) + ' used</b></div>' +
      stackbar(comp, gb) + '<div class="legend mini">' + comp.map(function (x) { return '<span class="li"><i style="background:' + x[2] + '"></i><span>' + esc(x[0]) + '</span></span>'; }).join('') + '</div>' +
      list.map(function (m) {
        var bar = m.percent !== null && m.percent !== undefined
          ? '<span class="meter ' + level(m.percent) + '"><i style="width:' + Math.min(100, Math.max(1, m.percent)) + '%"></i></span>'
          : '<span class="nolimit">no limit</span>';
        var val = gb(m.usedMb) + (m.maxMb ? '<small>of ' + gb(m.maxMb) + '</small>' : '');
        var label = poolLabel(m.name);
        return '<div class="mrow"><span class="mname"' + tipAttr(label, label === m.name ? null : m.name) + '>' + esc(label) + '</span>' + bar +
          '<span class="mpct">' + (m.percent !== null && m.percent !== undefined ? pct(m.percent) : '') + '</span><span class="mval">' + val + '</span></div>';
      }).join('') + '</div>';
  }).join('');
}
// ---- the application server's name: Tomcat, JBoss or Liberty
export function srvName(s) { return (s && s.appServerName) || 'Tomcat'; }
export function srvVersion(s) {
  var v = s && s.platform && s.platform.tomcatVersion;
  if (!v) return srvName(s);
  v = String(v).replace(/^Apache\s+/i, '').replace('/', ' ');
  return /^jboss$|^liberty$/i.test(v) ? srvName(s) : v;
}
export function busyThreads(j) {
  if (j.tomcatBusyThreads === null || j.tomcatBusyThreads === undefined) return '';
  return j.tomcatBusyThreads + (j.tomcatMaxThreads ? '/' + j.tomcatMaxThreads : '');
}
// ---- application server: connectors (requests, error rate, times) and connection pools (one line per pool name)
function connectorLabel(name) {
  var n = String(name || '').replace(/"/g, '');
  var m = /^(https?|ajp)-(?:nio2?|apr|bio)-(?:([\d.:a-f\[\]]+)-)?(\d+)$/i.exec(n);
  if (!m) return { title: n, sub: '' };
  return { title: m[1].toUpperCase() + ' ' + m[3], sub: m[2] ? m[2] : 'all addresses' };
}
function tomcatPools(requests, pools) {
  var html = '';
  if (requests.length) {
    html += '<div class="mhead"><span' + tipAttr('Connectors') + '>Connectors</span></div>' + requests.map(function (r) {
      var l = connectorLabel(r.connector), req = r.requestCount || 0, err = r.errorCount || 0, hasErr = r.errorCount !== null && r.errorCount !== undefined;
      var rate = req ? 100 * err / req : 0;
      var avg = req && r.processingTimeMs !== null && r.processingTimeMs !== undefined ? Math.round(r.processingTimeMs / req) : null;
      return '<div class="conn' + (req ? ' withd' : ' quiet') + '">' +
        (req && hasErr ? '<div class="cd">' + donut([['Answered', req - err, COL.OK], ['Errors', err, rate >= 10 ? COL.CRITICAL : COL.WARNING]], Math.round(100 - rate) + '%', 'answered', 64) + '</div>' : '') +
        '<div class="cname"><b>' + esc(l.title) + '</b><span class="hint">' + esc(l.sub) + '</span></div>' +
        '<div class="cstats"><span' + tipAttr('Connector requests') + '><b>' + num(req) + '</b> requests</span>' +
        (hasErr ? '<span class="' + (rate >= 10 ? 'tcrit' : rate >= 2 ? 'twarn' : '') + '"' + tipFor(tipText('Connector errors'), num(err) + ' / ' + num(req)) + '><b>' + (req ? (rate < 10 ? rate.toFixed(1) : Math.round(rate)) : 0) + ' %</b> errors</span>' : '') +
        (avg !== null ? '<span' + tipAttr('Average time') + '>avg <b>' + num(avg) + ' ms</b></span>' : '') +
        (r.maxTimeMs !== null && r.maxTimeMs !== undefined ? '<span' + tipAttr('Longest time') + '>max <b>' + num(r.maxTimeMs) + ' ms</b></span>' : '') + '</div>' +
        (req && hasErr ? '<span class="meter ' + (rate >= 10 ? 'crit' : rate >= 2 ? 'warn' : '') + '"><i style="width:' + Math.min(100, Math.max(rate ? 1 : 0, rate)) + '%"></i></span>' : '') +
        '</div>';
    }).join('');
  }
  // the same pool appears once per web application that links it: show it once
  var byName = {};
  pools.forEach(function (c) {
    var k = c.name || '?', p = byName[k];
    if (!p) byName[k] = p = { name: k, active: null, idle: null, max: null, apps: 0 };
    p.apps++;
    ['active', 'idle', 'max'].forEach(function (f) { if (c[f] !== null && c[f] !== undefined) p[f] = Math.max(p[f] || 0, c[f]); });
  });
  var list = Object.keys(byName).map(function (k) { return byName[k]; })
    .sort(function (a, b) { return ((b.active || 0) / (b.max || 1)) - ((a.active || 0) / (a.max || 1)) || a.name.localeCompare(b.name); });
  if (list.length) {
    html += '<div class="mhead" style="margin-top:14px"><span' + tipAttr('Connection pools') + '>Connection pools</span><b>' + list.filter(function (p) { return p.active; }).length + ' of ' + list.length + ' in use</b></div>' +
      list.map(function (p) {
        var use = p.max ? 100 * (p.active || 0) / p.max : null;
        var notes = [];
        if (p.idle !== null) notes.push(p.idle + ' idle');
        if (p.apps > 1) notes.push('used by ' + p.apps + ' apps');
        return '<div class="mrow pool"><span class="mname"' + tipAttr('Connection pool', p.name) + '>' + ic('db', 'sm') + '<span class="mtxt">' + esc(p.name.replace(/^jdbc\//, '')) +
          (notes.length ? '<span class="hint">' + notes.map(function (x) { return '<span>' + x + '</span>'; }).join(' · ') + '</span>' : '') + '</span></span>' +
          (use !== null ? '<span class="meter ' + level(use, 80, 95) + '"><i style="width:' + Math.min(100, use ? Math.max(1, use) : 0) + '%"></i></span>' : '<span class="nolimit">no limit</span>') +
          '<span class="mval">' + (p.active || 0) + '<small>of ' + (p.max !== null ? num(p.max) : '-') + '</small></span></div>';
      }).join('');
  }
  return html || '<div class="muted">not available</div>';
}
