/* The Control tab, EBX logs, Download: a zip of an environment's logs for a period, critical (the EBX kernel and
 * persistence logs with the application-server logs) or full (all EBX logs), the same as Diagnostics makes for
 * administrators. Made in the background on the service; this page follows it and starts the download when it is
 * ready. The download link is kept 24 hours. */
import { $, api, esc, ic, toast } from './core.js';
import { formDialog } from './uikit.js';

var zip = { env: null, job: null, timer: null };

function today() {
  var d = new Date();
  return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
}

function mb(bytes) { return bytes >= 1048576 ? (bytes / 1048576).toFixed(1) + ' MB' : Math.max(1, Math.round((bytes || 0) / 1024)) + ' kB'; }

function base(env) { return 'api/v1/control/logs/' + encodeURIComponent(env) + '/archive'; }

/** The line under the logs' tools: progress, the link when ready, or why it failed. */
function showZip(j) {
  var box = $('ctlZip');
  if (!j) { box.innerHTML = ''; return; }
  if (j.state === 'ready') {
    box.innerHTML = '<div class="logzip">' + ic('check', 'sm') + '<span>The zip is ready.</span> <a href="' + esc(j.download) + '" download translate="no">' +
      esc(j.name) + '</a> <span class="hint" translate="no">' + mb(j.sizeBytes) + '</span></div>';
  } else if (j.state === 'failed' || j.state === 'cancelled') {
    box.innerHTML = '<div class="logzip err">' + ic('warn', 'sm') + '<span>The zip could not be made.</span> <span translate="no">' + esc(j.error || '') + '</span></div>';
  } else {
    box.innerHTML = '<div class="logzip">' + ic('box', 'sm') + '<span>Zipping the logs</span> <b translate="no">' + (j.percent || 0) + '%</b> <span class="hint" translate="no">' +
      (j.files || 0) + ' · ' + mb(j.bytesTotal) + '</span></div>';
  }
}

/** Follows the zip until it is ready, then starts the download once. */
function followZip(env, id) {
  clearTimeout(zip.timer);
  api('GET', base(env) + '/' + encodeURIComponent(id)).then(function (j) {
    if (zip.job !== id) return;
    showZip(j);
    if (j.state === 'ready') {
      var a = document.createElement('a');
      a.href = j.download; a.download = j.name; document.body.appendChild(a); a.click(); a.remove();
    } else if (j.state === 'queued' || j.state === 'running') {
      zip.timer = setTimeout(function () { followZip(env, id); }, 1500);
    }
  }).catch(function (e) { showZip({ state: 'failed', error: e.message }); });
}

/** Asks for the period and critical or full, then starts the zip. */
export function zipDialog(env, envName) {
  var t = today();
  formDialog({ title: 'Download the logs', icon: 'box', color: 'blue', ok: 'Create zip',
    body: '<p class="hint"><span>Environment</span> <b translate="no">' + esc(envName) + '</b></p>' +
      '<div class="row"><div class="field"><label for="zipFrom">From</label><input type="date" id="zipFrom" value="' + t + '" max="' + t + '"></div>' +
      '<div class="field"><label for="zipTo">To</label><input type="date" id="zipTo" value="' + t + '" max="' + t + '"></div></div>' +
      '<div class="field"><label for="zipScope">Logs</label><select id="zipScope">' +
      '<option value="critical">Critical: the EBX kernel and persistence logs, with the application-server logs</option>' +
      '<option value="full">Full: all EBX logs, with the application-server logs</option></select></div>' +
      '<p class="hint">The zip is made on the service; this page starts the download when it is ready. The link is kept 24 hours.</p>',
    onOk: function (dlg) {
      var from = $('zipFrom').value, to = $('zipTo').value || from;
      if (!from || to < from) { toast('The end date is before the start date.', true); return false; }
      api('POST', base(env) + '?from=' + from + '&to=' + to + '&logs=' + $('zipScope').value).then(function (j) {
        dlg.close();
        zip.env = env; zip.job = j.id;
        showZip(j);
        followZip(env, j.id);
      }).catch(function (e) { toast(e.message, true); });
      return false;
    } });
}
