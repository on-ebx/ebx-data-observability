/* Configuration > Failover, AI, Server and storage, Passwords and Sign-in: Standard (the essentials) or Advanced
 * (everything), as numbered sections that open one at a time with a one-line summary, like Monitoring. Only what is
 * shown changes (uikit.js viewPane); the modules of each tab keep loading and saving their settings. */
import { $, chip, esc } from './core.js';
import { accDone, accSummary, viewPane } from './uikit.js';

var views = {};

/** A value as it is shown in a summary: kept as written, never translated. */
function sv(x) { return '<span translate="no">' + esc(x === null || x === undefined || x === '' ? '-' : x) + '</span>'; }
function box(id) { var el = $(id); return el ? el.value.trim() : ''; }
function pickedText(id) { var el = $(id); return el && el.selectedIndex >= 0 ? el.options[el.selectedIndex].textContent : ''; }
function text(id) { var el = $(id); return el ? el.textContent.trim() : ''; }
function radio(name) { var r = document.querySelector('input[name="' + name + '"]:checked'); return r ? r : null; }
function onOff(on) { return chip(on ? 'on' : 'off', on ? 'OK' : ''); }

function failover() {
  accSummary('foSum-standby', sv(text('foCount')));
  accSummary('foSum-auto', '<span>Failed checks</span> ' + sv(box('foAfter') || '5') + ' · <span>Cooldown</span> ' + sv(box('foCool') || '30m') +
    ' · <span>Wait for take-over</span> ' + sv(box('foWait') || '5m'));
}

function ai() {
  var prov = $('aiProv').value;
  accSummary('aiSum-provider', prov === 'none' ? '<span>None (built-in summaries)</span>' : sv(pickedText('aiProv')) + ' · ' + sv(box('aiModel')));
  accDone($('aiPane').querySelector('.nacclist'), 'provider', prov !== 'none');
  accSummary('aiSum-sent', '<span>Daily token budget</span> ' + sv(box('aiBudget') || '200000') + ' · ' +
    ($('aiLogs').checked ? '<span>Log text sent</span>' : '<span>Log text not sent</span>'));
  accSummary('aiSum-mcp', '<span>MCP server</span> ' + onOff($('mcpOn').checked));
  accSummary('aiSum-conn', box('aiProxy') ? '<span>Outbound proxy</span> ' + sv(box('aiProxy')) : '<span>No proxy</span>');
  var b = $('aiBackup').querySelector('.v');
  accSummary('aiSum-backup', b ? sv(b.textContent) : '<span>None</span>');
}

function server() {
  var head = $('aboutHead').querySelector('b');
  accSummary('srvSum-about', head ? sv(head.textContent) : '');
  accSummary('srvSum-data', '<span>Keep history for</span> ' + sv(box('stoKeep') || '30d') + ' · <span>Service log</span> ' + sv(pickedText('logLevel')));
  var now = $('srvNow').querySelector('.v');
  accSummary('srvSum-web', now ? sv(now.textContent) : '');
  accSummary('srvSum-embed', box('embSites') ? sv(box('embSites')) : '<span>No other site</span>');
}

function secrets() {
  // passwords are always encrypted: the part is done once the master key is on this server
  var key = $('secKeyFile').classList.contains('hidden');
  accSummary('secSum-mode', '<span>Encrypted</span>');
  accSummary('secSum-all', sv(text('secMsg')));
  accDone($('secPane').querySelector('.nacclist'), 'mode', key);
}

function signin() {
  var m = radio('ssoType'), t = m ? m.value : 'none';
  accSummary('ssoSum-mode', m ? '<span>' + esc(m.closest('.mode').querySelector('b').textContent) + '</span>' : '');
  accSummary('ssoSum-idp', sv(t === 'saml2' ? box('ssoMeta') : box('ssoIssuer')));
  accSummary('ssoSum-who', '<span>Administrator login ids</span> ' + sv(box('ssoAdminUsers')));
  accSummary('ssoSum-test', sv(text('ssoSwitchMsg')));
}

/** Advanced settings kept outside the boxes: the backup model of AI and its gateway headers (never sent to the screen). */
function aiExtra() { return ($('aiBackup').querySelector('[data-ai="nobackup"]') ? 1 : 0) + (Number($('aiHeaders').dataset.set) || 0); }

/** Summaries, numbers and the Advanced count drawn again after a tab loaded its settings (config.js, server.js, ...). */
export function refreshCfgViews() {
  Object.keys(views).forEach(function (k) { views[k].refresh(); });
}

/** Wiring done once at start; main.js calls it. */
export function init() {
  views.failover = viewPane($('foPane'), { name: 'failover', summaries: failover,
    std: 'How each standby takes over. Recommended limits for automatic failover.', adv: 'Adds when automatic failover starts.' });
  views.ai = viewPane($('aiPane'), { name: 'ai', summaries: ai, extra: aiExtra,
    std: 'Provider, model and what may be sent.', adv: 'Adds connection details and a backup model.' });
  views.server = viewPane($('srvPane'), { name: 'server', summaries: server,
    std: 'This service and how long its data is kept.', adv: 'Adds web addresses and HTTPS, the dashboard inside EBX and storage limits.' });
  views.secrets = viewPane($('secPane'), { name: 'secrets', summaries: secrets,
    std: 'How passwords are kept, and every password in use.', adv: 'Adds encrypting one password for the properties file.' });
  views.signin = viewPane($('ssoPane'), { name: 'signin', summaries: signin,
    std: 'The essentials of each step.', adv: 'Adds scopes, claims, groups, SAML signing, sign-out and direct sign-in.' });
}
