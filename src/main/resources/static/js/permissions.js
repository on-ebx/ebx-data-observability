/* Configuration > Users and permissions, the Permissions section: for each screen area and role, three icon buttons
 * (read-write, read-only, hidden), one click each, and for a feature (Download logs) allowed or not; a cell changed
 * from its saved value is highlighted until saved. The rows come in three groups (screens, the Configuration panes,
 * features); the Configuration group folds to one line with a count per level, and opens by itself when one of its
 * cells is changed. Also works out what a person with several roles may do (the most of their roles).
 * The edits are kept by users.js, which saves everything at once. */
import { esc, ic } from './core.js';

/** The three levels: [value, icon, label]. */
export var PERM_LEVELS = [['rw', 'edit', 'Read-write'], ['ro', 'eye', 'Read-only'], ['hidden', 'eyeoff', 'Hidden']];
/** A feature (Download logs): allowed or not. */
var FEATURE_LEVELS = [['rw', 'check', 'Allowed'], ['hidden', 'lock', 'Not allowed']];
/** The roles: [value, label, icon]; each has its colour (.role-admin, .role-operator, .role-viewer in uikit.css). */
export var ROLES = [['admin', 'Administrator', 'gear'], ['operator', 'Operator', 'zap'], ['viewer', 'Viewer', 'eye']];
var ROLE_TITLES = { admin: 'Administrator', operator: 'Operator', viewer: 'Viewer' };
var PERM_RANK = { hidden: 0, ro: 1, rw: 2 };
/** The Configuration group is folded (the screen remembers it while open). */
var folded = true;

function permLevel(v, feature) { return (feature ? FEATURE_LEVELS : PERM_LEVELS).filter(function (l) { return l[0] === v; })[0]; }

/** The group of a row: screens, config (the Configuration panes) or features. */
function group(a) { return a.configPane ? 'config' : a.feature ? 'features' : 'screens'; }

/** The value now: the edit not saved yet, or the saved one. */
function now(m, edits, role, a) { var e = edits[role] && edits[role][a.area]; return e || a.roles[role].access; }

function cell(area, role, c, value, feature) {
  var changed = value !== c.access;
  if (!c.editable) {
    var f = permLevel(c.access, feature);
    return '<td><span class="permfix perm-' + esc(c.access) + '" title="' + esc(f[2]) + '" aria-label="' + esc(f[2]) + '">' + ic(f[1], 'sm') + '</span></td>';
  }
  return '<td><span class="permseg' + (changed ? ' chgval' : '') + '" role="radiogroup" aria-label="' + esc(ROLE_TITLES[role]) + '">' +
    c.choices.map(function (v) {
      var l = permLevel(v, feature);
      return '<button type="button" class="permbtn perm-' + v + (v === value ? ' on' : '') + '" data-parea="' + esc(area) + '" data-prole="' + esc(role) + '" data-pv="' + v + '"' +
        ' role="radio" aria-checked="' + (v === value) + '" title="' + esc(l[2]) + (v === c.defaultAccess ? ' *' : '') + '" aria-label="' + esc(l[2]) + '">' + ic(l[1], 'sm') + '</button>';
    }).join('') + '</span></td>';
}

/** The folded Configuration line of one role: how many panes at each level. */
function summary(m, edits, role, rows) {
  return '<td><span class="permsum">' + PERM_LEVELS.map(function (l) {
    var n = rows.filter(function (a) { return now(m, edits, role, a) === l[0]; }).length;
    return n ? '<span class="perm-' + l[0] + '" title="' + esc(l[2]) + '">' + ic(l[1], 'sm') + '<b>' + n + '</b></span>' : '';
  }).join('') + '</span></td>';
}

function groupRow(m, edits, key, label, rows) {
  var foldable = key === 'config', changed = rows.some(function (a) { return m.roles.some(function (r) { return now(m, edits, r, a) !== a.roles[r].access; }); });
  var head = foldable
    ? '<button type="button" class="link permfold" data-pfold aria-expanded="' + !folded + '">' + ic(folded ? 'chev' : 'chevd', 'sm') + '<span>' + esc(label) + '</span></button>'
    : '<span>' + esc(label) + '</span>';
  return '<tr class="permgrp' + (changed ? ' chg' : '') + '"><th scope="rowgroup">' + head + ' <span class="ncount">' + rows.length + '</span></th>' +
    (foldable && folded ? m.roles.map(function (r) { return summary(m, edits, r, rows); }).join('') : '<td colspan="' + m.roles.length + '"></td>') + '</tr>';
}

/**
 * Draws the table into head and rows: m = the server's matrix ({roles, areas}), edits = {role: {area: value}} not
 * saved yet.
 */
export function drawPermissions(head, rows, m, edits) {
  head.innerHTML = '<tr><th>Screen area</th>' + m.roles.map(function (r) {
    var x = ROLES.filter(function (y) { return y[0] === r; })[0];
    return '<th><span class="permrole">' + ic(x[2], 'sm') + '<span>' + esc(ROLE_TITLES[r]) + '</span></span></th>';
  }).join('') + '</tr>';
  var groups = [['screens', 'Screens'], ['config', 'Configuration'], ['features', 'Features']];
  rows.innerHTML = groups.map(function (g) {
    var list = m.areas.filter(function (a) { return group(a) === g[0]; });
    if (!list.length) return '';
    var body = g[0] === 'config' && folded ? '' : list.map(function (a) {
      return '<tr' + (a.configPane ? ' class="permsub"' : '') + '><td>' + esc(a.title) + '</td>' + m.roles.map(function (r) {
        return cell(a.area, r, a.roles[r], now(m, edits, r, a), a.feature);
      }).join('') + '</tr>';
    }).join('');
    return groupRow(m, edits, g[0], g[1], list) + body;
  }).join('');
}

/** Opens or folds the Configuration group. */
export function toggleFold() { folded = !folded; }

/** Opens the Configuration group (a cell inside it was changed elsewhere, as by Back to defaults). */
export function unfold() { folded = false; }

/** The legend: what each icon means. */
export function permLegend() {
  return '<div class="permlegend hint">' + PERM_LEVELS.concat(FEATURE_LEVELS).map(function (l) { return '<span class="perm-' + l[0] + '">' + ic(l[1], 'sm') + '<span>' + l[2] + '</span></span>'; }).join('') +
    '<span>* marks the default.</span></div>';
}

/** The edits that put every changeable cell back to its default: {role: {area: value}}, only where it differs from the saved value. */
export function defaultEdits(m) {
  var out = {};
  m.areas.forEach(function (a) {
    m.roles.forEach(function (r) {
      var c = a.roles[r];
      if (c.editable && c.access !== c.defaultAccess) { out[r] = out[r] || {}; out[r][a.area] = c.defaultAccess; }
    });
  });
  return out;
}

/** What a person with these roles may do: [{title, level, feature, group}], the most of their roles per area. */
export function effective(m, edits, roles) {
  return m.areas.map(function (a) {
    var best = 'hidden';
    roles.forEach(function (r) { if (a.roles[r]) { var v = now(m, edits, r, a); if (PERM_RANK[v] > PERM_RANK[best]) best = v; } });
    return { title: a.title, level: permLevel(best, a.feature), group: group(a) };
  });
}
