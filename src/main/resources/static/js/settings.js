/* Configuration > Monitoring: the edition, how often to check, and the limits. Standard keeps it to the edition and the
 * frequency, with the recommended limits; Advanced shows every limit, the metrics for other tools and the edition's
 * features. Sections open one at a time, like Data health and Alerts and Notifications (uikit.js). */
import { $, appBase, chip, dur, durSeconds, esc } from './core.js';
import { saveValues, val } from './config.js';
import { fact } from './detail.js';
import { accDone, accInit, accRefresh, accSummary } from './uikit.js';

var monMode = 'standard';   // what the screen shows and saves
var monCfg = null;          // the settings last drawn (for the summaries)

// data health runs every 1 min, 5 min, 30 min, 1 hr, 6 hr or 24 hr; a value set otherwise in the file is shown as it is,
// marked, so saving the other settings does not change it
var DATA_CHOICES = { 60: '1m', 300: '5m', 1800: '30m', 3600: '1h', 21600: '6h', 86400: '24h' };
function setDataInterval(t) {
  var sel = $('iData'), sec = durSeconds(t) || 300;
  Array.prototype.slice.call(sel.querySelectorAll('option[data-other]')).forEach(function (o) { o.remove(); });
  if (DATA_CHOICES[sec]) { sel.value = DATA_CHOICES[sec]; return; }
  var o = document.createElement('option');
  o.value = t; o.dataset.other = '1'; o.textContent = dur(sec) + ' (set in the file; choose one of the others)';
  sel.appendChild(o); sel.value = t;
}

/** A value as it is shown in a summary: kept as written, never translated. */
function v(x) { return '<span translate="no">' + esc(x === null || x === undefined || x === '' ? '-' : x) + '</span>'; }

function limitValues(t) {
  $('tSlow').value = t.slowCheck || ''; $('tStart').value = /^0+[a-z]*$/i.test(t.startupGrace || '') ? '0' : t.startupGrace || '';
  $('tHeapW').value = t.heapWarningPercent || ''; $('tHeapC').value = t.heapCriticalPercent || ''; $('tGc').value = t.gcTimePercent || '';
  $('tThreads').value = t.tomcatThreadsPercent || ''; $('t5xx').value = t.http5xxPercent || ''; $('tDb').value = t.dbSlow || '';
  $('tStuck').value = t.stuckThreadAfter || ''; $('tIdleTx').value = t.idleInTransactionAfter || '';
  $('tDiskW').value = t.diskWarningPercent || ''; $('tDiskC').value = t.diskCriticalPercent || ''; $('tDiskRead').value = t.diskReadSlow || ''; $('tDiskWrite').value = t.diskWriteSlow || '';
  $('tLicW').value = t.licenseWarningDays === undefined ? '' : t.licenseWarningDays; $('tLicC').value = t.licenseCriticalDays === undefined ? '' : t.licenseCriticalDays;
  $('tLicTW').value = t.licenseTrialWarningDays === undefined ? '' : t.licenseTrialWarningDays; $('tLicTC').value = t.licenseTrialCriticalDays === undefined ? '' : t.licenseTrialCriticalDays;
}

/** Draws the Monitoring tab from the settings (config.js calls it when the configuration loads). */
export function renderMonitoring(c) {
  $('edSel').value = c.edition === 'full' ? 'full' : 'lite';
  $('edHint').textContent = c.edition === 'full' ? 'Platform, application server and business data.' : 'Platform and application server: EBX, database ping, logs, JMX, failover.';
  $('iPlatform').value = c.interval || ''; setDataInterval(c.dataInterval);
  monCfg = c;
  var t = c.thresholds || {};
  limitValues(t);
  monMode = t.mode === 'advanced' ? 'advanced' : 'standard';
  $('mModeNote').dataset.custom = t.custom ? '1' : '';
  $('cfgMetrics').innerHTML = '<div>Prometheus: ' + (c.metrics.prometheus ? chip('on', 'OK') + ' <code>' + esc(appBase()) + '/actuator/prometheus</code>' : chip('off')) + '</div>' +
    '<div>OTLP push: ' + (c.metrics.otlp ? chip('on', 'OK') : chip('off')) + '</div><div class="hint">Works with Grafana, Datadog, Dynatrace, Splunk and Elastic.</div>';
  var fs = c.full || {};
  $('cfgFull').innerHTML = '<div class="facts">' + [['db', 'Deeper database checks', fs.deepDatabaseChecks], ['box', 'Archive to a database', fs.archive],
    ['bell', 'On-call (critical alerts)', fs.oncall], ['plug', 'Companion tools', fs.integrations]].map(function (r) { return fact(r[0], r[1], r[2]); }).join('') +
    '</div><div class="hint">Settings under obs.full.* in the properties file.</div>';
  applyMonMode();
  monSummaries();
  $('mDirty').classList.add('hidden');
}

