/* Configuration > Passwords, first panel: the password rules people's passwords follow (lite, secure, single
 * sign-on). A password an administrator sets for a named user may be simple: its owner replaces it at the next
 * sign-in. A change of the rules never makes anyone change the password they have. */
import { $, api, esc, ic, toast } from './core.js';

/** The password rules: [value, icon, title, what it means]. */
var POLICIES = [['lite', 'key', 'Lite', 'Any password. The default.'],
  ['secure', 'lock', 'Secure', 'At least 12 characters, with letters, digits and a special character.'],
  ['sso', 'globe', 'Single sign-on', 'Named users sign in with their company account; the built-in admin account keeps its password.']];
var savedPolicy = null;

function drawRules(policy, ssoOn) {
  $('pwdRules').innerHTML = POLICIES.map(function (p) {
    return '<label class="mode"><input type="radio" name="pwdPolicy" value="' + p[0] + '"' + (p[0] === policy ? ' checked' : '') + '>' +
      '<span><b>' + ic(p[1], 'sm') + '<span>' + esc(p[2]) + '</span></b><small>' + esc(p[3]) + '</small></span></label>';
  }).join('');
  $('pwdSsoOff').classList.toggle('hidden', !(policy === 'sso' && !ssoOn));
}

/** Shows the rules from the Passwords screen's answer (/api/v1/admin/secrets). */
export function showPasswordRules(r) {
  savedPolicy = r.passwordPolicy;
  drawRules(r.passwordPolicy, r.ssoOn);
  $('pwdRules').dataset.sso = r.ssoOn ? '1' : '';
}

function save() {
  var c = document.querySelector('input[name="pwdPolicy"]:checked');
  if (!c || c.value === savedPolicy) { toast('Nothing to save'); return; }
  api('PUT', 'api/v1/config/values', { 'obs.security.password-policy': c.value }).then(function () {
    savedPolicy = c.value;
    toast('Saved: the rules apply when people next choose a password');
  }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start (the panel at the top of Passwords); main.js calls it. */
export function init() {
  var pane = document.querySelector('[data-cfgpane="secrets"]');
  var panel = document.createElement('div');
  panel.className = 'panel';
  panel.innerHTML = '<h2>' + ic('key') + 'Password rules</h2>' +
    '<p class="hint" style="margin-top:-8px">For the passwords people choose: named users and the built-in admin account. A password an administrator sets for a named user may be simple; its owner replaces it with one that follows these rules at the next sign-in. A change of the rules applies to new passwords only: nobody is asked to change the one they have.</p>' +
    '<div class="modes" id="pwdRules"></div>' +
    '<div class="ronote hidden" id="pwdSsoOff">Single sign-on is not on yet: until it is, named users cannot sign in. Set it up in Sign-in.</div>' +
    '<div class="row" style="margin-top:12px"><div class="auto"><button type="button" id="pwdRulesSave">' + ic('check', 'sm') + 'Save rules</button></div></div>';
  pane.insertBefore(panel, pane.firstChild);
  $('pwdRulesSave').onclick = save;
  $('pwdRules').addEventListener('change', function (e) {
    $('pwdSsoOff').classList.toggle('hidden', !(e.target.value === 'sso' && !$('pwdRules').dataset.sso));
  });
}
