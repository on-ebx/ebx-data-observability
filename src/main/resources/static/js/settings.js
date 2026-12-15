/* Configuration: monitoring settings. */
import { $ } from './core.js';
import { saveValues, val } from './config.js';


/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  // monitoring (alerts and notifications: js/notify.js)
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
