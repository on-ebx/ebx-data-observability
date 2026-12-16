/* Configuration > Alerts and Notifications, checking tools (administrators): who would get an alert, what its message
 * looks like, a sample sent for real, the delivery log, and the noise report with its one-click fix. */
import { $, api, esc, ic, state, time, toast } from './core.js';
import { KIND_NAMES, LANG_NAMES } from './notifyflow.js';

var SAMPLE_RULES = { 'ebx-down': 'EBX is down', 'db-slow': 'Slow database', 'jvm-heap': 'High memory', 'disk-full': 'Disk almost full',
  'table-stale': 'Data not updated', 'log-errors': 'Errors in the logs' };
var FORMATS = { email: 'Email', teams: 'Microsoft Teams', slack: 'Slack', webhook: 'Other webhook' };

function opts(map, value) {
  return Object.keys(map).map(function (k) { return '<option value="' + esc(k) + '"' + (k === value ? ' selected' : '') + '>' + esc(map[k]) + '</option>'; }).join('');
}

/** Fills the pickers of the tools (environments, rules, where to send a sample); notify.js calls it after loading. */
export function renderTools(names) {
  var envs = {};
  ((state.fleet && state.fleet.instances) || []).forEach(function (i) { envs[i.id] = i.label || i.id; });
  var keep = $('ntEnv').value;
  $('ntEnv').innerHTML = opts(envs, keep);
  if (!$('ntRule').options.length) $('ntRule').innerHTML = opts(SAMPLE_RULES, 'ebx-down');
  if (!$('ntFormat').options.length) $('ntFormat').innerHTML = opts(FORMATS, 'email');
  if (!$('ntLang').options.length) $('ntLang').innerHTML = opts(LANG_NAMES, 'en');
  $('ntTo').innerHTML = (names || []).map(function (n) { return '<option value="' + esc(n) + '" translate="no">' + esc(n) + '</option>'; }).join('');
}

function query() {
  return 'environment=' + encodeURIComponent($('ntEnv').value) + '&rule=' + encodeURIComponent($('ntRule').value) + '&severity=' + $('ntSev').value;
}

function who() {
  api('GET', 'api/v1/admin/notify/who?' + query()).then(function (rows) {
    $('ntOut').innerHTML = !rows.length ? '<p class="muted">Nobody: this alert is shown on the dashboard only.</p>'
      : '<table><thead><tr><th>Recipient</th><th>Through</th><th>When</th><th>Why</th></tr></thead><tbody>' + rows.map(function (r) {
        var when = r.mode === 'NOW' ? '<span class="chip OK">At once</span>' : r.mode === 'DIGEST' ? '<span class="chip WARN">In the digest</span>' : '<span class="chip">Not sent</span>';
        return '<tr><td translate="no">' + esc(r.recipient) + '</td><td translate="no">' + esc(r.via) + '</td><td>' + when + '</td><td translate="no">' + esc(r.reason) + '</td></tr>';
      }).join('') + '</tbody></table>';
  }).catch(function (e) { toast(e.message, true); });
}

function preview() {
  api('GET', 'api/v1/admin/notify/preview?' + query() + '&language=' + $('ntLang').value + '&type=' + $('ntFormat').value).then(function (p) {
    $('ntOut').innerHTML = '<div class="ntprev"><b translate="no">' + esc(p.subject) + '</b><pre translate="no">' + esc(p.text) + '</pre>' +
      (p.json ? '<details><summary>What the webhook receives</summary><pre translate="no">' + esc(p.json) + '</pre></details>' : '') + '</div>';
  }).catch(function (e) { toast(e.message, true); });
}

function sample() {
  var b = $('ntSample');
  b.disabled = true;
  api('POST', 'api/v1/admin/notify/sample', { name: $('ntTo').value, environment: $('ntEnv').value, rule: $('ntRule').value, severity: $('ntSev').value })
    .then(function (r) { b.disabled = false; toast(r.message, !r.ok); })
    .catch(function (e) { b.disabled = false; toast(e.message, true); });
}

function loadLog() {
  api('GET', 'api/v1/admin/notify/log?hours=48&limit=200').then(function (rows) {
    $('nLog').innerHTML = !rows.length ? '<tr><td colspan="5" class="muted">Nothing sent in the last 48 hours.</td></tr>' : rows.map(function (d) {
      return '<tr><td>' + time(d.ts) + '</td><td translate="no">' + esc(d.recipient) + '</td><td translate="no">' + esc(d.kind) + ' · ' + esc(d.instance) + (d.ruleKey ? ' · ' + esc(d.ruleKey) : '') + '</td>' +
        '<td>' + (d.ok ? '<span class="chip OK">Delivered</span>' : '<span class="chip CRITICAL">Failed</span>') + '</td><td class="muted" translate="no">' + esc(d.message) + '</td></tr>';
    }).join('');
  }).catch(function (e) { toast(e.message, true); });
}

function loadNoise() {
  api('GET', 'api/v1/admin/notify/noise?days=7').then(function (items) {
    $('nNoise').innerHTML = !items.length ? '<p class="muted">No kind of alert sent more than 20 messages in the last 7 days.</p>' : items.map(function (x, i) {
      var type = x.environmentType === '*' ? '*' : x.environmentType;
      return '<div class="nnoise"><div><b>' + esc(KIND_NAMES[x.kind] || x.kind) + '</b> · <span translate="no">' + esc(type) + '</span> · ' +
        '<span>' + x.messages + ' messages, ' + x.alerts + ' alerts.</span> ' +
        '<span class="muted">Most from</span> <span translate="no">' + esc(x.topRule) + ' · ' + esc(x.topEnvironment) + ' (' + x.topShare + ' %)</span></div>' +
        (x.fix ? '<button type="button" class="secondary small" data-nfix="' + i + '">' + ic('check', 'sm') + (x.fix === 'digest' ? 'Send them in the digest' : 'Dashboard only') + '</button>'
          : '<span class="muted">Add a known issue for this alert.</span>') + '</div>';
    }).join('');
    $('nNoise').querySelectorAll('[data-nfix]').forEach(function (b) {
      b.onclick = function () {
        var x = items[Number(b.dataset.nfix)];
        b.disabled = true;
        api('POST', 'api/v1/admin/notify/fix', { environmentType: x.environmentType, kind: x.kind, mode: x.fix })
          .then(function () { toast('Saved'); loadNoise(); document.dispatchEvent(new CustomEvent('obs-notify-changed')); })
          .catch(function (e) { b.disabled = false; toast(e.message, true); });
      };
    });
  }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start (event handlers); main.js calls it. */
export function init() {
  $('ntWho').onclick = who;
  $('ntPreview').onclick = preview;
  $('ntSample').onclick = sample;
  $('nLogLoad').onclick = loadLog;
  $('nNoiseLoad').onclick = loadNoise;
}
