/* Sign-in page: single sign-on, and (when allowed) the built-in accounts directly. */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var errors = {
    direct: 'Wrong user or password.',
    'direct-off': 'Sign-in with the built-in accounts is not allowed from here: use single sign-on.',
    sso: 'Single sign-on did not work. Try again, or ask an administrator of EBX Observability.'
  };
  var err = new URLSearchParams(location.search).get('error');
  if (err && errors[err]) { $('signinError').textContent = errors[err]; $('signinError').classList.remove('hidden'); }
  fetch('api/v1/signin-info', { credentials: 'same-origin', headers: { 'Accept': 'application/json' } })
    .then(function (r) { return r.json(); })
    .then(function (i) {
      if (i.appName) { $('appName').textContent = i.appName; document.title = 'Sign in · ' + i.appName; }
      if (i.sso) {
        $('ssoGo').textContent = i.label || 'Single sign-on';
        $('ssoGo').href = i.start;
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
