/* Shared building blocks of the sober screens (Alerts and Notifications, Data health): coloured icon badges, avatars,
 * a small form dialog, toggle chips, select options, and sections that open one at a time (accordion) with a one-line
 * summary when closed. Styles in notify.css (.nui scope). */
import { $, esc, grip, hider, ic } from './core.js';

/** A coloured square with an icon. */
export function nBadge(icon, color, small) {
  return '<span class="nbadge nb-' + color + (small ? ' sm' : '') + '">' + ic(icon, small ? 'sm' : '') + '</span>';
}

/**
 * A tile of a drill-down grid in the sober look: a coloured icon badge and the title, extra controls on the right, Hide
 * (brought back by the "Hidden" line above the grid) and the drag handle, a one-line hint, then the body. key: its data-key (order and size kept per person); span: 4, 6, 8 or 12.
 */
export function nTile(key, span, icon, color, title, hint, body, extra) {
  return '<section class="panel tile ntile span-' + span + '" data-key="' + esc(key) + '"><div class="th"><h3>' + nBadge(icon, color, true) +
    '<span>' + esc(title) + '</span></h3>' + (extra || '') + hider(title) + grip() + '</div>' + (hint ? '<div class="hint nthint">' + esc(hint) + '</div>' : '') +
    body + '</section>';
}

/**
 * The colour of a share used, changing with it: green up to 60 %, through amber at 85 % to red at 100 % (the bars turn
 * amber at 85 % and red at 95 %, so both tell the same story). A hue of the HSL wheel: 145 green, 40 amber, 0 red.
 */
export function shareHue(p) {
  p = Math.min(100, Math.max(0, p || 0));
  return Math.round(p <= 60 ? 145 : p <= 85 ? 145 - (p - 60) * 105 / 25 : 40 - (p - 85) * 40 / 15);
}
/** A point of the pie's top ellipse, deg clockwise from 12 o'clock; dy moves it down to the pie's bottom edge. */
function piePt(deg, dy) {
  var t = deg * Math.PI / 180;
  return (30 + 26 * Math.sin(t)).toFixed(2) + ',' + (19 - 13 * Math.cos(t) + (dy || 0)).toFixed(2);
}
/**
 * A 3D pie (inline SVG, a few shapes, the same for the disks and the memory): the share used as a slice from 12 o'clock, its visible edge darker, in the
 * colour of that share; the free share grey.
 */
