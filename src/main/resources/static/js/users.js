/* Configuration > Users and permissions: users and permissions on one screen. Role toggles, on/off switches and
 * permission cells change on a click and are saved together with one Save changes;
 * what differs from the saved value is highlighted, and Undo puts it all back. Adding a user (one row, Enter adds),
 * a new password and deleting are done at once. */
import { $, api, esc, ic, state, toast } from './core.js';
import { avatar, formDialog } from './uikit.js';
import { drawPermissions, permLegend } from './permissions.js';

/** The roles: [value, label, icon]. */
var ROLES = [['admin', 'Administrator', 'gear'], ['operator', 'Operator', 'zap'], ['viewer', 'Viewer', 'eye']];
var saved = null;
var edits = { users: {}, perms: {} };

function sameRoles(a, b) { return a.slice().sort().join(',') === b.slice().sort().join(','); }

/** How many changes wait for Save changes. */
function pending() {
  var n = 0;
  Object.keys(edits.users).forEach(function (u) { n += Object.keys(edits.users[u]).length; });
  Object.keys(edits.perms).forEach(function (r) { n += Object.keys(edits.perms[r]).length; });
  return n;
}

function drawBar() {
  var n = pending();
  $('accBar').classList.toggle('dirty', n > 0);
  $('accCount').textContent = n ? n + (n === 1 ? ' change' : ' changes') : '';
  $('accSave').disabled = !n;
  $('accUndo').disabled = !n;
}

function roleButtons(name, roles, savedRoles, fixed) {
  return ROLES.map(function (r) {
    var on = roles.indexOf(r[0]) >= 0, chg = !fixed && on !== (savedRoles.indexOf(r[0]) >= 0);
    return '<button type="button" class="roletog' + (on ? ' on' : '') + (chg ? ' chgval' : '') + '"' + (fixed ? ' disabled' : ' data-urole="' + esc(r[0]) + '" data-uname="' + esc(name) + '"') +
      ' aria-pressed="' + on + '" title="' + esc(r[1]) + '" aria-label="' + esc(r[1]) + '">' + ic(r[2], 'sm') + '<span>' + esc(r[1]) + '</span></button>';
  }).join('');
}

function userRow(u) {
  var e = edits.users[u.name] || {}, me = state.me && state.me.user === u.name;
  var roles = e.roles || u.roles, on = e.enabled === undefined ? u.enabled : e.enabled;
  return '<tr class="' + (on ? '' : 'off') + '"><td><span class="uname">' + avatar(u.name, true) + '<b translate="no">' + esc(u.name) + '</b>' + (me ? ' <span class="hint">(you)</span>' : '') + '</span>' +
    (u.mustChangePassword ? '<div class="hint">Changes the password at the next sign-in.</div>' : '') + '</td>' +
    '<td class="roles">' + roleButtons(u.name, roles, u.roles, false) + '</td>' +
    '<td><label class="switch' + (e.enabled !== undefined ? ' chgval' : '') + '" title="On or off"><input type="checkbox" data-uon="' + esc(u.name) + '"' + (on ? ' checked' : '') + (me ? ' disabled' : '') + '><span></span></label></td>' +
    '<td class="acts"><button type="button" class="secondary small accpwd" data-upwd="' + esc(u.name) + '" title="New password" aria-label="New password">' + ic('key', 'sm') + '</button>' +
    (me ? '' : '<button type="button" class="danger small" data-udel="' + esc(u.name) + '" title="Delete this user" aria-label="Delete this user">' + ic('trash', 'sm') + '</button>') + '</td></tr>';
}

function builtInRow(b) {
  return '<tr class="builtin' + (b.enabled ? '' : ' off') + '"><td><span class="uname">' + avatar(b.name, true) + '<b translate="no">' + esc(b.name) + '</b> <span class="ntag">Built-in</span></span></td>' +
    '<td class="roles">' + roleButtons(b.name, [b.role], [b.role], true) + '</td>' +
    '<td>' + (b.enabled ? '<span class="chip OK">On</span>' : '<a href="#config" data-goto="secrets">Set its password in Passwords</a>') + '</td><td></td></tr>';
}

