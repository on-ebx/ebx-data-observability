/* A tip behind a bulb: a short line with an amber bulb that opens the advice in place, and, for the tips the server
 * knows (SummaryService.TIPS), Explain with AI under it. What is open and the last AI answer are kept per environment,
 * so the refresh of a tile every few seconds does not close or empty them. */
import { api, esc, ic } from './core.js';
import { nBadge } from './uikit.js';

var opened = {};    // environment + tip: open
var answers = {};   // environment + tip: the last answer of the AI service

/**
 * The bulb and its advice; ai: the tip's name for the AI, or none. The text is not translated (it holds names and
 * commands from the server), unless translated is set: a fixed sentence of the screen, with its key in messages.
 */
export function bulbTip(instance, key, text, ai, translated) {
  var id = instance + '|' + key, open = !!opened[id];
  return '<div class="bulb' + (open ? ' open' : '') + '" data-bulb="' + esc(id) + '">' +
    '<button type="button" class="bulbbtn" aria-expanded="' + open + '">' + nBadge('bulb', 'amber', true) + '<span>Tip</span>' + ic('chevd', 'sm bulbchev') + '</button>' +
    '<div class="bulbbody"><p' + (translated ? '' : ' translate="no"') + '>' + esc(text) + '</p>' +
    (ai ? '<button type="button" class="secondary small" data-bulb-ai="' + esc(ai) + '">' + ic('spark', 'sm') + 'Explain with AI</button><div class="bulbai"></div>' : '') +
    '</div></div>';
}

/** Wires the bulbs of a drawn area (plain assignments: wiring again after a refresh never doubles them). show: detail.js showAiAnswer. */
export function wireBulbs(box, show) {
  box.querySelectorAll('[data-bulb]').forEach(function (b) {
    var id = b.dataset.bulb, inst = id.split('|')[0], out = b.querySelector('.bulbai'), ask = b.querySelector('[data-bulb-ai]');
    b.querySelector('.bulbbtn').onclick = function () {
      opened[id] = !b.classList.contains('open');
      b.classList.toggle('open', opened[id]);
      this.setAttribute('aria-expanded', String(opened[id]));
    };
    if (out && answers[id] && !out.childNodes.length) show(out, answers[id]);
    if (ask) ask.onclick = function () {
      ask.disabled = true;
      out.textContent = 'Asking the AI service...';
      api('POST', 'api/v1/ai/explain/tip/' + encodeURIComponent(ask.dataset.bulbAi) + '?instance=' + encodeURIComponent(inst))
        .then(function (r) { answers[id] = r; show(out, r); })
        .catch(function (e) { out.textContent = e.message; })
        .then(function () { ask.disabled = false; });
    };
  });
}
