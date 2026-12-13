/* Configuration: panes, saving values, loading the configuration. */
import { $, api, chip, dur, durSeconds, esc, ic, learnNames, safeUrl, state, toast } from './core.js';
import { loadFleet, renderWarnings } from './fleet.js';
import { fact } from './detail.js';
import { pickerInit, renderChecks } from './datahealth.js';
import { renderStandbys } from './failover.js';
import { renderSso } from './sso.js';
import { aiPresetShow } from './aisetup.js';
import { loadServer } from './server.js';
import { loadSecrets } from './secrets.js';
import { openWizard } from './wizard.js';
import { alertingButton, alertsOffText, wireAlerting } from './alerting.js';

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
// ------------------------------------------------------------------ configuration
function cfgPane(name) {
  state.cfgPane = name;
  document.querySelectorAll('#cfgNav [data-cfg]').forEach(function (b) { b.classList.toggle('on', b.dataset.cfg === name); });
  document.querySelectorAll('[data-cfgpane]').forEach(function (p) { p.classList.toggle('hidden', p.dataset.cfgpane !== name); });
  if (name === 'data' && state.cfg && state.cfg.edition === 'full') pickerInit();
  if (name === 'file' && !$('raw').value) $('rawLoad').click();
  if (name === 'secrets') loadSecrets();
  if (name === 'server') loadServer();
}
export function val(id) { return $(id).value.trim(); }
export function saveValues(values, msg) {
  return api('PUT', 'api/v1/config/values', values).then(function (r) { toast(msg || 'Saved'); renderWarnings(r.warnings || []); loadConfig(); loadFleet(); })
    .catch(function (e) { toast(e.message, true); });
}
export function loadConfig() {
  api('GET', 'api/v1/config').then(function (c) {
    state.cfg = c;
    learnNames(c.instances);
    // viewers get the settings without addresses, accounts or folders (empty): nothing to show then
    $('cfgFile').textContent = c.file ? 'File: ' + c.file + ' · store: ' + c.store : '';
    // environments
    $('cfgEnvs').innerHTML = c.instances.length ? c.instances.map(function (i) {
      var paths = (i.paths || []).map(function (p) {
        return '<div class="' + (p.reachable ? 'pathok' : 'pathbad') + '" title="' + esc(p.path) + '">' + ic(p.reachable ? 'check' : 'warn', 'sm') + esc(p.what) + (p.reachable ? '' : ': not reachable') + '</div>';
      }).join('');
      return '<tr><td><b translate="no">' + esc(i.label || i.id) + '</b>' + (i.label && i.label !== i.id ? '<div class="hint" translate="no" style="white-space:nowrap">id ' + esc(i.id) + '</div>' : '') + (i.enabled ? '' : ' ' + chip('disabled')) +
        (i.alertsOn === false ? '<div><span class="chip mutechip" title="' + esc(alertsOffText({ by: i.alerting.offBy, until: i.alerting.offUntil, reason: i.alerting.offReason })) + '">' + ic('mute', 'sm') + 'Alerts off</span></div>' : '') +
        '</td><td>' + chip(i.environment, 'envtag') + '</td><td><a href="' + safeUrl(i.baseUrl + '/ebx/') + '" target="_blank" rel="noopener noreferrer">' + esc(i.baseUrl) + '</a></td>' +
        '<td>' + esc(i.user || '-') + '<div class="hint">' + esc(i.password) + '</div></td><td>' + (paths || '<span class="muted">none</span>') + '</td>' +
        '<td>' + (i.databaseMonitored ? esc(i.databaseSource) + '<div class="hint">' + esc(i.databaseUrl || i.ebxProperties || '') + '</div>' : chip('not monitored')) + '</td>' +
        '<td>' + (i.jmxEnabled ? 'JMX ' + (i.jmxLocal ? 'local' + (i.jmxLocalMatch ? ' (' + esc(i.jmxLocalMatch) + (i.jmxLocalHttpPort ? ', http ' + esc(i.jmxLocalHttpPort) : '') + ')' : '') : (i.jmxUrl || i.jmxPort ? esc(i.jmxUrl || ((i.jmxHost || 'localhost') + ':' + i.jmxPort)) : 'remote')) : '<span class="muted">JMX off</span>') + '</td>' +
        '<td>' + (state.me.admin ? '<div class="rowacts">' + alertingButton(i.id, i.label || i.id, i.alertsOn === false, true) + '<button class="secondary small" data-edit="' + esc(i.id) + '">' + ic('edit', 'sm') + 'Edit</button><button class="danger small" data-del="' + esc(i.id) + '" title="Remove this environment" aria-label="Remove this environment">' + ic('trash', 'sm') + '</button></div>' : '') + '</td></tr>';
    }).join('') : '<tr><td colspan="8" class="empty">No environments configured</td></tr>';
    wireAlerting($('cfgEnvs'), function () { loadConfig(); loadFleet(); });
    document.querySelectorAll('[data-edit]').forEach(function (b) { b.onclick = function () { openWizard(c.instances.filter(function (i) { return i.id === b.dataset.edit; })[0]); }; });
    document.querySelectorAll('[data-del]').forEach(function (b) {
      b.onclick = function () {
        if (!confirm('Remove environment ' + b.dataset.del + ' from monitoring? Its history stays in the store.')) return;
        api('DELETE', 'api/v1/config/instances/' + encodeURIComponent(b.dataset.del)).then(function () { toast('Removed'); loadConfig(); loadFleet(); }).catch(function (e) { toast(e.message, true); });
      };
    });
    renderChecks(c);
    // alerts
    var a = c.alerts;
    $('cfgRouting').innerHTML = (a.routing || []).map(function (r, n) {
      var sel = function (k, v) { return '<select data-r="' + n + '" data-k="' + k + '">' + ['email', 'email,webhook', 'webhook', 'none'].map(function (o) { return '<option' + (o === (v || 'email') ? ' selected' : '') + '>' + o + '</option>'; }).join('') + '</select>'; };
      return '<tr data-env="' + esc(r.environment) + '"><td>' + chip(r.environment, 'envtag') + '</td><td>' + esc((r.instances || []).join(', ') || '-') + '</td>' +
        '<td>' + sel('critical', r.critical) + '</td><td><input data-r="' + n + '" data-k="critical-email" value="' + esc(r.criticalEmail || '') + '" placeholder="' + esc(a.criticalEmail || 'default') + '"></td>' +
        '<td>' + sel('warning', r.warning) + '</td><td><input data-r="' + n + '" data-k="warning-email" value="' + esc(r.warningEmail || '') + '" placeholder="' + esc(a.warningEmail || 'default') + '"></td></tr>';
    }).join('');
    $('mHost').value = a.smtpHost || ''; $('mPort').value = a.smtpPort || ''; $('mFrom').value = a.smtpFrom || ''; $('mUser').value = a.smtpUser || '';
    $('mPwd').value = ''; $('mPwd').placeholder = a.smtpPassword && a.smtpPassword !== '(not set)' ? 'keep ' + a.smtpPassword : 'not set';
    $('mCrit').value = a.criticalEmail || ''; $('mWarn').value = a.warningEmail || ''; $('mDigest').value = a.digest || '';
    // monitoring
    $('edSel').value = c.edition === 'full' ? 'full' : 'lite';
    $('edHint').textContent = c.edition === 'full' ? 'Platform, application server and business data.' : 'Platform and application server: EBX, database ping, logs, JMX, failover.';
    $('iPlatform').value = c.interval || ''; setDataInterval(c.dataInterval);
    var t = c.thresholds || {};
    $('tSlow').value = t.slowCheck || ''; $('tStart').value = /^0+[a-z]*$/i.test(t.startupGrace || '') ? '0' : t.startupGrace || ''; $('tHeapW').value = t.heapWarningPercent || ''; $('tHeapC').value = t.heapCriticalPercent || ''; $('tGc').value = t.gcTimePercent || '';
    $('tThreads').value = t.tomcatThreadsPercent || ''; $('t5xx').value = t.http5xxPercent || ''; $('tDb').value = t.dbSlow || '';
    $('tStuck').value = t.stuckThreadAfter || ''; $('tIdleTx').value = t.idleInTransactionAfter || '';
    $('tDiskW').value = t.diskWarningPercent || ''; $('tDiskC').value = t.diskCriticalPercent || ''; $('tDiskRead').value = t.diskReadSlow || ''; $('tDiskWrite').value = t.diskWriteSlow || '';
    $('tLicW').value = t.licenseWarningDays === undefined ? '' : t.licenseWarningDays; $('tLicC').value = t.licenseCriticalDays === undefined ? '' : t.licenseCriticalDays;
    $('dataEvery').textContent = dur(durSeconds(c.dataInterval) || 300);
    $('cfgMetrics').innerHTML = '<div>Prometheus: ' + (c.metrics.prometheus ? chip('on', 'OK') + ' <code>' + esc(location.origin) + '/actuator/prometheus</code>' : chip('off')) + '</div>' +
      '<div>OTLP push: ' + (c.metrics.otlp ? chip('on', 'OK') : chip('off')) + '</div><div class="hint">Works with Grafana, Datadog, Dynatrace, Splunk and Elastic.</div>';
    var fs = c.full || {};
    $('cfgFull').innerHTML = '<div class="facts">' + [['db', 'Deeper database checks', fs.deepDatabaseChecks], ['box', 'Archive to a database', fs.archive],
      ['bell', 'On-call (critical alerts)', fs.oncall], ['plug', 'Companion tools', fs.integrations]].map(function (r) { return fact(r[0], r[1], r[2]); }).join('') + '</div><div class="hint">Settings under obs.full.* in the properties file.</div>';
    // failover: policy, then one standby card per environment
    var fo = c.failover || {};
    $('foAfter').value = fo.afterFailures || 5; $('foCool').value = fo.cooldown || '';
    $('foWait').value = fo.activationTimeout || '';
    renderStandbys(c.instances);
    $('foState').textContent = fo.automatic ? fo.automatic + (fo.automatic === 1 ? ' environment fails' : ' environments fail') + ' over automatically.'
      : 'No environment fails over automatically: standbys are activated with Activate now.';
    renderSso(c.sso || {});
    // AI
    var ai = c.ai;
    $('aiProv').value = ai.provider || 'none'; $('aiModel').value = ai.model || ''; $('aiEndpoint').value = ai.endpoint || '';
    $('aiKey').value = ''; $('aiKey').placeholder = ai.apiKey && ai.apiKey !== '(not set)' ? 'keep ' + ai.apiKey : 'not set';
    $('aiProxy').value = ai.proxy || ''; $('aiVer').value = ai.apiVersion || ''; $('aiTimeout').value = ai.timeout || ''; $('aiBudget').value = ai.dailyTokenBudget || '';
    $('aiEffort').value = ai.reasoningEffort || ''; aiPresetShow();
    $('aiLogs').checked = ai.allowLogText !== false; $('aiHeaders').value = ''; $('aiHeaders').placeholder = (ai.headers || []).length ? 'configured: ' + ai.headers.join(', ') + ' (type to replace)' : $('aiHeaders').placeholder;
    $('cfgMcp').innerHTML = '<div class="facts">' + fact('plug', 'MCP server', ai.mcpEnabled ? location.origin + (ai.mcpPath || '/mcp') : 'off') + fact('server', 'Clients', (ai.mcpClients || []).join(', ') || 'none') +
      fact('edit', 'Assistants may propose known issues', ai.writeTools ? 'yes (admin approves)' : 'no') + '</div>';
    $('mcpOn').checked = !!ai.mcpEnabled;
    renderWarnings(c.warnings || []);
    cfgPane(state.cfgPane || 'envs');
  }).catch(function (e) { toast(e.message, true); });
}
// environments dropdown for a data check: All environments, each environment, and the saved value if it is a list
export function envOptions(insts, cur) {
  cur = (cur || '*').trim();
  var all = (window.OBSF && OBSF.t('env.all')) || 'All environments';
  var list = [['*', all, 'env.all']].concat(insts.map(function (i) { return [i.id, (i.label || i.id) + (i.environment ? ' (' + i.environment + ')' : '')]; }));
  if (!list.some(function (o) { return o[0] === cur; })) list.push([cur, cur]);
  return list.map(function (o) { return '<option value="' + esc(o[0]) + '"' + (o[2] ? ' data-msg="' + o[2] + '"' : '') + (o[0] === cur ? ' selected' : '') + '>' + esc(o[1]) + '</option>'; }).join('');
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  document.querySelectorAll('#cfgNav [data-cfg]').forEach(function (b) { b.onclick = function () { cfgPane(b.dataset.cfg); }; });
  document.addEventListener('click', function (e) { var a = e.target.closest('[data-goto]'); if (a) { state.cfgPane = a.dataset.goto; if (state.tab === 'config') cfgPane(a.dataset.goto); } });
}
