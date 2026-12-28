/* The theme picker of the top bar: System, Light or Dark, saved for the signed-in person (PUT /api/v1/me/theme) and
 * applied at once by theme.js. The saved choice wins over this browser's copy, so it follows the person everywhere. */
import { $, api, esc, ic, toast } from './core.js';

var CHOICES = [['system', 'monitor', 'System'], ['light', 'sun', 'Light'], ['dark', 'moon', 'Dark']];

function drawThemes() {
  var cur = window.OBST ? window.OBST.choice() : 'system';
  $('themeSlot').innerHTML = '<span class="themeseg" role="radiogroup" aria-label="Theme">' + CHOICES.map(function (c) {
    return '<button type="button" role="radio" class="themeb" data-theme-pick="' + c[0] + '" aria-checked="' + (c[0] === cur) + '" title="' + esc(c[2]) +
      '" aria-label="' + esc(c[2]) + '">' + ic(c[1], 'sm') + '</button>';
  }).join('') + '</span>';
}

/** The saved choice of the signed-in person (from /api/v1/me): applied when it differs from this browser's copy. */
export function showTheme(me) {
  if (me && me.theme && window.OBST && me.theme !== window.OBST.choice()) window.OBST.set(me.theme);
  drawThemes();
}

/** Wiring done once at start; main.js calls it. */
export function init() {
  drawThemes();
  $('themeSlot').addEventListener('click', function (e) {
    var b = e.target.closest('[data-theme-pick]');
    if (!b || !window.OBST) return;
    window.OBST.set(b.dataset.themePick);
    drawThemes();
    api('PUT', 'api/v1/me/theme', { theme: b.dataset.themePick }).catch(function (x) { toast(x.message, true); });
  });
}
