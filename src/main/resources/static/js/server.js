/* Configuration > Server and storage. */
import { $, api, esc, ic, num, state, toast } from './core.js';
import { loadAbout } from './about.js';
import { saveValues, val } from './config.js';
import { renderWarnings } from './fleet.js';
import { refreshCfgViews } from './cfgviews.js';

// server ports and storage
export function size(b) { return b >= 1073741824 ? (b / 1073741824).toFixed(1) + ' GB' : b >= 1048576 ? (b / 1048576).toFixed(1) + ' MB' : b >= 1024 ? Math.round(b / 1024) + ' KB' : (b || 0) + ' B'; }
/** An address this run answers on: scheme, this host, port and path (obs.server.context-path). */
function runningLink(scheme, port, ctx) {
  var u = scheme + '://' + location.hostname + ':' + port + ctx + '/';
  return '<a href="' + esc(u) + '">' + esc(u) + '</a>';
}
export function loadServer() {
  loadAbout();   // the About panel at the top of this pane
  api('GET', 'api/v1/admin/server').then(function (r) {
    var now = [];
    var ctx = r.runningContextPath || '';
    if (r.runningHttp) now.push(runningLink('http', r.runningHttp, ctx));
    if (r.runningHttps) now.push(runningLink('https', r.runningHttps, ctx));
    var ov = r.overrides || {};
    $('srvNow').innerHTML = '<span class="ic">' + ic('globe', 'sm') + '</span><span class="k">Running now</span><span class="v">' + (now.join(' · ') || '-') + '</span>' +
      (ov['obs.server.port'] || ov['obs.home'] ? '<div class="hint" style="grid-column:1/-1">Given at start, over the settings file: ' +
        [ov['obs.server.port'] ? 'port ' + esc(ov['obs.server.port']) : null, ov['obs.home'] ? 'data and logs in ' + esc(ov['obs.home']) : null].filter(Boolean).join(', ') +
        ' (' + (r.startOptions ? 'from <code>' + esc(r.startOptions) + '</code>, or ' : '') + 'start option --port / --home). ' +
        'The port below applies only when neither sets one.</div>' :
        r.startOptions ? '<div class="hint" style="grid-column:1/-1">The start scripts take the port and the data folder from <code>' + esc(r.startOptions) +
        '</code> when it sets them; change them there, then restart.</div>' : '');
    $('srvHttpOn').checked = r.httpEnabled; $('srvPort').value = r.port; $('srvAddr').value = r.address || ''; $('srvCtx').value = r.contextPath || '';
    $('srvHttpsOn').checked = r.httpsEnabled; $('srvHttpsPort').value = r.httpsPort; $('srvRedirect').checked = r.redirectHttp;
    $('srvKs').value = r.keyStore || ''; $('srvKsType').value = r.keyStoreType || 'PKCS12'; $('srvAlias').value = r.keyAlias || '';
    $('embSites').value = r.embedSites || ''; $('embCross').checked = !!r.embedCrossSite;
    $('srvKsPwd').value = ''; $('srvKsPwd').placeholder = r.keyStorePassword !== '(not set)' ? 'keep ' + r.keyStorePassword : 'not set';
    var p = r.runningProblem || r.keyStoreProblem;
    $('srvMsg').innerHTML = p ? '<div class="pathbad" style="margin:6px 0">' + ic('warn', 'sm') + esc(p) + '</div>' : (r.httpsEnabled ? '<div class="pathok" style="margin:6px 0">' + ic('check', 'sm') + 'Certificate opens with this password.</div>' : '');
    refreshCfgViews();
  }).catch(function (e) { toast(e.message, true); });
  api('GET', 'api/v1/admin/storage').then(function (r) {
    var d = r.data, l = r.logs, rows = d.rows || {};
    var line = function (icon, name, path, what) { return '<div class="sline">' + ic(icon, 'sm') + '<b>' + esc(name) + '</b><code>' + esc(path) + '</code><span>' + what + '</span></div>'; };
    $('stoTree').innerHTML = line('box', 'Service folder', r.home, 'obs.home') +
      '<div class="ssub">' + line('db', 'data', d.file, size(d.bytes) + ' · ' + num((rows.samples || 0) + (rows.samples_1m || 0)) + ' readings · ' + num(rows.events) + ' events · ' + num(rows.alerts) + ' alerts' + (d.oldest ? ' · since ' + new Date(d.oldest).toLocaleDateString() : '')) +
      line('file', 'logs', l.dir, l.files + ' files · ' + size(l.bytes)) +
      line('key', 'secrets', r.secretsDir, 'master key, certificates') + '</div>' +
      line('gear', 'Settings', r.configFile, 'kept outside the service folder');
    $('stoKeep').value = d.retention || ''; $('stoAudit').value = d.auditRetention || ''; $('stoRaw').value = d.rawRetention || ''; $('stoMem').value = d.memoryLimit || '';
    $('logKeep').value = l.keepDays; $('logMax').value = l.maxTotalSize || ''; var lv = String(l.level || 'off').toLowerCase(); $('logLevel').value = lv === 'info' || lv === 'debug' ? lv : 'off';
    refreshCfgViews();
  }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('srvSave').onclick = function () {
    var v = { 'obs.server.port': val('srvPort'), 'obs.server.address': val('srvAddr'), 'obs.server.context-path': val('srvCtx'), 'obs.server.http.enabled': String($('srvHttpOn').checked),
      'obs.server.https.enabled': String($('srvHttpsOn').checked), 'obs.server.https.port': val('srvHttpsPort'), 'obs.server.https.redirect-http': String($('srvRedirect').checked),
      'obs.server.https.key-store': val('srvKs'), 'obs.server.https.key-store-type': $('srvKsType').value, 'obs.server.https.key-alias': val('srvAlias') };
    if (!$('srvHttpOn').checked && !$('srvHttpsOn').checked) { toast('Keep HTTP or HTTPS on, or the dashboard cannot be reached', true); return; }
    if ($('srvKsPwd').value) v['obs.server.https.key-store-password'] = $('srvKsPwd').value;
    api('PUT', 'api/v1/config/values', v).then(function (r) { toast('Saved. Restart the service (scripts\\restart.cmd) to use the new ports.'); renderWarnings(r.warnings || []); loadServer(); })
      .catch(function (e) { toast(e.message, true); });
  };
  $('embSave').onclick = function () {
    saveValues({ 'obs.security.embed.allowed-sites': val('embSites'), 'obs.security.embed.cross-site': String($('embCross').checked) },
      'Saved. The sites apply at once; "On another domain" applies after a restart.');
  };
  $('stoSave').onclick = function () {
    saveValues({ 'obs.store.retention': val('stoKeep'), 'obs.store.audit-retention': val('stoAudit'), 'obs.store.raw-retention': val('stoRaw'), 'obs.store.memory-limit': val('stoMem'),
      'obs.logging.keep-days': val('logKeep'), 'obs.logging.max-total-size': val('logMax'), 'obs.logging.level': $('logLevel').value }, 'Storage settings saved');
  };
  $('stoLogs').onclick = function () {
    api('POST', 'api/v1/admin/storage/clear-logs').then(function (r) { toast(r.deleted + ' old log file(s) deleted, ' + size(r.bytes) + ' freed'); loadServer(); }).catch(function (e) { toast(e.message, true); });
  };
  $('stoClear').onclick = function () {
    if (!confirm('Delete all monitoring history (charts, events, closed alerts)? Settings, open alerts and known-issue rules are kept. This cannot be undone.')) return;
    api('POST', 'api/v1/admin/storage/clear-history').then(function (r) { toast('History cleared (' + num(r.rows) + ' rows)'); state.cache = {}; loadServer(); }).catch(function (e) { toast(e.message, true); });
  };
}
