/* The Threads tile of the Diagnostics tab (administrators): the figures of the last check, and the stuck-thread
 * analysis run on demand in the background (three looks at every thread, five seconds apart). It only reads the
 * threads: Java offers no safe way to stop one from outside, so none is offered. Started and polled by diagnostics.js. */
import { ago, esc, ic, meter, num, time } from './core.js';
import { CAUSES, srvName, threadsBody } from './detail.js';
import { hbars, legend, stackbar } from './minicharts.js';
import { nBadge, nTile } from './uikit.js';

/** About how long an analysis takes, for its progress bar. */
var ANALYSIS_SECONDS = 11;
var STATE_COLORS = [['RUNNABLE', 'Running', '#2E7D4F'], ['BLOCKED', 'Blocked', '#A83A50'], ['WAITING', 'Waiting', '#2F5DA8'], ['TIMED_WAITING', 'Timed waiting', '#7FA7D9']];

/** One figure of the strip: a badge, the figure large, its label under it. tone: warn or crit when it needs a look. */
function thKpi(icon, color, label, value, tone) {
  return '<div class="dxkpi' + (tone ? ' ' + tone : '') + '">' + nBadge(icon, color, true) + '<b class="v">' + value + '</b><span class="k">' + esc(label) + '</span></div>';
}
/** The figures of the last check (once a minute), free to show: no call to EBX. */
function thStrip(s) {
  var j = s.jvm || {}, t = s.threads || {}, n = (t.stuck || []).length, dead = j.deadlocked || 0;
  var busy = j.tomcatBusyThreads !== null && j.tomcatBusyThreads !== undefined ? num(j.tomcatBusyThreads) + (j.tomcatMaxThreads ? '<small> / ' + num(j.tomcatMaxThreads) + '</small>' : '') : '-';
  return '<div class="dxkpis">' + thKpi('flow', 'blue', 'Threads', num(j.threads)) +
    thKpi('timer', n ? 'rose' : 'green', 'Stuck threads', t.checked ? num(n) : '-', n >= 10 ? 'crit' : n ? 'warn' : '') +
    thKpi('lock', t.blocked ? 'amber' : 'green', 'Blocked threads', t.checked ? num(t.blocked) : '-', t.blocked ? 'warn' : '') +
    thKpi('alert', dead ? 'rose' : 'green', 'Deadlocked threads', num(dead), dead ? 'crit' : '') +
    thKpi('server', 'indigo', srvName(s) + ' threads busy', busy) + '</div>';
}
/** A thread that did not move: what it is, what it waits for (and who holds it), where, and its stack on demand. */
function heldRow(h) {
  var kind = h.kind === 'request' ? '<span class="chip dxkind">Request</span>' : h.kind === 'ebx' ? '<span class="chip dxkind">EBX</span>' : '';
  return '<tr><td><b translate="no">' + esc(h.thread) + '</b> ' + kind + '</td>' +
    '<td><span class="chip cause ' + esc(h.cause) + '">' + esc(CAUSES[h.cause] || 'Running') + '</span>' +
    (h.detail ? '<div class="hint"><span>held by</span> <span translate="no">' + esc(h.detail) + '</span></div>' : '') + '</td>' +
    '<td>' + (h.where ? '<span class="mono" translate="no">' + esc(h.where) + '</span>' : '<span class="muted">-</span>') +
    ((h.stack || []).length ? '<details class="tstack"><summary>Stack</summary><pre translate="no">' + esc(h.stack.join('\n')) + '</pre></details>' : '') + '</td>' +
    '<td class="right">' + (h.cpuPercent === null || h.cpuPercent === undefined ? '-' : esc(h.cpuPercent) + ' %') + '</td></tr>';
}
function heldTable(list) {
  return '<div class="scrollx"><table class="threads"><thead><tr><th>Thread</th><th>Waiting on</th><th>Where</th><th class="right">Processor</th></tr></thead><tbody>' +
    list.map(heldRow).join('') + '</tbody></table></div>';
}
/** A block of the result: a small heading with its count, then its content. */
function thBlock(icon, color, title, count, body) {
  return '<div class="dxblock"><div class="dxbh">' + nBadge(icon, color, true) + '<b>' + esc(title) + '</b>' +
    (count !== null ? '<span class="chip dxcount">' + num(count) + '</span>' : '') + '</div>' + body + '</div>';
}
/** The analysis: thread states, what did not move, crowded locks, the busiest threads. */
function thResult(r, job) {
  var states = STATE_COLORS.map(function (c) { return [c[1], (r.states || {})[c[0]] || 0, c[2]]; });
  var held = r.unchanged || [], locks = r.locks || [], busy = r.busiest || [];
  var out = '<div class="hint dxwhen"><span>Analysed</span> <span title="' + esc(time(job.endedAt)) + '">' + esc(ago(job.endedAt)) + '</span>' +
    (job.by ? ' <span>by</span> <b translate="no">' + esc(job.by) + '</b>' : '') + '<span> · </span><span>' + esc(r.seconds + ' s, ' + r.looks + ' looks') + '</span></div>' +
    '<div class="dxstates">' + stackbar(states) + legend(states) + '</div>';
  out += thBlock('warn', held.length ? 'rose' : 'green', 'Did not move', held.length, held.length ? heldTable(held)
    : '<div class="allgood">' + ic('check', 'sm') + '<span>No thread stayed on the same wait during the analysis.</span></div>');
  if (locks.length) {
    out += thBlock('lock', 'amber', 'Crowded locks', locks.length, locks.map(function (p) {
      return '<div class="dxlock"><span>' + esc(p.waiters + ' threads wait for a lock held by') + '</span> <b translate="no">' + esc(p.holder || '?') + '</b>' +
        '<div class="hint mono" translate="no">' + esc(p.lock) + ' · ' + esc((p.threads || []).join(', ')) + '</div></div>';
    }).join(''));
  }
  out += thBlock('cpu', 'orange', 'Busiest threads', r.cpuMeasured ? busy.length : null, !r.cpuMeasured ? '<div class="hint">This Java does not give the processor time of each thread.</div>'
    : busy.length ? hbars(busy.map(function (b) {
      return { label: b.thread, value: b.cpuPercent, color: 'var(--nb-orange)', note: b.where || b.state, text: esc(b.cpuPercent) + ' %' };
    }), 100) + '<div class="hint">Share of one processor over the analysis.</div>'
      : '<div class="hint">No thread used more than 5 % of a processor.</div>');
  return out;
}
/** Before any analysis (or while one runs): what the check of each minute saw. */
function thLastCheck(t) {
  if (!t || !t.checked) return '';
  var any = (t.stuck || []).length || (t.longRequests || []).length || (t.longTasks || []).length || t.busiestLockWaiters >= 2;
  return thBlock('clock', 'blue', 'Last check', null, any ? threadsBody(t)
    : '<div class="allgood">' + ic('check', 'sm') + '<span>Nothing stuck at the last check.</span></div>');
}
/** The analysis bar: its button, what it does, and its progress or error. */
function thAnalysis(job, busy) {
  var running = job && job.state === 'running';
  var bar = '<div class="dxrun"><button type="button" data-diag="analyse"' + (busy ? ' disabled title="Another diagnostic action is running. Wait until it is done."' : '') + '>' + ic('search', 'sm') +
    '<span>' + (job && job.state === 'ready' ? 'Analyse again' : 'Analyse stuck threads') + '</span></button>' +
    '<span class="hint">Three looks at every thread, five seconds apart. Runs in the background; nothing changes in EBX.</span></div>';
  if (running) {
    var secs = Math.max(0, (Date.now() - Date.parse(job.startedAt)) / 1000);
    bar += '<div class="dxprogress">' + meter(Math.min(95, 100 * secs / ANALYSIS_SECONDS), 101, 101) + '<span>Looking at the threads...</span></div>';
  } else if (job && job.state === 'failed') {
    bar += '<div class="diagmsg pathbad">' + esc(job.error) + '</div>';
  }
  return bar;
}
/** The Threads tile. job: the last stuck-thread analysis (or null); busy: another diagnostic is running. */
export function threadsTile(s, job, busy, jmxOn) {
  var body = !jmxOn ? '<div class="hint">Turn on memory and threads monitoring (JMX) for this environment to use the diagnostics.</div>'
    : thStrip(s) + thAnalysis(job, busy) + (job && job.state === 'ready' && job.result ? thResult(job.result, job) : thLastCheck(s.threads));
  return nTile('dxthreads', 12, 'flow', 'blue', 'Threads', 'Which threads are taking too long or stuck, and what they wait for.', body);
}
