/* Configuration > Users and permissions, bulk import of users from a CSV file (Export gives one with the right
 * columns), in two steps: Simulate shows line by line what would happen (add, change, unchanged, skipped, error) and
 * changes nothing; Import is on only after a simulation without errors, and applies it in one write. Changing the file
 * or the password asks for a new simulation. */
import { $, api, esc, ic, toast } from './core.js';
import { formDialog } from './uikit.js';

var ACTIONS = { ADD: ['Add', 'plus', 'OK'], CHANGE: ['Change', 'edit', 'iochip'], SAME: ['Unchanged', 'check', ''], SKIP: ['Skipped', 'eyeoff', ''], ERROR: ['Error', 'alert', 'ERROR'] };
var FIELDS = { roles: 'Roles', fullName: 'Full name', email: 'Email', enabled: 'On' };

function newValue(l, k) {
  if (k === 'roles') return (l.roles || []).join('+');
  if (k === 'enabled') return l.enabled ? 'yes' : 'no';
  return l[k] || '';
}

/** What a line does, in a few words: the changed fields (before and after), what a new user gets, or why not. */
function details(l) {
  if (l.message) return '<span class="' + (l.action === 'ERROR' ? 'ioerr' : 'hint') + '">' + esc(l.message) + '</span>';
  if (l.action === 'ADD') {
    return '<span class="iochg"><span>' + esc(FIELDS.roles) + '</span> <b translate="no">' + esc(newValue(l, 'roles')) + '</b></span>' +
      (l.fullName ? '<span class="iochg" translate="no">' + esc(l.fullName) + '</span>' : '') + (l.email ? '<span class="iochg" translate="no">' + esc(l.email) + '</span>' : '') +
      (l.enabled ? '' : '<span class="iochg">Switched off</span>');
  }
  return Object.keys(l.was || {}).map(function (k) {
    return '<span class="iochg"><span>' + esc(FIELDS[k]) + '</span> <s translate="no">' + esc(l.was[k] || '-') + '</s> ' + ic('chev', 'sm') + ' <b translate="no">' + esc(newValue(l, k) || '-') + '</b></span>';
  }).join('');
}

function drawPlan(p) {
  var counts = Object.keys(ACTIONS).filter(function (a) { return p.counts[a]; }).map(function (a) {
    return '<span class="chip ' + ACTIONS[a][2] + '">' + ic(ACTIONS[a][1], 'sm') + '<b>' + p.counts[a] + '</b> <span>' + esc(ACTIONS[a][0]) + '</span></span>';
  }).join('');
  var rows = p.lines.map(function (l) {
    var a = ACTIONS[l.action];
    return '<tr class="io-' + l.action.toLowerCase() + '"><td class="hint">' + l.line + '</td><td><b translate="no">' + esc(l.name || '-') + '</b></td>' +
      '<td><span class="chip ' + a[2] + '">' + ic(a[1], 'sm') + '<span>' + esc(a[0]) + '</span></span></td><td>' + details(l) + '</td></tr>';
  }).join('');
  $('ioOut').innerHTML = '<div class="iocounts">' + counts + '</div>' +
    (p.problem ? '<p class="ioerr">' + esc(p.problem) + '</p>' : '') +
    (rows ? '<div class="scrollx ioscroll"><table class="ntable iotable"><thead><tr><th>Line</th><th>User</th><th>What happens</th><th>Details</th></tr></thead><tbody>' + rows + '</tbody></table></div>' : '') +
    (p.notInFile.length ? '<p class="hint">Not in the file, kept as they are:</p><p class="hint" translate="no">' + p.notInFile.map(esc).join(', ') + '</p>' : '') +
    '<p class="hint">' + (p.canApply ? 'Nothing is changed yet: Import applies what is listed here.' : 'Nothing can be imported yet: fix the file and simulate again.') + '</p>';
  $('nfOk').disabled = !p.canApply;
}

function request(apply) {
  return { csv: $('ioText').value, password: $('ioPwd') ? $('ioPwd').value : '', apply: apply };
}

function stale() {
  $('nfOk').disabled = true;
  $('ioOut').innerHTML = '';
}

/** The import dialog; done() reloads the screen after an import. */
export function importDialog(ctx, done) {
  var sso = ctx.passwordPolicy === 'sso';
  var dlg = formDialog({ title: 'Import users', icon: 'upload', color: 'indigo', ok: 'Import',
    body: '<p class="hint">Start from Export: one line per user with the columns user, full name, email, roles (such as admin+operator) and on (yes or no).</p>' +
      '<p class="hint">Users not in the file are kept as they are. The built-in admin account is skipped.</p>' +
      '<div class="field"><label for="ioFile">CSV file</label><input id="ioFile" type="file" accept=".csv,text/csv,text/plain"></div>' +
      '<div class="field"><label for="ioText">Or paste the lines</label><textarea id="ioText" rows="5" spellcheck="false" translate="no"></textarea></div>' +
      (sso ? '' : '<div class="field"><label for="ioPwd">First password of new users</label><input id="ioPwd" type="password" autocomplete="new-password">' +
        '<div class="hint">They choose their own password at their first sign-in.</div></div>') +
      '<div class="row"><div class="auto"><button type="button" class="secondary" id="ioSim">' + ic('play', 'sm') + 'Simulate</button></div></div><div id="ioOut" aria-live="polite"></div>',
    onOk: function (d) {
      $('nfOk').disabled = true;
      api('POST', 'api/v1/admin/users/import', request(true)).then(function () {
        d.close(); toast('Users imported'); done();
      }).catch(function (e) { toast(e.message, true); $('nfOk').disabled = false; });
      return false;
    } });
  dlg.classList.add('nwide');
  dlg.addEventListener('close', function () { dlg.classList.remove('nwide'); }, { once: true });
  $('nfOk').disabled = true;
  $('ioFile').addEventListener('change', function () {
    var f = this.files && this.files[0];
    if (!f) return;
    if (f.size > 1000000) { toast('The file is too large: at most 1000 users.', true); return; }
    f.text().then(function (t) { $('ioText').value = t; stale(); });
  });
  $('ioText').addEventListener('input', stale);
  if ($('ioPwd')) $('ioPwd').addEventListener('input', stale);
  $('ioSim').onclick = function () {
    if (!$('ioText').value.trim()) { toast('Choose a CSV file or paste the lines first.', true); return; }
    api('POST', 'api/v1/admin/users/import', request(false)).then(drawPlan).catch(function (e) { toast(e.message, true); });
  };
}
