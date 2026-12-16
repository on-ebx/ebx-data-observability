/* Configuration > Alerts and Notifications, step 2: the people who get alerts and the on-call rotas, as cards edited
 * in a small dialog. Holds the draft of people, rotas, maintenance windows and options, saved with the rest of the
 * screen (notify.js reads plusForm; notifytimes.js draws the windows and options). */
import { $, esc, ic, state } from './core.js';
import { LANG_NAMES } from './notifyflow.js';
import { avatar, chipPicker, chipValues, formDialog, nBadge, options } from './uikit.js';

var plus = null;  // { people, rotas, windows, options, kinds, languages, hasPeople }

function copyOf(x) { return Object.assign({}, x); }

/** Takes the people, rotas, windows and options from GET /api/v1/notify. */
export function plusDraft(r) {
  plus = {
    people: (r.people || []).map(copyOf), rotas: (r.rotas || []).map(copyOf), windows: (r.maintenance || []).map(copyOf),
    options: Object.assign({ waits: {} }, r.options || {}), kinds: r.kinds || [], languages: r.languages || ['en', 'fr', 'es'],
    hasPeople: Array.isArray(r.people)
  };
  plus.options.waits = Object.assign({}, plus.options.waits || {});
}

/** The draft, for the other parts of the screen (they change its properties, never the draft itself). */
export function plusState() { return plus; }

/** What the screen saves (people only when this administrator could read them). */
export function plusForm() {
  if (!plus) return {};
  return { people: plus.hasPeople ? plus.people : null, rotas: plus.rotas, maintenance: plus.windows, options: plus.options };
}

/** The names routes may use besides destinations: rotas, then people. */
export function plusNames() {
  if (!plus) return { rotas: [], people: [] };
  return { rotas: plus.rotas.map(function (r) { return r.name; }).filter(Boolean), people: plus.people.map(function (p) { return p.name; }).filter(Boolean) };
}

/** Marks the screen as changed and draws it again (notify.js listens). */
export function plusChanged() {
  $('nDirty').classList.remove('hidden');
  document.dispatchEvent(new CustomEvent('obs-notify-redraw'));
}

// ------------------------------------------------------------------ drawing
/** Draws the people and rotas (notify.js calls it with the rest of the screen). */
export function renderPeople() {
  if (!plus) return;
  var admin = !!state.me.admin;
  $('nPeople').classList.toggle('hidden', !plus.hasPeople);
  $('nPeople').innerHTML = plus.people.map(function (p, i) {
    return '<div class="nperson' + (admin ? ' click' : '') + '"' + (admin ? ' role="button" tabindex="0" data-person="' + i + '"' : '') + '>' + avatar(p.name) +
      '<div class="nwho"><b translate="no">' + esc(p.name || '-') + '</b><span class="muted" translate="no">' + esc(p.email || '') + '</span>' +
      '<div class="ntags">' + (p.language ? '<span class="ntag">' + ic('globe', 'sm') + '<span>' + LANG_NAMES[p.language] + '</span></span>' : '') +
      (p.quietHours ? '<span class="ntag">' + ic('moon', 'sm') + '<span translate="no">' + esc(p.quietHours) + '</span></span>' : '') +
      (p.weeklySummary ? '<span class="ntag">' + ic('chart', 'sm') + '<span>Weekly summary</span></span>' : '') + '</div></div></div>';
  }).join('') + (admin ? '<button type="button" class="naddtile" id="nAddPerson">' + ic('plus') + '<span>Add a person</span></button>' : '');
  $('nRotas').innerHTML = plus.rotas.map(function (r, i) { return rotaCard(r, i, admin); }).join('') +
    (admin && plus.people.length ? '<button type="button" class="naddtile" id="nAddRota">' + ic('plus') + '<span>Add an on-call rota</span></button>' : '');
}

function rotaCard(r, i, admin) {
  var names = (r.people || '').split(',').map(function (x) { return x.trim(); }).filter(Boolean);
  return '<div class="nrota' + (admin ? ' click' : '') + '"' + (admin ? ' role="button" tabindex="0" data-rota="' + i + '"' : '') + '>' +
    '<div class="nhead">' + nBadge('rota', 'pink') + '<b translate="no">' + esc(r.name || '-') + '</b></div>' +
    '<div class="nchain">' + names.map(function (n) {
      return '<span class="nlink' + (n === r.onCallNow ? ' oncall' : '') + '" title="' + esc(n) + '">' + avatar(n, true) + '</span>';
    }).join('<span class="narrow">' + ic('chev', 'sm') + '</span>') + '</div>' +
    (r.onCallNow ? '<div class="ndetail"><span>On call now:</span> <b translate="no">' + esc(r.onCallNow) + '</b></div>' : '') +
    '<div class="ndetail"><span>' + (r.rotate === 'daily' ? 'Turns every day' : 'Turns every week') + '</span></div></div>';
}

