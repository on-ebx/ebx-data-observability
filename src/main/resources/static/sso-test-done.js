/* End of a test sign-in: the configuration page shows the result; this window closes. */
(function () {
  document.getElementById('closeMe').onclick = function () { window.close(); };
  setTimeout(function () { window.close(); }, 1500);
})();
