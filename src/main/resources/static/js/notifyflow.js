/* Configuration > Alerts and Notifications as sections that open one at a time, in setup order, each with a one-line
 * summary when closed; and what the sections share: coloured icon badges, avatars, the names of kinds and languages,
 * and a small form dialog. */
import { $, esc, ic, state } from './core.js';

export var KIND_NAMES = { ebx: 'EBX', database: 'Database', memory: 'Memory', threads: 'Threads', disk: 'Disk', license: 'License',
  logs: 'Logs', data: 'Data', failover: 'Failover', other: 'Other' };
export var KIND_LOOK = { ebx: ['server', 'indigo'], database: ['db', 'teal'], memory: ['mem', 'blue'], threads: ['cpu', 'orange'], disk: ['box', 'slate'],
  license: ['key', 'amber'], logs: ['file', 'slate'], data: ['table', 'green'], failover: ['swap', 'rose'], other: ['info', 'slate'] };
export var LANG_NAMES = { en: 'English', fr: 'French', es: 'Spanish' };
/** icon and colour of each kind of destination, and of rotas and people when they are ticked in the routes */
export var DEST_LOOK = { email: ['mail', 'blue'], teams: ['chat', 'indigo'], 'teams-legacy': ['chat', 'indigo'], slack: ['hash', 'magenta'],
  webhook: ['plug', 'orange'], rota: ['rota', 'pink'], person: ['users', 'teal'] };

/** A coloured square with an icon. */
export function nBadge(icon, color, small) {
  return '<span class="nbadge nb-' + color + (small ? ' sm' : '') + '">' + ic(icon, small ? 'sm' : '') + '</span>';
}

var AVATAR_COLORS = ['violet', 'teal', 'blue', 'orange', 'pink', 'green', 'indigo', 'amber'];

/** A round avatar with the initials of a name, always the same colour for the same name. */
export function avatar(name, small) {
  var n = String(name || '?').trim(), h = 0;
  for (var i = 0; i < n.length; i++) h = (h * 31 + n.charCodeAt(i)) % 997;
  var parts = n.split(/\s+/), ini = (parts[0][0] || '?') + (parts.length > 1 ? parts[parts.length - 1][0] : '');
  return '<span class="navatar nb-' + AVATAR_COLORS[h % AVATAR_COLORS.length] + (small ? ' sm' : '') + '" aria-hidden="true" translate="no">' + esc(ini.toUpperCase()) + '</span>';
}

/**
 * A small form in a dialog: o = { title, icon, color, body (HTML), ok (button text), onOk(dlg) returns false to stay open,
 * onRemove (optional) }. Returns the dialog, already open.
 */
export function formDialog(o) {
  var dlg = $('nFormDlg');
  if (!dlg) {
    dlg = document.createElement('dialog');
    dlg.id = 'nFormDlg';
    dlg.className = 'alertdlg nwiz nform';
    document.body.appendChild(dlg);
  }
  dlg.innerHTML = '<h3>' + nBadge(o.icon, o.color, true) + '<span>' + esc(o.title) + '</span></h3>' + o.body +
    '<div class="row nwbar">' + (o.onRemove ? '<div class="auto"><button type="button" class="danger" id="nfRemove">' + ic('trash', 'sm') + 'Remove</button></div>' : '') +
    '<div class="nfill"></div><div class="auto"><button type="button" class="secondary" id="nfCancel">Cancel</button></div>' +
    '<div class="auto"><button type="button" id="nfOk">' + ic('check', 'sm') + esc(o.ok || 'Done') + '</button></div></div>';
  $('nfCancel').onclick = function () { dlg.close(); };
  $('nfOk').onclick = function () { if (o.onOk(dlg) !== false) dlg.close(); };
  if (o.onRemove) $('nfRemove').onclick = function () { o.onRemove(); dlg.close(); };
  if (window.OBSF) window.OBSF.enhance(dlg);
  dlg.showModal();
  var first = dlg.querySelector('input:not([type=checkbox]), select');
  if (first) setTimeout(function () { first.focus(); }, 0);
  return dlg;
}

