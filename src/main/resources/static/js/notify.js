/* Configuration > Alerts and Notifications: loads and saves the screen, Standard or Advanced, the destinations and the
 * mail server, and the one-line summaries of the sections. Who gets what is in notifyroutes.js, the add-destination
 * wizard in notifywizard.js, people and rotas in notifyplus.js, windows and options in notifytimes.js. */
import { $, api, esc, ic, state, toast } from './core.js';
import { DEST_LOOK, LANG_NAMES, refreshAcc, setDone, setSummary } from './notifyflow.js';
import { nBadge } from './uikit.js';
import { applyRoutePreset, bindRoutes, copyRoute, kindsDialog, renameInRoutes, renderRoutes, tickRoute } from './notifyroutes.js';
import { KIND_LABEL, bindWizard, openDestWizard } from './notifywizard.js';
import { plusDraft, plusForm, plusNames, renderPeople } from './notifyplus.js';
import { renderTimes } from './notifytimes.js';
import { renderTools } from './notifytools.js';

var notifyData = null;   // the last answer of GET /api/v1/notify
var notifyDraft = null;  // what the screen shows and saves: { dests: [...], routes: { type: { critical: [], warning: [] } | null } }


/** Asks the server for the settings and draws the screen (Configuration calls it when it loads). */
export function loadNotify() {
  return api('GET', 'api/v1/notify').then(function (r) {
    notifyData = r;
    notifyDraft = draftOf(r);
    plusDraft(r);
    renderNotify();
    applyMode();
    $('nDirty').classList.add('hidden');
  }).catch(function (e) { toast(e.message, true); });
}

function advanced() { return notifyDraft && notifyDraft.mode === 'advanced'; }

/** Standard: one page with where, who and how often. Advanced: the four steps, with everything. */
function applyMode() {
  var adv = advanced();
  document.querySelector('.nflowpane').classList.toggle('std', !adv);
  document.querySelectorAll('input[name=nMode]').forEach(function (r) { r.checked = r.value === notifyDraft.mode; r.disabled = !state.me.admin; });
  var kept = notifyData.mode === 'advanced' || (notifyData.rotas || []).length || (notifyData.maintenance || []).length;
  $('nModeNote').classList.toggle('hidden', adv || !kept);
  refreshAcc();
}

function modeChanged(e) {
  notifyDraft.mode = e.target.value;
  renderNotify();
  applyMode();
  markDirty();
}

/** Every name a route can use: destinations, and in advanced mode on-call rotas and people. */
function routeNames() {
  if (!advanced()) return notifyDraft.dests.map(function (d) { return d.name; });
  var extra = plusNames();
  return notifyDraft.dests.map(function (d) { return d.name; }).concat(extra.rotas, extra.people);
}

function draftOf(r) {
  var routes = {};
  (r.routes || []).forEach(function (x) {
    routes[x.environmentType] = x.critical || x.warning
      ? { critical: (x.critical || []).slice(), warning: (x.warning || []).slice(), delivery: Object.assign({}, x.delivery || {}) } : null;
  });
  if (!routes['*']) routes['*'] = { critical: [], warning: [], delivery: {} };
  return {
    mode: r.mode === 'advanced' ? 'advanced' : 'standard',
    dests: (r.destinations || []).map(function (d) {
      return { name: d.name, type: d.type, to: d.to, webhook: d.webhook, last: d.last, was: d.name, language: d.language, weeklySummary: d.weeklySummary, failures: d.failures };
    }),
    routes: routes
  };
}

function markDirty() { $('nDirty').classList.remove('hidden'); summarize(); }

/** The one-line summary of each section, shown when it is closed. */
function summarize() {
  if (!notifyDraft) return;
  var n = notifyDraft.dests.length, bad = notifyDraft.dests.filter(function (d) { return d.last && !d.last.ok; }).length;
  setSummary('where', !n ? '<span>Dashboard only</span>' : '<span>' + (n === 1 ? '1 destination' : n + ' destinations') + '</span>' +
    (bad ? ' <span class="nbad">' + ic('warn', 'sm') + '<span>' + bad + ' failing</span></span>' : ''));
  var all = notifyDraft.routes['*'] || { critical: [] };
  setSummary('who', all.critical.length ? '<span>Critical alerts</span>: <span translate="no">' + esc(all.critical.join(', ')) + '</span>' : '<span>Dashboard only</span>');
  var digest = $('mDigest').value || '15m', rep = $('nRenotify').value || '30m';
  setSummary('when', '<span>Digest every ' + esc(digest) + '</span> · <span>Repeat every ' + esc(rep) + '</span>');
  var extra = plusNames();
  setSummary('people', '<span>' + extra.people.length + ' people, ' + extra.rotas.length + ' rotas</span>');
  setSummary('more', '<span>Optional</span>');
  setSummary('check', '<span>Preview, samples and the log</span>');
  setDone('where', n > 0);
  setDone('who', all.critical.length > 0);
  setDone('when', true);
  setDone('people', extra.people.length > 0);
}

