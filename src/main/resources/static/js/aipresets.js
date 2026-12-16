/* AI providers offered by Configuration > AI and its wizard: endpoint, where to get a key, free or paid. Data only, shared
 * by the form (aisetup.js) and the wizard (aiwizard.js). No model name is built in: the model list comes from the
 * provider (aimodels.js). Adding a provider is one entry here. */
import { esc } from './core.js';

export var AI_PRESETS = {
  gemini: { label: 'Google Gemini', note: 'Free tier', provider: 'openai-compatible', endpoint: 'https://generativelanguage.googleapis.com/v1beta/openai',
    effort: 'low', cloud: true, free: true, keyName: 'Google AI Studio', keyUrl: 'https://aistudio.google.com/apikey' },
  groq: { label: 'Groq', note: 'Free tier', provider: 'openai-compatible', endpoint: 'https://api.groq.com/openai/v1', effort: '', cloud: true, free: true,
    keyName: 'GroqCloud console', keyUrl: 'https://console.groq.com/keys' },
  openrouter: { label: 'OpenRouter', note: 'Free and paid models', provider: 'openai-compatible', endpoint: 'https://openrouter.ai/api/v1', effort: '',
    cloud: true, free: true, freeOnly: true, keyName: 'OpenRouter', keyUrl: 'https://openrouter.ai/settings/keys' },
  anthropic: { label: 'Anthropic', note: 'Paid', provider: 'anthropic', endpoint: '', effort: '', cloud: true,
    keyName: 'Anthropic Console', keyUrl: 'https://console.anthropic.com/settings/keys' },
  openai: { label: 'OpenAI', note: 'Paid', provider: 'openai', endpoint: '', effort: '', cloud: true, keyName: 'OpenAI platform', keyUrl: 'https://platform.openai.com/api-keys' },
  ollama: { label: 'Ollama', note: 'On your own server', provider: 'ollama', endpoint: 'http://localhost:11434', pull: 'llama3.1', effort: '', cloud: false,
    keyName: 'Ollama', keyUrl: 'https://ollama.com/download' },
  gateway: { label: 'Company gateway', note: 'OpenAI-compatible', provider: 'openai-compatible', endpoint: '', effort: '', cloud: false, gateway: true }
};

/** Which preset these settings are ('' for a company gateway or another provider). */
export function aiPresetOf(provider, endpoint) {
  var ep = (endpoint || '').toLowerCase();
  if (provider === 'ollama' || provider === 'anthropic' || provider === 'openai') return provider;
  if (provider !== 'openai-compatible') return '';
  if (ep.indexOf('generativelanguage.googleapis.com') >= 0) return 'gemini';
  if (ep.indexOf('api.groq.com') >= 0) return 'groq';
  if (ep.indexOf('openrouter.ai') >= 0) return 'openrouter';
  return '';
}

// brand names stay as they are; other link texts are translated
function aiLink(url, text, brand) {
  return '<a href="' + esc(url) + '" target="_blank" rel="noopener noreferrer"' + (brand ? ' translate="no"' : '') + '>' + esc(text) + '</a>';
}

/** What to do for a preset: where to get a key, and a privacy note for free tiers (one text node per sentence). */
export function aiPresetHint(id) {
  var p = AI_PRESETS[id];
  if (!p || p.gateway) return '<span>Fill in the fields below for your company\'s AI gateway or provider.</span>';
  var how = p.cloud
    ? '<span>' + (p.free ? 'Get a free API key:' : 'Get an API key:') + '</span> ' + aiLink(p.keyUrl, p.keyName, true) +
      '. <span>Paste it in API key, click Load models and pick one, then Test connection.</span>'
    : '<span>Install Ollama on a server this service can reach, then download a model:</span> <code translate="no">ollama pull ' + esc(p.pull) +
      '</code>. <span>Set the endpoint to that server (port 11434), then Load models. Nothing leaves your network.</span>';
  return '<div>' + how + '</div>' + (p.free
    ? '<div class="pathwarn"><span>Free tiers may use what is sent to improve their models, so log and alert text is not sent unless you allow it.</span></div>' : '');
}
