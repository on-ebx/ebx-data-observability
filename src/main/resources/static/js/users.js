/* Configuration > Users and permissions: two sections, Users and Permissions, under one bar that switches between
 * them and saves everything at once. Role toggles, on/off switches, a user's details and permission cells change on a
 * click; what differs from the saved value is highlighted, each section's tab shows a dot while it has changes, and
 * Undo puts it all back. The Users section counts users per role (a click filters on it) and has a search; adding a
 * user, a new password and deleting are done at once (userdlg.js). Standard shows the users; Advanced adds the
 * Permissions section and the export and import of users (uikit.js viewPane). */
import { $, ago, api, esc, ic, state, store, time, toast } from './core.js';
import { avatar, viewPane } from './uikit.js';
import { ROLES, defaultEdits, drawPermissions, permLegend, toggleFold, unfold } from './permissions.js';
import { accessDialog, addUserDialog, deleteDialog, editUserDialog, passwordDialog } from './userdlg.js';
import { importDialog } from './userio.js';

var saved = null;
var usersView = null;     // Standard or Advanced (uikit.js viewPane)
var edits = { users: {}, perms: {} };
var view = { section: store('obs.usp.section') === 'perms' ? 'perms' : 'users', q: '', filter: 'all' };

function sameRoles(a, b) { return a.slice().sort().join(',') === b.slice().sort().join(','); }
function count(o) { var n = 0; Object.keys(o).forEach(function (k) { n += Object.keys(o[k]).length; }); return n; }
function pending() { return count(edits.users) + count(edits.perms); }

function drawBar() {
  var n = pending();
  $('accBar').classList.toggle('dirty', n > 0);
  $('accCount').textContent = n ? (n === 1 ? '1 change' : n + ' changes') : '';
  $('accSave').disabled = !n;
  $('accUndo').disabled = !n;
  $('uspTabUsers').classList.toggle('chg', count(edits.users) > 0);
  $('uspTabPerms').classList.toggle('chg', count(edits.perms) > 0);
  $('uspUsersN').textContent = saved ? saved.users.length : '';
}

function showSection(s) {
  view.section = s;
  store('obs.usp.section', s);
  $('uspUsers').classList.toggle('hidden', s !== 'users');
  $('uspPerms').classList.toggle('hidden', s !== 'perms');
  $('uspTabUsers').setAttribute('aria-selected', s === 'users');
  $('uspTabPerms').setAttribute('aria-selected', s === 'perms');
}

/** A user as it is now: the saved values with the edits not saved yet. */
function userNow(u) {
  var e = edits.users[u.name] || {};
  return { roles: e.roles || u.roles, enabled: e.enabled === undefined ? u.enabled : e.enabled,
    fullName: e.fullName === undefined ? (u.fullName || '') : e.fullName, email: e.email === undefined ? (u.email || '') : e.email };
}

function isMe(name) { return state.me && state.me.user === name; }

/** One cell per role, always in the same column: a coloured icon when the user has it, a faint one to click when not. */
function roleCells(name, roles, savedRoles, fixed) {
  return ROLES.map(function (r) {
    var on = roles.indexOf(r[0]) >= 0, chg = !fixed && on !== (savedRoles.indexOf(r[0]) >= 0);
    if (fixed && !on) return '<td class="rolec"></td>';
    var own = !fixed && isMe(name) && r[0] === 'admin' && savedRoles.indexOf('admin') >= 0;
    var tip = own ? 'You cannot take the administrator role away from yourself.' : r[1];
    return '<td class="rolec"><button type="button" class="roleic role-' + r[0] + (on ? ' on' : '') + (chg ? ' chgval' : '') + '"' + (fixed || own ? ' disabled' : ' data-urole="' + esc(r[0]) + '" data-uname="' + esc(name) + '"') +
      ' aria-pressed="' + on + '" title="' + esc(tip) + '" aria-label="' + esc(r[1]) + '">' + ic(r[2], 'sm') + '</button></td>';
  }).join('');
}

function lastCell(ts) {
  return '<td class="ulast">' + (ts ? '<span title="' + esc(time(ts)) + '">' + esc(ago(ts)) + '</span>' : '<span class="hint">Never</span>') + '</td>';
}

function userCell(name, c, chg, tag) {
  var line2 = (c.fullName ? '<span translate="no">' + esc(name) + '</span>' : '') + (c.email ? '<span translate="no">' + esc(c.email) + '</span>' : '');
  return '<span class="uname">' + avatar(c.fullName || name, true) + '<span class="uwho' + (chg ? ' chgval' : '') + '"><span class="uline"><b translate="no">' + esc(c.fullName || name) + '</b>' +
    (tag || '') + '</span>' + (line2 ? '<span class="usub">' + line2 + '</span>' : '') + '</span></span>';
}

