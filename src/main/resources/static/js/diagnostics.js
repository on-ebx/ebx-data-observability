/* The Diagnostics tab of an environment (administrators): the Threads tile (diagthreads.js), the tools on the EBX JVM
 * with their recent results, and the log zips (diaglogs.js). What can take more than a moment runs in the background
 * on the service and is polled, so the screen never waits. This service's own memory, disk and log files are in the
 * status bar (svcbar.js). */
import { $, ago, api, dur, esc, ic, meter, nm, state, time, toast } from './core.js';
import { renderDetail } from './detail.js';
import { size } from './server.js';
import { nBadge, nTile } from './uikit.js';
import { threadsTile } from './diagthreads.js';
import { histTile } from './diaghist.js';
import { diagUrl, logsTile, wireLogs } from './diaglogs.js';

var diag = {}; // environment id -> { rec, msg, err, busy, jobs, mine, timer, jTimer, jobsAt }
function diagState(id) { return diag[id] || (diag[id] = { rec: null, msg: '', busy: '', jobs: [], mine: {} }); }
/** The background tools: icon, colour and name (the cards and Recent results). */
var DX_TOOLS = { 'thread-dumps': ['file', 'indigo', 'Thread dumps'], 'class-histogram': ['layers', 'violet', 'Class histogram'],
  gc: ['refresh', 'teal', 'Garbage collection'], 'support-bundle': ['box', 'green', 'Support bundle'] };
/** The actions that take long enough to be cancelled and left running (thread dumps: 40 s, support bundle: about a minute). */
var LONG = { 'support-bundle': true, 'thread-dumps': true };
var BUSY_TITLE = 'Another diagnostic action is running. Wait until it is done.';
var JMX_OFF = 'Turn on memory and threads monitoring (JMX) for this environment to use the diagnostics.';

function jmxOn(s) { var j = s.jvm || {}; return !!j.status && j.status !== 'OFF'; }
function lastJob(d, kind) { return (d.jobs || []).filter(function (j) { return j.kind === kind; })[0] || null; }
function anyRunning(d) { return (d.jobs || []).some(function (j) { return j.state === 'running'; }); }

/** The tiles of the Diagnostics tab, in their default order. */
export function diagSections(s) {
  var d = diagState(s.id), busy = !!d.busy || anyRunning(d), on = jmxOn(s);
  // full-width tiles, each as tall as its content: no tile is stretched to fill a column, so no empty space
  var hist = lastJob(d, 'class-histogram'), tiles = [threadsTile(s, lastJob(d, 'thread-analysis'), busy, on), toolsTile(s, d, busy, on)];
  if (on && hist && hist.state === 'ready' && hist.result) tiles.push(histTile(hist));
  return tiles.concat([logsTile(s)]);
}

