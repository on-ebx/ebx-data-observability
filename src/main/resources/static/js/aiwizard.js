/* Configuration > AI: the step-by-step set-up of the main AI model or of the backup model. 1 provider, 2 key and
 * model (the list read from the provider), 3 test, then save: Save is offered only once the test worked. */
import { $, api, esc, ic, toast } from './core.js';
import { loadConfig } from './config.js';
import { AI_PRESETS, aiPresetHint } from './aipresets.js';
import { modelPicker } from './aimodels.js';
import { loadAiStatus } from './aistatus.js';

/** Opens the wizard; target: main (obs.ai.llm) or backup (obs.ai.backup). */
export function openAiWizard(target) {
  var dlg = $('aiWizard');
  if (!dlg) {
    dlg = document.createElement('dialog');
    dlg.id = 'aiWizard';
    dlg.className = 'alertdlg aiwiz';
    document.body.appendChild(dlg);
  }
  var w = { dlg: dlg, target: target === 'backup' ? 'backup' : 'main', preset: null, model: '', ok: false };
  awPick(w);
  dlg.showModal();
}

function awTitle(w, step) {
  return '<h3>' + ic('spark', 'sm') + '<span>' + (w.target === 'backup' ? 'Backup AI model' : 'AI model') + '</span>' +
    '<span class="muted aisteps" translate="no">' + step + ' / 3</span></h3>';
}

/** Step 1: the provider. */
function awPick(w) {
  w.dlg.innerHTML = awTitle(w, 1) + '<p class="hint">' + (w.target === 'backup'
    ? '<span>The backup model answers when the main one fails (rate limit, quota, overloaded). A model on your own server or a free tier fits well.</span>'
    : '<span>Where should the summaries be written?</span>') + '</p><div class="nkinds">' +
    Object.keys(AI_PRESETS).map(function (k) {
      var p = AI_PRESETS[k];
      return '<button type="button" class="secondary nkind" data-p="' + k + '">' + ic(p.cloud ? 'globe' : 'server', 'sm') + '<b translate="no">' + esc(p.label) + '</b><span class="muted">' + esc(p.note) + '</span></button>';
    }).join('') + '</div><div class="row nwbar"><div class="auto"><button type="button" class="secondary" data-a="cancel">Cancel</button></div></div>';
  w.dlg.querySelectorAll('[data-p]').forEach(function (b) { b.onclick = function () { w.preset = b.dataset.p; w.model = ''; awConnect(w); }; });
  w.dlg.querySelector('[data-a="cancel"]').onclick = function () { w.dlg.close(); };
}

function awForm(w) {
  var p = AI_PRESETS[w.preset], ep = w.dlg.querySelector('[data-f="endpoint"]'), key = w.dlg.querySelector('[data-f="key"]');
  return { target: w.target, provider: p.provider, model: w.model, endpoint: ep ? ep.value.trim() : p.endpoint,
    apiKey: key && key.value ? key.value : null, reasoningEffort: p.effort };
}