function userRow(u) {
  var e = edits.users[u.name] || {}, me = isMe(u.name), c = userNow(u);
  var tag = (me ? ' <span class="ntag">You</span>' : '') + (u.mustChangePassword ? ' <span class="ntag amber" title="Changes the password at the next sign-in.">New password</span>' : '');
  return '<tr class="' + (c.enabled ? '' : 'off') + '"><td>' + userCell(u.name, c, e.fullName !== undefined || e.email !== undefined, tag) + '</td>' +
    roleCells(u.name, c.roles, u.roles, false) + lastCell(u.lastSignIn) +
    '<td><label class="switch' + (e.enabled !== undefined ? ' chgval' : '') + '" title="' + (me ? 'You cannot switch off your own account.' : 'On or off') + '"><input type="checkbox" data-uon="' + esc(u.name) + '"' + (c.enabled ? ' checked' : '') + (me ? ' disabled' : '') + '><span></span></label></td>' +
    '<td class="acts"><button type="button" class="secondary small" data-uedit="' + esc(u.name) + '" title="Edit details" aria-label="Edit details">' + ic('edit', 'sm') + '</button>' +
    '<button type="button" class="secondary small" data-uacc="' + esc(u.name) + '" title="What this user may do" aria-label="What this user may do">' + ic('shield', 'sm') + '</button>' +
    (saved.passwordPolicy === 'sso' ? '' : '<button type="button" class="secondary small" data-upwd="' + esc(u.name) + '" title="New password" aria-label="New password">' + ic('key', 'sm') + '</button>') +
    (me ? '' : '<button type="button" class="danger small" data-udel="' + esc(u.name) + '" title="Delete this user" aria-label="Delete this user">' + ic('trash', 'sm') + '</button>') + '</td></tr>';
}

function builtInRow(b) {
  return '<tr class="builtin' + (b.enabled ? '' : ' off') + '"><td>' + userCell(b.name, { fullName: '', email: '' }, false, ' <span class="ntag">Built-in</span>') + '</td>' +
    roleCells(b.name, [b.role], [b.role], true) + lastCell(b.lastSignIn) +
    '<td>' + (b.enabled ? '<span class="chip OK">On</span>' : '<a href="#config" data-goto="secrets">Set its password in Passwords</a>') + '</td>' +
    '<td class="acts"><button type="button" class="secondary small" data-uacc="' + esc(b.name) + '" data-urole1="' + esc(b.role) + '" title="What this user may do" aria-label="What this user may do">' + ic('shield', 'sm') + '</button></td></tr>';
}

/** The user matches the search and the chosen role (or off) filter. */
function userShown(name, c) {
  var q = view.q.toLowerCase();
  if (q && (name + ' ' + c.fullName + ' ' + c.email).toLowerCase().indexOf(q) < 0) return false;
  if (view.filter === 'off') return !c.enabled;
  return view.filter === 'all' || c.roles.indexOf(view.filter) >= 0;
}

/** The counts per role over the named users; a click filters on it. */
function drawStats() {
  var list = saved.users.map(userNow);
  var stats = [['all', 'Users', 'users', list.length]].concat(ROLES.map(function (r) {
    return [r[0], r[1] + 's', r[2], list.filter(function (c) { return c.roles.indexOf(r[0]) >= 0; }).length];
  })).concat([['off', 'Switched off', 'eyeoff', list.filter(function (c) { return !c.enabled; }).length]]);
  $('uspStats').innerHTML = stats.map(function (s) {
    return '<button type="button" class="ustat role-' + s[0] + (view.filter === s[0] ? ' on' : '') + '" data-ufilter="' + s[0] + '" aria-pressed="' + (view.filter === s[0]) + '">' +
      ic(s[2], 'sm') + '<b>' + s[3] + '</b><span>' + esc(s[1]) + '</span></button>';
  }).join('');
}

function drawUsers() {
  var rows = saved.users.filter(function (u) { return userShown(u.name, userNow(u)); }).map(userRow).join('');
  var builtIn = saved.builtIn.filter(function (b) { return userShown(b.name, { fullName: '', email: '', roles: [b.role], enabled: b.enabled }); }).map(builtInRow).join('');
  $('accUsers').innerHTML = rows || (!saved.users.length ? '<tr><td colspan="8" class="uempty">No named users yet. Add one for each colleague, so the audit trail says who did what.</td></tr>'
    : builtIn ? '' : '<tr><td colspan="8" class="uempty">No user matches.</td></tr>');
  $('accBuiltIn').innerHTML = builtIn ? '<tr class="permgrp"><th colspan="8">Built-in accounts</th></tr>' + builtIn : '';
  drawStats();
}

