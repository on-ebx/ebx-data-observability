/* Alerts view. */
import { $, ago, api, chip, esc, ic, nm, time, toast } from './core.js';
import { aiSummary } from './detail.js';

// ------------------------------------------------------------------ alerts
export function loadAlerts() {
  var q = 'api/v1/alerts?status=' + $('alertStatus').value + ($('alertInstance').value ? '&instance=' + encodeURIComponent($('alertInstance').value) : '');
  api('GET', q).then(function (rows) {
    $('alertRows').innerHTML = rows.length ? rows.map(function (a) {
      return '<tr><td>' + chip(a.severity) + (a.status !== 'OPEN' ? ' ' + chip(a.status) : '') + '</td><td translate="no">' + esc(nm(a.instance)) + '</td>' +
        '<td><b>' + esc(a.title) + '</b><div class="muted">' + esc(a.detail) + '</div><div class="hint">' + esc(a.ruleKey) + ' · ' + esc(a.id) + (a.suppressedBy ? ' · known issue ' + esc(a.suppressedBy) : '') + '</div>' +
        '<div class="ai hidden" id="ex-' + esc(a.id) + '" style="margin-top:8px"></div></td>' +
        '<td>' + time(a.firstSeen) + '</td><td>' + ago(a.lastSeen) + '</td><td>' + esc(a.occurrences) + '</td>' +
        '<td><button class="secondary small" data-explain="' + esc(a.id) + '">' + ic('spark', 'sm') + 'Explain</button></td></tr>';
    }).join('') : '<tr><td colspan="7" class="empty">' + ic('check') + ' No alerts</td></tr>';
    document.querySelectorAll('[data-explain]').forEach(function (b) {
      b.onclick = function () {
        var out = $('ex-' + b.dataset.explain);
        out.classList.remove('hidden');
        out.textContent = 'Explaining...';
        api('GET', 'api/v1/ai/explain/' + encodeURIComponent(b.dataset.explain)).then(function (r) { out.textContent = r.summary || r.error; }).catch(function (e) { out.textContent = e.message; });
      };
    });
  }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('alertStatus').onchange = loadAlerts;
  $('alertInstance').onchange = loadAlerts;
  $('aiFleet').onclick = function () { aiSummary($('alertInstance').value, $('aiFleetOut')); };
}
