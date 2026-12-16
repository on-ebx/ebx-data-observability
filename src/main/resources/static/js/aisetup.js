/* Configuration > AI, the form: quick setup, Load models (aimodels.js), Test connection with the settings as typed and
 * Save once a test worked, the backup model card, and the buttons that open the wizard (aiwizard.js). */
import { $, api, esc, ic } from './core.js';
import { saveValues, val } from './config.js';
import { AI_PRESETS, aiPresetHint, aiPresetOf } from './aipresets.js';
import { modelPicker } from './aimodels.js';
import { loadAiStatus } from './aistatus.js';
import { openAiWizard } from './aiwizard.js';

// the settings a test depends on: changing one asks for a new test before Save
var AI_CONNECTION = ['aiProv', 'aiModel', 'aiEndpoint', 'aiKey', 'aiProxy', 'aiVer', 'aiEffort', 'aiTimeout', 'aiHeaders'];
var aiTestedOk = true;    // the saved settings, or a test that worked since the last change
var aiPicker = null;

/** Shows the quick setup that matches the fields (called when the configuration is loaded and when they change). */
export function aiPresetShow() {
  var id = aiPresetOf($('aiProv').value, $('aiEndpoint').value);
  $('aiPreset').value = id;
  $('aiPresetHint').innerHTML = aiPresetHint(id);
}

function aiPresetApply(id) {
  var p = AI_PRESETS[id];
  $('aiPresetHint').innerHTML = aiPresetHint(id);
  if (!p || p.gateway) return;
  $('aiProv').value = p.provider;
  $('aiEndpoint').value = p.endpoint;
  $('aiModel').value = '';
  $('aiEffort').value = p.effort;
  if (p.free) $('aiLogs').checked = false;
  $('aiModels').classList.add('hidden');
  aiChanged();
  $('aiMsg').textContent = p.cloud ? 'Filled in. Paste the API key, then Load models.' : 'Filled in. Check the endpoint, then Load models.';
}

/** The settings as typed (a blank key keeps the saved one), for Load models and Test connection. */
function aiForm() {
  return { target: 'main', provider: $('aiProv').value, model: $('aiModel').value.trim(), endpoint: $('aiEndpoint').value.trim(), apiKey: $('aiKey').value || null,
    proxy: $('aiProxy').value.trim(), apiVersion: $('aiVer').value.trim(), reasoningEffort: $('aiEffort').value, timeout: $('aiTimeout').value.trim() };
}

function aiLoadModels() {
  var p = AI_PRESETS[aiPresetOf($('aiProv').value, $('aiEndpoint').value)];
  $('aiLoad').disabled = true;
  $('aiMsg').textContent = 'Reading the models...';
  aiPicker.load(aiForm(), p && p.freeOnly, true).then(function (list) {
    $('aiMsg').textContent = list.length ? '' : 'The provider listed no chat model.';
    $('aiModels').classList.toggle('hidden', !list.length);
  }).catch(function (e) { $('aiMsg').innerHTML = '<span class="pathbad">' + ic('warn', 'sm') + esc(e.message) + '</span>'; })
    .then(function () { $('aiLoad').disabled = false; });
}