export function pie3d(p) {
  var f = Math.min(1, Math.max(0, (p || 0) / 100)), h = shareHue(p), top = 'hsl(' + h + ',62%,50%)', side = 'hsl(' + h + ',60%,34%)';
  var deg = 360 * f, D = 8;
  var out = '<svg class="dk3d" viewBox="0 0 60 42" aria-hidden="true">' +
    // the whole pie: its edge, then its top (free share)
    '<path d="M4,19 v' + D + ' A26,13 0 0 0 56,' + (19 + D) + ' v-' + D + ' Z" style="fill:var(--pie-side)"/>' +
    '<ellipse cx="30" cy="' + (19 + D) + '" rx="26" ry="13" style="fill:var(--pie-side)"/>' +
    '<ellipse cx="30" cy="19" rx="26" ry="13" style="fill:var(--pie-empty);stroke:var(--pie-edge)" stroke-width=".8"/>';
  if (f >= 0.999) {
    out += '<path d="M4,19 v' + D + ' A26,13 0 0 0 56,' + (19 + D) + ' v-' + D + ' Z" fill="' + side + '"/>' +
      '<ellipse cx="30" cy="19" rx="26" ry="13" fill="' + top + '"/>';
  } else if (f > 0) {
    // the slice's edge shows where it covers the front half of the pie (90 to 270 degrees)
    var edge = Math.min(270, deg);
    if (edge > 90) {
      out += '<path d="M' + piePt(90) + ' A26,13 0 0 1 ' + piePt(edge) + ' L' + piePt(edge, D) + ' A26,13 0 0 0 ' + piePt(90, D) + ' Z" fill="' + side + '"/>';
    }
    out += '<path d="M30,19 L' + piePt(0) + ' A26,13 0 ' + (deg > 180 ? 1 : 0) + ' 1 ' + piePt(deg) + ' Z" fill="' + top + '"/>';
  }
  return out + '<ellipse cx="30" cy="16" rx="17" ry="5" fill="#fff" opacity=".18"/></svg>';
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

// ------------------------------------------------------------------ Standard or Advanced: what a tab shows
/** Is this box of an Advanced part set to something else than its default (the placeholder, or data-default)? */
function setAway(el) {
  if (el.closest('.hidden')) return false;
  if (el.type === 'checkbox' || el.type === 'radio') return el.dataset.default !== undefined && String(el.checked) !== el.dataset.default;
  if (el.type === 'password' || el.type === 'hidden' || el.type === 'button') return false;
  if (el.tagName === 'SELECT') return el.dataset.default !== undefined && el.value !== el.dataset.default;
  var v = el.value.trim();
  return v !== '' && v !== (el.placeholder || '').trim();
}

/**
 * A Configuration tab that shows its essentials (Standard) or everything (Advanced). Only what is shown changes: nothing
 * is saved, every tab opens in Standard, and values kept in Advanced parts stay as they are. Puts the header (choice,
 * one-line hint, Open all) at the top of the pane; parts marked .nadv show in Advanced only, .std-only in Standard only.
 * With a list of sections (.nacclist), they open one at a time and are numbered. The Advanced choice shows how many
 * Advanced settings differ from their defaults, so nothing set there is out of sight without notice.
 * o: { name, std, adv (hints), extra() (more Advanced settings in use, counted by the tab), summaries(), onMode(standard) }.
 */
export function viewPane(pane, o) {
  pane.classList.add('vpane', 'std');
  var hdr = document.createElement('div');
  hdr.className = 'nhdr vhdr';
  hdr.innerHTML = '<div class="nseg" role="radiogroup" aria-label="What this tab shows">' +
    '<label><input type="radio" name="vm-' + esc(o.name) + '" value="standard" checked><span>Standard</span></label>' +
    '<label title="Settings that differ from their defaults are counted here"><input type="radio" name="vm-' + esc(o.name) + '" value="advanced">' +
    '<span>Advanced<b class="vcount hidden" translate="no"></b></span></label></div>' +
    '<span class="hint std-only">' + o.std + '</span><span class="hint nadv">' + o.adv + '</span><span class="nfill"></span>' +
    '<button type="button" class="link vexpand">Open all</button>';
  pane.insertBefore(hdr, pane.firstChild);
  var list = pane.querySelector('.nacclist'), expand = hdr.querySelector('.vexpand');
  var shown = function () {
    if (!list) return [];
    var std = pane.classList.contains('std'), admin = !document.querySelector('.area-ro');
    return Array.prototype.filter.call(list.children, function (d) {
      return d.classList.contains('nacc') && !d.classList.contains('hidden') && !(std && d.classList.contains('nadv')) && !(d.classList.contains('admin-only') && !admin);
    });
  };
  if (list) accInit(list, expand, shown); else expand.classList.add('hidden');
  var count = function () {
    var n = 0;
    pane.querySelectorAll('.nadv input, .nadv select, .nadv textarea').forEach(function (el) { if (setAway(el)) n++; });
    n += o.extra ? o.extra() : 0;
    var b = hdr.querySelector('.vcount');
    b.textContent = n ? String(n) : '';
    b.classList.toggle('hidden', !n);
  };
  var refresh = function () {
    if (list) {
      var all = shown();
      accRefresh(all);
      if (all.length && !all.some(function (d) { return d.open; })) all[0].open = true;
    }
    if (o.summaries) o.summaries();
    count();
  };
  hdr.addEventListener('change', function (e) {
    if (e.target.name !== 'vm-' + o.name) return;
    pane.classList.toggle('std', e.target.value !== 'advanced');
    if (o.onMode) o.onMode(e.target.value !== 'advanced');
    refresh();
  });
  var queued = false;
  var later = function () { if (queued) return; queued = true; requestAnimationFrame(function () { queued = false; refresh(); }); };
  pane.addEventListener('input', later);
  pane.addEventListener('change', later);
  return { refresh: refresh };
}