// ------------------------------------------------------------------ the tools tile
/** One tool as a card: badge and name, one line of what it does (the details behind the i), then its button or progress. */
function toolRow(icon, color, title, hint, more, actions) {
  return '<div class="dxtool nb-' + color + '"><div class="dxhead">' + nBadge(icon, color, true) + '<b>' + esc(title) + '</b>' +
    '<span class="dxmore" tabindex="0" title="' + esc(more) + '">' + ic('info', 'sm') + '</span></div><div class="hint">' + esc(hint) + '</div>' +
    '<div class="dact">' + actions + '</div></div>';
}
/** While a tool runs, its card says so: a spinner, the step reached (dump 2 of 3) and the time it has taken. */
function runningHtml(j) {
  var secs = Math.max(0, Math.round((Date.now() - Date.parse(j.startedAt)) / 1000));
  return '<span class="dxbusy"><span class="spin sm"></span><span>Running</span>' +
    (j.steps ? ' <span>' + esc('Step ' + Math.min(j.steps, (j.step || 0) + 1) + ' of ' + j.steps) + '</span>' : '') +
    ' <span class="muted" translate="no">' + esc(dur(secs)) + '</span></span>';
}
/** The button of a tool, or its progress while it runs; disabled with the reason while another action runs. */
function toolButton(d, kind, action, cls, icon, label, busy) {
  var j = lastJob(d, kind);
  if (j && j.state === 'running' && LONG[kind]) {
    // the long ones can be stopped, and need no watching: the result waits under Recent results
    return runningHtml(j) + '<button class="secondary small" type="button" data-jobcancel="' + esc(j.id) + '">' + ic('x', 'sm') + 'Cancel</button>' +
      '<div class="hint dxleave">You can leave this page and come back: the download waits under Recent results, and you are told when it is ready.</div>';
  }
  if (j && j.state === 'running') return runningHtml(j);
  return '<button class="' + cls + ' small" type="button" data-diag="' + action + '"' + (busy ? ' disabled title="' + BUSY_TITLE + '"' : '') + '>' + ic(icon, 'sm') + label + '</button>';
}
/** The flight recording: start (with its length), its progress, or download. */
function recHtml(d, busy) {
  var rec = d.rec || { state: 'none' }, dis = busy ? ' disabled title="' + BUSY_TITLE + '"' : '';
  if (rec.state === 'running') {
    var p = rec.seconds ? 100 * (rec.seconds - (rec.secondsLeft || 0)) / rec.seconds : 0;
    return '<span class="diagrec">' + meter(p, 101, 101) + '<b translate="no">' + dur(rec.secondsLeft) + '</b> <span>left</span></span>' +
      '<button class="secondary small" type="button" data-diag="cancel"' + dis + '>' + ic('trash', 'sm') + 'Discard</button>';
  }
  if (rec.state === 'ready') {
    return '<button class="small" type="button" data-diag="download"' + dis + '>' + ic('download', 'sm') + (rec.sizeBytes ? 'Download recording (.jfr, ' + Math.max(1, Math.round(rec.sizeBytes / 1048576)) + ' MB)' : 'Download recording (.jfr)') + '</button>' +
      '<button class="secondary small" type="button" data-diag="cancel"' + dis + '>' + ic('trash', 'sm') + 'Discard</button>';
  }
  var secs = d.secs || 120;
  return '<select id="diagSecs">' + [[60, '1 minute'], [120, '2 minutes'], [300, '5 minutes'], [600, '10 minutes']].map(function (o) {
    return '<option value="' + o[0] + '"' + (o[0] === secs ? ' selected' : '') + '>' + o[1] + '</option>'; }).join('') + '</select>' +
    '<button class="secondary small" type="button" data-diag="record"' + dis + '>' + ic('play', 'sm') + 'Start recording</button>';
}
/** A result of the last hour: running, failed, a file to download, or the garbage collection's figures. */
function resultRow(id, j) {
  var t = DX_TOOLS[j.kind], st, r = j.result || {};
  if (j.state === 'running') st = runningHtml(j);
  else if (j.state === 'failed') st = '<span class="pathbad">' + esc(j.error) + '</span>';
  else if (j.state === 'cancelled') st = '<span class="muted">Cancelled</span>';
  else if (j.file) {
    st = '<a class="btn small" href="' + esc(diagUrl(id, 'jobs/' + encodeURIComponent(j.id) + '/download')) + '" download="' + esc(j.file) + '">' + ic('download', 'sm') +
      '<span>Download</span> <span translate="no">(' + esc(size(j.sizeBytes)) + ')</span></a>';
  } else st = '<span>' + esc('Heap ' + r.beforeMb + ' MB before, ' + r.afterMb + ' MB after: ' + r.freedMb + ' MB freed in ' + r.tookMs + ' ms.') + '</span>';
  return '<div class="dxres">' + nBadge(t[0], t[1], true) + '<div class="dxtext"><b>' + esc(t[2]) + '</b> <span class="hint"><span title="' + esc(time(j.startedAt)) + '">' +
    esc(ago(j.startedAt)) + '</span> <span>by</span> <span translate="no">' + esc(j.by) + '</span></span><div class="dact">' + st + '</div></div></div>';
}
function toolCards(d, busy) {
  return '<div class="dxtools">' +
    toolRow('box', 'green', 'Support bundle', 'Typically what support asks for, in one zip.',
      'Three thread dumps 20 seconds apart, the last thread analysis, the figures of the last check and the critical logs of yesterday and today. About a minute.',
      toolButton(d, 'support-bundle', 'bundle', 'secondary', 'download', 'Create bundle', busy)) +
    toolRow('file', 'indigo', 'Thread dumps', 'Three dumps, 20 seconds apart, in one zip.',
      'Every thread and what it waits for, like jstack, three times 20 seconds apart: a thread on the same lines in all three is stuck. Safe at any time.',
      toolButton(d, 'thread-dumps', 'threads', 'secondary', 'download', 'Take thread dumps', busy)) +
    toolRow('layers', 'violet', 'Class histogram', 'Which classes fill the memory, and what grew.',
      'Which classes fill the memory. Runs a full garbage collection first: EBX pauses briefly.',
      toolButton(d, 'class-histogram', 'histogram', 'secondary', 'layers', 'Take histogram', busy)) +
    toolRow('zap', 'orange', 'Flight recording (JFR)', 'What EBX spends its time and memory on.',
      'What EBX spends its time and memory on, with low overhead. Open it in JDK Mission Control.', recHtml(d, busy)) +
    toolRow('refresh', 'teal', 'Garbage collection', 'Frees unused memory now; EBX pauses.',
      'Asks Java to free unused memory now. EBX pauses while it runs, and it rarely helps: Java does this by itself.',
      toolButton(d, 'gc', 'gc', 'danger', 'refresh', 'Run collection', busy)) + '</div>';
}
function toolsTile(s, d, busy, on) {
  if (!on) return nTile('dxtools', 12, 'gear', 'indigo', 'Tools', '', '<div class="hint">' + JMX_OFF + '</div>');
  var done = (d.jobs || []).filter(function (j) { return DX_TOOLS[j.kind] && j.state !== 'running'; });
  var msg = d.busy ? '<div class="hint diagmsg">' + esc(d.busy) + '</div>' : d.msg ? '<div class="diagmsg ' + (d.err ? 'pathbad' : 'pathok') + '">' + esc(d.msg) + '</div>' : '';
  var body = toolCards(d, busy) + msg +
    (done.length ? '<div class="dxresults"><div class="dxbh"><b>Recent results</b><span class="hint">Kept one hour.</span></div><div class="dxreslist">' +
      done.map(function (j) { return resultRow(s.id, j); }).join('') + '</div></div>' : '') +
    '<div class="hint dxfoot">Administrators only. Each action is recorded in Events.</div>';
  return nTile('dxtools', 12, 'gear', 'indigo', 'Tools', 'Run on the EBX Java process, in the background.', body);
}

