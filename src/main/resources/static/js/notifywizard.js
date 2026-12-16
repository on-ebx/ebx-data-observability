/* Configuration > Alerts and Notifications, the add-destination wizard: pick the kind, paste the address, send a test,
 * then save. Works on the draft of notify.js, reached through the context it binds (bindWizard). */
import { $, api, esc, ic, toast } from './core.js';
import { DEST_LOOK, LANG_NAMES } from './notifyflow.js';
import { nBadge } from './uikit.js';
import { renameInRoutes } from './notifyroutes.js';

/** { draft(), data(), advanced(), save() } from notify.js */
var nw = null;

/** notify.js gives this module its draft and helpers once, at start. */
export function bindWizard(ctx) { nw = ctx; }

export var KIND_LABEL = { email: 'Email', teams: 'Microsoft Teams', slack: 'Slack', webhook: 'Other webhook', 'teams-legacy': 'Teams (older connector)' };

var KIND_HELP = {
  teams: ['In Teams, open the channel, then More options (⋯) and Workflows.',
    'Choose "Post to a channel when a webhook request is received" and follow the steps.',
    'Copy the address it gives you and paste it below.'],
  slack: ['On api.slack.com/apps, create an app for your workspace (From scratch).',
    'Open Incoming Webhooks, switch it on, then Add New Webhook and pick the channel.',
    'Copy the webhook address (https://hooks.slack.com/services/...) and paste it below.'],
  webhook: ['Paste the address of any tool that accepts a JSON post: Google Chat, Mattermost or your own script.',
    'The message has a text field, and the subject, severity, environment and rule apart.']
};
var KIND_NOTE = {
  email: 'Send to one or more addresses.',
  teams: 'Post a card to a Teams channel.',
  slack: 'Post a message to a Slack channel.',
  webhook: 'Any tool that takes a JSON post.'
};