function drawPerms() { drawPermissions($('permHead'), $('permRows'), saved.permissions, edits.perms); }

function drawAll() { drawUsers(); drawPerms(); drawBar(); }

/** Loads the screen; changes not saved yet are kept and shown on top. */
export function loadUsers() {
  Promise.all([api('GET', 'api/v1/admin/users'), api('GET', 'api/v1/admin/permissions')]).then(function (r) {
    saved = r[0];
    saved.permissions = r[1];
    drawAll();
    usersView.refresh();
  }).catch(function (e) { toast(e.message, true); });
}

/** Keeps an edit only while it differs from the saved value. */
function editUser(name, key, value, savedValue) {
  var e = edits.users[name] = edits.users[name] || {};
  if (key === 'roles' ? sameRoles(value, savedValue) : value === savedValue) delete e[key]; else e[key] = value;
  if (!Object.keys(e).length) delete edits.users[name];
  drawUsers(); drawBar();
}

function findUser(name) { return saved.users.filter(function (x) { return x.name === name; })[0]; }

function toggleRole(name, role) {
  var u = findUser(name), cur = userNow(u).roles.slice();
  cur = cur.indexOf(role) >= 0 ? cur.filter(function (x) { return x !== role; }) : cur.concat([role]);
  if (!cur.length) { toast('A user keeps at least one role.', true); return; }
  editUser(name, 'roles', cur, u.roles);
}

function setPerm(role, area, v) {
  var a = saved.permissions.areas.filter(function (x) { return x.area === area; })[0];
  var p = edits.perms[role] = edits.perms[role] || {};
  if (v === a.roles[role].access) delete p[area]; else p[area] = v;
  if (!Object.keys(p).length) delete edits.perms[role];
  drawPerms(); drawBar();
}

/** Back to defaults: the default of every cell, kept with the other changes until Save changes. */
function toDefaults() {
  edits.perms = defaultEdits(saved.permissions);
  if (!count(edits.perms)) { toast('Every screen area already has the default permissions.'); return; }
  unfold();
  drawPerms(); drawBar();
  toast('Defaults shown: Save changes keeps them, Undo puts the current ones back.');
}

function saveAll() {
  var body = { users: Object.keys(edits.users).map(function (n) {
    var e = edits.users[n];
    return { name: n, roles: e.roles || null, enabled: e.enabled === undefined ? null : e.enabled,
      fullName: e.fullName === undefined ? null : e.fullName, email: e.email === undefined ? null : e.email };
  }) };
  if (Object.keys(edits.perms).length) body.permissions = edits.perms;
  $('accSave').disabled = true;
  api('PUT', 'api/v1/admin/access', body).then(function (r) {
    edits = { users: {}, perms: {} };
    saved = r; saved.permissions = { roles: r.roles, areas: r.areas };
    drawAll();
    toast('Saved: people see it at their next page load');
  }).catch(function (e) { drawBar(); toast(e.message, true); });
}

function undo() {
  edits = { users: {}, perms: {} };
  drawAll();
}

function onUsersClick(e) {
  var b = e.target.closest('button');
  if (!b) return;
  var u = b.dataset.uname || b.dataset.uedit || b.dataset.uacc || b.dataset.upwd || b.dataset.udel;
  if (b.dataset.urole) toggleRole(b.dataset.uname, b.dataset.urole);
  else if (b.dataset.uedit) {
    var c = userNow(findUser(u));
    editUserDialog(findUser(u), c, function (full, mail) {
      editUser(u, 'fullName', full, findUser(u).fullName || '');
      editUser(u, 'email', mail, findUser(u).email || '');
    });
  } else if (b.dataset.uacc) accessDialog(u, b.dataset.urole1 ? [b.dataset.urole1] : userNow(findUser(u)).roles, saved.permissions, edits.perms, pending() > 0);
  else if (b.dataset.upwd) passwordDialog(u, saved.passwordRule, loadUsers);
  else if (b.dataset.udel) deleteDialog(u, loadUsers);
}

