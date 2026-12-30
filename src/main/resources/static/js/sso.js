/* Configuration > Sign-in: single sign-on (check, test, switch on). */
import { $, ago, api, appBase, esc, ic, toast } from './core.js';
import { saveValues, val } from './config.js';
import { fact } from './detail.js';
import { refreshCfgViews } from './cfgviews.js';

// single sign-on (Configuration > Sign-in): choose, check, save (and restart for a new provider), test, switch on
var ssoSaved = {};
function ssoType() { var r = document.querySelector('input[name="ssoType"]:checked'); return r ? r.value : 'none'; }
function ssoForm() {
  return { type: ssoType(), issuerUri: val('ssoIssuer'), clientId: val('ssoClient'), clientSecret: val('ssoSecret'), idpMetadataUri: val('ssoMeta'),
    signingKeyFile: val('ssoSignKey'), signingCertificateFile: val('ssoSignCert') };
}
function ssoShow() {
  var t = ssoType();
  document.querySelectorAll('#ssoModes .mode').forEach(function (m) { m.classList.toggle('on', m.querySelector('input').checked); });
  document.querySelectorAll('.sso-on').forEach(function (el) { el.classList.toggle('hidden', t === 'none'); });
  document.querySelectorAll('.sso-oidc').forEach(function (el) { el.classList.toggle('hidden', t !== 'oidc'); });
  document.querySelectorAll('.sso-saml2').forEach(function (el) { el.classList.toggle('hidden', t !== 'saml2'); });
  var base = appBase();
  var rows = t === 'oidc' ? [['Redirect URI (sign-in)', base + '/login/oauth2/code/sso'], ['Sign-out page', base + '/signed-out'],
      ['Application type', 'Web application, authorization code flow, with a client secret']]
    : t === 'saml2' ? [['Entity id (identifier)', val('ssoEntity') || base + '/saml2/service-provider-metadata/sso'],
      ['Reply URL (Assertion Consumer Service)', base + '/login/saml2/sso/sso'], ['Metadata of this service', base + '/saml2/service-provider-metadata/sso'],
      ['Name id', 'the login id: user name or e-mail']] : [];
  $('ssoUrls').innerHTML = rows.map(function (r) { return fact('globe', r[0], r[1]); }).join('') +
    '<div class="hint" style="grid-column:1/-1">To map groups, also send them ' + (t === 'oidc' ? 'in the ID token (a "groups" or "roles" claim)' : 'as an attribute (for example http://schemas.microsoft.com/ws/2008/06/identity/claims/groups)') + '.</div>';
}
function ssoLine(l) { var c = { ok: 'pathok', info: 'hint', warn: 'pathwarn', error: 'pathbad' }[l.level] || 'hint';
  return '<div class="' + c + '">' + ic(l.level === 'ok' ? 'check' : l.level === 'info' ? 'info' : 'warn', 'sm') + '<b>' + esc(l.item) + '</b> <span translate="no">' + esc(l.text) + '</span></div>'; }
