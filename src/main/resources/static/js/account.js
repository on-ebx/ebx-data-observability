/* My account: who is signed in, with which role, and changing one's own password (users of Configuration → Users). */
import { $, api, esc, ic, toast } from './core.js';

var accountMe = null;

/** Makes the name in the top bar open My account; asks for a new password at once after a one-time password. */
export function initAccount(me) {
  accountMe = me;
  var u = $('user');
  u.setAttribute('role', 'button');
  u.setAttribute('tabindex', '0');
  u.title = 'My account';
  u.onclick = function () { accountDialog(); };
  u.onkeydown = function (e) { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); accountDialog(); } };
  if (me.mustChangePassword) passwordDialog(true);
}

function accountDlg() {
  var d = $('accountDlg');
  if (!d) {
    d = document.createElement('dialog');
    d.id = 'accountDlg';
    d.className = 'alertdlg nwiz nform';
    document.body.appendChild(d);
  }
  return d;
}

function accountDialog() {
  var me = accountMe, d = accountDlg();
  var how = me.ownPassword ? '<button type="button" id="accPwd">' + ic('key', 'sm') + 'Change my password</button>'
    : me.sso ? '<p class="hint">You signed in with single sign-on: your password and MFA are those of your identity provider.</p>'
      : '<p class="hint">The password of this account is set by an administrator on Configuration → Passwords.</p>';
  d.innerHTML = '<h3>' + ic('users') + '<span>My account</span></h3>' +
    '<div class="facts two"><span class="k">User</span><span class="v" translate="no">' + esc(me.user) + '</span>' +
    (me.displayName ? '<span class="k">Name</span><span class="v" translate="no">' + esc(me.displayName) + '</span>' : '') +
    '<span class="k">Role</span><span class="v">' + esc(me.role === 'admin' ? 'Admin' : me.role === 'operator' ? 'Operator' : 'Viewer') + '</span></div>' +
    how + '<div class="row nwbar"><div class="nfill"></div><div class="auto"><button type="button" class="secondary" id="accClose">Close</button></div></div>';
  if (window.OBSF) window.OBSF.enhance(d);
  $('accClose').onclick = function () { d.close(); };
  if ($('accPwd')) $('accPwd').onclick = function () { d.close(); passwordDialog(false); };
  d.showModal();
}

/** Changing one's own password; forced (no Cancel) after a one-time password. */
function passwordDialog(forced) {
  var d = accountDlg();
  d.innerHTML = '<h3>' + ic('key') + '<span>' + (forced ? 'Choose your password' : 'Change my password') + '</span></h3>' +
    (forced ? '<p class="hint">You signed in with a one-time password. Choose your own to go on.</p>' : '') +
    '<div class="field"><label>' + (forced ? 'One-time password' : 'Current password') + '</label><input id="accCur" type="password" autocomplete="current-password" required></div>' +
    '<div class="field"><label>New password</label><input id="accNew" type="password" autocomplete="new-password" minlength="12" maxlength="128" required>' +
    '<div class="hint">At least 12 characters, without your user name. A few words make a good one.</div></div>' +
    '<div class="field"><label>New password again</label><input id="accNew2" type="password" autocomplete="new-password" required></div>' +
    '<div class="pathbad hidden" id="accErr"></div>' +
    '<div class="row nwbar"><div class="nfill"></div>' +
    (forced ? '<div class="auto"><a class="btn secondary" href="logout">Sign out</a></div>' : '<div class="auto"><button type="button" class="secondary" id="accCancel">Cancel</button></div>') +
    '<div class="auto"><button type="button" id="accSave">' + ic('check', 'sm') + 'Save</button></div></div>';
  if (window.OBSF) window.OBSF.enhance(d);
  if ($('accCancel')) $('accCancel').onclick = function () { d.close(); };
  d.oncancel = function (e) { if (forced) e.preventDefault(); };
  $('accSave').onclick = function () { savePassword(forced, d); };
  d.showModal();
  setTimeout(function () { $('accCur').focus(); }, 0);
}

function savePassword(forced, d) {
  var err = $('accErr'), next = $('accNew').value;
  var fail = function (m) { err.textContent = m; err.classList.remove('hidden'); };
  if (!$('accCur').value) { fail('Type your current password.'); return; }
  if (next.length < 12) { fail('Choose a password of at least 12 characters (a few words make a good one).'); return; }
  if (next !== $('accNew2').value) { fail('The two new passwords are not the same.'); return; }
  api('POST', 'api/v1/me/password', { current: $('accCur').value, next: next }).then(function () {
    d.close();
    toast('Password changed');
    if (forced) location.reload();
  }).catch(function (e) { fail(e.message); });
}