// ------------------------------------------------------------------ drawing
function renderNotify() {
  if (!notifyData) return;
  var admin = !!state.me.admin;
  $('nLegacy').classList.toggle('hidden', !notifyData.legacy || !notifyDraft.dests.length);
  $('nDests').innerHTML = notifyDraft.dests.map(function (d, i) { return destCard(d, i, admin); }).join('') +
    (admin ? '<button type="button" class="naddtile" id="nAdd">' + ic('plus') + '<span>Add destination</span></button>'
      : notifyDraft.dests.length ? '' : '<p class="muted">No destination yet.</p>');
  renderRoutes(admin);
  renderPeople();
  renderTimes();
  renderTools(routeNames());
  $('mDigest').value = notifyData.digest || '';
  $('nRenotify').value = notifyData.renotify || '';
  $('nResolved').checked = notifyData.sendResolved !== false;
  $('nResolved').disabled = !admin;
  summarize();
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
  var look = DEST_LOOK[d.type] || ['send', 'slate'];
  var status = d.last ? (d.last.ok ? '<span class="chip OK">' + ic('check', 'sm') + 'Works</span>' : '<span class="chip CRITICAL">' + ic('warn', 'sm') + 'Failed</span>')
    : '<span class="chip WARN">Not tested</span>';
  var detail = d.type === 'email' ? d.to : d.webhook;
  return '<div class="ncard ncard-' + look[1] + '">' +
    '<div class="nhead">' + nBadge(look[0], look[1]) + '<div class="nwho"><b translate="no">' + esc(d.name) + '</b><span class="muted">' + esc(KIND_LABEL[d.type] || d.type) + '</span></div><span class="nfill"></span>' + status + '</div>' +
    (detail ? '<div class="ndetail" translate="no">' + esc(detail) + '</div>' : '') +
    (d.last && !d.last.ok && d.last.message ? '<div class="ndetail bad">' + esc(d.last.message) + '</div>' : '') +
    (d.failures >= 3 ? '<div class="ndetail bad">' + ic('warn', 'sm') + '<span>Failed ' + d.failures + ' times in a row.</span> <span>Check it with Test.</span></div>' : '') +
    (advanced() && (d.language || d.weeklySummary) ? '<div class="ntags">' + (d.language ? '<span class="ntag">' + ic('globe', 'sm') + '<span>' + LANG_NAMES[d.language] + '</span></span>' : '') +
      (d.weeklySummary ? '<span class="ntag">' + ic('chart', 'sm') + '<span>Weekly summary</span></span>' : '') + '</div>' : '') +
    (admin ? '<div class="nacts"><button type="button" class="secondary small" data-ntest="' + i + '">' + ic('zap', 'sm') + 'Test</button>' +
      '<button type="button" class="secondary small" data-nedit="' + i + '">' + ic('edit', 'sm') + 'Edit</button>' +
      '<button type="button" class="danger small" data-nrm="' + i + '" title="Remove" aria-label="Remove">' + ic('trash', 'sm') + '</button></div>' : '') +
    '</div>';
}

// ------------------------------------------------------------------ changes on the screen
/** Mail server presets: the host and port of common services (the user of SendGrid is apikey). */
var MAIL_PRESETS = {
  m365: ['smtp.office365.com', 587], gmail: ['smtp.gmail.com', 587], ses: ['email-smtp.eu-west-1.amazonaws.com', 587],
  sendgrid: ['smtp.sendgrid.net', 587], relay: ['localhost', 25]
};

