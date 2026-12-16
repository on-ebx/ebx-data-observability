/* My notifications (every signed-in person): what I get, my language, quiet hours, weekly summary and mutes; and the
 * page the links in alert messages open (acknowledge, mute, open an alert or an environment), after sign-in. */
import { $, api, esc, ic, nm, state, time, toast } from './core.js';
import { show } from './shell.js';
import { renderDetail } from './detail.js';
import { renderEnvs } from './glance.js';
import { LANG_NAMES } from './notifyflow.js';

var MUTE_HOURS = [1, 4, 8, 24, 72, 168];

function dialog(id) {
  var dlg = $(id);
  if (!dlg) {
    dlg = document.createElement('dialog');
    dlg.id = id;
    dlg.className = 'alertdlg nwiz';
    document.body.appendChild(dlg);
  }
  return dlg;
}

// ------------------------------------------------------------------ My notifications
/** Opens My notifications. */
export function openMine() {
  api('GET', 'api/v1/me/notifications').then(drawMine).catch(function (e) { toast(e.message, true); });
}

function drawMine(m) {
  var dlg = dialog('myNotify'), p = m.prefs || {}, me = m.person;
  dlg.innerHTML = '<h3>' + ic('bell', 'sm') + 'My notifications</h3>' +
    (me ? '<p class="hint"><span>Messages go to</span> <b translate="no">' + esc(me.email) + '</b></p>' + routesHtml(m)
      : '<p class="hint"><span>You are not in the people list yet.</span> <span>Ask an administrator to add you, with your sign-in name.</span></p>') +
    '<div class="row"><div class="field"><label>Language</label><select id="myLang"><option value="">Default</option>' +
    Object.keys(LANG_NAMES).map(function (l) { return '<option value="' + l + '"' + (p.language === l ? ' selected' : '') + '>' + LANG_NAMES[l] + '</option>'; }).join('') + '</select></div>' +
    '<div class="field"><label>Quiet hours</label><input id="myQuiet" placeholder="22:00-07:00" value="' + esc(p.quietHours || (me && me.quietHours) || '') + '"></div></div>' +
    '<label class="plain"><input type="checkbox" id="myQuietCrit"' + (p.quietCritical ? ' checked' : '') + '> Critical alerts wait for the end of my quiet hours too</label>' +
    '<label class="plain"><input type="checkbox" id="myWeekly"' + ((p.weeklySummary !== null && p.weeklySummary !== undefined ? p.weeklySummary : me && me.weeklySummary) ? ' checked' : '') + '> Send me the weekly health summary</label>' +
    '<h4>Muted for me</h4>' + mutesHtml(p.mutes || []) +
    '<div class="row nwbar"><div class="auto"><button type="button" class="secondary" id="myClose">Close</button></div>' +
    '<div class="auto"><button type="button" id="mySave">' + ic('check', 'sm') + 'Save</button></div></div>';
  $('myClose').onclick = function () { dlg.close(); };
  $('mySave').onclick = function () {
    api('PUT', 'api/v1/me/notifications', { language: $('myLang').value || null, quietHours: $('myQuiet').value.trim() || null,
      quietCritical: $('myQuietCrit').checked, weeklySummary: $('myWeekly').checked })
      .then(function (r) { drawMine(r); toast('Saved'); }).catch(function (e) { toast(e.message, true); });
  };
  dlg.querySelectorAll('[data-unmute]').forEach(function (b) {
    b.onclick = function () {
      api('DELETE', 'api/v1/me/mutes?what=' + encodeURIComponent(b.dataset.what) + '&value=' + encodeURIComponent(b.dataset.unmute))
        .then(drawMine).catch(function (e) { toast(e.message, true); });
    };
  });
  if (!dlg.open) dlg.showModal();
}

function routesHtml(m) {
  var r = (m.routes || []).map(function (x) {
    var what = x.critical && x.warning ? 'Critical alerts and warnings' : x.critical ? 'Critical alerts' : 'Warnings';
    var env = x.environmentType === '*' ? '<span>All other environments</span>' : '<span translate="no">' + esc(x.environmentType) + '</span>';
    return '<li><span>' + what + '</span> · ' + env + ' · <span translate="no">' + esc(x.via) + '</span></li>';
  }).join('');
  var rotas = (m.rotas || []).map(function (x) {
    return '<li><span translate="no">' + esc(x.name) + '</span> · ' + (x.me ? '<b>You are on call now.</b>' : '<span>On call now:</span> <span translate="no">' + esc(x.onCallNow || '-') + '</span>') + '</li>';
  }).join('');
  return (r ? '<h4>What you get</h4><ul class="nmine">' + r + '</ul>' : '<p class="muted">No route names you yet.</p>') + (rotas ? '<h4>On-call rotas</h4><ul class="nmine">' + rotas + '</ul>' : '');
}