// ------------------------------------------------------------------ background actions, polled while one runs
function diagRefresh(id) { if (state.selected === id && state.detailTab === 'diag') renderDetail(id, false); }
function fileDownload(url, name) {
  var a = document.createElement('a');
  a.href = url; a.download = name;
  document.body.appendChild(a); a.click();
  setTimeout(function () { a.remove(); }, 1000);
}
function jobsPoll(id) {
  var d = diagState(id);
  clearTimeout(d.jTimer);
  d.jobsAt = Date.now();
  return api('GET', diagUrl(id, 'jobs')).then(function (jobs) {
    d.jobs = jobs || [];
    // a file asked for on this page is downloaded as soon as it is ready (it stays in Recent results for an hour)
    var here = state.selected === id && state.detailTab === 'diag', mineRunning = false;
    d.jobs.forEach(function (j) {
      if (!d.mine[j.id]) return;
      if (j.state === 'running') { mineRunning = true; return; }
      delete d.mine[j.id];
      if (j.state !== 'ready' || !j.file) return;
      if (here) fileDownload(diagUrl(id, 'jobs/' + encodeURIComponent(j.id) + '/download'), j.file);
      else toast(DX_TOOLS[j.kind][2] + ' of ' + nm(id) + ' is ready: download it from Diagnostics, under Recent results.');
    });
    diagRefresh(id);
    // while the page shows it, or while an action started here runs (the person may have gone elsewhere)
    if (anyRunning(d) && (state.selected === id || mineRunning)) d.jTimer = setTimeout(function () { jobsPoll(id); }, here ? 1500 : 5000);
  }).catch(function () { });
}
function startJob(id, kind) {
  var d = diagState(id);
  d.msg = ''; d.err = false;
  return api('POST', diagUrl(id, 'jobs?kind=' + kind)).then(function (j) {
    d.mine[j.id] = true;
    d.jobs = [j].concat((d.jobs || []).filter(function (x) { return x.kind !== kind; }));
    diagRefresh(id);
    return jobsPoll(id);
  }).catch(function (e) { d.msg = e.message; d.err = true; diagRefresh(id); });
}
// the flight recording keeps its own calls: it runs on the EBX JVM for minutes, and its file is streamed from there
function recDownload(url, fallbackName) {
  return fetch(url, { method: 'GET', credentials: 'same-origin' }).then(function (r) {
    if (!r.ok) return r.text().then(function (t) { var m; try { m = JSON.parse(t).error; } catch (e) { m = null; } throw new Error(m || ('HTTP ' + r.status)); });
    var cd = r.headers.get('content-disposition') || '', m = /filename="?([^";]+)"?/.exec(cd);
    return r.blob().then(function (b) {
      var u = URL.createObjectURL(b);
      fileDownload(u, m ? m[1] : fallbackName);
      setTimeout(function () { URL.revokeObjectURL(u); }, 1000);
      return b.size;
    });
  });
}
function recPoll(id) {
  var d = diagState(id);
  clearTimeout(d.timer);
  api('GET', diagUrl(id, 'recording')).then(function (rec) {
    // told even on another tab or environment: the recording is kept an hour on EBX, then discarded
    if (d.rec && d.rec.state === 'running' && rec.state === 'ready') toast('Flight recording of ' + nm(id) + ' ready to download.');
    d.rec = rec;
    diagRefresh(id);
    if (rec.state === 'running') d.timer = setTimeout(function () { recPoll(id); }, Math.min(5000, Math.max(1000, (rec.secondsLeft || 1) * 1000)));
  }).catch(function () { });
}
function recAction(id, a) {
  var d = diagState(id);
  function run(label, p) {
    d.busy = label; d.msg = ''; d.err = false; diagRefresh(id);
    return p.then(function (msg) { d.busy = ''; d.msg = msg; d.err = false; diagRefresh(id); })
      .catch(function (e) { d.busy = ''; d.msg = e.message; d.err = true; diagRefresh(id); });
  }
  if (a === 'record') {
    var secs = Number(($('diagSecs') || {}).value || 120);
    run('Starting the recording...', api('POST', diagUrl(id, 'recording?seconds=' + secs)).then(function (rec) { d.rec = rec; recPoll(id); return 'Recording started.'; }));
  }
  if (a === 'download') run('Downloading the recording...', recDownload(diagUrl(id, 'recording/download'), id + '.jfr').then(function (n) {
    d.rec = { state: 'none' }; return 'Recording downloaded (' + Math.max(1, Math.round(n / 1048576)) + ' MB).';
  }));
  if (a === 'cancel' && confirm('Discard this recording?')) {
    run('Discarding...', api('DELETE', diagUrl(id, 'recording')).then(function () { d.rec = { state: 'none' }; return 'Recording discarded.'; }));
  }
}
/** Wires the tab after each drawing (plain assignments, so wiring again never doubles a handler). */
export function wireDiag(s) {
  wireLogs(s);
  var id = s.id, d = diagState(id), name = nm(id);
  // what runs or was made earlier, maybe by another administrator: looked at when the tab opens, then every 30 s at most
  if (!d.jobsAt || Date.now() - d.jobsAt > 30000) { jobsPoll(id); recPoll(id); }
  if ($('diagSecs')) $('diagSecs').onchange = function () { d.secs = Number($('diagSecs').value); };
  document.querySelectorAll('#detail [data-jobcancel]').forEach(function (b) {
    b.onclick = function () {
      b.disabled = true;
      api('DELETE', diagUrl(id, 'jobs/' + encodeURIComponent(b.dataset.jobcancel))).then(function () { delete d.mine[b.dataset.jobcancel]; return jobsPoll(id); })
        .catch(function (e) { d.msg = e.message; d.err = true; diagRefresh(id); });
    };
  });
  document.querySelectorAll('#detail [data-diag]').forEach(function (b) {
    b.onclick = function () {
      var a = b.dataset.diag;
      if (a === 'analyse') startJob(id, 'thread-analysis');
      else if (a === 'threads') startJob(id, 'thread-dumps');
      else if (a === 'bundle') startJob(id, 'support-bundle');
      else if (a === 'histogram') { if (confirm('Take a class histogram of ' + name + '? Java runs a full garbage collection first, so EBX pauses briefly.')) startJob(id, 'class-histogram'); }
      else if (a === 'gc') { if (confirm('Run a full garbage collection on ' + name + ' now? EBX pauses while it runs (longer on a large heap).')) startJob(id, 'gc'); }
      else recAction(id, a);
    };
  });
}
