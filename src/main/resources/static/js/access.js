/* What this person may see and change: the permissions of each screen area (/api/v1/me areas: rw, ro, hidden),
 * applied once to the tabs, the Configuration panes and anything marked data-area. The server refuses the same. */
import { state } from './core.js';

/** The Configuration pane ids and the area each belongs to. */
export var PANE_AREAS = { envs: 'config-envs', data: 'config-data', alerting: 'config-alerting', monitoring: 'config-monitoring',
  failover: 'config-failover', ai: 'config-ai', server: 'config-server', secrets: 'config-secrets', signin: 'config-signin',
  users: 'config-users', control: 'config-control', file: 'config-file' };
/** The tabs and the area each belongs to; Configuration shows when one of its panes does. */
var TAB_AREAS = { overview: 'overview', views: 'views', alerts: 'alerts', events: 'events', known: 'known-issues', control: 'control' };

/** rw, ro or hidden for this person; before /api/v1/me answers, what the role alone allows. */
export function access(area) {
  var a = state.me && state.me.areas;
  if (a && a[area]) return a[area];
  return state.me && state.me.admin ? 'rw' : 'ro';
}
export function canSee(area) { return access(area) !== 'hidden'; }
export function canChange(area) { return access(area) === 'rw'; }

/** The control plane (actions and runs): operators, while it is on. */
export function controlPlane() { return !!(state.me && state.me.control) && canSee('control'); }
/** The Control tab shows for the control plane or the EBX logs (administrators and operators by default). */
export function controlTab() { return controlPlane() || canSee('logs'); }

/** The Configuration pane to open: this one if visible, else the first visible one. */
export function visiblePane(name) {
  if (name && canSee(PANE_AREAS[name] || '')) return name;
  var all = Object.keys(PANE_AREAS);
  for (var i = 0; i < all.length; i++) if (canSee(PANE_AREAS[all[i]])) return all[i];
  return null;
}

/** The tab to show: this one if visible, else the first visible one (a link to a hidden tab lands there). */
export function visibleTab(tab) {
  if (tab === 'config' && visiblePane(null)) return 'config';
  if (tab === 'control' && controlTab()) return tab;
  if (tab && tab !== 'control' && TAB_AREAS[tab] && canSee(TAB_AREAS[tab])) return tab;
  var order = ['overview', 'views', 'alerts', 'events', 'known'];
  for (var i = 0; i < order.length; i++) if (canSee(TAB_AREAS[order[i]])) return order[i];
  return visiblePane(null) ? 'config' : 'overview';
}

/**
 * Hides what is hidden and marks what is read-only (class area-ro: inputs locked, change buttons hidden, a note at
 * the top), for the tabs, the Configuration navigation and panes, and any element with data-area.
 */
export function applyAreas() {
  document.querySelectorAll('.sub a.tab[data-tab]').forEach(function (a) {
    var t = a.dataset.tab;
    var show = t === 'config' ? !!visiblePane(null) : t === 'control' ? controlTab() : canSee(TAB_AREAS[t] || t);
    a.classList.toggle('hidden', !show);
  });
  Object.keys(PANE_AREAS).forEach(function (p) {
    var area = PANE_AREAS[p];
    document.querySelectorAll('#cfgNav [data-cfg="' + p + '"]').forEach(function (b) { b.classList.toggle('hidden', !canSee(area)); });
    document.querySelectorAll('[data-cfgpane="' + p + '"]').forEach(function (el) { mark(el, area); });
  });
  Object.keys(TAB_AREAS).forEach(function (t) { var v = document.getElementById('view-' + t); if (v) mark(v, TAB_AREAS[t]); });
  document.querySelectorAll('[data-area]').forEach(function (el) { mark(el, el.dataset.area); });
  var check = document.getElementById('checkNow');
  if (check && !canChange('overview')) check.classList.add('hidden');
}

/** Read-only for a person who could change it by role: they see a note and no change buttons. */
function mark(el, area) {
  var ro = access(area) === 'ro' && state.me && state.me.admin;
  el.classList.toggle('area-ro', ro);
  var note = el.querySelector(':scope > .ronote');
  if (ro && !note) {
    note = document.createElement('div');
    note.className = 'ronote';
    note.innerHTML = '<span>Read only for your role.</span> <span>An administrator can change this in Configuration, Users and permissions.</span>';
    el.insertBefore(note, el.firstChild);
  } else if (!ro && note) {
    note.remove();
  }
}
