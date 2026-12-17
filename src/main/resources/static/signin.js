/* Sign-in page: single sign-on, and (when allowed) the built-in accounts directly. */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var errors = {
    direct: 'Wrong user or password.',
    'direct-off': 'Sign-in with the built-in accounts is not allowed from here; use single sign-on.',
    sso: 'Single sign-on did not work. Try again, or ask an administrator of EBX Observability.'
  };
  var framed = false;
  try { framed = window.self !== window.top; } catch (e) { framed = true; }
  var q = new URLSearchParams(location.search);
  // back to the framed address after signing in: a path of this service only (not //other.site or javascript:),
  // given from the service's own path (obs.server.context-path), so it is opened next to this page
  var then = q.get('then');
  then = then && /^\/(?![\/\\])[^\\\s\x00-\x1f]*$/.test(then) ? '.' + then : './';
  $('ssoReload').onclick = function () { location.href = then; };
  var err = q.get('error');
  if (err && errors[err]) { $('signinError').textContent = errors[err]; $('signinError').classList.remove('hidden'); }
  fetch('api/v1/signin-info', { credentials: 'same-origin', headers: { 'Accept': 'application/json' } })
    .then(function (r) { return r.json(); })
    .then(function (i) {
      if (i.appName) { $('appName').textContent = i.appName; $('barName').textContent = i.appName; document.title = 'Sign in · ' + i.appName; }
      if (i.sso) {
        $('ssoGo').textContent = i.label || 'Single sign-on';
        $('ssoGo').href = i.start;
        if (framed) {
          // inside a frame (EBX): identity providers refuse to show their page there, so sign in in a new window, then reload
          $('ssoGo').target = '_blank';
          $('ssoGo').rel = 'noopener';
          $('ssoHint').textContent = 'Opens in a new window. After signing in there, reload this page.';
          $('ssoReload').classList.remove('hidden');
        }
        $('ssoBox').classList.remove('hidden');
      }
      if (i.direct) {
        $('directBox').classList.remove('hidden');
        if (i.sso) $('orLine').classList.remove('hidden');
        if (!i.sso) $('u').focus();
      } else {
        $('noWay').classList.remove('hidden');
      }
    })
    .catch(function () { $('directBox').classList.remove('hidden'); });
})();
