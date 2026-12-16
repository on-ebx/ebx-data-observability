/* Configuration > Alerts and Notifications, step 3: maintenance windows as cards edited in a small dialog, and the
 * optional delivery choices as dropdowns (language, weekly summary, hourly limit, flapping, waits per kind of alert). */
import { $, esc, ic, state } from './core.js';
import { KIND_LOOK, KIND_NAMES, LANG_NAMES } from './notifyflow.js';
import { chipPicker, chipValues, formDialog, nBadge, options } from './uikit.js';
import { plusChanged, plusState } from './notifyplus.js';

var DAYS = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN'];
var DAY_SHORT = { MON: 'Mon', TUE: 'Tue', WED: 'Wed', THU: 'Thu', FRI: 'Fri', SAT: 'Sat', SUN: 'Sun' };
var DAY_LONG = { MON: 'Monday', TUE: 'Tuesday', WED: 'Wednesday', THU: 'Thursday', FRI: 'Friday', SAT: 'Saturday', SUN: 'Sunday' };

/** "SAT,SUN 01:00-05:00" (or MON-FRI ...) as { days: [...], from, to }; null when it cannot be read. */
function parseWeekly(s) {
  var m = /^\s*([A-Za-z,-]+)\s+(\d{1,2}:\d{2})-(\d{1,2}:\d{2})\s*$/.exec(s || '');
  if (!m) return null;
  var days = [];
  m[1].toUpperCase().split(',').forEach(function (part) {
    var r = part.split('-'), a = DAYS.indexOf(r[0].slice(0, 3)), b = r.length > 1 ? DAYS.indexOf(r[1].slice(0, 3)) : a;
    for (var i = a; a >= 0 && b >= 0; i = (i + 1) % 7) { if (days.indexOf(DAYS[i]) < 0) days.push(DAYS[i]); if (i === b) break; }
  });
  var pad = function (t) { return t.length === 4 ? '0' + t : t; };
  return { days: days, from: pad(m[2]), to: pad(m[3]) };
}

// ------------------------------------------------------------------ maintenance windows
/** Draws the windows and the options (notify.js calls it with the rest of the screen). */
export function renderTimes() {
  var plus = plusState();
  if (!plus) return;
  var admin = !!state.me.admin;
  $('nWindows').innerHTML = plus.windows.map(function (w, i) { return windowCard(w, i, admin); }).join('') +
    (admin ? '<button type="button" class="naddtile" id="nAddWindow">' + ic('plus') + '<span>Add a maintenance window</span></button>' : '') +
    (!plus.windows.length && !admin ? '<p class="muted">No maintenance window.</p>' : '');
  renderOptions(plus, admin);
}

function windowCard(w, i, admin) {
  var wk = parseWeekly(w.weekly), envs = (w.environments || '*').split(',').map(function (x) { return x.trim(); }).filter(Boolean);
  var when = wk ? '<span>Every</span> <span>' + wk.days.map(function (d) { return DAY_SHORT[d]; }).join(', ') + '</span> <span translate="no">' + esc(wk.from + '–' + wk.to) + '</span>'
    : '<span translate="no">' + esc((w.start || '').replace('T', ' ') + ' → ' + (w.end || '').replace('T', ' ')) + '</span>';
  return '<div class="nwin' + (admin ? ' click' : '') + '"' + (admin ? ' role="button" tabindex="0" data-win="' + i + '"' : '') + '>' +
    '<div class="nhead">' + nBadge('moon', 'indigo') + '<div class="nwho"><b>' + when + '</b>' + (w.reason ? '<span class="muted" translate="no">' + esc(w.reason) + '</span>' : '') + '</div>' +
    (w.activeNow ? '<span class="chip WARN">Now</span>' : '') + '</div><div class="ntags">' + envs.map(function (e) {
      return e === '*' ? '<span class="ntag">' + ic('globe', 'sm') + '<span>All environments</span></span>' : '<span class="ntag" translate="no">' + esc(e) + '</span>';
    }).join('') + '</div></div>';
}

