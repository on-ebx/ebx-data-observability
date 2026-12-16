/* Configuration > Alerts and Notifications: where alerts go (email, Teams, Slack or any webhook, all optional), who gets
 * what per environment type, delivery (digest, repeat, resolved) and the mail server. Adding or editing a destination
 * is a short wizard: pick the kind, paste the address, send a test, then save. */
import { $, api, chip, esc, ic, state, toast } from './core.js';

var notifyData = null;   // the last answer of GET /api/v1/notify
var notifyDraft = null;  // what the screen shows and saves: { dests: [...], routes: { type: { critical: [], warning: [] } | null } }

var KIND_LABEL = { email: 'Email', teams: 'Microsoft Teams', slack: 'Slack', webhook: 'Other webhook', 'teams-legacy': 'Teams (older connector)' };
var KIND_ICON = { email: 'mail', teams: 'send', slack: 'send', webhook: 'plug', 'teams-legacy': 'send' };

/** Asks the server for the settings and draws the screen (Configuration calls it when it loads). */
export function loadNotify() {
  return api('GET', 'api/v1/notify').then(function (r) {
    notifyData = r;
    notifyDraft = draftOf(r);
    renderNotify();
    $('nDirty').classList.add('hidden');
  }).catch(function (e) { toast(e.message, true); });
}

function draftOf(r) {
  var routes = {};
  (r.routes || []).forEach(function (x) {
    routes[x.environmentType] = x.critical || x.warning ? { critical: (x.critical || []).slice(), warning: (x.warning || []).slice() } : null;
  });
  if (!routes['*']) routes['*'] = { critical: [], warning: [] };
  return {
    dests: (r.destinations || []).map(function (d) { return { name: d.name, type: d.type, to: d.to, webhook: d.webhook, last: d.last, was: d.name }; }),
    routes: routes
  };
}

function markDirty() { $('nDirty').classList.remove('hidden'); }

// ------------------------------------------------------------------ drawing
function renderNotify() {
  if (!notifyData) return;
  var admin = !!state.me.admin;
  $('nLegacy').classList.toggle('hidden', !notifyData.legacy || !notifyDraft.dests.length);
  $('nDests').innerHTML = notifyDraft.dests.length ? notifyDraft.dests.map(function (d, i) { return destCard(d, i, admin); }).join('')
    : '<p class="muted">No destination yet.</p>';
  renderRoutes(admin);
  $('mDigest').value = notifyData.digest || '';
  $('nRenotify').value = notifyData.renotify || '';
  $('nResolved').checked = notifyData.sendResolved !== false;
  $('nResolved').disabled = !admin;
  var m = notifyData.mail;
  $('nMailBox').classList.toggle('hidden', !m);
  if (m) {
    $('mHost').value = m.host || ''; $('mPort').value = m.port || ''; $('mFrom').value = m.from || ''; $('mUser').value = m.user || '';
    $('mPwd').value = ''; $('mPwd').placeholder = m.password && m.password !== '(not set)' ? 'keep ' + m.password : 'not set';
    // open when an email destination needs it
    if (!m.host && notifyDraft.dests.some(function (d) { return d.type === 'email'; })) $('nMailBox').open = true;
  }
}

function destCard(d, i, admin) {
  var status = d.last ? (d.last.ok ? '<span class="chip OK">Works</span>' : '<span class="chip CRITICAL">Failed</span>')
    : '<span class="chip WARN">Not tested</span>';
  var detail = d.type === 'email' ? d.to : d.webhook;
  return '<div class="ncard">' +
    '<div class="nhead">' + ic(KIND_ICON[d.type] || 'send') + '<b translate="no">' + esc(d.name) + '</b><span class="muted">' + esc(KIND_LABEL[d.type] || d.type) + '</span><span class="nfill"></span>' + status + '</div>' +
    (detail ? '<div class="ndetail" translate="no">' + esc(detail) + '</div>' : '') +
    (d.last && !d.last.ok && d.last.message ? '<div class="ndetail bad">' + esc(d.last.message) + '</div>' : '') +
    (admin ? '<div class="nacts"><button type="button" class="secondary small" data-ntest="' + i + '">' + ic('zap', 'sm') + 'Test</button>' +
      '<button type="button" class="secondary small" data-nedit="' + i + '">' + ic('edit', 'sm') + 'Edit</button>' +
      '<button type="button" class="danger small" data-nrm="' + i + '" title="Remove" aria-label="Remove">' + ic('trash', 'sm') + '</button></div>' : '') +
    '</div>';
}