/** The kind of a webhook from its address (the same rules as the server). */
function kindOfUrl(u) {
  var m = /^https?:\/\/([^/:?#]+)/i.exec((u || '').trim());
  if (!m) return null;
  var h = m[1].toLowerCase();
  if (h === 'hooks.slack.com') return 'slack';
  if (/\.(logic\.azure|powerplatform|powerautomate)\.com$/.test(h)) return 'teams';
  if (/\.webhook\.office\.com$/.test(h) || h === 'outlook.office.com' || h === 'outlook.office365.com') return 'teams-legacy';
  return 'webhook';
}

// the wizard's state: w = { dlg, index, editing, type, base, tested, result }
export function openDestWizard(index) {
  var dlg = $('nWizard');
  if (!dlg) {
    dlg = document.createElement('dialog');
    dlg.id = 'nWizard';
    dlg.className = 'alertdlg nwiz';
    document.body.appendChild(dlg);
  }
  var editing = index !== null && index !== undefined ? nw.draft().dests[index] : null;
  var w = { dlg: dlg, index: index, editing: editing, type: editing ? editing.type : null, tested: false, result: null };
  if (w.type) wizardDetail(w); else wizardPick(w);
  dlg.showModal();
}

/** Step 1: the kind of destination. */
function wizardPick(w) {
  w.dlg.innerHTML = '<h3>' + nBadge('plus', 'green', true) + '<span>Add destination</span></h3><p class="hint">Where should alerts go?</p><div class="nkinds">' +
    ['email', 'teams', 'slack', 'webhook'].map(function (k) {
      return '<button type="button" class="secondary nkind" data-k="' + k + '">' + nBadge(DEST_LOOK[k][0], DEST_LOOK[k][1]) + '<b>' + KIND_LABEL[k] + '</b><span class="muted">' + KIND_NOTE[k] + '</span></button>';
    }).join('') + '</div><div class="row nwbar"><div class="auto"><button type="button" class="secondary" id="nwCancel">Cancel</button></div></div>';
  w.dlg.querySelectorAll('[data-k]').forEach(function (b) { b.onclick = function () { w.type = b.dataset.k; wizardDetail(w); }; });
  $('nwCancel').onclick = function () { w.dlg.close(); };
}

/** A free name for a new destination of this kind: Slack, Slack 2, ... */
function freeName(base) {
  var used = nw.draft().dests.map(function (d) { return d.name.toLowerCase(); });
  var n = { email: 'Email', teams: 'Teams', slack: 'Slack', webhook: 'Webhook' }[base], k = 2, out = n;
  while (used.indexOf(out.toLowerCase()) >= 0) out = n + ' ' + (k++);
  return out;
}

/** Step 2: name, address, test and save. */
function wizardDetail(w) {
  var e = w.editing;
  w.base = w.type === 'teams-legacy' ? 'teams' : w.type;
  var noMail = nw.data().mail && !nw.data().mail.host && !$('mHost').value.trim();
  var address = w.type === 'email'
    ? '<div class="field"><label>Addresses</label><input id="nwTo" value="' + esc(e ? e.to || '' : '') + '" placeholder="ops@company.com, oncall@company.com" autocomplete="off"><div class="hint">Separate addresses with commas.</div></div>' +
      (noMail ? '<p class="hint">Set the mail server under Delivery and save it, then send the test.</p>' : '')
    : '<ol class="nsteps">' + (KIND_HELP[w.base] || []).map(function (s) { return '<li>' + esc(s) + '</li>'; }).join('') + '</ol>' +
      '<div class="field"><label>Webhook address</label><input id="nwUrl" autocomplete="off" spellcheck="false" placeholder="' +
      (e && e.webhook ? 'keep the saved address' : 'https://...') + '"><div class="hint" id="nwKind"></div></div>';
  w.dlg.innerHTML = '<h3>' + nBadge((DEST_LOOK[w.type] || ['send'])[0], (DEST_LOOK[w.type] || [0, 'slate'])[1], true) + '<span>' + KIND_LABEL[w.base] + '</span></h3>' +
    '<div class="field"><label>Name</label><input id="nwName" maxlength="60" value="' + esc(e ? e.name : freeName(w.base)) + '" translate="no"><div class="hint">Shown on this screen and in the routes.</div></div>' +
    address + '<div class="row' + (nw.advanced() ? '' : ' hidden') + '"><div class="field"><label>Language of its messages</label><select id="nwLang"><option value="">Default</option>' +
    Object.keys(LANG_NAMES).map(function (l) { return '<option value="' + l + '"' + (e && e.language === l ? ' selected' : '') + '>' + LANG_NAMES[l] + '</option>'; }).join('') +
    '</select></div></div><label class="ntog' + (nw.advanced() ? '' : ' hidden') + '"><input type="checkbox" id="nwWeekly"' + (e && e.weeklySummary ? ' checked' : '') + '><span>Send the weekly health summary here too</span></label>' +
    '<div class="nwres" id="nwRes"></div><div class="row nwbar">' +
    (e ? '' : '<div class="auto"><button type="button" class="secondary" id="nwBack">Back</button></div>') +
    '<div class="auto"><button type="button" class="secondary" id="nwCancel">Cancel</button></div>' +
    '<div class="auto"><button type="button" class="secondary" id="nwTest">' + ic('zap', 'sm') + 'Send a test</button></div>' +
    '<div class="auto"><button type="button" id="nwSave" disabled>' + ic('check', 'sm') + 'Save</button></div></div>';
  if ($('nwBack')) $('nwBack').onclick = function () { w.type = null; wizardPick(w); };
  $('nwCancel').onclick = function () { w.dlg.close(); };
  if ($('nwUrl')) $('nwUrl').oninput = function () { wizardChanged(w); };
  if ($('nwTo')) $('nwTo').oninput = function () { wizardChanged(w); };
  $('nwName').oninput = function () { wizardGate(w); };
  $('nwTest').onclick = function () { wizardTest(w); };
  $('nwSave').onclick = function () { wizardSave(w); };
  wizardGate(w);
  setTimeout(function () { ($('nwUrl') || $('nwTo') || $('nwName')).focus(); }, 0);
}

/** Saving needs a test that worked, unless only the name changed. */
function wizardGate(w) {
  var e = w.editing;
  var keep = e && (!$('nwUrl') || !$('nwUrl').value.trim()) && (!$('nwTo') || $('nwTo').value.trim() === (e.to || ''));
  $('nwSave').disabled = !(w.tested || keep);
}

/** An address was typed: a new test is needed; a Teams address of the older connectors gets the older card. */
function wizardChanged(w) {
  w.tested = false; w.result = null;
  if ($('nwUrl')) {
    var k = kindOfUrl($('nwUrl').value);
    if (w.base === 'teams' && k) w.type = k === 'teams-legacy' ? 'teams-legacy' : 'teams';
    $('nwKind').textContent = !k ? '' : k === 'teams-legacy' ? 'An older Teams connector address: it gets the older card.'
      : k !== w.base && k !== 'webhook' ? 'This looks like a ' + KIND_LABEL[k] + ' address.' : '';
  }
  wizardGate(w);
}

function wizardForm(w) {
  return { name: $('nwName').value.trim(), type: w.type, to: $('nwTo') ? $('nwTo').value.trim() : null,
    webhookUrl: $('nwUrl') ? $('nwUrl').value.trim() || null : null, was: w.editing ? w.editing.was : null,
    language: $('nwLang').value || null, weeklySummary: $('nwWeekly').checked };
}

function wizardTest(w) {
  var b = $('nwTest');
  b.disabled = true;
  $('nwRes').innerHTML = '<span class="muted">Sending a test...</span>';
  api('POST', 'api/v1/admin/notify/test', wizardForm(w)).then(function (r) {
    w.tested = r.ok; w.result = r;
    $('nwRes').innerHTML = '<div class="trow ' + (r.ok ? 'ok' : 'bad') + '">' + ic(r.ok ? 'check' : 'warn') + '<span>' + esc(r.message) + '</span></div>';
    b.disabled = false; wizardGate(w);
  }).catch(function (err) { $('nwRes').innerHTML = '<span class="pathbad">' + esc(err.message) + '</span>'; b.disabled = false; });
}

function wizardSave(w) {
  var c = wizardForm(w), e = w.editing;
  var clash = nw.draft().dests.some(function (d) { return d !== e && d.name.toLowerCase() === c.name.toLowerCase(); });
  if (!c.name || /,/.test(c.name) || clash) { toast(clash ? 'Another destination has this name.' : 'Give it a short name without commas.', true); return; }
  var d = { name: c.name, type: c.type, to: c.to, webhookUrl: c.webhookUrl, was: e ? e.was : null, language: c.language, weeklySummary: c.weeklySummary,
    webhook: c.webhookUrl ? null : e && e.webhook, last: w.result || (e && e.last) };
  if (e) {
    if (e.name !== d.name) renameInRoutes(e.name, d.name);
    nw.draft().dests[w.index] = d;
  } else {
    nw.draft().dests.push(d);
    // the first destination gets every alert to start with; Who gets what can change that
    if (nw.draft().dests.length === 1) nw.draft().routes['*'] = { critical: [d.name], warning: [d.name], delivery: {} };
  }
  nw.save().then(function (ok) { if (ok) w.dlg.close(); });
}
