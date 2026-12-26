/* Someone's own password: the key in the top bar, and the dialog that opens by itself when the password was set by
 * an administrator or does not follow the password rules (the server refuses everything else until it is changed).
 * While typing, each rule shows as met (green tick) or not yet (red cross), and Change stays off until all are met.
 * The rules are the server's (access/PasswordRules); the server checks them again. */
import { $, api, esc, ic, state, toast } from './core.js';
import { formDialog } from './uikit.js';

/** The rules of a policy: [label, test(new password, user name)]. */
function pwdRules(policy) {
  var rules = [['Not empty', function (p) { return p.length > 0; }], ['At most 128 characters', function (p) { return p.length <= 128; }]];
  if (policy === 'secure') {
    rules = rules.concat([
      ['At least 12 characters', function (p) { return p.length >= 12; }],
      ['A letter', function (p) { return /\p{L}/u.test(p); }],
      ['A digit', function (p) { return /\p{Nd}/u.test(p); }],
      ['A special character, such as - ! # or @', function (p) { return /[^\p{L}\p{Nd}]/u.test(p); }],
      ['Without the user name', function (p, u) { return !u || p.toLowerCase().indexOf(u.toLowerCase()) < 0; }]]);
  }
  return rules;
}

/** Ticks or crosses each rule for what is typed now; true when all are met. */
function checkRules() {
  var cur = $('myPwdOld').value, p = $('myPwdNew').value, again = $('myPwdNew2').value, user = state.me.user;
  var list = pwdRules(state.me.passwordPolicy).map(function (r) { return [r[0], r[1](p, user)]; });
  list.push(['Different from the current password', p.length > 0 && p !== cur]);
  list.push(['Typed the same twice', p.length > 0 && p === again]);
  var all = list.every(function (x) { return x[1]; });
  $('myPwdRules').innerHTML = list.map(function (x) {
    return '<li class="' + (x[1] ? 'ok' : 'bad') + '">' + ic(x[1] ? 'check' : 'warn', 'sm') + '<span>' + esc(x[0]) + '</span></li>';
  }).join('');
  $('myPwdNew').classList.toggle('pwdbad', p.length > 0 && !all);
  $('myPwdNew').classList.toggle('pwdok', all);
  $('myPwdNew2').classList.toggle('pwdbad', again.length > 0 && again !== p);
  $('myPwdNew2').classList.toggle('pwdok', again.length > 0 && again === p);
  $('nfOk').disabled = !all || !cur;
  return all;
}

function open(forced) {
  var dlg = formDialog({ title: 'Change my password', icon: 'key', color: 'amber', ok: 'Change',
    body: (forced ? '<p class="ronote">Choose your own password to go on: yours was set by an administrator or does not follow the password rules.</p>' : '') +
      '<div class="field"><label for="myPwdOld">Current password</label><input id="myPwdOld" type="password" autocomplete="current-password"></div>' +
      '<div class="field"><label for="myPwdNew">New password</label><input id="myPwdNew" type="password" autocomplete="new-password"></div>' +
      '<div class="field"><label for="myPwdNew2">New password again</label><input id="myPwdNew2" type="password" autocomplete="new-password"></div>' +
      '<ul class="pwdrules" id="myPwdRules" aria-live="polite"></ul>',
    onOk: function (d) {
      if (!checkRules()) return false;
      api('POST', 'api/v1/me/password', { current: $('myPwdOld').value, password: $('myPwdNew').value }).then(function () {
        d.close(); toast('Password changed');
        if (forced) location.reload();
      }).catch(function (e) { toast(e.message, true); });
      return false;
    } });
  ['myPwdOld', 'myPwdNew', 'myPwdNew2'].forEach(function (id) { $(id).addEventListener('input', checkRules); });
  checkRules();
  if (forced) {
    // nothing else works until the password is changed: the dialog stays
    $('nfCancel').classList.add('hidden');
    dlg.addEventListener('cancel', function (e) { e.preventDefault(); });
  }
}

/** For someone signed in with a password: the Change password key in the top bar, and the dialog at once when it must be changed. */
export function showPasswordChange(me) {
  if (!me.localUser) return;
  var b = document.createElement('button');
  b.type = 'button'; b.className = 'secondary small mypwd'; b.title = 'Change my password'; b.setAttribute('aria-label', 'Change my password');
  b.innerHTML = ic('key', 'sm');
  b.onclick = function () { open(false); };
  $('user').after(b);
  if (me.mustChangePassword) open(true);
}
