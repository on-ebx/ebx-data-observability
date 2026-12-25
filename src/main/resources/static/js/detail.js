/* Drill-down for one environment. */
import { $, RANGES, ago, api, chip, dur, envOpt, esc, gb, grip, hider, ic, level, licenseBadge, meter, nm, num, pct, safeUrl, startupText, state, time, toast } from './core.js';
import { applyOrder, fitItems, isOff, masonry, offBarHtml, orderedKeys, patch, swap } from './layout.js';
import { loadFleet, statusChip } from './fleet.js';
import { alertingButton, alertsOffText, wireAlerting, wouldRaiseText } from './alerting.js';
import { COL, changeBar, donut, hbars, stackbar } from './minicharts.js';
import { renderEnvs } from './glance.js';
import { diagBody, wireDiag } from './diagnostics.js';
import { loadCharts, loadDataCharts, openModal } from './charts.js';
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
/** Hours as people say them, as the advice does: 45 min, 3 h, 2 days. */
function hoursText(h) {
  if (h === null || h === undefined) return null;
  if (h < 1) return Math.max(1, Math.round(h * 60)) + ' min';
  return h < 48 ? Math.round(h) + ' h' : Math.round(h / 24) + ' days';
}
/** The out-of-memory forecast under the memory rings: how fast the memory left after GC rises and when it is full. */
function forecastLine(f) {
  if (!f) return '';
  // for information only (never an alert): amber when, at this pace, memory is full within half a day
  var soon = f.status === 'RISING' && f.hoursToFull !== null && f.hoursToFull !== undefined && f.hoursToFull <= 12;
  var cls = soon ? 'twarn' : '', full = hoursText(f.hoursToFull), text;
  if (f.status === 'LEARNING') text = 'Not enough clean-ups seen yet';
  else if (f.status === 'STEADY') text = 'Steady';
  else text = full ? 'Rising ' + f.percentPerHour.toFixed(1) + ' % an hour, full in about ' + full : 'Rising ' + f.percentPerHour.toFixed(1) + ' % an hour';
  return '<div class="facts forecast">' + factHtml(soon ? 'warn' : 'chart', 'Memory forecast',
    '<span' + (cls ? ' class="' + cls + '"' : '') + '>' + esc(text) + '</span>') + '</div>';
}
/** Deadlocked threads, or why they could not be looked for (a read-only JMX user cannot ask the JVM for them). */
function deadlockFact(j, t) {
  if (t && !t.checked) {
    var why = t.notChecked === 'readonly' ? 'The JMX user may only read: give it read and write access to look for deadlocks and stuck threads.'
      : 'JMX did not answer the question: it is asked again every minute.';
    return factHtml('alert', 'Deadlocked threads', '<span class="muted" title="' + esc(why) + '">not checked</span>');
  }
  return fact('alert', 'Deadlocked threads', j.deadlocked);
}
/** Stuck request threads and threads blocked on a lock, once the threads have been looked at. */
function threadFacts(t) {
  if (!t || !t.checked) return '';
  var n = (t.stuck || []).length;
  return factHtml('timer', 'Stuck threads', '<span class="' + (n >= 10 ? 'tcrit' : n ? 'twarn' : '') + '">' + (n ? '<b>' + n + '</b>' : '0') + '</span>') +
    fact('lock', 'Blocked threads', t.blocked);
}
function threadsWorthShowing(t) {
  return !!t && t.checked && ((t.stuck || []).length > 0 || (t.longRequests || []).length > 0 || (t.longTasks || []).length > 0 || t.busiestLockWaiters >= 2);
}
var CAUSES = { database: 'Database', lock: 'Lock', network: 'Outside call', sending: 'Sending to the browser', waiting: 'Another thread', running: 'Running' };
/** One stuck thread or long task: what, for how long, waiting on what, where, and its stack on demand. */
function stuckRow(x) {
  var cause = CAUSES[x.cause] || 'Running';
  var expected = x.kind === 'expected';
  return '<tr><td><b translate="no">' + esc(x.thread) + '</b>' + (expected ? ' <span class="chip expected">Expected</span>' : '') + (x.uri ? '<div class="hint mono" translate="no">' + esc(x.uri) + '</div>' : '') + '</td>' +
    '<td class="right">' + dur(x.seconds) + '</td>' +
    '<td><span class="chip cause ' + esc(x.cause || 'running') + '">' + esc(cause) + '</span>' + (x.detail && !expected ? '<div class="hint"><span>held by</span> <span translate="no">' + esc(x.detail) + '</span></div>' : '') +
    (expected && x.detail ? '<div class="hint mono" translate="no">' + esc(x.detail) + '</div>' : '') + '</td>' +
    '<td>' + (x.where ? '<span class="mono" translate="no">' + esc(x.where) + '</span>' : '<span class="muted">-</span>') +
    ((x.stack || []).length ? '<details class="tstack"><summary>Stack</summary><pre translate="no">' + esc(x.stack.join('\n')) + '</pre></details>' : '') + '</td></tr>';
}
function stuckTable(list) {
  return '<div class="scrollx"><table class="threads"><thead><tr><th>Thread</th><th class="right">For</th><th>Waiting on</th><th>Where</th></tr></thead><tbody>' +
    list.map(stuckRow).join('') + '</tbody></table></div>';
}
/** The threads section: stuck requests (alerted on), the busiest lock, and long EBX tasks (for information). */
function threadsBody(t) {
  var stuck = t.stuck || [], reqs = t.longRequests || [], longs = t.longTasks || [], out = '';
  if (stuck.length) out += '<div class="mlhead"><b>Stuck requests</b></div>' + stuckTable(stuck);
  if (t.busiestLockWaiters >= 2) out += '<div class="hint" style="margin-top:8px">' + ic('lock', 'sm') + ' <span>' + esc(t.busiestLockWaiters + ' threads wait for a lock held by ') + '</span><b translate="no">' + esc(t.busiestLockOwner || '?') + '</b></div>';
  if (reqs.length) out += '<div class="mlhead" style="margin-top:14px"><b>Long requests</b><span class="hint">for information, not alerted on</span></div>' + stuckTable(reqs);
  if (longs.length) out += '<div class="mlhead" style="margin-top:14px"><b>Long EBX tasks</b><span class="hint">for information, not alerted on</span></div>' + stuckTable(longs);
  return out + '<div class="hint" style="margin-top:8px"><span>Looked at once a minute; only reading the threads, nothing changes in EBX. Take a thread dump in Diagnostics for support.</span></div>';
}
/** One data source: its connections as a bar (active, idle, stale, idle in a transaction), the figures, and its daily peaks. */
function dataSourceBlock(d) {
  var p = d.pool, ss = d.sharedWith ? null : d.sessions, ok = ss && ss.status === 'OK';
  var chips = (d.repository ? '<span class="chip dsrepo">Repository</span>' : '') +
    (d.name === 'ebx.properties' ? '<span class="chip WARNING">No pool</span>' : '');
  var head = '<div class="dshead"><b translate="no">' + esc(d.name) + '</b>' + chips + '</div>';
  var bar = '';
  if (ok) {
    var fresh = Math.max(0, ss.idle - ss.stale), cap = Math.max(p && p.max ? p.max : 0, ss.active + ss.idle + ss.idleInTransaction, 1);
    var seg = function (n, cls, label) { return n > 0 ? '<i class="' + cls + '" style="width:' + (100 * n / cap).toFixed(2) + '%" title="' + esc(label) + '"></i>' : ''; };
    bar = '<div class="cbar">' + seg(ss.active, 'c-act', 'Active') + seg(fresh, 'c-idle', 'Idle') + seg(ss.stale, 'c-stale', 'Stale') +
      seg(ss.idleInTransaction, 'c-tx', 'Idle in transaction') + '</div>' +
      '<div class="clegend"><span><i class="c-act"></i>Active</span><span><i class="c-idle"></i>Idle</span><span><i class="c-stale"></i>Stale</span><span><i class="c-tx"></i>Idle in transaction</span></div>';
  } else if (p && p.max) {
    bar = '<div class="cbar">' + (p.active ? '<i class="c-act" style="width:' + Math.min(100, 100 * p.active / p.max).toFixed(2) + '%"></i>' : '') + '</div>';
  }
  var f = '';
  if (p) f += fact('layers', 'In use', p.active === null || p.active === undefined ? null : (p.max ? p.active + ' of ' + p.max : String(p.active))) + fact('box', 'Idle in the pool', p.idle);
  if (ok) {
    f += fact('pulse', 'Active', ss.active) + factHtml('clock', 'Idle', esc(ss.idle) + (ss.oldestIdleSeconds && ss.idle ? ' <span class="muted">·</span> <span class="muted">' + esc('oldest ' + dur(ss.oldestIdleSeconds)) + '</span>' : '')) +
      factHtml('timer', 'Stale', '<span class="' + (ss.stale >= 5 ? 'twarn' : '') + '">' + esc(ss.stale) + '</span>') +
      factHtml('lock', 'Idle in transaction', '<span class="' + (ss.idleInTransaction ? 'twarn' : '') + '">' + esc(ss.idleInTransaction) + '</span>' +
        (ss.oldestIdleInTransactionSeconds !== null && ss.oldestIdleInTransactionSeconds !== undefined && ss.idleInTransaction ? ' <span class="muted">·</span> <span class="muted">' + esc('oldest ' + dur(ss.oldestIdleInTransactionSeconds)) + '</span>' : '') +
        (ss.idleInTransactionHost && ss.idleInTransaction ? ' <span class="muted" translate="no">(' + esc(ss.idleInTransactionHost) + ')</span>' : ''));
    if (ss.databaseTotal !== null && ss.databaseTotal !== undefined) f += fact('db', 'Whole database', ss.databaseMax ? ss.databaseTotal + ' of ' + ss.databaseMax : String(ss.databaseTotal));
  }
  var days = (d.dailyPeaks || []), top = Math.max.apply(null, days.map(function (v) { return v || 0; }).concat([p && p.max ? p.max : 1]));
  var peaks = d.peakDays > 0 ? '<div class="peaks"><span class="k"' + tipAttr('Daily peak (7 days)') + '>Daily peak (7 days)</span><span class="pbars">' + days.map(function (v) {
    return '<i style="height:' + (v === null ? 0 : Math.max(4, 100 * v / top)).toFixed(0) + '%" title="' + (v === null ? '-' : esc(Math.round(v))) + '"></i>';
  }).join('') + '</span><span class="v" translate="no">' + esc(Math.round(Math.max.apply(null, days.map(function (v) { return v || 0; })))) + (p && p.max ? ' / ' + esc(p.max) : '') + '</span></div>' : '';
  var hosts = ok && ss.byHost && Object.keys(ss.byHost).length ? '<div class="hint"><span>Sessions per machine:</span> <span translate="no">' +
    Object.keys(ss.byHost).map(function (h) { return esc(h) + ' ' + esc(ss.byHost[h]); }).join(' · ') + '</span></div>' : '';
  var note = d.sharedWith ? '<div class="hint"><span>' + esc('Same database and user as ' + d.sharedWith + ': its sessions are counted there.') + '</span></div>'
    : !ss ? '<div class="hint"><span>Its database is not read: its address and user are not in the server\'s configuration.</span></div>'
    : !ok ? '<div class="hint twarn"><span>' + esc(ss.error || 'Not checked') + '</span></div>' : '';
  return '<div class="dsblock">' + head + bar + (f ? '<div class="facts" style="margin-top:8px">' + f + '</div>' : '') + peaks + hosts + note + '</div>';
}
/** The database connections per data source, and the threads waiting for one (both editions). */
function connectionsBody(c) {
  var out = (c.waiting > 0 ? '<div class="hint twarn" style="margin-bottom:8px">' + ic('warn', 'sm') + ' <span>' + esc(c.waiting + ' threads waiting for a connection') + '</span></div>' : '') +
    (c.poolsProblem ? '<div class="hint twarn" style="margin-bottom:8px"><span>' + esc(c.poolsProblem === 'slow'
      ? 'The connection pools gave no answer over JMX in time; they are read again in 15 minutes.'
      : 'An earlier read of the connection pools is still waiting for an answer.') + '</span></div>' : '') +
    '<div class="dslist">' + (c.dataSources || []).map(dataSourceBlock).join('') + '</div>';
  return out + '<div class="hint" style="margin-top:8px"><span>Looked at once a minute, in the database\'s own session list; statement text is never read.</span></div>';
}
// ---- hiding items of "What needs attention": for everyone (administrators) or for oneself, for a while or for good
var hides = { team: [], mine: [] }, hidesAt = 0, hideOpen = null, hideScope = 'env', hideWho = 'team', hiddenFoldOpen = false;
var RANK = { INFO: 0, WARNING: 1, ERROR: 2 };
/** What an item is, whatever its figures: its component and wording with the numbers left out (as the server keeps it). */
function adviceKey(a) { return (a.component || '') + '|' + String(a.reason || '').replace(/\d+([.,]\d+)?/g, '#'); }
function firstNumber(t) { var m = /\d+(?:\.\d+)?/.exec(String(t || '')); return m ? parseFloat(m[0]) : null; }
/** An item hidden at one level comes back early when its level goes up, or when its figure at least doubles (and grows by 3). */
function gotWorse(h, a) {
  if ((RANK[a.level] || 0) > (RANK[h.level] || 0)) return true;
  var v = firstNumber(a.reason);
  return h.value !== null && h.value !== undefined && v !== null && v >= 2 * h.value && v >= h.value + 3;
}
function hidesOf(id) {
  var now = Date.now(), out = [];
  [['team', hides.team], ['mine', hides.mine]].forEach(function (l) {
    (l[1] || []).forEach(function (h) {
      if ((h.instance === '*' || h.instance === id) && (h.until === null || h.until === undefined || h.until > now)) out.push({ h: h, who: l[0] });
    });
  });
  return out;
}
function hiddenBy(a, id) {
  var k = adviceKey(a), list = hidesOf(id);
  for (var i = 0; i < list.length; i++) { if (list[i].h.key === k && !gotWorse(list[i].h, a)) return list[i]; }
  return null;
}
function refreshHides(id) {
  hidesAt = Date.now();
  api('GET', 'api/v1/hidden-advice').then(function (r) {
    hides = { team: (r && r.team) || [], mine: (r && r.mine) || [] };
    if (state.selected === id) renderDetail(id, false);
  }).catch(function () { /* the items simply show */ });
}
function advRow(a, i) {
  var k = adviceKey(a), open = hideOpen === k;
  var panel = !open ? '' : '<div class="hidepanel"><span class="muted">Remind me in</span>' +
    [[1, '1 day'], [3, '3 days'], [7, '7 days'], [0, 'Never']].map(function (d) { return '<button class="secondary small" data-hide-days="' + d[0] + '" data-hide-i="' + i + '">' + esc(d[1]) + '</button>'; }).join('') +
    '<select data-hide-scope><option value="env"' + (hideScope === 'env' ? ' selected' : '') + '>This environment</option><option value="all"' + (hideScope === 'all' ? ' selected' : '') + '>All environments</option></select>' +
    (state.me.operator ? '<select data-hide-who><option value="team"' + (hideWho === 'team' ? ' selected' : '') + '>For everyone</option><option value="me"' + (hideWho === 'me' ? ' selected' : '') + '>Only for me</option></select>' : '') +
    '<button class="link" data-hide-cancel>Cancel</button><div class="hint">It comes back early if it gets worse.</div></div>';
  return '<div class="adv"><span class="ic ' + esc(a.level) + '">' + ic(a.level === 'INFO' ? 'info' : 'alert') + '</span><div class="advbody"><b>' + esc(a.reason) + '</b>' +
    (a.fix ? '<div class="fix">' + ic('check', 'sm') + ' ' + esc(a.fix) + '</div>' : '') + panel + '</div>' +
    (open ? '' : '<button class="link hidebtn" data-hide-adv="' + i + '" title="Hide">' + ic('eyeoff', 'sm') + '<span>Hide</span></button>') + '</div>';
}
/** What needs attention: the items not hidden, then the hidden ones in a fold, each with who hid it and until when. */
function attentionBody(s, adv) {
  var shown = [], idx = [];
  adv.forEach(function (a, i) { if (!hiddenBy(a, s.id)) { shown.push(a); idx.push(i); } });
  var list = hidesOf(s.id);
  var body = shown.length ? shown.map(function (a, j) { return advRow(a, idx[j]); }).join('')
    : '<div class="allgood">' + ic('check') + ' ' + (adv.length ? 'Nothing else needs attention.' : 'Nothing to fix. Everything on this environment looks as expected.') + '</div>';
  if (!list.length) return body;
  var present = {};
  adv.forEach(function (a) { present[adviceKey(a)] = a; });
  return body + '<details class="hiddenadv"' + (hiddenFoldOpen ? ' open' : '') + '><summary>' + esc('Hidden (' + list.length + ')') + '</summary>' + list.map(function (x) {
    var h = x.h, a = present[h.key], back = a && gotWorse(h, a);
    var can = x.who === 'mine' || state.me.operator;
    return '<div class="hrow"><div><span>' + esc(a ? a.reason : h.text) + '</span><div class="hint">' +
      (h.until ? '<span>until</span> <span translate="no">' + esc(new Date(h.until).toLocaleDateString(document.documentElement.lang || undefined)) + '</span>' : '<span>never reminded</span>') +
      (h.instance === '*' ? '<span> · </span><span>all environments</span>' : '') +
      (x.who === 'mine' ? '<span> · </span><span>only for you</span>' : '<span> · </span><span>' + esc('by ' + h.by) + '</span>') +
      (back ? '<span> · </span><span class="twarn">shown again: it got worse</span>' : '') + '</div></div>' +
      (can ? '<button class="link" data-show-key="' + esc(h.key) + '" data-show-inst="' + esc(h.instance) + '" data-show-who="' + x.who + '">Show again</button>' : '') + '</div>';
  }).join('') + '</details>';
}
function wireHides(s) {
  var box = $('detail'), adv = s.advice || [];
  box.querySelectorAll('[data-hide-adv]').forEach(function (b) {
    b.onclick = function () { hideOpen = adviceKey(adv[Number(b.dataset.hideAdv)]); renderDetail(s.id, false); };
  });
  box.querySelectorAll('[data-hide-cancel]').forEach(function (b) { b.onclick = function () { hideOpen = null; renderDetail(s.id, false); }; });
  box.querySelectorAll('[data-hide-scope]').forEach(function (x) { x.onchange = function () { hideScope = x.value; }; });
  box.querySelectorAll('[data-hide-who]').forEach(function (x) { x.onchange = function () { hideWho = x.value; }; });
  box.querySelectorAll('[data-hide-days]').forEach(function (b) {
    b.onclick = function () {
      var a = adv[Number(b.dataset.hideI)];
      var team = state.me.operator && hideWho === 'team';
      api('POST', team ? 'api/v1/admin/hidden-advice' : 'api/v1/me/hidden-advice', { key: adviceKey(a), instance: hideScope === 'all' ? '*' : s.id,
        text: a.reason, level: a.level, value: firstNumber(a.reason), days: Number(b.dataset.hideDays) }).then(function () {
        hideOpen = null;
        refreshHides(s.id);
      }).catch(function (e) { toast(e.message, true); });
    };
  });
  box.querySelectorAll('[data-show-key]').forEach(function (b) {
    b.onclick = function () {
      var q = '?key=' + encodeURIComponent(b.dataset.showKey) + '&instance=' + encodeURIComponent(b.dataset.showInst);
      api('DELETE', (b.dataset.showWho === 'team' ? 'api/v1/admin/hidden-advice' : 'api/v1/me/hidden-advice') + q).then(function () { refreshHides(s.id); })
        .catch(function (e) { toast(e.message, true); });
    };
  });
  var fold = box.querySelector('details.hiddenadv');
  if (fold) fold.ontoggle = function () { hiddenFoldOpen = fold.open; };
}
/** Business data health (Full edition): the table of checked data, and a live trend of the record count of each table. */
function dataHealth(s) {
  // the table's name for everyone; where it lives (dataspace, dataset, path) for administrators
  var where = function (c) { return state.me.admin ? '<div class="hint" translate="no">' + esc(c.dataspace) + ' / ' + esc(c.dataset) + ' · ' + esc(c.table) + '</div>' : ''; };
  var rowsHtml = (s.checks || []).map(function (c) {
    return '<tr><td><b translate="no">' + esc(c.label || c.table) + '</b>' + where(c) + '</td>' +
      '<td>' + statusChip(c.status === 'OK' ? 'OK' : c.status, s, 'data:' + c.subject) + (c.error ? '<div class="hint">' + esc(c.error) + '</div>' : '') + '</td>' +
      '<td class="right">' + num(c.rows) + '</td><td>' + (c.ageSeconds === null ? '-' : dur(c.ageSeconds) + (c.ageApproximate ? ' (est.)' : '')) + (c.freshnessLimitSeconds ? ' <span class="muted">/ ' + dur(c.freshnessLimitSeconds) + '</span>' : '') + '</td>' +
      '<td class="right">' + (c.baseline ? num(Math.round(c.baseline)) : '-') + '</td><td>' + changeBar(c.rows, c.baseline) + '</td></tr>';
  }).join('');
  // the record count of each table over time: drawn once, then painted by charts.js, so a refresh does not redraw the panel
  var dataCharts = (s.checks || []).filter(function (c) { return c.subject; }).map(function (c, n) {
    var name = c.label || c.table;
    return '<div class="chart dchart" data-dsub="' + esc(c.subject) + '" data-title="' + esc(name) + '"><div class="t"><span translate="no">' + esc(name) + '</span>' +
      '<span class="tv"><b id="dv-' + n + '">-</b></span></div><svg data-dsub="' + esc(c.subject) + '" data-dn="' + n + '"></svg></div>';
  }).join('');
  var dataRanges = dataCharts ? '<div class="charttools">' + RANGES.map(function (r) { return '<button data-range="' + r[0] + '" class="' + (state.range === r[0] ? 'on' : '') + '">' + r[1] + '</button>'; }).join('') + '</div>' : '';
  var body = s.dataNote ? '<div class="muted">' + esc(s.dataNote) + '</div>' : rowsHtml ? '<div class="scrollx"><table><thead><tr><th>Data</th><th>Status</th><th class="right">Records</th><th>Last change / limit</th><th class="right">24 h average</th><th>Change</th></tr></thead><tbody>' + rowsHtml + '</tbody></table></div>' +
    (dataCharts ? '<div class="hint dtrend"><span>Records over time.</span> <span>Click a chart to enlarge it.</span></div><div class="charts">' + dataCharts + '</div>' : '')
    : '<div class="muted">No data chosen yet. <a href="#config" data-goto="data">Choose data</a>.</div>';
  return { body: body, tools: dataRanges };
}