function mailPreset(e) {
  var b = e.target.closest('[data-mpreset]'), p = b && MAIL_PRESETS[b.dataset.mpreset];
  if (!p || !state.me.admin) return;
  $('mHost').value = p[0];
  $('mPort').value = p[1];
  if (b.dataset.mpreset === 'sendgrid' && !$('mUser').value) $('mUser').value = 'apikey';
  document.querySelectorAll('[data-mpreset]').forEach(function (x) { x.classList.toggle('on', x === b); });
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

function testDest(i) {
  var d = notifyDraft.dests[i];
  var b = document.querySelector('[data-ntest="' + i + '"]');
  if (b) b.disabled = true;
  api('POST', 'api/v1/admin/notify/test', { name: d.name, type: d.type, to: d.to, webhookUrl: d.webhookUrl || null, was: d.was || null, language: d.language || null })
    .then(function (r) { d.last = r; renderNotify(); toast(r.message, !r.ok); })
    .catch(function (e) { toast(e.message, true); if (b) b.disabled = false; });
}

/** Saves everything on the screen at once; resolves true when saved. */
function notifySave() {
  var all = notifyDraft.routes['*'];
  var routes = [{ environmentType: '*', critical: all.critical, warning: all.warning, delivery: all.delivery || {} }];
  Object.keys(notifyDraft.routes).forEach(function (t) {
    var r = notifyDraft.routes[t];
    if (t !== '*' && r) routes.push({ environmentType: t, critical: r.critical, warning: r.warning, delivery: r.delivery || {} });
  });
  var port = $('mPort').value.trim();
  var body = Object.assign(advanced() ? plusForm() : {}, {
    mode: notifyDraft.mode,
    destinations: notifyDraft.dests.map(function (d) {
      return { name: d.name, type: d.type, to: d.to || null, webhookUrl: d.webhookUrl || null, was: d.was || null, language: d.language || null, weeklySummary: !!d.weeklySummary };
    }),
    routes: routes, digest: $('mDigest').value.trim(), renotify: $('nRenotify').value.trim(), sendResolved: $('nResolved').checked,
    mail: notifyData.mail ? { host: $('mHost').value.trim(), port: port ? Number(port) : null, from: $('mFrom').value.trim(), user: $('mUser').value.trim(), password: $('mPwd').value || null } : null
  });
  return api('PUT', 'api/v1/admin/notify', body).then(function (r) {
    notifyData = r.notify;
    notifyDraft = draftOf(r.notify);
    plusDraft(r.notify);
    renderNotify();
    applyMode();
    $('nDirty').classList.add('hidden');
    toast('Saved');
    return true;
  }).catch(function (e) { toast(e.message, true); return false; });
}

/** Wiring done once at start (event handlers); main.js calls it. */
export function init() {
  var ctx = { draft: function () { return notifyDraft; }, data: function () { return notifyData; }, advanced: advanced, names: routeNames,
    dirty: markDirty, save: notifySave };
  bindRoutes(ctx);
  bindWizard(ctx);
  $('nSave').onclick = notifySave;
  $('nDests').addEventListener('click', function (e) {
    var b = e.target.closest('button');
    if (!b) return;
    if (b.id === 'nAdd') openDestWizard(null);
    else if (b.dataset.ntest !== undefined) testDest(Number(b.dataset.ntest));
    else if (b.dataset.nedit !== undefined) openDestWizard(Number(b.dataset.nedit));
    else if (b.dataset.nrm !== undefined) removeDest(Number(b.dataset.nrm));
  });
  $('nRoutes').addEventListener('change', function (e) {
    if (e.target.dataset && e.target.dataset.nt) tickRoute(e.target);
    else if (e.target.dataset && e.target.dataset.ncopy !== undefined) copyRoute(e.target);
  });
  $('nRoutes').addEventListener('click', function (e) { var b = e.target.closest('[data-nkinds]'); if (b) kindsDialog(b.dataset.nkinds); });
  $('nPresets').addEventListener('click', function (e) { var b = e.target.closest('[data-npreset]'); if (b) applyRoutePreset(b.dataset.npreset); });
  $('mPresetBox').addEventListener('click', mailPreset);
  $('nMode').addEventListener('change', modeChanged);
  document.addEventListener('obs-notify-changed', loadNotify);
  document.addEventListener('obs-notify-redraw', function () { renderNotify(); });
  ['mDigest', 'nRenotify', 'nResolved', 'mHost', 'mPort', 'mFrom', 'mUser', 'mPwd'].forEach(function (id) {
    $(id).addEventListener('change', markDirty);
    $(id).addEventListener('input', markDirty);
  });
}