// ------------------------------------------------------------------ editing
function personDialog(i) {
  var p = i === null ? { name: '', email: '' } : plus.people[i];
  var others = plus.people.filter(function (x) { return x !== p && x.name; }).map(function (x) { return [x.name, x.name]; });
  var q = (p.quietHours || '').split('-');
  var langs = [['', 'Default']].concat(plus.languages.map(function (l) { return [l, LANG_NAMES[l]]; }));
  formDialog({
    title: i === null ? 'Add a person' : 'Edit a person', icon: 'users', color: 'violet', ok: 'Done',
    body: '<div class="row"><div class="field"><label>Name</label><input id="pfName" required maxlength="60" value="' + esc(p.name) + '" translate="no"></div>' +
      '<div class="field"><label>Email</label><input id="pfEmail" required type="email" value="' + esc(p.email) + '" placeholder="name@company.com" translate="no"></div></div>' +
      '<div class="row"><div class="field"><label>Sign-in</label><input id="pfLogin" value="' + esc(p.login || '') + '" translate="no"><div class="hint">So they can open My notifications.</div></div>' +
      '<div class="field"><label>Language</label><select id="pfLang">' + options(langs, p.language || '') + '</select></div></div>' +
      '<label class="ntog"><input type="checkbox" id="pfQuiet"' + (p.quietHours ? ' checked' : '') + '><span>Quiet hours</span></label>' +
      '<div class="npair" id="pfQuietBox"><input type="time" id="pfFrom" value="' + esc(q[0] || '22:00') + '"><span>to</span><input type="time" id="pfTo" value="' + esc(q[1] || '07:00') + '"></div>' +
      '<div class="row"><div class="field"><label>Manager</label><select id="pfManager">' + options([['', 'Nobody']].concat(others), p.manager || '') + '</select></div></div>' +
      '<label class="ntog"><input type="checkbox" id="pfWeekly"' + (p.weeklySummary ? ' checked' : '') + '><span>Send the weekly health summary</span></label>',
    onOk: function () { return savePerson(i, p); },
    onRemove: i === null ? null : function () { plus.people.splice(i, 1); plusChanged(); }
  });
  var sync = function () { $('pfQuietBox').classList.toggle('hidden', !$('pfQuiet').checked); };
  $('pfQuiet').onchange = sync;
  sync();
}

function savePerson(i, p) {
  var name = $('pfName').value.trim(), email = $('pfEmail').value.trim();
  if (!name || /,/.test(name)) { $('pfName').reportValidity(); return false; }
  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) { $('pfEmail').reportValidity(); return false; }
  var d = { name: name, email: email, login: $('pfLogin').value.trim(), language: $('pfLang').value, manager: $('pfManager').value,
    quietHours: $('pfQuiet').checked ? $('pfFrom').value + '-' + $('pfTo').value : '', weeklySummary: $('pfWeekly').checked };
  if (i === null) plus.people.push(d); else plus.people[i] = Object.assign(p, d);
  plusChanged();
  return true;
}

function rotaDialog(i) {
  var r = i === null ? { name: '', people: '', rotate: 'weekly', escalateAfter: '15m' } : plus.rotas[i];
  var chosen = (r.people || '').split(',').map(function (x) { return x.trim(); }).filter(Boolean);
  var people = plus.people.filter(function (x) { return x.name; }).map(function (x) { return [x.name, x.name, 'users', 'teal']; });
  formDialog({
    title: i === null ? 'Add an on-call rota' : 'Edit an on-call rota', icon: 'rota', color: 'pink', ok: 'Done',
    body: '<div class="field"><label>Name</label><input id="rfName" required maxlength="60" value="' + esc(r.name) + '" placeholder="Night on call" translate="no"></div>' +
      '<div class="field"><label>People, in turn</label>' + chipPicker('rfPeople', people, chosen) + '</div>' +
      '<div class="row"><div class="field"><label>Turns</label><div class="nseg"><label><input type="radio" name="rfRotate" value="weekly"' + (r.rotate === 'daily' ? '' : ' checked') + '><span>Every week</span></label>' +
      '<label><input type="radio" name="rfRotate" value="daily"' + (r.rotate === 'daily' ? ' checked' : '') + '><span>Every day</span></label></div></div>' +
      '<div class="field"><label>First turn starts</label><input type="datetime-local" id="rfStart" value="' + esc(r.start || '') + '"></div></div>' +
      '<div class="row"><div class="field"><label>Escalate after</label><input data-f="escalateAfter" value="' + esc(r.escalateAfter || '') + '"></div>' +
      '<div class="field"><label>Then call</label><select id="rfManager">' + options([['', 'The manager of the person on call']].concat(people.map(function (x) { return [x[0], x[1]]; })), r.manager || '') + '</select></div></div>',
    onOk: function (dlg) {
      var name = $('rfName').value.trim(), ppl = chipValues(dlg, 'rfPeople');
      if (!name || /,/.test(name) || !ppl.length) { $('rfName').reportValidity(); return false; }
      var d = { name: name, people: ppl.join(', '), rotate: dlg.querySelector('input[name=rfRotate]:checked').value, start: $('rfStart').value,
        escalateAfter: dlg.querySelector('[data-f=escalateAfter]').value, manager: $('rfManager').value };
      if (i === null) plus.rotas.push(d); else plus.rotas[i] = Object.assign(r, d);
      plusChanged();
      return true;
    },
    onRemove: i === null ? null : function () { plus.rotas.splice(i, 1); plusChanged(); }
  });
}

function openedCard(e) {
  if (e.type === 'keydown' && e.key !== 'Enter' && e.key !== ' ') return;
  var t = e.target.closest('[data-person], [data-rota], #nAddPerson, #nAddRota');
  if (!t || !state.me.admin) return;
  if (e.type === 'keydown') e.preventDefault();
  if (t.id === 'nAddPerson') personDialog(null);
  else if (t.id === 'nAddRota') rotaDialog(null);
  else if (t.dataset.person !== undefined) personDialog(Number(t.dataset.person));
  else rotaDialog(Number(t.dataset.rota));
}

/** Wiring done once at start (event handlers); main.js calls it. */
export function init() {
  ['nPeople', 'nRotas'].forEach(function (id) {
    $(id).addEventListener('click', openedCard);
    $(id).addEventListener('keydown', openedCard);
  });
}
