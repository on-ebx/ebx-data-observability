/* Configuration > Users and permissions, the dialogs of the Users section: add a user, edit a user's full name and
 * email, what a user may do (the most of their roles, with the changes not saved yet), a new password, delete.
 * Adding, a new password and deleting are saved at once; editing details is kept with the other changes until
 * Save changes (users.js). */
import { $, api, esc, ic, toast } from './core.js';
import { formDialog } from './uikit.js';
import { ROLES, effective } from './permissions.js';

function dlgField(id, label, value, type, hint) {
  return '<div class="field"><label for="' + id + '">' + esc(label) + '</label><input id="' + id + '" type="' + (type || 'text') + '" value="' + esc(value || '') + '"' +
    (type === 'password' ? ' autocomplete="new-password"' : ' autocomplete="off"') + '>' + (hint ? '<div class="hint">' + esc(hint) + '</div>' : '') + '</div>';
}

function okOnEnter(dlg) {
  dlg.addEventListener('keydown', function (e) { if (e.key === 'Enter' && e.target.tagName === 'INPUT') { e.preventDefault(); $('nfOk').click(); } });
}

/** Adds a user: name, optional full name and email, roles, first password (none with single sign-on). */
export function addUserDialog(ctx, done) {
  var sso = ctx.passwordPolicy === 'sso';
  var dlg = formDialog({ title: 'Add a user', icon: 'users', color: 'violet', ok: 'Add',
    body: '<div class="nu2">' + dlgField('nuName', 'User name', '', 'text', 'Letters, digits and . _ - or @, no spaces.') +
      dlgField('nuFull', 'Full name', '', 'text', 'Optional') + '</div>' +
      dlgField('nuMail', 'Email', '', 'email', 'Optional') +
      '<div class="field"><label>Roles</label><div class="roles" id="nuRoles">' + ROLES.map(function (r) {
        return '<button type="button" class="roletog role-' + r[0] + (r[0] === 'viewer' ? ' on' : '') + '" data-nrole="' + r[0] + '" aria-pressed="' + (r[0] === 'viewer') + '">' + ic(r[2], 'sm') + '<span>' + esc(r[1]) + '</span></button>';
      }).join('') + '</div><div class="hint">Every role may view. Operators run the control plane; administrators change the settings.</div></div>' +
      (sso ? '' : dlgField('nuPwd', 'First password', '', 'password') + '<p class="hint">' + esc(ctx.passwordRule) + '</p><p class="hint">They choose their own password at their first sign-in.</p>'),
    onOk: function (d) {
      var roles = Array.prototype.map.call(d.querySelectorAll('#nuRoles .roletog.on'), function (b) { return b.dataset.nrole; });
      var body = { name: $('nuName').value.trim(), fullName: $('nuFull').value, email: $('nuMail').value, roles: roles, password: sso ? '' : $('nuPwd').value };
      api('POST', 'api/v1/admin/users', body).then(function () {
        d.close();
        toast(sso ? 'User added' : 'User added: they choose their own password at their first sign-in');
        done();
      }).catch(function (e) { toast(e.message, true); });
      return false;
    } });
  $('nuRoles').addEventListener('click', function (e) {
    var b = e.target.closest('button');
    if (b) { b.classList.toggle('on'); b.setAttribute('aria-pressed', b.classList.contains('on')); }
  });
  okOnEnter(dlg);
}

/** Edits a user's full name and email; the change waits for Save changes. */
export function editUserDialog(u, cur, keep) {
  var dlg = formDialog({ title: 'Details of ' + u.name, icon: 'edit', color: 'blue', ok: 'Done',
    body: dlgField('euFull', 'Full name', cur.fullName, 'text', 'Optional') + dlgField('euMail', 'Email', cur.email, 'email', 'Optional') +
      '<p class="hint">Kept with your other changes until you save them.</p>',
    onOk: function () {
      var mail = $('euMail').value.trim();
      if (mail && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(mail)) { toast('Email: an address such as jane.doe@example.com.', true); return false; }
      keep($('euFull').value.trim(), mail);
    } });
  okOnEnter(dlg);
}

/** What a user may do in each screen area, with the changes not saved yet. */
export function accessDialog(name, roles, m, edits, unsaved) {
  var rows = effective(m, edits, roles), last = '';
  var body = '<div class="effroles">' + ROLES.filter(function (r) { return roles.indexOf(r[0]) >= 0; }).map(function (r) {
    return '<span class="roletog on role-' + r[0] + '">' + ic(r[2], 'sm') + '<span>' + esc(r[1]) + '</span></span>';
  }).join('') + '</div><div class="scrollx effscroll"><table class="ntable efftable"><tbody>' + rows.map(function (x) {
    var head = x.group !== last && x.group !== 'screens' ? '<tr class="permgrp"><th colspan="2">' + (x.group === 'config' ? 'Configuration' : 'Features') + '</th></tr>' : '';
    last = x.group;
    return head + '<tr class="perm-' + x.level[0] + '"><td>' + esc(x.title) + '</td><td class="efflvl">' + ic(x.level[1], 'sm') + '<span>' + esc(x.level[2]) + '</span></td></tr>';
  }).join('') + '</tbody></table></div>' +
    '<p class="hint">A person with several roles gets the most of them.</p>' + (unsaved ? '<p class="hint chgnote">With the changes not saved yet.</p>' : '');
  var dlg = formDialog({ title: 'What ' + name + ' may do', icon: 'shield', color: 'teal', ok: 'Done', body: body, onOk: function () { } });
  $('nfCancel').classList.add('hidden');
  return dlg;
}

/** An administrator chooses a new password for a user, changed by them at their next sign-in. */
export function passwordDialog(name, rule, done) {
  var dlg = formDialog({ title: 'New password for ' + name, icon: 'key', color: 'amber', ok: 'Save',
    body: dlgField('uPwd', 'New password', '', 'password') + '<p class="hint">' + esc(rule) + '</p><p class="hint">They choose their own password at their next sign-in.</p>',
    onOk: function (d) {
      api('POST', 'api/v1/admin/users/' + encodeURIComponent(name) + '/password', { password: $('uPwd').value })
        .then(function () { d.close(); toast('Saved'); done(); }).catch(function (e) { toast(e.message, true); });
      return false;
    } });
  okOnEnter(dlg);
}

/** Deletes a user after asking. */
export function deleteDialog(name, done) {
  formDialog({ title: 'Delete user ' + name + '?', icon: 'trash', color: 'rose', ok: 'Delete',
    body: '<p>They can no longer sign in.</p><p class="hint">The audit trail keeps what they did.</p>',
    onOk: function (d) {
      api('DELETE', 'api/v1/admin/users/' + encodeURIComponent(name)).then(function () { d.close(); toast('Deleted'); done(); })
        .catch(function (x) { toast(x.message, true); });
      return false;
    } });
  $('nfOk').classList.add('danger');
}
