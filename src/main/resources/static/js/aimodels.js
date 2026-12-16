/* A model picker: the chat models a provider offers, read from the provider (POST /api/v1/admin/ai/models, kept 10
 * minutes by the service), with a search box, Free only, and Recommended / Free badges. Used by the AI form and the AI
 * wizard; each gets its own picker in its own element. At most 80 rows are drawn; the search narrows the rest. */
import { api, esc, num } from './core.js';

var PICKER_ROWS = 80;

/**
 * Builds a picker in root. onPick(id) runs when a model is clicked. Returns load(form, freeOnly) (a promise of the list,
 * picking the newest recommended model when choose is true) and select(id).
 */
export function modelPicker(root, onPick) {
  var p = { models: [], chosen: '', timer: 0 };
  root.innerHTML = '<div class="row"><div class="field" style="flex:1 1 220px"><input data-mp="find" placeholder="Search models" autocomplete="off"></div>' +
    '<div class="auto"><label class="plain"><input type="checkbox" data-mp="free"> Free only</label></div></div><div class="ailist" data-mp="list"></div>';
  var find = root.querySelector('[data-mp="find"]'), free = root.querySelector('[data-mp="free"]'), list = root.querySelector('[data-mp="list"]');

  function draw() {
    var q = find.value.trim().toLowerCase();
    var shown = p.models.filter(function (m) { return (!free.checked || m.free) && (!q || m.id.toLowerCase().indexOf(q) >= 0); });
    list.innerHTML = shown.slice(0, PICKER_ROWS).map(function (m) {
      return '<button type="button" class="aimodel' + (m.id === p.chosen ? ' on' : '') + '" data-model="' + esc(m.id) + '"><span translate="no">' + esc(m.id) + '</span>' +
        (m.recommended ? '<span class="chip OK">Recommended</span>' : '') + (m.free ? '<span class="chip INFO">Free</span>' : '') +
        (m.contextTokens ? '<span class="muted">' + esc(num(m.contextTokens)) + ' tokens</span>' : '') + '</button>';
    }).join('') + (shown.length > PICKER_ROWS ? '<div class="muted"><span>Type to search the other models.</span></div>' : '') +
      (!shown.length ? '<div class="muted"><span>No model matches.</span></div>' : '');
  }
  // typing redraws once it pauses, so a long list stays smooth
  find.addEventListener('input', function () { clearTimeout(p.timer); p.timer = setTimeout(draw, 120); });
  free.addEventListener('change', draw);
  list.addEventListener('click', function (e) {
    var b = e.target.closest('[data-model]');
    if (!b) return;
    p.chosen = b.dataset.model;
    draw();
    onPick(p.chosen);
  });

  return {
    load: function (form, freeOnly, choose) {
      free.checked = !!freeOnly;
      return api('POST', 'api/v1/admin/ai/models', form).then(function (r) {
        p.models = r.models || [];
        p.chosen = form.model || '';
        if (choose && !p.chosen) {
          var pick = p.models.filter(function (m) { return m.recommended && (m.free || !free.checked); })[0] || p.models[0];
          if (pick) { p.chosen = pick.id; onPick(pick.id); }
        }
        draw();
        return p.models;
      });
    },
    select: function (id) { p.chosen = id || ''; draw(); }
  };
}