/** A check's time: 0.42 ms under 1 ms, 37 ms below 1 s, then 1.2 s. */
function timingText(ms) {
  if (ms >= 1000) return (ms / 1000).toFixed(1) + ' s';
  return (ms < 1 ? ms.toFixed(2) : String(Math.round(ms))) + ' ms';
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
  if (Date.now() - hidesAt > 60000) refreshHides(s.id);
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
    ring(ramUsedPct, 'Machine RAM ' + gb(p.machineRamMb), p.machineFreeRamMb ? gb(p.machineFreeRamMb) + ' free' + (p.systemLoad ? ' · load ' + p.systemLoad.toFixed(2) : '') : 'not available', 'Machine RAM') +
    forecastLine(s.heapForecast));
  sec('activity', 4, 'pulse', 'Activity', '<div class="facts">' +
    fact('cpu', 'JVM CPU', pct(j.cpuPercent)) + fact('refresh', 'GC time (last interval)', pct(j.gcTimePercent)) + fact('flow', 'Threads', j.threads) +
    deadlockFact(j, s.threads) + threadFacts(s.threads) + fact('server', srvName(s) + ' threads busy', j.tomcatBusyThreads !== null && j.tomcatBusyThreads !== undefined ? j.tomcatBusyThreads + (j.tomcatMaxThreads ? ' of ' + j.tomcatMaxThreads : '') : null) +
    fact('globe', 'Requests (last interval)', t.enabled ? t.requests : null) + fact('warn', 'HTTP 5xx / 4xx', t.enabled ? t.errors5xx + ' / ' + t.errors4xx : null) +
    fact('file', 'Log errors (last interval)', s.logs && s.logs.enabled ? s.logs.errors : null) + '</div>');
  if (threadsWorthShowing(s.threads)) sec('threads', 12, 'flow', 'Stuck threads and long tasks', threadsBody(s.threads));
  sec('attention', 12, 'alert', 'What needs attention', attentionBody(s, adv));
  // "What needs attention" cannot be hidden: hiding the list of problems would defeat the dashboard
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
    var dh = dataHealth(s);
    sec('data', 12, 'shield', 'Business data health', dh.body, dh.tools);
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
  if (s.connections && (s.connections.dataSources || []).length) sec('connections', 6, 'db', 'Database connections', connectionsBody(s.connections));
  if (s.reclaim) sec('dbspace', 6, 'layers', 'Database space', reclaimBody(s.reclaim));
  // microseconds when the service sends them, so a check under 1 ms reads 0.42 ms instead of 0 ms
  var micros = s.timingsMicros || {}, timings = {};
  Object.keys(s.timings || {}).forEach(function (k) { timings[k] = micros[k] !== undefined ? micros[k] / 1000 : s.timings[k]; });
  var slowMs = (state.fleet && state.fleet.slowCheckMs) || 10000;
  var maxMs = Math.max.apply(null, Object.keys(timings).map(function (k) { return timings[k]; }).concat([1]));
  sec('timings', 4, 'timer', 'How long each check took', '<div class="timings">' + Object.keys(timings).map(function (k) {
    var ms = timings[k], slow = ms > slowMs;
    return '<span class="k"' + tipAttr(k) + '>' + (slow ? ic('warn', 'sm') + ' ' : '') + esc(k) + '</span><span class="bar' + (slow ? ' slow' : '') + '"><i style="width:' + Math.max(2, 100 * ms / maxMs).toFixed(1) + '%"></i></span><span class="v' + (slow ? ' slow' : '') + '">' + timingText(ms) + '</span>';
  }).join('') + '</div><div class="hint" style="margin-top:8px">Every call has a time limit, so EBX is never kept busy. Anything slower than ' + Math.round(slowMs / 1000) + ' s raises a warning.</div>');

  if (state.me.operator) sec('diag', 12, 'cpu', 'Diagnostics', diagBody(s));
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
  if (state.me.operator) wireDiag(s);
  wireHides(s);
  $('closeDetail').onclick = function () { state.selected = null; renderEnvs(state.fleet.instances); renderDetail(null); };
  box.querySelectorAll('.charttools [data-range]').forEach(function (b) { b.onclick = function () { state.range = Number(b.dataset.range); renderDetail(s.id, false); }; });
  box.querySelectorAll('.chart').forEach(function (c) {
    c.onclick = function (e) {
      if (e.target.closest('.grip') || e.target.closest('.rsz')) return;
      if (c.dataset.dsub) openModal(s.id, 'table_rows', c.dataset.title, '', c.dataset.dsub, true);
      else openModal(s.id, c.dataset.metric, c.dataset.title, c.dataset.unit);
    };
  });
  box.querySelectorAll('[data-goto]').forEach(function (a) { a.onclick = function () { state.cfgPane = a.dataset.goto; }; });
  loadCharts(s.id, fresh || scroll);
  loadDataCharts(s.id);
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
    foot.textContent = '— ' + (r.source || '') + (r.model ? ' · ' + r.model : '') + (r.answeredBy === 'backup' ? ' (backup)' : '');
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
