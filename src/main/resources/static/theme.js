/* The theme of the page, set before it is drawn (loaded in <head>, no flash of the other theme): System (the default:
 * follows the computer and changes with it), Light or Dark. The choice is kept per person on the server (themepick.js)
 * and copied in this browser, so the next page opens in it at once. Plain script, for Chrome, Edge and Safari alike. */
(function () {
  var KEY = 'obs.theme', root = document.documentElement;
  var mq = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;
  function choice() {
    var v = null;
    try { v = localStorage.getItem(KEY); } catch (e) { /* private window: System */ }
    return v === 'light' || v === 'dark' ? v : 'system';
  }
  function apply() {
    var c = choice();
    root.setAttribute('data-theme', c === 'system' ? (mq && mq.matches ? 'dark' : 'light') : c);
    root.setAttribute('data-theme-choice', c);
  }
  apply();
  // the computer switches between light and dark (at sunset, say): System follows; Safari before 14 has addListener only
  if (mq && mq.addEventListener) mq.addEventListener('change', apply);
  else if (mq && mq.addListener) mq.addListener(apply);
  window.OBST = {
    choice: choice,
    set: function (c) {
      try { localStorage.setItem(KEY, c === 'light' || c === 'dark' ? c : 'system'); } catch (e) { /* this page only */ }
      apply();
    }
  };
})();