/** Toggle chips for a list of values: [[value, label, icon, color]]; the ticked ones are in chosen. */
export function chipPicker(name, items, chosen) {
  return '<div class="nchips">' + items.map(function (x) {
    var on = chosen.some(function (c) { return String(c).toLowerCase() === String(x[0]).toLowerCase(); });
    return '<label class="nchip"><input type="checkbox" name="' + name + '" value="' + esc(x[0]) + '"' + (on ? ' checked' : '') + '>' +
      (x[2] ? nBadge(x[2], x[3], true) : '') + '<span' + (x[4] ? '' : ' translate="no"') + '>' + esc(x[1]) + '</span></label>';
  }).join('') + '</div>';
}

/** The values ticked in a chip picker of this dialog. */
export function chipValues(root, name) {
  return Array.prototype.map.call(root.querySelectorAll('input[name="' + name + '"]:checked'), function (x) { return x.value; });
}

/** Options of a select: [[value, label]], with the current value kept when it is not one of them. */
export function options(list, value) {
  var has = list.some(function (x) { return String(x[0]) === String(value === null || value === undefined ? '' : value); });
  return (has || value === null || value === undefined || value === '' ? '' : '<option value="' + esc(value) + '" selected translate="no">' + esc(value) + '</option>') +
    list.map(function (x) { return '<option value="' + esc(x[0]) + '"' + (String(x[0]) === String(value) ? ' selected' : '') + '>' + esc(x[1]) + '</option>'; }).join('');
}

// ------------------------------------------------------------------ the sections, one open at a time
/** The sections of this mode (Standard leaves out the advanced ones) and role (Check is for administrators). */
function visibleSections() {
  var std = document.querySelector('.nflowpane').classList.contains('std'), admin = !!state.me.admin;
  return Array.prototype.filter.call(document.querySelectorAll('#nAcc > .nacc'), function (d) {
    return !(std && d.classList.contains('nadv')) && !(!admin && d.classList.contains('admin-only'));
  });
}

/** Numbers the sections shown (Standard has fewer) and hides Continue on the last one. */
export function refreshAcc() {
  var shown = visibleSections();
  shown.forEach(function (d, i) {
    d.querySelector('.nnum').textContent = String(i + 1);
    var next = d.querySelector('[data-nnext]');
    if (next) next.classList.toggle('hidden', i === shown.length - 1);
  });
}

/** The one-line summary shown on a closed section (HTML, values already escaped). */
export function setSummary(key, html) {
  var el = $('nSum-' + key);
  if (el) el.innerHTML = html;
}

/** Marks a section as set up (its number turns green while it is closed). */
export function setDone(key, done) {
  var d = document.querySelector('#nAcc > .nacc[data-sec="' + key + '"]');
  if (d) d.classList.toggle('done', !!done);
}

/** Opens one section and closes the others (the setup goes top to bottom). */
export function openSection(d) {
  document.querySelectorAll('#nAcc > .nacc').forEach(function (x) { if (x !== d) x.open = false; });
  d.open = true;
  d.querySelector('summary').scrollIntoView({ block: 'nearest', behavior: 'smooth' });
}

function continued(b) {
  var shown = visibleSections(), cur = b.closest('.nacc'), i = shown.indexOf(cur);
  if (i >= 0 && i < shown.length - 1) openSection(shown[i + 1]);
}

/** Opens every section, or closes them all again. */
function expandAll() {
  var all = document.querySelectorAll('#nAcc > .nacc'), open = $('nExpand').dataset.open !== '1';
  all.forEach(function (d) { if (open) d.removeAttribute('name'); else d.setAttribute('name', 'nacc'); d.open = open; });
  if (!open && all.length) all[0].open = true;
  $('nExpand').dataset.open = open ? '1' : '';
  $('nExpand').textContent = open ? 'Close all' : 'Open all';
}

/** Wiring done once at start (event handlers); main.js calls it. */
export function init() {
  $('nAcc').addEventListener('click', function (e) { var b = e.target.closest('[data-nnext]'); if (b) continued(b); });
  // browsers without exclusive details: opening one closes the others, unless all were opened on purpose
  $('nAcc').addEventListener('toggle', function (e) {
    var d = e.target;
    if (d.classList && d.classList.contains('nacc') && d.open && $('nExpand').dataset.open !== '1') {
      document.querySelectorAll('#nAcc > .nacc').forEach(function (x) { if (x !== d) x.open = false; });
    }
  }, true);
  $('nExpand').onclick = expandAll;
}
