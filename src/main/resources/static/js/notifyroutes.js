/* Configuration > Alerts and Notifications, Who gets what: a compact table with a row per environment type, the
 * names to tap for critical alerts and for warnings, delivery by kind of alert (Advanced), ready-made setups and Copy
 * from. Works on the draft of notify.js, reached through the context it binds (bindRoutes). */
import { $, esc, ic, state, toast } from './core.js';
import { DEST_LOOK, KIND_LOOK, KIND_NAMES } from './notifyflow.js';
import { formDialog, nBadge } from './uikit.js';
import { plusNames } from './notifyplus.js';

/** { draft(), data(), advanced(), names(), dirty() } from notify.js */
var nr = null;

/** notify.js gives this module its draft and helpers once, at start. */
export function bindRoutes(ctx) { nr = ctx; }

/** A compact table: a row per environment type, the names to tap for critical alerts and for warnings. */
export function renderRoutes(admin) {
  var names = nr.names();
  var all = nr.draft().routes['*'];
  var rows = (nr.data().routes || []).slice();
  if (!rows.some(function (x) { return x.environmentType === '*'; })) rows.push({ environmentType: '*', environments: [] });
  var types = rows.map(function (x) { return x.environmentType; });
  $('nRoutes').innerHTML = !names.length ? '<p class="muted">Add a destination first.</p>' :
    '<div class="nrgrid' + (nr.advanced() ? ' adv' : '') + '"><div class="nrh">Environment type</div><div class="nrh nsev crit">' + ic('siren', 'sm') + '<span>Critical alerts</span></div>' +
    '<div class="nrh nsev warn">' + ic('warn', 'sm') + '<span>Warnings</span></div>' + (nr.advanced() ? '<div class="nrh">By kind of alert</div>' : '') +
    rows.map(function (x) {
      var t = x.environmentType, own = nr.draft().routes[t], use = own || all, follow = t !== '*' && !own;
      return '<div class="nrenv' + (follow ? ' nfollow' : '') + '">' + nBadge(t === '*' ? 'globe' : 'layers', t === '*' ? 'blue' : 'violet', true) +
        '<div class="nwho">' + (t === '*' ? '<b>All other environments</b>' : '<b translate="no">' + esc(t.toUpperCase()) + '</b>') +
        (x.environments && x.environments.length ? '<small class="muted" translate="no">' + esc(x.environments.join(', ')) + '</small>' : '') +
        (follow ? '<small class="muted">Same as all other environments</small>' : '') + (admin && nr.advanced() ? copySelect(t, types) : '') + '</div></div>' +
        '<div class="nrcell' + (follow ? ' nfollow' : '') + '" data-label="Critical alerts">' + routeCell(t, 'critical', use, names, admin) + '</div>' +
        '<div class="nrcell' + (follow ? ' nfollow' : '') + '" data-label="Warnings">' + routeCell(t, 'warning', use, names, admin) + '</div>' +
        (nr.advanced() ? '<div class="nrcell">' + kindsCell(t, use, admin) + '</div>' : '');
    }).join('') + '</div>';
}

/** The look of a name in the routes: its destination kind, or rota, or person. */
function lookOf(n) {
  var d = nr.draft().dests.filter(function (x) { return x.name.toLowerCase() === n.toLowerCase(); })[0];
  if (d) return DEST_LOOK[d.type] || ['send', 'slate'];
  return plusNames().rotas.indexOf(n) >= 0 ? DEST_LOOK.rota : DEST_LOOK.person;
}

function routeCell(t, sev, use, names, admin) {
  return '<div class="nchips">' + names.map(function (n) {
    var on = (use[sev] || []).some(function (v) { return v.toLowerCase() === n.toLowerCase(); }), look = lookOf(n);
    return '<label class="nchip"><input type="checkbox" data-nt="' + esc(t) + '" data-ns="' + sev + '" value="' + esc(n) + '"' + (on ? ' checked' : '') + (admin ? '' : ' disabled') + '>' +
      nBadge(look[0], look[1], true) + '<span translate="no">' + esc(n) + '</span></label>';
  }).join('') + (use[sev] && use[sev].length ? '' : '<span class="muted nnone">Dashboard only</span>') + '</div>';
}

var MODE_NAMES = { now: 'At once', digest: 'In the digest', dashboard: 'Dashboard only' };

/** The kinds of alert with their own delivery in this route, and the button to choose them. */
function kindsCell(t, use, admin) {
  var d = use.delivery || {};
  var set = Object.keys(d).map(function (k) {
    var look = KIND_LOOK[k] || ['info', 'slate'];
    return '<span class="ntag" title="' + esc(MODE_NAMES[d[k]] || d[k]) + '">' + nBadge(look[0], look[1], true) + '<span><span>' + esc(KIND_NAMES[k] || k) + '</span>: <span>' + esc(MODE_NAMES[d[k]] || d[k]) + '</span></span></span>';
  }).join('');
  return '<div class="ntags">' + (set || '<span class="muted">As usual</span>') + (admin ? '<button type="button" class="link" data-nkinds="' + esc(t) + '">Choose</button>' : '') + '</div>';
}