function renderRoutes(admin) {
  var names = notifyDraft.dests.map(function (d) { return d.name; });
  var all = notifyDraft.routes['*'];
  var rows = (notifyData.routes || []).slice();
  if (!rows.some(function (x) { return x.environmentType === '*'; })) rows.push({ environmentType: '*', environments: [] });
  $('nRoutes').innerHTML = !names.length ? '<tr><td colspan="4" class="muted">Add a destination first.</td></tr>' : rows.map(function (x) {
    var t = x.environmentType, own = notifyDraft.routes[t], use = own || all;
    var cell = function (sev) {
      return names.map(function (n) {
        var on = (use[sev] || []).some(function (v) { return v.toLowerCase() === n.toLowerCase(); });
        return '<label class="plain nchk"><input type="checkbox" data-nt="' + esc(t) + '" data-ns="' + sev + '" value="' + esc(n) + '"' + (on ? ' checked' : '') + (admin ? '' : ' disabled') + '> <span translate="no">' + esc(n) + '</span></label>';
      }).join('') + (use[sev] && use[sev].length ? '' : '<span class="muted nnone">Dashboard only</span>');
    };
    return '<tr' + (t !== '*' && !own ? ' class="nfollow"' : '') + '><td>' + (t === '*' ? '<b>All other environments</b>' : chip(t, 'envtag')) +
      (t !== '*' && !own ? '<div class="muted nsame">Same as all other environments</div>' : '') + '</td>' +
      '<td translate="no">' + esc((x.environments || []).join(', ') || '-') + '</td><td>' + cell('critical') + '</td><td>' + cell('warning') + '</td></tr>';
  }).join('');
}

// ------------------------------------------------------------------ changes on the screen
function tickRoute(input) {
  var t = input.dataset.nt, sev = input.dataset.ns;
  // a row that followed all other environments gets its own choice, starting from theirs
  if (!notifyDraft.routes[t]) {
    var all = notifyDraft.routes['*'];
    notifyDraft.routes[t] = { critical: all.critical.slice(), warning: all.warning.slice() };
  }
  var list = notifyDraft.routes[t][sev].filter(function (v) { return v.toLowerCase() !== input.value.toLowerCase(); });
  if (input.checked) list.push(input.value);
  notifyDraft.routes[t][sev] = list;
  renderRoutes(!!state.me.admin);
  markDirty();
}

function removeDest(i) {
  var d = notifyDraft.dests[i];
  if (!confirm('Remove ' + d.name + '? Alerts stop going there once you save.')) return;
  notifyDraft.dests.splice(i, 1);
  renameInRoutes(d.name, null);
  renderNotify();
  markDirty();
}

/** Renames (or, with to null, removes) a destination in every route. */
function renameInRoutes(from, to) {
  Object.keys(notifyDraft.routes).forEach(function (t) {
    var r = notifyDraft.routes[t];
    if (!r) return;
    ['critical', 'warning'].forEach(function (sev) {
      r[sev] = r[sev].map(function (v) { return v.toLowerCase() === from.toLowerCase() ? to : v; }).filter(Boolean);
    });
  });
}

function testDest(i) {
  var d = notifyDraft.dests[i];
  var b = document.querySelector('[data-ntest="' + i + '"]');
  if (b) b.disabled = true;
  api('POST', 'api/v1/admin/notify/test', { name: d.name, type: d.type, to: d.to, webhookUrl: d.webhookUrl || null, was: d.was || null })
    .then(function (r) { d.last = r; renderNotify(); toast(r.message, !r.ok); })
    .catch(function (e) { toast(e.message, true); if (b) b.disabled = false; });
}

/** Saves everything on the screen at once; resolves true when saved. */
function notifySave() {
  var routes = [{ environmentType: '*', critical: notifyDraft.routes['*'].critical, warning: notifyDraft.routes['*'].warning }];
  Object.keys(notifyDraft.routes).forEach(function (t) {
    var r = notifyDraft.routes[t];
    if (t !== '*' && r) routes.push({ environmentType: t, critical: r.critical, warning: r.warning });
  });
  var port = $('mPort').value.trim();
  var body = {
    destinations: notifyDraft.dests.map(function (d) { return { name: d.name, type: d.type, to: d.to || null, webhookUrl: d.webhookUrl || null, was: d.was || null }; }),
    routes: routes, digest: $('mDigest').value.trim(), renotify: $('nRenotify').value.trim(), sendResolved: $('nResolved').checked,
    mail: notifyData.mail ? { host: $('mHost').value.trim(), port: port ? Number(port) : null, from: $('mFrom').value.trim(), user: $('mUser').value.trim(), password: $('mPwd').value || null } : null
  };
  return api('PUT', 'api/v1/admin/notify', body).then(function (r) {
    notifyData = r.notify;
    notifyDraft = draftOf(r.notify);
    renderNotify();
    $('nDirty').classList.add('hidden');
    toast('Saved');
    return true;
  }).catch(function (e) { toast(e.message, true); return false; });
}

// ------------------------------------------------------------------ the wizard: kind, address, test, save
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
function openDestWizard(index) {
  var dlg = $('nWizard');
  if (!dlg) {
    dlg = document.createElement('dialog');
    dlg.id = 'nWizard';
    dlg.className = 'alertdlg nwiz';
    document.body.appendChild(dlg);
  }
  var editing = index !== null && index !== undefined ? notifyDraft.dests[index] : null;
  var w = { dlg: dlg, index: index, editing: editing, type: editing ? editing.type : null, tested: false, result: null };
  if (w.type) wizardDetail(w); else wizardPick(w);
  dlg.showModal();
}