function applyMonMode() {
  document.querySelector('[data-cfgpane="monitoring"]').classList.toggle('std', monMode !== 'advanced');
  document.querySelectorAll('input[name=mMode]').forEach(function (r) { r.checked = r.value === monMode; });
  $('mModeNote').classList.toggle('hidden', monMode === 'advanced' || $('mModeNote').dataset.custom !== '1');
  accRefresh(monSections());
  // the first section is open when nothing else is: Standard has only that one
  if (!$('mAcc').querySelector('.nacc[open]')) $('mAcc').querySelector('.nacc').open = true;
}

/** The sections of this mode (Standard: the edition only) and edition (Data Observability features: Full only, hidden by fleet.js). */
function monSections() {
  var std = monMode !== 'advanced';
  return Array.prototype.filter.call(document.querySelectorAll('#mAcc > .nacc'), function (d) {
    return !(std && d.classList.contains('nadv')) && !d.classList.contains('hidden');
  });
}

/** The one-line summary of each section, from what the boxes say now. */
function monSummaries() {
  var acc = $('mAcc'), c = monCfg;
  accSummary('mSum-edition', ($('edSel').value === 'full' ? '<span>EBX Data Observability</span>' : '<span>EBX Observability</span>') + ' · ' + v(val('iPlatform') || '5s') +
    ($('edSel').value === 'full' ? ' · ' + v(val('iData') || '5m') : ''));
  accSummary('mSum-ebx', '<span>Slow check after</span> ' + v(val('tSlow') || '10s') + ' · <span>Database slow after</span> ' + v(val('tDb') || '500ms'));
  accSummary('mSum-memory', '<span>Heap</span> ' + v((val('tHeapW') || 85) + ' / ' + (val('tHeapC') || 95) + ' %') + ' · <span>GC time %</span> ' + v(val('tGc') || 10));
  accSummary('mSum-disks', v((val('tDiskW') || 85) + ' / ' + (val('tDiskC') || 95) + ' %') + ' · ' + v((val('tDiskRead') || '2ms') + ' / ' + (val('tDiskWrite') || '10ms')));
  accSummary('mSum-license', '<span>Enterprise</span> ' + v((val('tLicW') || 180) + ' / ' + (val('tLicC') || 60)) + ' · <span>Trial</span> ' + v((val('tLicTW') || 15) + ' / ' + (val('tLicTC') || 7)));
  accSummary('mSum-metrics', c && c.metrics ? 'Prometheus ' + chip(c.metrics.prometheus ? 'on' : 'off', c.metrics.prometheus ? 'OK' : '') : '');
  accDone(acc, 'edition', true);
}

/** What Save writes: the edition and frequency; in Advanced also every limit; the mode in both. */
function monitoringValues() {
  var out = { 'obs.edition': $('edSel').value, 'obs.interval': val('iPlatform'), 'obs.data-interval': val('iData'), 'obs.thresholds.mode': monMode };
  if (monMode !== 'advanced') return out;
  return Object.assign(out, { 'obs.thresholds.slow-check': val('tSlow'),
    'obs.thresholds.heap-warning-percent': val('tHeapW'), 'obs.thresholds.heap-critical-percent': val('tHeapC'), 'obs.thresholds.gc-time-percent': val('tGc'),
    'obs.thresholds.tomcat-threads-percent': val('tThreads'), 'obs.thresholds.http-5xx-percent': val('t5xx'), 'obs.thresholds.db-slow': val('tDb'), 'obs.thresholds.startup-grace': val('tStart'),
    'obs.thresholds.stuck-thread-after': val('tStuck'), 'obs.thresholds.idle-in-transaction-after': val('tIdleTx'),
    'obs.thresholds.disk-warning-percent': val('tDiskW'), 'obs.thresholds.disk-critical-percent': val('tDiskC'),
    'obs.thresholds.disk-read-slow': val('tDiskRead'), 'obs.thresholds.disk-write-slow': val('tDiskWrite'),
    'obs.thresholds.license-warning-days': val('tLicW'), 'obs.thresholds.license-critical-days': val('tLicC'),
    'obs.thresholds.license-trial-warning-days': val('tLicTW'), 'obs.thresholds.license-trial-critical-days': val('tLicTC') });
}

function monEdited() {
  $('mDirty').classList.remove('hidden');
  monSummaries();
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  accInit($('mAcc'), $('mExpand'), monSections);
  $('mMode').addEventListener('change', function (e) { monMode = e.target.value; applyMonMode(); monEdited(); });
  $('mAcc').addEventListener('change', monEdited);
  $('mAcc').addEventListener('input', monEdited);
  $('saveMonitoring').onclick = function () { saveValues(monitoringValues(), 'Monitoring settings saved'); };
}