/** The pane's frame: the bar (sections, changes, Undo, Save changes), the Users section, the Permissions section. */
function frame() {
  return '<div class="accbar" id="accBar"><div class="usptabs" role="tablist">' +
    '<button type="button" role="tab" class="usptab" id="uspTabUsers" data-usec="users">' + ic('users', 'sm') + '<span>Users</span><span class="ncount" id="uspUsersN"></span></button>' +
    '<button type="button" role="tab" class="usptab nadv" id="uspTabPerms" data-usec="perms">' + ic('shield', 'sm') + '<span>Permissions</span></button></div>' +
    '<div class="nfill"></div><span class="acccount" id="accCount"></span>' +
    '<button type="button" class="secondary" id="accUndo" disabled>' + ic('undo', 'sm') + 'Undo</button>' +
    '<button type="button" id="accSave" disabled>' + ic('check', 'sm') + 'Save changes</button></div>' +
    '<section id="uspUsers" class="panel" role="tabpanel"><h2>' + ic('users') + 'Users</h2>' +
    '<p class="hint uintro">Give each colleague their own user, so the audit trail says who did what.</p>' +
    '<div class="ustats" id="uspStats"></div>' +
    '<div class="utools"><span class="usearch">' + ic('search', 'sm') + '<input id="uspSearch" type="search" placeholder="Search by name or email" aria-label="Search by name or email" autocomplete="off" data-nosuggest></span>' +
    '<div class="nfill"></div><a class="btn secondary-link nadv" id="userExport" href="api/v1/admin/users/export" download>' + ic('download', 'sm') + 'Export</a>' +
    '<button type="button" class="secondary nadv" id="userImport">' + ic('upload', 'sm') + 'Import</button>' +
    '<button type="button" id="userAdd">' + ic('plus', 'sm') + 'Add a user</button></div>' +
    '<div class="scrollx"><table class="ntable usertable"><thead><tr><th>User</th>' + ROLES.map(function (r) {
      return '<th class="rolec"><span class="rolehead role-' + r[0] + '">' + ic(r[2], 'sm') + '<span>' + esc(r[1]) + '</span></span></th>';
    }).join('') + '<th class="ulast">Last sign-in</th><th>On</th><th></th></tr></thead>' +
    '<tbody id="accUsers"></tbody><tbody id="accBuiltIn"></tbody></table></div></section>' +
    '<section id="uspPerms" class="panel" role="tabpanel"><h2>' + ic('shield') + 'Permissions</h2>' +
    '<p class="hint uintro">What each role may do in each part of the screens. A person with several roles gets the most of them.</p>' +
    '<div class="utools">' + permLegend() + '<div class="nfill"></div><button type="button" class="secondary" id="permReset">' + ic('undo', 'sm') + 'Back to defaults</button></div>' +
    '<div class="scrollx"><table class="ntable permtable"><thead id="permHead"></thead><tbody id="permRows"></tbody></table></div></section>';
}

/** Wiring done once at start (the frame, event handlers); main.js calls it. */
export function init() {
  $('usersPane').innerHTML = frame();
  // Standard on each visit: the users; Advanced adds Permissions (the section last chosen there) and export and import
  usersView = viewPane($('usersPane'), { name: 'users', std: 'Who may sign in, and with which roles.', adv: 'Adds what each role may do, and the export and import of users.',
    extra: function () { var d = saved ? defaultEdits(saved.permissions) : {}; return Object.keys(d).reduce(function (n, r) { return n + Object.keys(d[r]).length; }, 0); },
    onMode: function (std) { showSection(std ? 'users' : view.last || 'users'); } });
  view.last = view.section;
  showSection('users');
  $('accBar').querySelector('.usptabs').addEventListener('click', function (e) { var b = e.target.closest('[data-usec]'); if (b) { view.last = b.dataset.usec; showSection(b.dataset.usec); } });
  $('accSave').onclick = saveAll;
  $('accUndo').onclick = undo;
  $('userAdd').onclick = function () { addUserDialog(saved, loadUsers); };
  $('userImport').onclick = function () {
    if (count(edits.users)) { toast('Save or undo your changes of users first: an import starts from the saved users.', true); return; }
    importDialog(saved, loadUsers);
  };
  $('uspSearch').addEventListener('input', function () { view.q = this.value.trim(); drawUsers(); });
  $('uspStats').addEventListener('click', function (e) {
    var b = e.target.closest('[data-ufilter]');
    if (b) { view.filter = view.filter === b.dataset.ufilter ? 'all' : b.dataset.ufilter; drawUsers(); }
  });
  $('accUsers').addEventListener('click', onUsersClick);
  $('accBuiltIn').addEventListener('click', onUsersClick);
  $('accUsers').addEventListener('change', function (e) {
    var c = e.target.closest('input[data-uon]');
    if (c) editUser(c.dataset.uon, 'enabled', c.checked, findUser(c.dataset.uon).enabled);
  });
  $('permRows').addEventListener('click', function (e) {
    var b = e.target.closest('button[data-pv]');
    if (b) setPerm(b.dataset.prole, b.dataset.parea, b.dataset.pv);
    else if (e.target.closest('[data-pfold]')) { toggleFold(); drawPerms(); }
  });
  $('permReset').onclick = toDefaults;
  // leaving with changes not saved: the browser asks first
  window.addEventListener('beforeunload', function (e) { if (saved && pending()) { e.preventDefault(); e.returnValue = ''; } });
}
