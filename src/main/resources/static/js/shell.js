/* Page shell: zoom, theme and navigation between the views. */
import { $, api, state, store } from './core.js';
import { loadConfig } from './config.js';
import { resetLayout } from './layout.js';
import { loadAlerts } from './alerts.js';
import { loadEvents } from './events.js';
import { loadKnown } from './known.js';
import { loadViews } from './views.js';
import { visibleTab } from './access.js';
import { loadControl } from './control.js';

// ------------------------------------------------------------------ zoom
export var zoom = Number(store('obs.zoom')) || 1;
function applyZoom() { document.documentElement.style.setProperty('--zoom', zoom); store('obs.zoom', String(zoom)); }
// ------------------------------------------------------------------ navigation
export function show(tab) {
  tab = visibleTab(tab);
  state.tab = tab;
  document.body.dataset.tab = tab;
  document.querySelectorAll('.sub a.tab').forEach(function (a) {
    a.classList.toggle('active', a.dataset.tab === tab);
    // on a narrow screen the bar scrolls sideways: keep the open tab in view
    if (a.dataset.tab === tab && a.scrollIntoView) a.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  });
  ['overview', 'views', 'alerts', 'events', 'known', 'control', 'config'].forEach(function (v) { $('view-' + v).classList.toggle('hidden', v !== tab); });
  if (tab === 'views') loadViews();
  if (tab === 'alerts') loadAlerts();
  if (tab === 'events') loadEvents();
  if (tab === 'known') loadKnown();
  if (tab === 'config') loadConfig();
  if (tab === 'control') loadControl();
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  // the icons written in index.html get the same i-<name> class as the ones drawn by ic(), for their colour
  document.querySelectorAll('svg.i > use').forEach(function (u) { var h = u.getAttribute('href') || ''; if (h.indexOf('#i-') === 0) u.parentNode.classList.add(h.slice(1)); });
  $('resetLayout').onclick = function () { resetLayout(); };
  $('zoomIn').onclick = function () { zoom = Math.min(1.6, +(zoom + 0.1).toFixed(2)); applyZoom(); };
  $('zoomOut').onclick = function () { zoom = Math.max(0.7, +(zoom - 0.1).toFixed(2)); applyZoom(); };
  applyZoom();
  // ------------------------------------------------------------------ theme
  api('GET', 'api/v1/theme').then(function (t) {
    var root = document.documentElement.style;
    // only colours set for the company (obs.theme.*): the EBX defaults are left to app.css and themes.css, so the Dark
    // theme keeps its own lighter accent; a company colour applies in both themes
    var DEFAULTS = { '--main': '#7F17FF', '--sub': '#07073C', '--btn': '#5FFFB7', '--btn-border': '#33837A' };
    [['--main', t.main], ['--sub', t.subHeader], ['--btn', t.button], ['--btn-border', t.buttonBorder]].forEach(function (c) {
      var v = c[1] ? String(c[1]).trim() : '';
      if (v && v.toUpperCase() !== DEFAULTS[c[0]] && /^#[0-9a-fA-F]{3,8}$|^rgb/.test(v)) root.setProperty(c[0], v);
    });
  }).catch(function () { });
  window.addEventListener('hashchange', function () { show(location.hash.replace('#', '') || 'overview'); });
}
