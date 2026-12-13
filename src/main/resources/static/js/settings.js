/* Configuration: alert routing, mail, monitoring and AI settings. */
import { $, api, toast } from './core.js';
import { saveValues, val } from './config.js';


/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  // alert routing, mail, monitoring, failover, AI
  $('saveRouting').onclick = function () {
    var v = {};
    document.querySelectorAll('#cfgRouting tr').forEach(function (tr) {
      var env = tr.dataset.env;
      tr.querySelectorAll('[data-k]').forEach(function (el) { v['obs.environments.' + env + '.alerts.' + el.dataset.k] = el.value.trim(); });
    });
    saveValues(v, 'Alert routing saved');
  };
  $('saveMail').onclick = function () {
    var v = { 'obs.mail.host': val('mHost'), 'obs.mail.port': val('mPort'), 'obs.mail.from': val('mFrom'), 'obs.mail.user': val('mUser'),
      'obs.alerts.critical.email': val('mCrit'), 'obs.alerts.warning.email': val('mWarn'), 'obs.alerts.warning.digest': val('mDigest') };
    if (val('mPwd')) v['obs.mail.password'] = val('mPwd');
    saveValues(v, 'Mail settings saved');
  };
  $('testNotify').onclick = function () { api('POST', 'api/v1/notify/test').then(function (r) { toast(r.results.join(' | ')); }).catch(function (e) { toast(e.message, true); }); };
  $('saveMonitoring').onclick = function () {
    saveValues({ 'obs.edition': $('edSel').value, 'obs.interval': val('iPlatform'), 'obs.data-interval': val('iData'), 'obs.thresholds.slow-check': val('tSlow'),
      'obs.thresholds.heap-warning-percent': val('tHeapW'), 'obs.thresholds.heap-critical-percent': val('tHeapC'), 'obs.thresholds.gc-time-percent': val('tGc'),
      'obs.thresholds.tomcat-threads-percent': val('tThreads'), 'obs.thresholds.http-5xx-percent': val('t5xx'), 'obs.thresholds.db-slow': val('tDb'), 'obs.thresholds.startup-grace': val('tStart'),
      'obs.thresholds.stuck-thread-after': val('tStuck'), 'obs.thresholds.idle-in-transaction-after': val('tIdleTx'),
      'obs.thresholds.disk-warning-percent': val('tDiskW'), 'obs.thresholds.disk-critical-percent': val('tDiskC'),
      'obs.thresholds.disk-read-slow': val('tDiskRead'), 'obs.thresholds.disk-write-slow': val('tDiskWrite'),
      'obs.thresholds.license-warning-days': val('tLicW'), 'obs.thresholds.license-critical-days': val('tLicC') }, 'Monitoring settings saved');
  };
}
