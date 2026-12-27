/* Configuration > Users and permissions, the permissions table: for each screen area and role, three icon buttons
 * (read-write, read-only, hidden), one click each, and for a feature (Download logs) allowed or not; a cell changed from its saved value is highlighted until saved.
 * The edits are kept by users.js, which saves everything at once. */
import { esc, ic } from './core.js';

/** The three levels: [value, icon, label]. */
export var PERM_LEVELS = [['rw', 'edit', 'Read-write'], ['ro', 'eye', 'Read-only'], ['hidden', 'eyeoff', 'Hidden']];
/** A feature (Download logs): allowed or not. */
var FEATURE_LEVELS = [['rw', 'check', 'Allowed'], ['hidden', 'lock', 'Not allowed']];
var ROLE_TITLES = { admin: 'Administrator', operator: 'Operator', viewer: 'Viewer' };

function permLevel(v, feature) { return (feature ? FEATURE_LEVELS : PERM_LEVELS).filter(function (l) { return l[0] === v; })[0]; }

function cell(area, role, c, now, feature) {
  var changed = now !== c.access;
  if (!c.editable) {
    var f = permLevel(c.access, feature);
    return '<td><span class="permfix perm-' + esc(c.access) + '" title="' + esc(f[2]) + '" aria-label="' + esc(f[2]) + '">' + ic(f[1], 'sm') + '</span></td>';
  }
  return '<td><span class="permseg' + (changed ? ' chgval' : '') + '" role="radiogroup" aria-label="' + esc(ROLE_TITLES[role]) + '">' +
    c.choices.map(function (v) {
      var l = permLevel(v, feature);
      return '<button type="button" class="permbtn perm-' + v + (v === now ? ' on' : '') + '" data-parea="' + esc(area) + '" data-prole="' + esc(role) + '" data-pv="' + v + '"' +
        ' role="radio" aria-checked="' + (v === now) + '" title="' + esc(l[2]) + (v === c.defaultAccess ? ' *' : '') + '" aria-label="' + esc(l[2]) + '">' + ic(l[1], 'sm') + '</button>';
    }).join('') + '</span></td>';
}

/**
 * Draws the table into head and rows: m = the server's matrix ({roles, areas}), edits = {role: {area: value}} not
 * saved yet.
 */
export function drawPermissions(head, rows, m, edits) {
  head.innerHTML = '<tr><th>Screen area</th>' + m.roles.map(function (r) { return '<th>' + esc(ROLE_TITLES[r]) + '</th>'; }).join('') + '</tr>';
  rows.innerHTML = m.areas.map(function (a) {
    return '<tr' + (a.configPane ? ' class="permsub"' : a.feature ? ' class="permfeat"' : '') + '><td>' + esc(a.title) + '</td>' + m.roles.map(function (r) {
      var c = a.roles[r], e = edits[r] && edits[r][a.area];
      return cell(a.area, r, c, e || c.access, a.feature);
    }).join('') + '</tr>';
  }).join('');
}

/** The legend under the table: what each icon means. */
export function permLegend() {
  return '<div class="permlegend hint">' + PERM_LEVELS.concat(FEATURE_LEVELS).map(function (l) { return '<span class="perm-' + l[0] + '">' + ic(l[1], 'sm') + '<span>' + l[2] + '</span></span>'; }).join('') +
    '<span>* marks the default.</span></div>';
}
