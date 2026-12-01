/* Diagnostics (administrators): on the EBX JVM (thread dump, flight recording, histogram, GC, log zip), and on this service (memory, logs). */
import { $, api, dur, esc, gb, ic, level, meter, nm, pct, safeUrl, state, toast } from './core.js';
import { renderDetail, srvName } from './detail.js';
import { size } from './server.js';
import { tipAttr } from './tips.js';

// ------------------------------------------------------------------ diagnostics on the EBX JVM (administrators)
// Thread dump, flight recording (JFR), class histogram and garbage collection, over the JMX connection.
var diag = {}; // environment id -> { rec: recording status, msg: last result, busy: action running }
function diagState(id) { return diag[id] || (diag[id] = { rec: null, msg: '', busy: '' }); }
// one tool: title and what it does on top, its controls at the bottom
function diagTool(title, hint, actions, cls) {
  return '<div class="dtool' + (cls ? ' ' + cls : '') + '"><div class="dtext"><b>' + title + '</b><div class="hint">' + hint + '</div></div>' +
    '<div class="dact">' + actions + '</div></div>';
}
// a framed group: what it acts on, then its tools
function diagGroup(cls, icon, title, name, hint, body) {
  return '<section class="dgroup ' + cls + '"><header class="dghead">' + ic(icon, 'sm') + '<b>' + title + '</b>' +
    (name ? '<span class="dgname" translate="no">' + esc(name) + '</span>' : '') + '<span class="hint">' + hint + '</span></header>' + body + '</section>';
}
function ebxGroup(s, tools, after) {
  return diagGroup('dg-ebx', 'server', 'EBX environment', nm(s.id), 'Acts on the EBX Java process and reads its log files.',
    '<div class="dtools">' + tools + logsRow(s) + '</div>' + (after || ''));
}
export function diagBody(s) {
  var j = s.jvm || {};
  if (!j.status || j.status === 'OFF') {
    return '<div class="diag">' + ebxGroup(s, '',
      '<div class="hint">Turn on memory and threads monitoring (JMX) for this environment to use the other diagnostics (thread dump, flight recording, class histogram).</div>') +
      serviceRows() + '</div>';
  }
  var d = diagState(s.id), rec = d.rec || { state: 'none' }, busy = d.busy;
  var dis = busy ? ' disabled' : '';
  var recHtml;
  if (rec.state === 'running') {
    recHtml = '<span class="diagrec">' + ic('timer', 'sm') + 'Recording: <b>' + dur(rec.secondsLeft) + '</b> left</span>' +
      '<button class="secondary small" type="button" data-diag="cancel"' + dis + '>Discard</button>';
  } else if (rec.state === 'ready') {
    recHtml = '<button class="small" type="button" data-diag="download"' + dis + '>' + ic('file', 'sm') + 'Download recording (.jfr' + (rec.sizeBytes ? ', ' + Math.max(1, Math.round(rec.sizeBytes / 1048576)) + ' MB' : '') + ')</button>' +
      '<button class="secondary small" type="button" data-diag="cancel"' + dis + '>Discard</button>';
  } else {
    var secs = d.secs || 120;
    recHtml = '<select id="diagSecs">' + [[60, '1 minute'], [120, '2 minutes'], [300, '5 minutes'], [600, '10 minutes']].map(function (o) {
      return '<option value="' + o[0] + '"' + (o[0] === secs ? ' selected' : '') + '>' + o[1] + '</option>'; }).join('') + '</select>' +
      '<button class="secondary small" type="button" data-diag="record"' + dis + '>' + ic('zap', 'sm') + 'Start recording</button>';
  }
  var tools =
    diagTool('Thread dump', 'Every thread and what it waits for, like jstack. Safe at any time: take two or three, a few seconds apart, when EBX is slow or stuck.',
      '<button class="secondary small" type="button" data-diag="threads"' + dis + '>' + ic('file', 'sm') + 'Download (.txt)</button>') +
    diagTool('Flight recording (JFR)', 'What EBX spends its time and memory on, with low overhead. Open it in JDK Mission Control.', recHtml) +
    diagTool('Class histogram', 'Which classes fill the memory. Runs a full garbage collection first: EBX pauses briefly.',
      '<button class="secondary small" type="button" data-diag="histogram"' + dis + '>' + ic('file', 'sm') + 'Download (.txt)</button>') +
    diagTool('Garbage collection', 'Asks Java to free unused memory now. EBX pauses while it runs, and it rarely helps: Java does this by itself.',
      '<button class="danger small" type="button" data-diag="gc"' + dis + '>' + ic('refresh', 'sm') + 'Run now</button>');
  var msg = busy ? '<div class="hint diagmsg">' + esc(busy) + '...</div>' : d.msg ? '<div class="diagmsg ' + (d.err ? 'pathbad' : 'pathok') + '">' + esc(d.msg) + '</div>' : '';
  return '<div class="diag">' + ebxGroup(s, tools, msg) + serviceRows() +
    '<div class="hint">Administrators only. Each action is recorded in Events.</div></div>';
}
// ---- log files: a zip of the EBX and application-server logs for a period, made in the background
function isoDay(dt) { return dt.getFullYear() + '-' + ('0' + (dt.getMonth() + 1)).slice(-2) + '-' + ('0' + dt.getDate()).slice(-2); }
function logsRow(s) {
  var d = diagState(s.id), today = isoDay(new Date());
  var from = d.lFrom || today, to = d.lTo || from, scope = d.lScope || 'critical';
  // each text whole and the same for every application server, so it is translated as one
  return '<div class="dtool wide logarch"><div class="dtext"><b>Log files</b><div class="hint">' +
      '<span>The EBX and application-server logs of a period as one zip. The download link is kept 24 hours.</span>' +
      ' <span class="muted" translate="no">(EBX + ' + esc(srvName(s)) + ')</span></div></div>' +
    '<div class="dact"><label class="plain"><span>Between</span> <input type="date" id="lgFrom" value="' + esc(from) + '" max="' + today + '"></label>' +
      '<label class="plain"><span>and</span> <input type="date" id="lgTo" value="' + esc(to) + '" max="' + today + '"></label>' +
      '<select id="lgScope" title="Critical: the EBX kernel and persistence logs, with the application-server logs. Full: all EBX logs, with the application-server logs.">' +
        '<option value="critical"' + (scope === 'critical' ? ' selected' : '') + ' title="The EBX kernel and persistence logs, with the application-server logs">Critical</option>' +
        '<option value="full"' + (scope === 'full' ? ' selected' : '') + ' title="All EBX logs, with the application-server logs">Full</option></select>' +
      '<button class="secondary small" type="button" data-logs="create"' + (d.lBusy ? ' disabled' : '') + '>' + ic('box', 'sm') + 'Create zip</button></div>' +
    '<div id="lgJobs">' + logJobsHtml(s.id) + '</div></div>';
}
function logJobsHtml(id) {
  var d = diagState(id), jobs = d.logs || [];
  var rows = jobs.map(function (j) {
    var what = (j.scope === 'full' ? 'Full' : 'Critical') + ' · ' + esc(j.from) + (j.to !== j.from ? ' to ' + esc(j.to) : '');
    var st;
    if (j.state === 'running' || j.state === 'queued') {
      st = '<span class="inline">' + meter(j.percent, 101, 101) + '<span>' + (j.state === 'queued' ? 'waiting' : j.percent + ' %') + ' · ' + j.filesDone + '/' + j.files + ' files · ' + size(j.bytesDone) + ' of ' + size(j.bytesTotal) + '</span></span>' +
        ' <button class="secondary small" type="button" data-logdel="' + esc(j.id) + '">Cancel</button>';
    } else if (j.state === 'ready') {
      var left = Math.max(0, Math.round((Date.parse(j.expiresAt) - Date.now()) / 3600000));
      st = '<a class="btn small" href="' + safeUrl(j.download) + '" download="' + esc(j.name) + '">' + ic('file', 'sm') + 'Download ' + esc(j.name) + ' (' + size(j.sizeBytes) + ')</a>' +
        ' <span class="muted">deleted in ' + (left < 1 ? 'less than an hour' : left + ' h') + '</span>' +
        ' <button class="danger small" type="button" data-logdel="' + esc(j.id) + '" title="Delete now">' + ic('trash', 'sm') + '</button>';
    } else if (j.state === 'failed') {
      st = '<span class="pathbad">' + esc(j.error || 'Failed') + '</span> <button class="secondary small" type="button" data-logdel="' + esc(j.id) + '">Remove</button>';
    } else {
      st = '<span class="muted">Cancelled</span> <button class="secondary small" type="button" data-logdel="' + esc(j.id) + '">Remove</button>';
    }
    return '<div class="logjob"><span class="lw">' + ic('box', 'sm') + what + (j.by ? ' <span class="muted">by ' + esc(j.by) + '</span>' : '') + '</span><span class="dact">' + st + '</span></div>';
  }).join('');
  return (d.lMsg ? '<div class="diagmsg ' + (d.lErr ? 'pathbad' : 'pathok') + '">' + esc(d.lMsg) + '</div>' : '') + rows;
}
function logsShow(id) { var box = $('lgJobs'); if (box && state.selected === id) { box.innerHTML = logJobsHtml(id); wireLogJobs(id); } }
function logsPoll(id) {
  var d = diagState(id);
  clearTimeout(d.lTimer);
  return api('GET', diagUrl(id, 'logs')).then(function (jobs) {
    d.logs = jobs || [];
    var active = d.logs.some(function (j) { return j.state === 'running' || j.state === 'queued'; });
    if (!active && d.lInfo) { d.lMsg = ''; d.lInfo = false; }   // the "Zipping ..." note goes once the link is there
    logsShow(id);
    if (active && state.selected === id) {
      d.lTimer = setTimeout(function () { logsPoll(id); }, 1500);
    }
  }).catch(function () { });
}
function wireLogJobs(id) {
  var d = diagState(id);
  document.querySelectorAll('#lgJobs [data-logdel]').forEach(function (b) {
    b.onclick = function () {
      var j = (d.logs || []).filter(function (x) { return x.id === b.dataset.logdel; })[0];
      if (j && j.state === 'ready' && !confirm('Delete this zip now? The link stops working.')) return;
      api('DELETE', diagUrl(id, 'logs/' + encodeURIComponent(b.dataset.logdel))).then(function () { d.lMsg = ''; return logsPoll(id); })
        .catch(function (e) { d.lMsg = e.message; d.lErr = true; logsShow(id); });
    };
  });
}
function wireLogs(s) {
  var id = s.id, d = diagState(id);
  if (!$('lgFrom')) return;
  $('lgFrom').onchange = function () {
    d.lFrom = $('lgFrom').value;
    if (!d.lTo || d.lTo < d.lFrom) { d.lTo = d.lFrom; $('lgTo').value = d.lFrom; }
  };
  $('lgTo').onchange = function () { d.lTo = $('lgTo').value; };
  $('lgScope').onchange = function () { d.lScope = $('lgScope').value; };
  var btn = document.querySelector('#detail [data-logs="create"]');
  btn.onclick = function () {
    var from = $('lgFrom').value, to = $('lgTo').value || from, scope = $('lgScope').value;
    if (!from) { d.lMsg = 'Choose the start date.'; d.lErr = true; logsShow(id); return; }
    if (to < from) { d.lMsg = 'The end date is before the start date.'; d.lErr = true; logsShow(id); return; }
    d.lBusy = true; btn.disabled = true; d.lMsg = 'Listing the log files...'; d.lErr = false; logsShow(id);
    api('POST', diagUrl(id, 'logs?from=' + from + '&to=' + to + '&logs=' + scope)).then(function (j) {
      d.lBusy = false; btn.disabled = false;
      d.lMsg = 'Zipping ' + j.files + ' files (' + size(j.bytesTotal) + ' of logs). The download link appears here when it is ready; you can leave this page.';
      d.lErr = false; d.lInfo = true;
      return logsPoll(id);
    }).catch(function (e) { d.lBusy = false; btn.disabled = false; d.lMsg = e.message; d.lErr = true; logsShow(id); });
  };
  wireLogJobs(id);
  // archives made earlier (maybe by someone else), or still being made when this page was left
  var active = (d.logs || []).some(function (j) { return j.state === 'running' || j.state === 'queued'; });
  if (!d.lPolled || active) { d.lPolled = true; logsPoll(id); }
}
function diagUrl(id, path) { return 'api/v1/admin/diagnostics/' + encodeURIComponent(id) + '/' + path; }
// a file answer (thread dump, histogram, recording) becomes a download in the browser
function diagDownload(method, url, fallbackName) {
  return fetch(url, { method: method, credentials: 'same-origin' }).then(function (r) {
    if (!r.ok) return r.text().then(function (t) { var m; try { m = JSON.parse(t).error; } catch (e) { m = null; } throw new Error(m || ('HTTP ' + r.status)); });
    var cd = r.headers.get('Content-Disposition') || '', m = /filename="?([^";]+)"?/.exec(cd);
    return r.blob().then(function (b) {
      var a = document.createElement('a');
      a.href = URL.createObjectURL(b); a.download = m ? m[1] : fallbackName;
      document.body.appendChild(a); a.click();
      setTimeout(function () { URL.revokeObjectURL(a.href); a.remove(); }, 1000);
      return b.size;
    });
  });
}
function diagRefresh(id) { if (state.selected === id) renderDetail(id, false); }
function diagPoll(id) {
  var d = diagState(id);
  clearTimeout(d.timer);
  api('GET', diagUrl(id, 'recording')).then(function (rec) {
    d.rec = rec;
    diagRefresh(id);
    if (rec.state === 'running') d.timer = setTimeout(function () { diagPoll(id); }, Math.min(5000, Math.max(1000, (rec.secondsLeft || 1) * 1000)));
  }).catch(function () { });
}
export function wireDiag(s) {
  wireLogs(s);
  wireService();
  var id = s.id, d = diagState(id);
  if (!d.polled) { d.polled = true; diagPoll(id); }   // a recording started earlier, maybe by someone else
  function run(label, p) {
    d.busy = label; d.msg = ''; d.err = false; diagRefresh(id);
    return p.then(function (msg) { d.busy = ''; d.msg = msg; d.err = false; diagRefresh(id); })
      .catch(function (e) { d.busy = ''; d.msg = e.message; d.err = true; diagRefresh(id); });
  }
  if ($('diagSecs')) $('diagSecs').onchange = function () { d.secs = Number($('diagSecs').value); };
  document.querySelectorAll('#detail [data-diag]').forEach(function (b) {
    b.onclick = function () {
      var a = b.dataset.diag, name = nm(id);
      if (a === 'threads') run('Taking a thread dump', diagDownload('POST', diagUrl(id, 'thread-dump'), id + '-threads.txt').then(function (n) { return 'Thread dump downloaded (' + Math.max(1, Math.round(n / 1024)) + ' KB).'; }));
      if (a === 'histogram') {
        if (!confirm('Take a class histogram of ' + name + '? Java runs a full garbage collection first, so EBX pauses briefly.')) return;
        run('Taking a class histogram', diagDownload('POST', diagUrl(id, 'class-histogram'), id + '-classes.txt').then(function (n) { return 'Class histogram downloaded (' + Math.max(1, Math.round(n / 1024)) + ' KB).'; }));
      }
      if (a === 'gc') {
        if (!confirm('Run a full garbage collection on ' + name + ' now? EBX pauses while it runs (longer on a large heap).')) return;
        run('Running garbage collection', api('POST', diagUrl(id, 'gc')).then(function (r) {
          return 'Heap ' + r.beforeMb + ' MB before, ' + r.afterMb + ' MB after: ' + r.freedMb + ' MB freed in ' + r.tookMs + ' ms.';
        }));
      }
      if (a === 'record') {
        var secs = Number(($('diagSecs') || {}).value || 120);
        run('Starting the recording', api('POST', diagUrl(id, 'recording?seconds=' + secs)).then(function (rec) { d.rec = rec; diagPoll(id); return 'Recording started.'; }));
      }
      if (a === 'download') run('Downloading the recording', diagDownload('GET', diagUrl(id, 'recording/download'), id + '.jfr').then(function (n) {
        d.rec = { state: 'none' }; return 'Recording downloaded (' + Math.max(1, Math.round(n / 1048576)) + ' MB).';
      }));
      if (a === 'cancel') {
        if (!confirm('Discard this recording?')) return;
        run('Discarding', api('DELETE', diagUrl(id, 'recording')).then(function () { d.rec = { state: 'none' }; return 'Recording discarded.'; }));
      }
    };
  });
}