function mutesHtml(mutes) {
  var live = mutes.filter(function (x) { return x.until > Date.now(); });
  return !live.length ? '<p class="muted">Nothing is muted.</p>' : '<ul class="nmine">' + live.map(function (x) {
    return '<li><span translate="no">' + esc(x.what) + ': ' + esc(x.what === 'env' ? nm(x.value) : x.value) + '</span> · <span>until</span> <span>' + time(x.until) + '</span> ' +
      '<button type="button" class="secondary small" data-what="' + esc(x.what) + '" data-unmute="' + esc(x.value) + '">Unmute</button></li>';
  }).join('') + '</ul>';
}

// ------------------------------------------------------------------ the page a message's link opens
function ackDialog(a) {
  var dlg = dialog('myAction');
  dlg.innerHTML = '<h3>' + ic('check', 'sm') + 'Acknowledge this alert?</h3><p><b translate="no">' + esc(a.title) + '</b></p>' +
    '<p class="hint" translate="no">' + esc(nm(a.instance)) + ' · ' + esc(a.ruleKey) + '</p>' +
    (a.ackBy ? '<p><span>Already acknowledged by</span> <b translate="no">' + esc(a.ackBy) + '</b></p>' : '<p class="hint">It is no longer repeated or escalated, and the people who got it are told you are on it.</p>') +
    '<div class="row nwbar"><div class="auto"><button type="button" class="secondary" id="actClose">Close</button></div>' +
    (a.ackBy || a.status !== 'OPEN' ? '' : '<div class="auto"><button type="button" id="actGo">' + ic('check', 'sm') + 'Acknowledge</button></div>') + '</div>';
  $('actClose').onclick = function () { dlg.close(); };
  if ($('actGo')) {
    $('actGo').onclick = function () {
      api('POST', 'api/v1/me/alerts/' + encodeURIComponent(a.id) + '/ack').then(function () { toast('Acknowledged'); dlg.close(); show('alerts'); })
        .catch(function (e) { toast(e.message, true); });
    };
  }
  dlg.showModal();
}

function muteDialog(a) {
  var dlg = dialog('myAction');
  dlg.innerHTML = '<h3>' + ic('mute', 'sm') + 'Mute for me</h3><p><b translate="no">' + esc(a.title) + '</b></p>' +
    '<div class="row"><div class="field"><label>What</label><select id="actWhat"><option value="alert">This alert</option><option value="rule">This kind of alert on every environment</option>' +
    '<option value="env">Everything from this environment</option></select></div>' +
    '<div class="field"><label>For</label><select id="actHours">' + MUTE_HOURS.map(function (h) { return '<option value="' + h + '">' + h + ' h</option>'; }).join('') + '</select></div></div>' +
    '<div class="row nwbar"><div class="auto"><button type="button" class="secondary" id="actClose">Close</button></div>' +
    '<div class="auto"><button type="button" id="actGo">' + ic('mute', 'sm') + 'Mute</button></div></div>';
  $('actHours').value = '4';
  $('actClose').onclick = function () { dlg.close(); };
  $('actGo').onclick = function () {
    var what = $('actWhat').value;
    api('POST', 'api/v1/me/mutes', { what: what, value: what === 'alert' ? a.id : what === 'rule' ? a.ruleKey : a.instance, hours: Number($('actHours').value) })
      .then(function () { toast('Muted'); dlg.close(); }).catch(function (e) { toast(e.message, true); });
  };
  dlg.showModal();
}

/** Follows the link of a message (?alert=, &action=ack|mute, ?action=mine, ?env=) once the page has loaded. */
export function followLink(page) {
  var env = page.get('env'), id = page.get('alert'), action = page.get('action');
  if (env && state.fleet && (state.fleet.instances || []).some(function (x) { return x.id === env; })) {
    state.selected = env;
    renderEnvs(state.fleet.instances || []);
    renderDetail(env, true);
  }
  if (action === 'mine') { openMine(); return; }
  if (!id) return;
  show('alerts');
  api('GET', 'api/v1/me/alerts/' + encodeURIComponent(id)).then(function (a) {
    if (action === 'ack') ackDialog(a);
    else if (action === 'mute') muteDialog(a);
    else ackDialog(a);
  }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start: the My notifications button in the top bar; main.js calls it. */
export function init() {
  var b = document.createElement('button');
  b.type = 'button'; b.className = 'secondary small mynotify'; b.id = 'myNotifyBtn';
  b.title = 'My notifications'; b.setAttribute('aria-label', 'My notifications');
  b.innerHTML = ic('bell', 'sm');
  b.onclick = openMine;
  b.classList.add('hidden');
  $('user').before(b);
}

/** The bell shows once the signed-in user is known, in the advanced notification settings only (main.js calls it). */
export function showBell(me) {
  $('myNotifyBtn').classList.toggle('hidden', !me || me.notifyMode !== 'advanced');
}
