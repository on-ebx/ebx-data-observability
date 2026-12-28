/* Log zips of the Diagnostics tab (administrators, or a role allowed to download logs): the EBX and application-server
 * logs of a period as one zip, made in the background on this service, with progress, cancel and a download link. */
import { $, api, esc, ic, meter, safeUrl, state } from './core.js';
import { srvName } from './detail.js';
import { size } from './server.js';
import { canChange } from './access.js';
import { nTile } from './uikit.js';

var logStates = {}; // environment id -> { lFrom, lTo, lScope, lBusy, lMsg, lErr, lInfo, logs, lTimer, lPolled }
function logState(id) { return logStates[id] || (logStates[id] = {}); }

/** The Log files tile: a period, critical or full, and the zips made (by anyone) with their progress or link. */
export function logsTile(s) {
  return nTile('dxlogs', 12, 'list', 'cyan', 'Log files', 'The EBX and application-server logs of a period as one zip. The download link is kept 24 hours.',
    logsRow(s), '<span class="muted dxsub" translate="no">EBX + ' + esc(srvName(s)) + '</span>');
}
function isoDay(dt) { return dt.getFullYear() + '-' + ('0' + (dt.getMonth() + 1)).slice(-2) + '-' + ('0' + dt.getDate()).slice(-2); }
function logsRow(s) {
  if (!canChange('log-download')) {
    return '<div class="hint"><span>Downloading logs is not allowed for your role.</span> ' +
      '<span>An administrator can change this in Configuration, Users and permissions.</span></div>';
  }
  var d = logState(s.id), today = isoDay(new Date());
  var from = d.lFrom || today, to = d.lTo || from, scope = d.lScope || 'critical';
  return '<div class="logarch"><div class="dact"><label class="plain"><span>Between</span> <input type="date" id="lgFrom" value="' + esc(from) + '" max="' + today + '"></label>' +
      '<label class="plain"><span>and</span> <input type="date" id="lgTo" value="' + esc(to) + '" max="' + today + '"></label>' +
      '<select id="lgScope" title="Critical: the EBX kernel and persistence logs, with the application-server logs. Full: all EBX logs, with the application-server logs.">' +
        '<option value="critical"' + (scope === 'critical' ? ' selected' : '') + ' title="The EBX kernel and persistence logs, with the application-server logs">Critical</option>' +
        '<option value="full"' + (scope === 'full' ? ' selected' : '') + ' title="All EBX logs, with the application-server logs">Full</option></select>' +
      '<button class="secondary small" type="button" data-logs="create"' + (d.lBusy ? ' disabled' : '') + '>' + ic('box', 'sm') + 'Create zip</button></div>' +
    '<div id="lgJobs">' + logJobsHtml(s.id) + '</div></div>';
}
function logJobsHtml(id) {
  var d = logState(id), jobs = d.logs || [];
  var rows = jobs.map(function (j) {
    var what = (j.scope === 'full' ? 'Full' : 'Critical') + ' · ' + esc(j.from) + (j.to !== j.from ? ' to ' + esc(j.to) : '');
    var st;
    if (j.state === 'running' || j.state === 'queued') {
      st = '<span class="inline">' + meter(j.percent, 101, 101) + '<span>' + (j.state === 'queued' ? 'waiting' : j.percent + ' %') + ' · ' + j.filesDone + '/' + j.files + ' files · ' + size(j.bytesDone) + ' of ' + size(j.bytesTotal) + '</span></span>' +
        ' <button class="secondary small" type="button" data-logdel="' + esc(j.id) + '">Cancel</button>';
    } else if (j.state === 'ready') {
      var left = Math.max(0, Math.round((Date.parse(j.expiresAt) - Date.now()) / 3600000));
      st = '<a class="btn small" href="' + safeUrl(j.download) + '" download="' + esc(j.name) + '">' + ic('download', 'sm') + 'Download ' + esc(j.name) + ' (' + size(j.sizeBytes) + ')</a>' +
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
  var d = logState(id);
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
  var d = logState(id);
  document.querySelectorAll('#lgJobs [data-logdel]').forEach(function (b) {
    b.onclick = function () {
      var j = (d.logs || []).filter(function (x) { return x.id === b.dataset.logdel; })[0];
      if (j && j.state === 'ready' && !confirm('Delete this zip now? The link stops working.')) return;
      api('DELETE', diagUrl(id, 'logs/' + encodeURIComponent(b.dataset.logdel))).then(function () { d.lMsg = ''; return logsPoll(id); })
        .catch(function (e) { d.lMsg = e.message; d.lErr = true; logsShow(id); });
    };
  });
}
export function wireLogs(s) {
  var id = s.id, d = logState(id);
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
export function diagUrl(id, path) { return 'api/v1/admin/diagnostics/' + encodeURIComponent(id) + '/' + path; }