// ------------------------------------------------------------------ this service: its memory and its own log files
// The markup stays the same at every refresh (so the panel is not rebuilt); the figures are filled in place, from a
// status asked for at most every SVC_EVERY ms whatever the number of refreshes.
var SVC_EVERY = 10000;
var svc = { status: null, at: 0, loading: false, days: 1, info: null };
var SVC_DAYS = [[1, 'Last 24 hours'], [7, 'Last 7 days'], [30, 'Last 30 days'], [0, 'All']];
function svcUrl(path) { return 'api/v1/admin/service/' + path; }
function serviceRows() {
  return diagGroup('dg-svc', 'cpu', 'EBX Observability (this service)', '', 'The monitoring service itself: its memory and its own log files.',
    '<div class="dtools">' +
    '<div class="dtool wide svc"><div class="dtext"><b>Memory</b>' +
      '<div class="hint">Memory used by this monitoring service. Its history database is kept outside the Java heap.</div></div>' +
      '<div id="svcMem" class="svcmem"></div></div>' +
    diagTool('Service logs', 'The log files of this monitoring service as one zip, for a support request.<div class="svcinfo" id="svcLogInfo"></div>',
      '<select id="svcDays">' + SVC_DAYS.map(function (o) {
        return '<option value="' + o[0] + '"' + (o[0] === svc.days ? ' selected' : '') + '>' + o[1] + '</option>'; }).join('') + '</select>' +
      '<button class="secondary small" type="button" id="svcLogs">' + ic('box', 'sm') + 'Download (.zip)</button>') +
    '</div>');
}
function svcBar(label, tip, used, max) {
  var p = max ? 100 * used / max : null;
  return '<div class="mrow"><span class="mname"' + tipAttr(tip) + '>' + esc(label) + '</span>' +
    (p !== null ? '<span class="meter ' + level(p) + '"><i style="width:' + Math.min(100, Math.max(1, p)) + '%"></i></span><span class="mpct">' + pct(p) + '</span>'
      : '<span class="nolimit">no limit</span><span class="mpct"></span>') +
    '<span class="mval">' + gb(used) + (max ? '<small>of ' + gb(max) + '</small>' : '') + '</span></div>';
}
function svcShowStatus() {
  var box = $('svcMem'), st = svc.status;
  if (!box) return;
  if (!st) { box.innerHTML = '<div class="hint">Reading the memory of this service...</div>'; return; }
  box.innerHTML = svcBar('Java heap', 'Service heap', st.heapUsedMb, st.heapMaxMb) +
    (st.storeUsedMb !== null && st.storeUsedMb !== undefined ? svcBar('History database', 'Service history database', st.storeUsedMb, st.storeLimitMb) : '') +
    svcBar('Other Java memory', 'Service other memory', st.nonHeapUsedMb, null) +
    '<div class="hint svcfacts" translate="no">' + [st.version ? 'v' + esc(st.version) : null, 'PID ' + esc(st.pid), esc(st.threads) + ' threads',
      'up ' + dur(st.uptimeSeconds)].filter(Boolean).join(' · ') + '</div>';
}
function svcLoad() {
  if (svc.loading || Date.now() - svc.at < SVC_EVERY) { svcShowStatus(); return; }
  svc.loading = true;
  api('GET', svcUrl('status')).then(function (st) { svc.status = st; svc.at = Date.now(); })
    .catch(function () { svc.at = Date.now(); })   // not available (not an administrator, service restarting): try again later
    .then(function () { svc.loading = false; svcShowStatus(); });
}
function svcShowInfo() {
  var box = $('svcLogInfo');
  if (!box) return;
  var i = svc.info;
  box.textContent = !i ? '' : i.files ? i.files + ' files · ' + size(i.bytes) : 'No log file in this period.';
}
function svcLoadInfo() {
  var days = svc.days;
  return api('GET', svcUrl('logs/info?days=' + days)).then(function (i) {
    if (days === svc.days) { svc.info = i; svcShowInfo(); }
    return i;
  });
}
function wireService() {
  var sel = $('svcDays'), btn = $('svcLogs');
  if (!sel || !btn) return;
  svcLoad();
  if (svc.info) svcShowInfo(); else svcLoadInfo().catch(function () { });
  sel.onchange = function () { svc.days = Number(sel.value); svc.info = null; svcShowInfo(); svcLoadInfo().catch(function () { }); };
  btn.onclick = function () {
    btn.disabled = true;
    svcLoadInfo().then(function (i) {
      if (!i.files) { toast('No log file in this period.', true); return; }
      // a plain link: the browser streams the zip to disk, nothing is held in this page
      var a = document.createElement('a');
      a.href = svcUrl('logs?days=' + svc.days);
      a.download = '';
      document.body.appendChild(a); a.click(); a.remove();
    }).catch(function (e) { toast(e.message, true); }).then(function () { btn.disabled = false; });
  };
}
