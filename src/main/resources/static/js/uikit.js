/* Shared building blocks of the sober screens (Alerts and Notifications, Data health): coloured icon badges, avatars,
 * a small form dialog, toggle chips, select options, and sections that open one at a time (accordion) with a one-line
 * summary when closed. Styles in notify.css (.nui scope). */
import { $, esc, ic } from './core.js';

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

// ------------------------------------------------------------------ sections that open one at a time
/** Numbers the shown sections of a list (details.nacc) and hides Continue on the last one. */
export function accRefresh(shown) {
  shown.forEach(function (d, i) {
    d.querySelector('.nnum').textContent = String(i + 1);
    var next = d.querySelector('[data-nnext]');
    if (next) next.classList.toggle('hidden', i === shown.length - 1);
  });
}

/** The one-line summary shown on a closed section (HTML, values already escaped). */
export function accSummary(id, html) {
  var el = $(id);
  if (el) el.innerHTML = html;
}

/** Marks a section as set up (its number turns green while it is closed). */
export function accDone(list, key, done) {
  var d = list.querySelector('.nacc[data-sec="' + key + '"]');
  if (d) d.classList.toggle('done', !!done);
}

/** Opens one section of the list and closes the others. */
export function accOpen(list, d) {
  list.querySelectorAll('.nacc').forEach(function (x) { if (x !== d) x.open = false; });
  d.open = true;
  d.querySelector('summary').scrollIntoView({ block: 'nearest', behavior: 'smooth' });
}

/**
 * Wires a list of sections: Continue opens the next shown one, opening one closes the others (also in browsers without
 * exclusive details), and the expand button opens or closes them all. shown() gives the sections of the current mode.
 */
export function accInit(list, expand, shown) {
  list.addEventListener('click', function (e) {
    var b = e.target.closest('[data-nnext]');
    if (!b) return;
    var all = shown(), i = all.indexOf(b.closest('.nacc'));
    if (i >= 0 && i < all.length - 1) accOpen(list, all[i + 1]);
  });
  list.addEventListener('toggle', function (e) {
    var d = e.target;
    if (d.classList && d.classList.contains('nacc') && d.open && expand.dataset.open !== '1') {
      list.querySelectorAll('.nacc').forEach(function (x) { if (x !== d) x.open = false; });
    }
  }, true);
  expand.onclick = function () {
    var secs = list.querySelectorAll('.nacc'), open = expand.dataset.open !== '1';
    secs.forEach(function (d) { if (open) d.removeAttribute('name'); else d.setAttribute('name', d.dataset.group || 'nacc'); d.open = open; });
    if (!open && secs.length) secs[0].open = true;
    expand.dataset.open = open ? '1' : '';
    expand.textContent = open ? 'Close all' : 'Open all';
  };
}
