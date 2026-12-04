/* Signed-out page: the product name of this edition (EBX Observability or EBX Data Observability), as on the sign-in page. */
(function () {
  'use strict';
  fetch('api/v1/signin-info', { credentials: 'same-origin', headers: { 'Accept': 'application/json' } })
    .then(function (r) { return r.json(); })
    .then(function (i) { if (i.appName) { document.getElementById('barName').textContent = i.appName; document.title = 'Signed out · ' + i.appName; } })
    .catch(function () { });
})();