/** Environment types and environments to choose a window's scope from. */
function scopes() {
  var out = [['*', 'All environments', 'globe', 'blue', true]], seen = {};
  ((state.fleet && state.fleet.instances) || []).forEach(function (x) {
    var t = (x.environment || '').toLowerCase();
    if (t && !seen[t]) { seen[t] = 1; out.push([t, t.toUpperCase(), 'layers', 'violet']); }
  });
  ((state.fleet && state.fleet.instances) || []).forEach(function (x) { out.push([x.id, x.label || x.id, 'server', 'indigo']); });
  return out;
}

function windowDialog(i) {
  var plus = plusState(), w = i === null ? { environments: '*', weekly: 'SUN 02:00-04:00' } : plus.windows[i];
  var wk = parseWeekly(w.weekly) || { days: [], from: '02:00', to: '04:00' }, once = !w.weekly && i !== null;
  formDialog({
    title: i === null ? 'Add a maintenance window' : 'Edit a maintenance window', icon: 'moon', color: 'indigo', ok: 'Done',
    body: '<div class="field"><label>Environments</label>' + chipPicker('wfEnv', scopes(), (w.environments || '*').split(',').map(function (x) { return x.trim(); })) + '</div>' +
      '<div class="nseg"><label><input type="radio" name="wfKind" value="weekly"' + (once ? '' : ' checked') + '><span>Every week</span></label>' +
      '<label><input type="radio" name="wfKind" value="once"' + (once ? ' checked' : '') + '><span>Once</span></label></div>' +
      '<div id="wfWeekly"><div class="field"><label>Days</label>' + chipPicker('wfDays', DAYS.map(function (d) { return [d, DAY_SHORT[d], null, null, true]; }), wk.days) + '</div>' +
      '<div class="npair"><input type="time" id="wfFrom" value="' + esc(wk.from) + '"><span>to</span><input type="time" id="wfTo" value="' + esc(wk.to) + '"></div></div>' +
      '<div id="wfOnce" class="npair"><input type="datetime-local" id="wfStart" value="' + esc(w.start || '') + '"><span>to</span><input type="datetime-local" id="wfEnd" value="' + esc(w.end || '') + '"></div>' +
      '<div class="field"><label>Reason</label><input id="wfReason" value="' + esc(w.reason || '') + '" placeholder="EBX upgrade"></div>',
    onOk: function (dlg) { return saveWindow(dlg, i, w); },
    onRemove: i === null ? null : function () { plus.windows.splice(i, 1); plusChanged(); }
  });
  var sync = function () {
    var weekly = document.querySelector('input[name=wfKind]:checked').value === 'weekly';
    $('wfWeekly').classList.toggle('hidden', !weekly);
    $('wfOnce').classList.toggle('hidden', weekly);
  };
  document.querySelectorAll('input[name=wfKind]').forEach(function (r) { r.onchange = sync; });
  sync();
}

function saveWindow(dlg, i, w) {
  var plus = plusState(), weekly = dlg.querySelector('input[name=wfKind]:checked').value === 'weekly';
  var envs = chipValues(dlg, 'wfEnv'), days = chipValues(dlg, 'wfDays');
  var d = { environments: envs.indexOf('*') >= 0 || !envs.length ? '*' : envs.join(', '), reason: $('wfReason').value.trim() };
  if (weekly) {
    if (!days.length) { dlg.querySelector('input[name=wfDays]').focus(); return false; }
    d.weekly = days.join(',') + ' ' + $('wfFrom').value + '-' + $('wfTo').value; d.start = ''; d.end = '';
  } else {
    if (!$('wfStart').value || !$('wfEnd').value || $('wfStart').value >= $('wfEnd').value) { $('wfEnd').focus(); return false; }
    d.weekly = ''; d.start = $('wfStart').value; d.end = $('wfEnd').value;
  }
  if (i === null) plus.windows.push(d); else plus.windows[i] = Object.assign(w, d);
  plusChanged();
  return true;
}

// ------------------------------------------------------------------ options
var LIMITS = ['10', '20', '50', '100', '0'];
var FLAPS = ['3', '4', '6', '10', '0'];
var TIMES = ['06:00', '07:00', '08:00', '09:00', '10:00', '12:00', '17:00'];