/** Step 1: the kind of destination. */
function wizardPick(w) {
  w.dlg.innerHTML = '<h3>' + ic('plus', 'sm') + 'Add destination</h3><p class="hint">Where should alerts go?</p><div class="nkinds">' +
    ['email', 'teams', 'slack', 'webhook'].map(function (k) {
      return '<button type="button" class="secondary nkind" data-k="' + k + '">' + ic(KIND_ICON[k], 'sm') + '<b>' + KIND_LABEL[k] + '</b><span class="muted">' + KIND_NOTE[k] + '</span></button>';
    }).join('') + '</div><div class="row nwbar"><div class="auto"><button type="button" class="secondary" id="nwCancel">Cancel</button></div></div>';
  w.dlg.querySelectorAll('[data-k]').forEach(function (b) { b.onclick = function () { w.type = b.dataset.k; wizardDetail(w); }; });
  $('nwCancel').onclick = function () { w.dlg.close(); };
}

/** A free name for a new destination of this kind: Slack, Slack 2, ... */
function freeName(base) {
  var used = notifyDraft.dests.map(function (d) { return d.name.toLowerCase(); });
  var n = { email: 'Email', teams: 'Teams', slack: 'Slack', webhook: 'Webhook' }[base], k = 2, out = n;
  while (used.indexOf(out.toLowerCase()) >= 0) out = n + ' ' + (k++);
  return out;
}

/** Step 2: name, address, test and save. */
function wizardDetail(w) {
  var e = w.editing;
  w.base = w.type === 'teams-legacy' ? 'teams' : w.type;
  var noMail = notifyData.mail && !notifyData.mail.host && !$('mHost').value.trim();
  var address = w.type === 'email'
    ? '<div class="field"><label>Addresses</label><input id="nwTo" value="' + esc(e ? e.to || '' : '') + '" placeholder="ops@company.com, oncall@company.com" autocomplete="off"><div class="hint">Separate addresses with commas.</div></div>' +
      (noMail ? '<p class="hint">Set the mail server under Delivery and save it, then send the test.</p>' : '')
    : '<ol class="nsteps">' + (KIND_HELP[w.base] || []).map(function (s) { return '<li>' + esc(s) + '</li>'; }).join('') + '</ol>' +
      '<div class="field"><label>Webhook address</label><input id="nwUrl" autocomplete="off" spellcheck="false" placeholder="' +
      (e && e.webhook ? 'keep the saved address' : 'https://...') + '"><div class="hint" id="nwKind"></div></div>';
  w.dlg.innerHTML = '<h3>' + ic(KIND_ICON[w.type] || 'send', 'sm') + '<span>' + KIND_LABEL[w.base] + '</span></h3>' +
    '<div class="field"><label>Name</label><input id="nwName" maxlength="60" value="' + esc(e ? e.name : freeName(w.base)) + '" translate="no"><div class="hint">Shown on this screen and in the routes.</div></div>' +
    address + '<div class="nwres" id="nwRes"></div><div class="row nwbar">' +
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
    webhookUrl: $('nwUrl') ? $('nwUrl').value.trim() || null : null, was: w.editing ? w.editing.was : null };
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
  var clash = notifyDraft.dests.some(function (d) { return d !== e && d.name.toLowerCase() === c.name.toLowerCase(); });
  if (!c.name || /,/.test(c.name) || clash) { toast(clash ? 'Another destination has this name.' : 'Give it a short name without commas.', true); return; }
  var d = { name: c.name, type: c.type, to: c.to, webhookUrl: c.webhookUrl, was: e ? e.was : null,
    webhook: c.webhookUrl ? null : e && e.webhook, last: w.result || (e && e.last) };
  if (e) {
    if (e.name !== d.name) renameInRoutes(e.name, d.name);
    notifyDraft.dests[w.index] = d;
  } else {
    notifyDraft.dests.push(d);
    // the first destination gets every alert to start with; Who gets what can change that
    if (notifyDraft.dests.length === 1) notifyDraft.routes['*'] = { critical: [d.name], warning: [d.name] };
  }
  notifySave().then(function (ok) { if (ok) w.dlg.close(); });
}

/** Wiring done once at start (event handlers); main.js calls it. */
export function init() {
  $('nAdd').onclick = function () { openDestWizard(null); };
  $('nSave').onclick = notifySave;
  $('nDests').addEventListener('click', function (e) {
    var b = e.target.closest('button');
    if (!b) return;
    if (b.dataset.ntest !== undefined) testDest(Number(b.dataset.ntest));
    else if (b.dataset.nedit !== undefined) openDestWizard(Number(b.dataset.nedit));
    else if (b.dataset.nrm !== undefined) removeDest(Number(b.dataset.nrm));
  });
  $('nRoutes').addEventListener('change', function (e) { if (e.target.dataset && e.target.dataset.nt) tickRoute(e.target); });
  ['mDigest', 'nRenotify', 'nResolved', 'mHost', 'mPort', 'mFrom', 'mUser', 'mPwd'].forEach(function (id) {
    $(id).addEventListener('change', markDirty);
    $(id).addEventListener('input', markDirty);
  });
}