// ------------------------------------------------------------------ test before save
function aiChanged() {
  aiTestedOk = $('aiProv').value === 'none';
  aiGate();
}
function aiGate() {
  $('saveAi').disabled = !aiTestedOk;
  $('saveAi').title = aiTestedOk ? '' : 'Test connection first';
}
function aiTest() {
  $('aiMsg').textContent = 'Testing...';
  api('POST', 'api/v1/admin/ai/test', aiForm()).then(function (r) {
    $('aiMsg').innerHTML = (r.ok ? '<span class="pathok">' + ic('check', 'sm') : '<span class="pathbad">' + ic('warn', 'sm')) + esc(r.message) + '</span>';
    aiTestedOk = !!r.ok || $('aiProv').value === 'none';
    aiGate();
  }).catch(function (e) { $('aiMsg').textContent = e.message; });
}
function aiSave() {
  if ($('saveAi').disabled) return;
  var v = { 'obs.ai.llm.provider': $('aiProv').value, 'obs.ai.llm.model': val('aiModel'), 'obs.ai.llm.endpoint': val('aiEndpoint'), 'obs.ai.llm.proxy': val('aiProxy'),
    'obs.ai.llm.api-version': val('aiVer'), 'obs.ai.llm.timeout': val('aiTimeout'), 'obs.ai.summary.daily-token-budget': val('aiBudget'), 'obs.ai.llm.allow-log-text': String($('aiLogs').checked),
    'obs.ai.llm.reasoning-effort': $('aiEffort').value };
  if (val('aiKey')) v['obs.ai.llm.api-key'] = val('aiKey');
  $('aiHeaders').value.split('\n').forEach(function (l) { var i = l.indexOf('='); if (i > 0) v['obs.ai.llm.headers.' + l.substring(0, i).trim()] = l.substring(i + 1).trim(); });
  saveValues(v, 'AI settings saved').then(loadAiStatus);
}

// ------------------------------------------------------------------ the backup model
function aiBackupCard(b) {
  $('aiBackup').innerHTML = b
    ? '<div class="facts"><span class="ic">' + ic('refresh', 'sm') + '</span><span class="k">Backup model</span><span class="v" translate="no">' + esc(b.provider + ' · ' + (b.model || '?')) + '</span></div>' +
      '<div class="row admin-only"><div></div><div class="auto"><button type="button" class="secondary small" data-ai="backup">' + ic('edit', 'sm') + 'Change</button></div>' +
      '<div class="auto"><button type="button" class="danger small" data-ai="nobackup">' + ic('trash', 'sm') + 'Remove</button></div></div>'
    : '<div class="row"><div class="hint"><span>No backup model: when the main model fails, the built-in summary is shown.</span></div>' +
      '<div class="auto admin-only"><button type="button" class="secondary small" data-ai="backup">' + ic('plus', 'sm') + 'Add a backup model</button></div></div>';
}
function aiRemoveBackup() {
  if (!confirm('Remove the backup model?')) return;
  var v = {};
  ['provider', 'model', 'endpoint', 'api-key', 'reasoning-effort', 'proxy'].forEach(function (k) { v['obs.ai.backup.' + k] = ''; });
  saveValues(v, 'Backup model removed').then(loadAiStatus);
}

/** The saved settings are shown again (Configuration loaded or saved): nothing to test; the status and backup redrawn. */
export function aiLoaded(ai) {
  aiTestedOk = true;
  aiGate();
  $('aiModels').classList.add('hidden');
  aiBackupCard(ai && ai.backup);
  loadAiStatus();
}

export function init() {
  aiPicker = modelPicker($('aiModels'), function (id) { $('aiModel').value = id; aiChanged(); });
  $('aiPreset').addEventListener('change', function () { aiPresetApply($('aiPreset').value); });
  ['aiProv', 'aiEndpoint'].forEach(function (id) { $(id).addEventListener('change', aiPresetShow); });
  AI_CONNECTION.forEach(function (id) { $(id).addEventListener('input', aiChanged); $(id).addEventListener('change', aiChanged); });
  $('aiModel').addEventListener('input', function () { aiPicker.select($('aiModel').value.trim()); });
  $('aiLoad').onclick = aiLoadModels;
  $('aiTest').onclick = aiTest;
  $('saveAi').onclick = aiSave;
  $('aiWizardOpen').onclick = function () { openAiWizard('main'); };
  $('aiBackup').addEventListener('click', function (e) {
    var b = e.target.closest('[data-ai]');
    if (b && b.dataset.ai === 'backup') openAiWizard('backup');
    else if (b && b.dataset.ai === 'nobackup') aiRemoveBackup();
  });
}