function drawUsers() {
  $('accUsers').innerHTML = saved.users.map(userRow).join('') + saved.builtIn.map(builtInRow).join('');
}

function drawAll() {
  // with password rules "single sign-on", named users have no password here
  document.querySelectorAll('.accpwd').forEach(function (el) { el.classList.toggle('hidden', saved.passwordPolicy === 'sso'); });
  drawUsers();
  drawPermissions($('permHead'), $('permRows'), saved.permissions, edits.perms);
  drawBar();
}

/** Loads the screen; changes not saved yet are kept and shown on top. */
export function loadUsers() {
  Promise.all([api('GET', 'api/v1/admin/users'), api('GET', 'api/v1/admin/permissions')]).then(function (r) {
    saved = r[0];
    saved.permissions = r[1];
    drawAll();
  }).catch(function (e) { toast(e.message, true); });
}

/** Keeps an edit only while it differs from the saved value. */
function editUser(name, key, value, savedValue) {
  var e = edits.users[name] = edits.users[name] || {};
  if (key === 'roles' ? sameRoles(value, savedValue) : value === savedValue) delete e[key]; else e[key] = value;
  if (!Object.keys(e).length) delete edits.users[name];
}

function toggleRole(name, role) {
  var u = saved.users.filter(function (x) { return x.name === name; })[0];
  var cur = (edits.users[name] && edits.users[name].roles) || u.roles.slice();
  cur = cur.indexOf(role) >= 0 ? cur.filter(function (x) { return x !== role; }) : cur.concat([role]);
  if (!cur.length) { toast('A user keeps at least one role.', true); return; }
  editUser(name, 'roles', cur, u.roles);
  drawUsers(); drawBar();
}

function setPerm(role, area, v) {
  var a = saved.permissions.areas.filter(function (x) { return x.area === area; })[0];
  var p = edits.perms[role] = edits.perms[role] || {};
  if (v === a.roles[role].access) delete p[area]; else p[area] = v;
  if (!Object.keys(p).length) delete edits.perms[role];
  drawPermissions($('permHead'), $('permRows'), saved.permissions, edits.perms);
  drawBar();
}

