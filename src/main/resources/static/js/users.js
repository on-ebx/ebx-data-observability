/* Configuration → Users (admins): the people who sign in with a user name and password of this service. */
import { $, api, esc, ic, toast } from './core.js';
import { formDialog, options } from './uikit.js';

var ROLES = [['viewer', 'Viewer'], ['operator', 'Operator'], ['admin', 'Admin']];
var userList = { users: [], builtIn: [] };

/** Loads the list and draws the pane (called when the Users pane opens). */
export function loadUsers() {
  api('GET', 'api/v1/admin/users').then(function (r) { userList = r; renderUsers(); }).catch(function (e) { toast(e.message, true); });
}

function roleName(r) { return (ROLES.filter(function (x) { return x[0] === r; })[0] || ROLES[0])[1]; }

function renderUsers() {
  var rows = userList.users.map(function (u) {
    return '<tr><td><b translate="no">' + esc(u.name) + '</b>' + (u.displayName ? '<div class="hint" translate="no">' + esc(u.displayName) + '</div>' : '') + '</td>' +
      '<td><span class="chip role-' + esc(u.role) + '">' + roleName(u.role) + '</span></td>' +
      '<td translate="no">' + esc(u.email || '') + '</td>' +
      '<td>' + (!u.enabled ? '<span class="chip off">Switched off</span>' : u.mustChangePassword ? '<span class="chip WARNING">Must choose a password</span>' : '<span class="chip OK">Active</span>') + '</td>' +
      '<td><div class="rowacts"><button class="secondary small" type="button" data-uedit="' + esc(u.name) + '">' + ic('edit', 'sm') + 'Edit</button>' +
      '<button class="secondary small" type="button" data-ureset="' + esc(u.name) + '">' + ic('key', 'sm') + 'Reset password</button>' +
      '<button class="danger small" type="button" data-udel="' + esc(u.name) + '" title="Remove this user" aria-label="Remove this user">' + ic('trash', 'sm') + '</button></div></td></tr>';
  }).join('');
  var built = userList.builtIn.map(function (b) { return '<b translate="no">' + esc(b.name) + '</b> <span class="hint">(' + roleName(b.role) + ')</span>'; }).join(', ');
  $('usersPane').innerHTML = '<div class="panel"><h2>' + ic('users') + 'Users</h2>' +
    '<p class="hint"><span>People who sign in with a user name and password of this service.</span> <span>Admins change the settings.</span> ' +
    '<span>Operators handle alerts, run Check now and the diagnostics, manage known issues and start the standby.</span> <span>Viewers see everything.</span></p>' +
    '<div class="row"><div class="hint"><span>Built-in accounts:</span> ' + built + '. <span>Their passwords are on Configuration → Passwords.</span></div>' +
    '<div class="auto"><button type="button" id="uAdd">' + ic('plus', 'sm') + 'Add a user</button></div></div>' +
    (rows ? '<div class="scrollx"><table><thead><tr><th>User</th><th>Role</th><th>Email</th><th>State</th><th></th></tr></thead><tbody>' + rows + '</tbody></table></div>'
      : '<div class="empty">No users yet: only the built-in accounts and single sign-on.</div>') + '</div>';
  if (window.OBSF) window.OBSF.enhance($('usersPane'));
  wireUsers();
}

function wireUsers() {
  $('uAdd').onclick = function () { userDialog(null); };
  document.querySelectorAll('[data-uedit]').forEach(function (b) {
    b.onclick = function () { userDialog(userList.users.filter(function (u) { return u.name === b.dataset.uedit; })[0]); };
  });
  document.querySelectorAll('[data-ureset]').forEach(function (b) {
    b.onclick = function () {
      if (!confirm('Give {0} a new one-time password? Their current password stops working.'.replace('{0}', b.dataset.ureset))) return;
      api('POST', 'api/v1/admin/users/' + encodeURIComponent(b.dataset.ureset) + '/reset-password').then(function (r) { oneTimeDialog(r); loadUsers(); })
        .catch(function (e) { toast(e.message, true); });
    };
  });
  document.querySelectorAll('[data-udel]').forEach(function (b) {
    b.onclick = function () {
      if (!confirm('Remove the user {0}? They can no longer sign in.'.replace('{0}', b.dataset.udel))) return;
      api('DELETE', 'api/v1/admin/users/' + encodeURIComponent(b.dataset.udel)).then(function () { toast('User removed'); loadUsers(); })
        .catch(function (e) { toast(e.message, true); });
    };
  });
}

function userDialog(u) {
  var add = !u;
  u = u || { name: '', displayName: '', email: '', role: 'viewer', enabled: true };
  formDialog({
    title: add ? 'Add a user' : 'Edit a user', icon: 'users', color: 'violet', ok: add ? 'Add' : 'Save',
    body: '<div class="row"><div class="field"><label>User name</label><input id="ufName" required maxlength="64" pattern="[A-Za-z0-9._@\\-]{2,64}" value="' + esc(u.name) + '"' +
        (add ? '' : ' disabled') + ' translate="no" autocomplete="off"><div class="hint">Letters, digits and . _ - @, no spaces.</div></div>' +
      '<div class="field"><label>Name</label><input id="ufDisplay" maxlength="80" value="' + esc(u.displayName || '') + '" translate="no"></div></div>' +
      '<div class="row"><div class="field"><label>Email</label><input id="ufEmail" type="email" value="' + esc(u.email || '') + '" placeholder="name@company.com" translate="no"></div>' +
      '<div class="field"><label>Role</label><select id="ufRole">' + options(ROLES, u.role) + '</select></div></div>' +
      (add ? '<p class="hint">A one-time password is made for the user and shown once: they choose their own at their first sign-in.</p>'
        : '<label class="ntog"><input type="checkbox" id="ufEnabled"' + (u.enabled ? ' checked' : '') + '><span>Can sign in</span></label>'),
    onOk: function () { return saveUser(add, u); }
  });
}

function saveUser(add, u) {
  var name = $('ufName');
  if (add && !name.checkValidity()) { name.reportValidity(); return false; }
  if (!$('ufEmail').checkValidity()) { $('ufEmail').reportValidity(); return false; }
  var body = { name: name.value.trim(), displayName: $('ufDisplay').value.trim(), email: $('ufEmail').value.trim(), role: $('ufRole').value,
    enabled: add ? true : $('ufEnabled').checked };
  var call = add ? api('POST', 'api/v1/admin/users', body) : api('PUT', 'api/v1/admin/users/' + encodeURIComponent(u.name), body);
  call.then(function (r) { if (add) oneTimeDialog(r); else toast('User saved'); loadUsers(); }).catch(function (e) { toast(e.message, true); });
}

function oneTimeDialog(r) {
  formDialog({
    title: 'One-time password', icon: 'key', color: 'amber', ok: 'Done',
    body: '<p><span>Give this password to</span> <b translate="no">' + esc(r.user.name) + '</b>.</p>' +
      '<div class="encout"><code id="uOnce" translate="no">' + esc(r.oneTimePassword) + '</code><button class="secondary small" type="button" id="uCopy">' + ic('copy', 'sm') + 'Copy</button></div>' +
      '<p class="hint"><span>It is shown only now and works once: they choose their own password at their first sign-in.</span></p>',
    onOk: function () { return true; }
  });
  $('uCopy').onclick = function () {
    try { navigator.clipboard.writeText($('uOnce').textContent).then(function () { toast('Copied'); }, function () { toast('Select the text and copy it', true); }); }
    catch (e) { toast('Select the text and copy it', true); }
  };
}