/** Step 2: the endpoint when it is needed, the key, and the model from the provider's list (or typed). */
function awConnect(w) {
  var p = AI_PRESETS[w.preset];
  w.dlg.innerHTML = awTitle(w, 2) + '<div class="hint aihint">' + aiPresetHint(w.preset) + '</div>' +
    (p.cloud && !p.gateway ? '' : '<div class="field"><label>Endpoint</label><input data-f="endpoint" value="' + esc(p.endpoint) + '" placeholder="https://ai-gateway.company.com/v1"></div>') +
    (p.provider === 'ollama' ? '' : '<div class="field"><label>API key</label><input data-f="key" type="password" autocomplete="new-password" placeholder="keep the saved key"></div>') +
    '<div class="row"><div class="field" style="flex:1 1 240px"><label>Model</label><input data-f="model" translate="no" value="' + esc(w.model) + '"></div>' +
    '<div class="auto"><button type="button" class="secondary" data-a="load">' + ic('list', 'sm') + 'Load models</button></div></div>' +
    '<div class="aimodels" data-a="picker"></div><div class="nwres" data-a="msg"></div>' +
    '<div class="row nwbar"><div class="auto"><button type="button" class="secondary" data-a="back">Back</button></div>' +
    '<div class="auto"><button type="button" class="secondary" data-a="cancel">Cancel</button></div>' +
    '<div class="auto"><button type="button" data-a="next" disabled>Next</button></div></div>';
  var q = function (a) { return w.dlg.querySelector('[data-a="' + a + '"]'); }, model = w.dlg.querySelector('[data-f="model"]');
  var gate = function () { w.model = model.value.trim(); q('next').disabled = !w.model; };
  var picker = modelPicker(q('picker'), function (id) { model.value = id; gate(); });
  q('picker').classList.add('hidden');
  model.oninput = function () { gate(); picker.select(model.value.trim()); };
  q('load').onclick = function () {
    q('load').disabled = true;
    q('msg').innerHTML = '<span class="muted">Reading the models...</span>';
    picker.load(awForm(w), p.freeOnly, true).then(function (list) {
      q('msg').textContent = list.length ? '' : 'The provider listed no chat model.';
      q('picker').classList.toggle('hidden', !list.length);
    }).catch(function (e) { q('msg').innerHTML = '<span class="pathbad">' + esc(e.message) + '</span>'; })
      .then(function () { q('load').disabled = false; });
  };
  q('back').onclick = function () { awPick(w); };
  q('cancel').onclick = function () { w.dlg.close(); };
  q('next').onclick = function () { w.form = awForm(w); awTest(w); };
  gate();
}

/** Step 3: a test with these settings; Save only once it worked. */
function awTest(w) {
  w.dlg.innerHTML = awTitle(w, 3) + '<p class="hint"><span translate="no">' + esc(AI_PRESETS[w.preset].label + ' · ' + w.model) + '</span></p>' +
    '<div class="nwres" data-a="msg"><span class="muted">Testing...</span></div>' +
    '<div class="row nwbar"><div class="auto"><button type="button" class="secondary" data-a="back">Back</button></div>' +
    '<div class="auto"><button type="button" class="secondary" data-a="again">' + ic('zap', 'sm') + 'Test again</button></div>' +
    '<div class="auto"><button type="button" data-a="save" disabled>' + ic('check', 'sm') + 'Save</button></div></div>';
  var q = function (a) { return w.dlg.querySelector('[data-a="' + a + '"]'); };
  var run = function () {
    q('save').disabled = true;
    q('msg').innerHTML = '<span class="muted">Testing...</span>';
    api('POST', 'api/v1/admin/ai/test', w.form).then(function (r) {
      q('msg').innerHTML = '<div class="trow ' + (r.ok ? 'ok' : 'bad') + '">' + ic(r.ok ? 'check' : 'warn') + '<span>' + esc(r.message) + '</span></div>';
      q('save').disabled = !r.ok;
    }).catch(function (e) { q('msg').innerHTML = '<span class="pathbad">' + esc(e.message) + '</span>'; });
  };
  q('back').onclick = function () { awConnect(w); };
  q('again').onclick = run;
  q('save').onclick = function () { awSave(w); };
  run();
}

function awSave(w) {
  var p = AI_PRESETS[w.preset], f = w.form, pre = w.target === 'backup' ? 'obs.ai.backup.' : 'obs.ai.llm.';
  var v = {};
  v[pre + 'provider'] = f.provider;
  v[pre + 'model'] = f.model;
  v[pre + 'endpoint'] = f.endpoint || '';
  v[pre + 'reasoning-effort'] = f.reasoningEffort || '';
  if (f.apiKey) v[pre + 'api-key'] = f.apiKey;
  // free tiers may train on what is sent: the main model's log and alert text stays off until allowed
  if (w.target === 'main' && p.free) v['obs.ai.llm.allow-log-text'] = 'false';
  // the wizard stays open when the save is refused, with the reason
  api('PUT', 'api/v1/config/values', v).then(function () {
    toast(w.target === 'backup' ? 'Backup model saved' : 'AI model saved');
    w.dlg.close();
    loadConfig();
    loadAiStatus();
  }).catch(function (e) { w.dlg.querySelector('[data-a="msg"]').innerHTML = '<span class="pathbad">' + esc(e.message) + '</span>'; });
}