function copySelect(t, types) {
  var others = types.filter(function (x) { return x !== t; });
  return others.length ? '<select class="ncopy" aria-label="Copy from" data-ncopy="' + esc(t) + '"><option value="">Copy from...</option>' +
    others.map(function (o) { return '<option value="' + esc(o) + '"' + (o === '*' ? '>All other environments' : ' translate="no">' + esc(o)) + '</option>'; }).join('') + '</select>' : '';
}

export function tickRoute(input) {
  var t = input.dataset.nt, sev = input.dataset.ns;
  // a row that followed all other environments gets its own choice, starting from theirs
  if (!nr.draft().routes[t]) {
    nr.draft().routes[t] = routeCopy(nr.draft().routes['*']);
  }
  var list = nr.draft().routes[t][sev].filter(function (v) { return v.toLowerCase() !== input.value.toLowerCase(); });
  if (input.checked) list.push(input.value);
  nr.draft().routes[t][sev] = list;
  renderRoutes(!!state.me.admin);
  nr.dirty();
}

function routeCopy(r) {
  return { critical: r.critical.slice(), warning: r.warning.slice(), delivery: Object.assign({}, r.delivery || {}) };
}

/** A row takes the choices of another row (Copy from). */
export function copyRoute(sel) {
  var t = sel.dataset.ncopy, from = sel.value;
  if (!from) return;
  nr.draft().routes[t] = routeCopy(nr.draft().routes[from] || nr.draft().routes['*']);
  renderRoutes(!!state.me.admin);
  nr.dirty();
}

/** Per kind of alert, in this row: as usual, at once, in the digest, or on the dashboard only. */
export function kindsDialog(t) {
  var r = nr.draft().routes[t] || nr.draft().routes['*'], d = r.delivery || {};
  formDialog({
    title: 'By kind of alert', icon: 'gear', color: 'amber', ok: 'Done',
    body: '<p class="hint">As usual: critical alerts at once, warnings by email in the digest.</p><div class="nkindsel">' + Object.keys(KIND_NAMES).map(function (k) {
      var look = KIND_LOOK[k];
      return '<div class="field"><label>' + nBadge(look[0], look[1], true) + '<span>' + KIND_NAMES[k] + '</span></label><select data-nk="' + k + '"><option value="">As usual</option>' +
        Object.keys(MODE_NAMES).map(function (m) { return '<option value="' + m + '"' + (d[k] === m ? ' selected' : '') + '>' + MODE_NAMES[m] + '</option>'; }).join('') + '</select></div>';
    }).join('') + '</div>',
    onOk: function (dlg) {
      var own = nr.draft().routes[t] || (nr.draft().routes[t] = routeCopy(nr.draft().routes['*']));
      own.delivery = {};
      dlg.querySelectorAll('[data-nk]').forEach(function (x) { if (x.value) own.delivery[x.dataset.nk] = x.value; });
      renderRoutes(!!state.me.admin);
      nr.dirty();
      return true;
    }
  });
}

/** Ready-made setups: every destination ticked in a pattern that suits most teams. */
var PRESETS = {
  critical: function (all) { return { '*': { critical: all, warning: [], delivery: {} } }; },
  everything: function (all) { return { '*': { critical: all, warning: all, delivery: {} } }; },
  production: function (all) {
    var out = { '*': { critical: all, warning: [], delivery: { logs: 'dashboard', data: 'digest' } } };
    (nr.data().routes || []).forEach(function (x) {
      if (/prod/i.test(x.environmentType)) out[x.environmentType] = { critical: all, warning: all, delivery: { logs: 'digest' } };
    });
    return out;
  }
};

export function applyRoutePreset(name) {
  var all = nr.draft().dests.map(function (d) { return d.name; });
  if (!all.length) { toast('Add a destination first.', true); return; }
  var r = PRESETS[name](all);
  Object.keys(nr.draft().routes).forEach(function (t) { nr.draft().routes[t] = null; });
  Object.keys(r).forEach(function (t) { nr.draft().routes[t] = r[t]; });
  renderRoutes(!!state.me.admin);
  nr.dirty();
}

/** Renames (or, with to null, removes) a destination in every route. */
export function renameInRoutes(from, to) {
  Object.keys(nr.draft().routes).forEach(function (t) {
    var r = nr.draft().routes[t];
    if (!r) return;
    ['critical', 'warning'].forEach(function (sev) {
      r[sev] = r[sev].map(function (v) { return v.toLowerCase() === from.toLowerCase() ? to : v; }).filter(Boolean);
    });
  });
}
