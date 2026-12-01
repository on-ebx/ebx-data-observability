/* Configuration > AI: quick setup with a free service (Google Gemini, Groq) or a model on your own server (Ollama). */
import { $, esc } from './core.js';

// endpoint, suggested model and links of each service; model names change, so each one links to its model list
var AI_PRESETS = {
  gemini: { provider: 'openai-compatible', endpoint: 'https://generativelanguage.googleapis.com/v1beta/openai', model: 'gemini-3.8-flash',
    effort: 'low', cloud: true, keyName: 'Google AI Studio', keyUrl: 'https://aistudio.google.com/apikey', models: 'https://ai.google.dev/gemini-api/docs/models' },
  groq: { provider: 'openai-compatible', endpoint: 'https://api.groq.com/openai/v1', model: 'llama-3.3-70b-versatile',
    effort: '', cloud: true, keyName: 'GroqCloud console', keyUrl: 'https://console.groq.com/keys', models: 'https://console.groq.com/docs/models' },
  ollama: { provider: 'ollama', endpoint: 'http://localhost:11434', model: 'llama3.1',
    effort: '', cloud: false, keyName: 'Ollama', keyUrl: 'https://ollama.com/download', models: 'https://ollama.com/library' }
};

/** Which quick setup the current fields are ('' when none: a company gateway or another provider). */
function aiPresetOf() {
  var prov = $('aiProv').value, ep = $('aiEndpoint').value.toLowerCase();
  if (prov === 'ollama') return 'ollama';
  if (prov !== 'openai-compatible') return '';
  if (ep.indexOf('generativelanguage.googleapis.com') >= 0) return 'gemini';
  if (ep.indexOf('api.groq.com') >= 0) return 'groq';
  return '';
}

// brand names stay as they are; other link texts are translated
function aiLink(url, text, brand) {
  return '<a href="' + esc(url) + '" target="_blank" rel="noopener noreferrer"' + (brand ? ' translate="no"' : '') + '>' + esc(text) + '</a>';
}

// one text node per sentence, so each is translated as a whole
function aiPresetHint(id) {
  var p = AI_PRESETS[id];
  if (!p) return '<span>Fill in the fields below for your company\'s AI gateway or provider.</span>';
  var how = p.cloud
    ? '<span>Get a free API key:</span> ' + aiLink(p.keyUrl, p.keyName, true) + '. <span>Paste it in API key, click Save, then Test connection.</span>'
    : '<span>Install Ollama on a server this service can reach, then download the model:</span> <code translate="no">ollama pull ' + esc(p.model) +
      '</code>. <span>Set the endpoint to that server (port 11434). Nothing leaves your network.</span>';
  var privacy = p.cloud
    ? '<div class="pathwarn"><span>Free tiers may use what is sent to improve their models, so log and alert text is not sent unless you allow it.</span></div>' : '';
  return '<div>' + how + '</div>' + privacy +
    '<div><span>Model names change: if this one is refused, pick another from the</span> ' + aiLink(p.models, 'model list', false) + '.</div>';
}

/** Shows the quick setup that matches the fields (called when the configuration is loaded and when they change). */
export function aiPresetShow() {
  var id = aiPresetOf();
  $('aiPreset').value = id;
  $('aiPresetHint').innerHTML = aiPresetHint(id);
}

function aiPresetApply(id) {
  var p = AI_PRESETS[id];
  if (!p) { $('aiPresetHint').innerHTML = aiPresetHint(''); return; }
  $('aiProv').value = p.provider;
  $('aiEndpoint').value = p.endpoint;
  $('aiModel').value = p.model;
  $('aiEffort').value = p.effort;
  if (p.cloud) $('aiLogs').checked = false;
  $('aiPresetHint').innerHTML = aiPresetHint(id);
  $('aiMsg').textContent = p.cloud ? 'Filled in. Paste the API key, then Save and Test connection.' : 'Filled in. Check the endpoint, then Save and Test connection.';
}

export function init() {
  $('aiPreset').addEventListener('change', function () { aiPresetApply($('aiPreset').value); });
  ['aiProv', 'aiEndpoint'].forEach(function (id) { $(id).addEventListener('change', aiPresetShow); });
}
