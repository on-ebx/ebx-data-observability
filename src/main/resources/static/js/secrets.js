/* Configuration > Passwords. */
import { $, api, chip, esc, ic, toast } from './core.js';
import { loadConfig } from './config.js';
import { loadFleet, renderWarnings } from './fleet.js';
import { fact } from './detail.js';
import { showPasswordRules } from './pwdrules.js';
import { refreshCfgViews } from './cfgviews.js';

// passwords: plain or encrypted
// one password, set directly from its row: typed (encrypted in Encrypted mode) or a reference
function secEdit(tr, mode) {
  var open = tr.nextElementSibling && tr.nextElementSibling.classList.contains('secedit');
  document.querySelectorAll('#secRows .secedit').forEach(function (x) { x.remove(); });
  if (open) return;
  var key = tr.dataset.key, ed = document.createElement('tr');
  ed.className = 'secedit';
  ed.innerHTML = '<td colspan="4"><div class="row" style="align-items:flex-end">' +
    '<div class="field" style="flex:2 1 320px;margin:0"><label>New value for ' + esc(key) + '</label>' +
      '<input type="password" autocomplete="new-password" data-reveal="off" placeholder="the password itself, or env:NAME / file:C:/path.txt / vault:path#field"></div>' +
    '<div class="auto"><label class="plain"><input type="checkbox" data-show> Show</label></div>' +
    '<div class="auto"><button class="small" type="button" data-save>' + ic('lock', 'sm') + (mode === 'encrypted' ? 'Save encrypted' : 'Save') + '</button></div>' +
    (tr.dataset.removable ? '<div class="auto"><button class="danger small" type="button" data-remove title="For a feature that is not used">' + ic('trash', 'sm') + 'Remove</button></div>' : '') +
    '<div class="auto"><button class="secondary small" type="button" data-cancel>Cancel</button></div></div>' +
    '<div class="hint" data-note>A value starting with env:, file: or vault: is kept as a reference; anything else is the password itself.</div></td>';
  tr.after(ed);
  var input = ed.querySelector('input[type=password]');
  input.focus();
  ed.querySelector('[data-show]').onchange = function () { input.type = this.checked ? 'text' : 'password'; };
  input.oninput = function () {
    var ref = /^(env|file|vault):/.test(input.value.trim());
    ed.querySelector('[data-note]').textContent = ref ? 'Kept as a reference: the service reads it from there.' :
      mode === 'encrypted' ? 'Stored as ENC(...) with the master key; never shown again.' : 'Stored as typed (Plain text mode).';
  };
  var send = function (body, msg) {
    api('PUT', 'api/v1/admin/secrets/value', body).then(function (r) {
      toast(msg(r), r.resolves === false); renderWarnings(r.warnings || []); loadSecrets();
    }).catch(function (e) { toast(e.message, true); });
  };
  ed.querySelector('[data-save]').onclick = function () {
    if (!input.value.trim()) { toast('Type the password or a reference first', true); return; }
    send({ key: key, value: input.value }, function (r) {
      return r.resolves ? key + ' saved' + (r.stored === 'encrypted' ? ' encrypted' : r.stored === 'reference' ? ' as a reference' : '') + ' and usable.' : 'Saved, but not usable yet: ' + r.problem;
    });
  };
  input.onkeydown = function (e) { if (e.key === 'Enter') ed.querySelector('[data-save]').click(); if (e.key === 'Escape') ed.remove(); };
  var rm = ed.querySelector('[data-remove]');
  if (rm) rm.onclick = function () {
    if (!confirm('Remove ' + key + ' from the configuration? Only do this for a feature that is not used.')) return;
    send({ key: key, remove: true }, function () { return key + ' removed'; });
  };
  ed.querySelector('[data-cancel]').onclick = function () { ed.remove(); };
}
export function loadSecrets() {
  api('GET', 'api/v1/admin/secrets').then(function (r) {
    showPasswordRules(r);
    document.querySelectorAll('input[name="secMode"]').forEach(function (x) { x.checked = x.value === r.mode; x.closest('.mode').classList.toggle('on', x.checked); });
    $('secKey').innerHTML = fact('key', 'Master key', r.masterKey) +
      '<span class="ic">' + ic(r.keyAvailable ? 'check' : 'warn', 'sm') + '</span><span class="k">Available on this server</span><span class="v">' +
      (r.keyAvailable ? '<span class="pathok">yes · fingerprint ' + esc(r.fingerprint) + '</span>' : '<span class="pathbad">no</span>') + '</span>';
    $('secKeyFile').classList.toggle('hidden', !!r.keyAvailable);
    var plain = r.secrets.filter(function (x) { return x.kind === 'plain' && x.key !== 'obs.alerts.webhook.url'; }).length;
    $('secEncAll').disabled = !plain || !r.keyAvailable;
    $('secEncAll').title = !r.keyAvailable ? 'Needs a master key first' : plain ? 'Rewrites ' + plain + ' plain password(s) as ENC(...)' : 'No plain passwords left';
    $('secMsg').textContent = plain ? plain + ' password(s) in plain text.' : 'No plain-text passwords.';
    var mode = r.mode;
    $('secRows').innerHTML = r.secrets.length ? r.secrets.map(function (x) {
      var cls = x.kind === 'encrypted' ? 'OK' : x.kind === 'reference' ? 'INFO' : (r.mode === 'encrypted' ? 'CRITICAL' : 'WARNING');
      var fix = !x.resolves || (x.kind === 'plain' && r.mode === 'encrypted');
      return '<tr data-key="' + esc(x.key) + '" data-removable="' + (x.removable ? '1' : '') + '"><td><code>' + esc(x.key) + '</code></td><td>' + chip(x.kind, cls) + ' <span class="muted">' + esc(x.kind === 'reference' ? x.value : '') + '</span></td>' +
        '<td>' + (x.resolves ? '<span class="pathok">' + ic('check', 'sm') + 'yes</span>' : '<span class="pathbad" title="' + esc(x.problem || '') + '">' + ic('warn', 'sm') + 'no</span>' +
          (x.problem ? '<div class="hint">' + esc(x.problem) + '</div>' : '')) + '</td>' +
        '<td class="right" style="white-space:nowrap"><button class="' + (fix ? '' : 'secondary ') + 'small" type="button" data-secfix>' + ic(fix ? 'key' : 'edit', 'sm') + (fix ? 'Fix' : 'Change') + '</button></td></tr>';
    }).join('') : '<tr><td colspan="4" class="empty">No passwords configured</td></tr>';
    document.querySelectorAll('#secRows [data-secfix]').forEach(function (b) { b.onclick = function () { secEdit(b.closest('tr'), mode); }; });
    refreshCfgViews();
  }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  document.querySelectorAll('input[name="secMode"]').forEach(function (x) {
    x.onchange = function () { document.querySelectorAll('#secModes .mode').forEach(function (m) { m.classList.toggle('on', m.querySelector('input').checked); }); };
  });
  $('secSave').onclick = function () {
    var m = document.querySelector('input[name="secMode"]:checked');
    if (!m) return;
    api('PUT', 'api/v1/config/values', { 'obs.secrets.mode': m.value }).then(function (r) {
      toast(m.value === 'encrypted' ? 'Passwords set to Encrypted' + (r.encrypted ? '; ' + r.encrypted + ' plain password(s) encrypted in the file.' : '.') : 'Passwords set to Plain text. Existing ENC(...) values keep working.');
      renderWarnings(r.warnings || []); loadSecrets(); loadFleet();
    }).catch(function (e) { toast(e.message, true); });
  };
  $('secKeyFile').onclick = function () {
    api('POST', 'api/v1/admin/secrets/key-file').then(function (r) { toast((r.created ? 'Master key created: ' : 'Using existing key: ') + r.file + '. Back it up.'); loadSecrets(); })
      .catch(function (e) { toast(e.message, true); });
  };
  $('secEncAll').onclick = function () {
    if (!confirm('Rewrite every plain-text password in the properties file as ENC(...)?')) return;
    $('secEncAll').disabled = true;
    api('POST', 'api/v1/admin/secrets/encrypt-all').then(function (r) { toast(r.encrypted + ' password(s) encrypted'); loadSecrets(); loadConfig(); })
      .catch(function (e) { toast(e.message, true); loadSecrets(); });
  };
  $('secEnc').onclick = function () {
    if (!$('secPlain').value) { toast('Type the password first', true); return; }
    api('POST', 'api/v1/admin/secrets/encrypt', { value: $('secPlain').value }).then(function (r) {
      $('secPlain').value = '';
      $('secOut').textContent = r.encrypted;
      $('secOutBox').classList.remove('hidden');
    }).catch(function (e) { toast(e.message, true); });
  };
  $('secCopy').onclick = function () {
    var t = $('secOut').textContent;
    try { navigator.clipboard.writeText(t).then(function () { toast('Copied'); }, function () { toast('Select the text and copy it', true); }); } catch (e) { toast('Select the text and copy it', true); }
  };
}