function saveAll() {
  var body = { users: Object.keys(edits.users).map(function (n) { return { name: n, roles: edits.users[n].roles || null, enabled: edits.users[n].enabled === undefined ? null : edits.users[n].enabled }; }) };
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

function addUser() {
  var roles = Array.prototype.map.call(document.querySelectorAll('#accNewRoles .roletog.on'), function (b) { return b.dataset.nrole; });
  var body = { name: $('accNewName').value.trim(), roles: roles, password: $('accNewPwd').value };
  api('POST', 'api/v1/admin/users', body).then(function () {
    $('accNewName').value = ''; $('accNewPwd').value = '';
    toast('User added: they choose their own password at their first sign-in');
    loadUsers();
    $('accNewName').focus();
  }).catch(function (e) { toast(e.message, true); });
}

function newPassword(name) {
  formDialog({ title: 'New password for ' + name, icon: 'key', color: 'amber', ok: 'Save',
    body: '<div class="field"><label for="uPwd">New password</label><input id="uPwd" type="password" autocomplete="new-password"></div>' +
      '<p class="hint">' + esc(saved.passwordRule) + '</p><p class="hint">They choose their own password at their next sign-in.</p>',
    onOk: function (dlg) {
      api('POST', 'api/v1/admin/users/' + encodeURIComponent(name) + '/password', { password: $('uPwd').value })
        .then(function () { dlg.close(); toast('Saved'); loadUsers(); }).catch(function (e) { toast(e.message, true); });
      return false;
    } });
  $('uPwd').addEventListener('keydown', function (e) { if (e.key === 'Enter') $('nfOk').click(); });
}

function onUsersClick(e) {
  var b = e.target.closest('button');
  if (!b) return;
  if (b.dataset.urole) toggleRole(b.dataset.uname, b.dataset.urole);
  else if (b.dataset.upwd) newPassword(b.dataset.upwd);
  else if (b.dataset.udel && confirm('Delete user ' + b.dataset.udel + '? They can no longer sign in. The audit trail keeps what they did.')) {
    api('DELETE', 'api/v1/admin/users/' + encodeURIComponent(b.dataset.udel)).then(function () { toast('Deleted'); loadUsers(); }).catch(function (x) { toast(x.message, true); });
  }
}

/** The pane's frame: the save bar, password rules, users, permissions. */
function frame() {
  return '<div class="accbar" id="accBar"><span class="acccount" id="accCount"></span><div class="nfill"></div>' +
    '<button type="button" class="secondary" id="accUndo" disabled>' + ic('undo', 'sm') + 'Undo</button>' +
    '<button type="button" id="accSave" disabled>' + ic('check', 'sm') + 'Save changes</button></div>' +
    '<div class="panel"><h2>' + ic('users') + 'Users</h2>' +
    '<p class="hint" style="margin-top:-8px">Give each colleague their own user, so the audit trail says who did what. Administrators change the settings, operators run the control plane, viewers look; a user with several roles may do everything each of them allows.</p>' +
    '<div class="accnew"><input id="accNewName" placeholder="jane.doe" aria-label="User name" autocomplete="off" data-nosuggest>' +
    '<span class="roles" id="accNewRoles">' + ROLES.map(function (r) {
      return '<button type="button" class="roletog' + (r[0] === 'viewer' ? ' on' : '') + '" data-nrole="' + r[0] + '" title="' + esc(r[1]) + '" aria-label="' + esc(r[1]) + '">' + ic(r[2], 'sm') + '<span>' + esc(r[1]) + '</span></button>';
    }).join('') + '</span>' +
    '<input id="accNewPwd" class="accpwd" type="password" autocomplete="new-password" placeholder="First password" aria-label="First password">' +
    '<button type="button" id="userAdd">' + ic('plus', 'sm') + 'Add</button></div>' +
    '<div class="scrollx"><table class="ntable usertable"><tbody id="accUsers"></tbody></table></div></div>' +
    '<div class="panel"><h2>' + ic('shield') + 'Permissions</h2>' +
    '<p class="hint" style="margin-top:-8px">What each role may do in each part of the screens. A person with several roles gets the most of them.</p>' +
    '<div class="scrollx"><table class="ntable permtable"><thead id="permHead"></thead><tbody id="permRows"></tbody></table></div>' + permLegend() +
    '<div class="row"><div class="auto"><button type="button" class="secondary" id="permReset">' + ic('undo', 'sm') + 'Back to defaults</button></div></div></div>';
}

/** Wiring done once at start (the frame, event handlers); main.js calls it. */
export function init() {
  $('usersPane').innerHTML = frame();
  $('accSave').onclick = saveAll;
  $('accUndo').onclick = undo;
  $('userAdd').onclick = addUser;
  [$('accNewName'), $('accNewPwd')].forEach(function (i) { i.addEventListener('keydown', function (e) { if (e.key === 'Enter') addUser(); }); });
  $('accNewRoles').addEventListener('click', function (e) { var b = e.target.closest('button'); if (b) b.classList.toggle('on'); });
  $('accUsers').addEventListener('click', onUsersClick);
  $('accUsers').addEventListener('change', function (e) {
    var c = e.target.closest('input[data-uon]');
    if (!c) return;
    var u = saved.users.filter(function (x) { return x.name === c.dataset.uon; })[0];
    editUser(u.name, 'enabled', c.checked, u.enabled);
    drawUsers(); drawBar();
  });
  $('permRows').addEventListener('click', function (e) {
    var b = e.target.closest('button[data-pv]');
    if (b) setPerm(b.dataset.prole, b.dataset.parea, b.dataset.pv);
  });
  $('permReset').onclick = function () {
    if (!confirm('Put every screen area back to the default permissions of each role?')) return;
    api('POST', 'api/v1/admin/permissions/reset').then(function (r) { edits.perms = {}; saved.permissions = r; drawAll(); toast('Defaults back'); })
      .catch(function (x) { toast(x.message, true); });
  };
  // leaving with changes not saved: the browser asks first
  window.addEventListener('beforeunload', function (e) { if (saved && pending()) { e.preventDefault(); e.returnValue = ''; } });
}