function renderOptions(plus, admin) {
  var o = plus.options, wk = (o.weeklySummary || '').trim().split(/\s+/);
  $('nWaits').innerHTML = plus.kinds.map(function (k) {
    var look = KIND_LOOK[k] || ['info', 'slate'];
    return '<div class="field nwait" data-kind="' + k + '"><label>' + nBadge(look[0], look[1], true) + '<span>' + KIND_NAMES[k] + '</span></label>' +
      '<input data-f="wait" value="' + esc(o.waits[k] || '') + '"' + (admin ? '' : ' disabled') + '></div>';
  }).join('');
  if (window.OBSF) window.OBSF.enhance($('nWaits'));
  $('noUrl').value = o.publicUrl || '';
  $('noLang').innerHTML = options(plus.languages.map(function (l) { return [l, LANG_NAMES[l]]; }), o.language || 'en');
  $('noWeeklyDay').innerHTML = options([['off', 'Off']].concat(DAYS.map(function (d) { return [d, DAY_LONG[d]]; })), wk[0] ? wk[0].slice(0, 3).toUpperCase() : 'off');
  $('noWeeklyTime').innerHTML = options(TIMES.map(function (t) { return [t, t]; }), wk[1] || '08:00');
  $('noLimit').innerHTML = options(LIMITS.map(function (n) { return [n, n === '0' ? 'No limit' : n + ' an hour']; }), o.hourlyLimit === null || o.hourlyLimit === undefined ? '20' : String(o.hourlyLimit));
  $('noFlap').innerHTML = options(FLAPS.map(function (n) { return [n, n === '0' ? 'Off' : n + ' times in an hour']; }), o.flapping === null || o.flapping === undefined ? '4' : String(o.flapping));
  $('noWindow').value = o.groupWindow || '';
  $('noBackoff').checked = o.repeatBackoff !== false;
  $('noAi').checked = !!o.aiSummary;
  ['noUrl', 'noLang', 'noWeeklyDay', 'noWeeklyTime', 'noLimit', 'noFlap', 'noWindow', 'noBackoff', 'noAi'].forEach(function (id) { $(id).disabled = !admin; });
  $('noWeeklyTime').classList.toggle('hidden', $('noWeeklyDay').value === 'off');
}

function optionChanged(e) {
  var o = plusState().options;
  var kind = e && e.target.closest && e.target.closest('[data-kind]');
  if (kind) { o.waits[kind.dataset.kind] = e.target.value; $('nDirty').classList.remove('hidden'); return; }
  o.publicUrl = $('noUrl').value.trim(); o.language = $('noLang').value; o.groupWindow = $('noWindow').value;
  o.weeklySummary = $('noWeeklyDay').value === 'off' ? '' : $('noWeeklyDay').value + ' ' + $('noWeeklyTime').value;
  o.hourlyLimit = Number($('noLimit').value); o.flapping = Number($('noFlap').value);
  o.repeatBackoff = $('noBackoff').checked; o.aiSummary = $('noAi').checked;
  $('noWeeklyTime').classList.toggle('hidden', $('noWeeklyDay').value === 'off');
  $('nDirty').classList.remove('hidden');
}

function openedWindow(e) {
  if (e.type === 'keydown' && e.key !== 'Enter' && e.key !== ' ') return;
  var t = e.target.closest('[data-win], #nAddWindow');
  if (!t || !state.me.admin) return;
  if (e.type === 'keydown') e.preventDefault();
  windowDialog(t.id === 'nAddWindow' ? null : Number(t.dataset.win));
}

/** Wiring done once at start (event handlers); main.js calls it. */
export function init() {
  $('nWindows').addEventListener('click', openedWindow);
  $('nWindows').addEventListener('keydown', openedWindow);
  $('nWaits').addEventListener('change', optionChanged);
  ['noUrl', 'noLang', 'noWeeklyDay', 'noWeeklyTime', 'noLimit', 'noFlap', 'noWindow', 'noBackoff', 'noAi'].forEach(function (id) {
    $(id).addEventListener('change', optionChanged);
  });
  $('noUrl').addEventListener('input', optionChanged);
}