// where it stands: saved, loaded (restart), tested, switched on
function ssoState() {
  return api('GET', 'api/v1/admin/sso/state').then(function (st) {
    var names = { none: 'built-in accounts only', oidc: 'OIDC', saml2: 'SAML 2.0' };
    var step = function (done, now, text) { return '<li class="' + (done ? 'done' : now ? 'now' : '') + '">' + text + '</li>'; };
    var cfgd = st.saved !== 'none';
    $('ssoSteps').innerHTML = !cfgd ? step(true, false, 'Sign-in with the built-in accounts' + (st.running !== 'none' ? ' (restart to unload ' + names[st.running] + ')' : '')) :
      step(true, false, names[st.saved] + ' saved') +
      step(st.loaded, !st.loaded, st.loaded ? 'Loaded' : 'Restart to load it (scripts\\restart.cmd)') +
      step(st.tested, st.loaded && !st.tested, st.tested ? 'Sign-in tested' : 'Test a sign-in') +
      step(st.active, st.tested && !st.active, st.active ? 'Switched on' : 'Switch on');
    $('ssoTest').disabled = !(cfgd && st.loaded);
    $('ssoOn').disabled = !(st.loaded && st.tested) || st.active;
    $('ssoOff').disabled = !st.enabled;
    $('ssoDirect').disabled = st.builtIn === false;
    $('ssoBuiltInOff').classList.toggle('hidden', st.builtIn !== false);
    var dt = st.directTest;
    $('ssoDirectOut').innerHTML = !dt ? '' : ssoLine({ level: dt.ok ? 'ok' : 'error', item: 'Built-in sign-in of ' + dt.user,
      text: (dt.ok ? 'works, as an administrator' : dt.reason) + ' (tested ' + ago(dt.at) + ')' });
    $('ssoSwitchMsg').textContent = st.active ? 'On: people sign in with ' + names[st.saved] + '.' : st.enabled ? 'On in the file, but not loaded: restart.' : 'Off: nothing changes for anyone yet.';
    var t = st.test;
    $('ssoTestOut').innerHTML = !t ? '' : '<div class="ssotest">' +
      (t.ok ? ssoLine({ level: t.roles && t.roles.length ? 'ok' : 'warn', item: 'Signed in as', text: t.user + (t.email && t.email !== t.user ? ' (' + t.email + ')' : '') }) +
        ssoLine({ level: t.roles && t.roles.length ? 'ok' : 'warn', item: 'Role', text: t.roles && t.roles.length ? (t.roles.indexOf('ADMIN') >= 0 ? 'administrator' : 'viewer') + ' (' + t.reason + ')' : 'not authorized: ' + t.reason }) +
        ssoLine({ level: 'info', item: 'Groups', text: (t.groups || []).join(', ') || 'none sent' }) +
        '<details class="hint"><summary>Everything the identity provider sent (' + Object.keys(t.attributes || {}).length + ')</summary><table class="kv">' +
          Object.keys(t.attributes || {}).map(function (k) { return '<tr><td translate="no">' + esc(k) + '</td><td translate="no">' + esc(t.attributes[k]) + '</td></tr>'; }).join('') + '</table></details>'
        : ssoLine({ level: 'error', item: 'Test failed', text: t.error })) +
      '<div class="hint">Tested ' + ago(t.at) + (st.tested ? '' : ' with other settings than the ones loaded now: test again') + '.</div></div>';
    refreshCfgViews();
    return st;
  }).catch(function () { });
}
export function renderSso(s) {
  ssoSaved = s;
  document.querySelectorAll('input[name="ssoType"]').forEach(function (r) { r.checked = r.value === (s.type || 'none'); r.onchange = ssoShow; });
  var o = s.oidc || {}, sa = s.saml2 || {};
  $('ssoIssuer').value = o.issuerUri || ''; $('ssoClient').value = o.clientId || ''; $('ssoScopes').value = o.scopes || ''; $('ssoUserClaim').value = o.usernameClaim || '';
  $('ssoSecret').value = ''; $('ssoSecret').placeholder = o.clientSecret && o.clientSecret !== '(not set)' ? 'keep ' + o.clientSecret : 'secret from the identity provider';
  $('ssoMeta').value = sa.idpMetadataUri || ''; $('ssoEntity').value = sa.entityId || ''; $('ssoSignKey').value = sa.signingKeyFile || ''; $('ssoSignCert').value = sa.signingCertificateFile || '';
  $('ssoLabel').value = s.label || ''; $('ssoAdminGroups').value = s.adminGroups || ''; $('ssoViewerGroups').value = s.viewerGroups || '';
  $('ssoAdminUsers').value = s.adminUsers || ''; $('ssoViewerUsers').value = s.viewerUsers || '';
  $('ssoOperatorUsers').value = s.operatorUsers || ''; $('ssoOperatorGroups').value = s.operatorGroups || '';
  $('ssoGroupsAttr').value = s.groupsAttribute || ''; $('ssoGroupsAttr').placeholder = s.defaultGroupsAttribute || 'groups';
  $('ssoDirect').value = s.directAccess || 'any';
  $('ssoLogout').value = s.logoutUrl || '';
  $('ssoEntity').oninput = ssoShow;
  ssoShow();
  ssoState();
}
var ssoWin = null;
function ssoSwitch(on) {
  if (!on && !confirm('Switch single sign-on off? People sign in with the built-in accounts again, at once.')) return;
  api('PUT', 'api/v1/admin/sso/enabled', $('ssoDirect').disabled ? { enabled: on } : { enabled: on, directAccess: $('ssoDirect').value }).then(function () {
    toast(on ? 'Single sign-on is on' : 'Single sign-on is off'); ssoState();
  }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('ssoCheck').onclick = function () {
    $('ssoCheckOut').innerHTML = '<div class="hint">Reading the identity provider...</div>';
    api('POST', 'api/v1/admin/sso/check', ssoForm()).then(function (r) {
      $('ssoCheckOut').innerHTML = r.lines.map(ssoLine).join('') + (r.ready ? '<div class="hint">Looks right. Save, restart if asked, then test a sign-in.</div>' : '');
    }).catch(function (e) { $('ssoCheckOut').innerHTML = ssoLine({ level: 'error', item: 'Check', text: e.message }); });
  };
  $('ssoSave').onclick = function () {
    var t = ssoType();
    var v = { 'obs.security.sso.type': t, 'obs.security.sso.label': val('ssoLabel'), 'obs.security.sso.admin-groups': val('ssoAdminGroups'),
      'obs.security.sso.viewer-groups': val('ssoViewerGroups'), 'obs.security.sso.admin-users': val('ssoAdminUsers'), 'obs.security.sso.viewer-users': val('ssoViewerUsers'),
      'obs.security.sso.operator-users': val('ssoOperatorUsers'), 'obs.security.sso.operator-groups': val('ssoOperatorGroups'),
      'obs.security.sso.groups-attribute': val('ssoGroupsAttr'),
      'obs.security.sso.logout-url': val('ssoLogout'),
      'obs.security.sso.oidc.issuer-uri': val('ssoIssuer'), 'obs.security.sso.oidc.client-id': val('ssoClient'),
      'obs.security.sso.oidc.scopes': val('ssoScopes'), 'obs.security.sso.oidc.username-claim': val('ssoUserClaim'),
      'obs.security.sso.saml2.idp-metadata-uri': val('ssoMeta'), 'obs.security.sso.saml2.entity-id': val('ssoEntity'),
      'obs.security.sso.saml2.signing-key-file': val('ssoSignKey'), 'obs.security.sso.saml2.signing-certificate-file': val('ssoSignCert') };
    if (val('ssoSecret')) v['obs.security.sso.oidc.client-secret'] = val('ssoSecret');   // empty box: keep the saved secret
    if (!$('ssoDirect').disabled) v['obs.security.sso.direct-access'] = $('ssoDirect').value;   // disabled: built-in accounts off in the file
    if (t === 'none') v['obs.security.sso.enabled'] = 'false';
    if (t !== 'none' && $('ssoDirect').value === 'off' && !val('ssoAdminUsers') && !val('ssoAdminGroups')) {
      toast('Map a login id to the admin role first: with direct sign-in off, nobody could change settings.', true); return;
    }
    saveValues(v, 'Sign-in saved').then(ssoState);
  };
  $('ssoTest').onclick = function () {
    ssoWin = window.open('sso/test', 'ssotest', 'width=640,height=760');
    $('ssoSwitchMsg').textContent = 'Sign in in the new window...';
    var since = Date.now();
    (function poll() {
      ssoState().then(function (st) {
        var fresh = st && st.test && Date.parse(st.test.at) >= since - 2000;
        if (!fresh && Date.now() - since < 300000 && !(ssoWin && ssoWin.closed && Date.now() - since > 3000)) setTimeout(poll, 2000);
      });
    })();
  };
  $('ssoDirectTest').onclick = function () {
    api('POST', 'api/v1/admin/sso/test-direct', { user: val('ssoDirectUser'), password: $('ssoDirectPwd').value }).then(function () {
      $('ssoDirectPwd').value = ''; ssoState();
    }).catch(function (e) { $('ssoDirectPwd').value = ''; $('ssoDirectOut').innerHTML = ssoLine({ level: 'error', item: 'Built-in sign-in', text: e.message }); });
  };
  $('ssoOn').onclick = function () { ssoSwitch(true); };
  $('ssoOff').onclick = function () { ssoSwitch(false); };
  $('saveMcp').onclick = function () {
    var on = $('mcpOn').checked;
    saveValues({ 'obs.ai.mcp.enabled': String(on) }, on ? 'MCP server on' : 'MCP server off');
  };
}
