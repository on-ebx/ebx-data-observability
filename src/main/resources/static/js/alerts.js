/* Alerts view. */
import { $, ago, api, chip, esc, ic, nm, state, time, toast } from './core.js';
import { aiSummary, showAiAnswer } from './detail.js';

// ------------------------------------------------------------------ alerts
export function loadAlerts() {
  var q = 'api/v1/alerts?status=' + $('alertStatus').value + ($('alertInstance').value ? '&instance=' + encodeURIComponent($('alertInstance').value) : '');
  api('GET', q).then(function (rows) {
    $('alertRows').innerHTML = rows.length ? rows.map(function (a) {
      return '<tr><td>' + chip(a.severity) + (a.status !== 'OPEN' ? ' ' + chip(a.status) : '') + '</td><td translate="no">' + esc(nm(a.instance)) + '</td>' +
        '<td><b translate="no">' + esc(a.title) + '</b><div class="muted" translate="no">' + esc(a.detail) + '</div><div class="hint">' + esc(a.ruleKey) + ' · ' + esc(a.id) + (a.suppressedBy ? ' · known issue ' + esc(a.suppressedBy) : '') + '</div>' +
        (a.dismissedBy ? '<div class="hint"><span>Dismissed by</span> <span translate="no">' + esc(a.dismissedBy) + '</span> · <span>' + ago(a.dismissedAt) + '</span>' +
          (a.status === 'DISMISSED' ? ' · <span>quiet until the problem clears, or turns critical</span>' : '') + '</div>' : '') +
        (a.ackBy ? '<div class="hint"><span>Acknowledged by</span> <span translate="no">' + esc(a.ackBy) + '</span> · <span>' + ago(a.ackAt) + '</span></div>' : '') +
        '<div class="ai hidden" id="ex-' + esc(a.id) + '" style="margin-top:8px"></div></td>' +
        '<td>' + time(a.firstSeen) + '</td><td>' + ago(a.lastSeen) + '</td><td>' + esc(a.occurrences) + '</td>' +
        '<td><div class="acts"><button class="secondary small" data-explain="' + esc(a.id) + '">' + ic('spark', 'sm') + 'Explain</button>' +
        (a.status === 'OPEN' && !a.ackBy ? '<button class="secondary small" data-ack="' + esc(a.id) + '" title="I am on it: no more repeats or escalation">' + ic('check', 'sm') + 'Acknowledge</button>' : '') +
        (state.me.operator && a.status === 'OPEN' && a.severity === 'WARNING' ? '<button class="secondary small" data-dismiss="' + esc(a.id) + '"' +
          ' title="Hides this warning until its problem clears; it opens again if it turns critical">' + ic('check', 'sm') + 'Dismiss</button>' : '') +
        (state.me.operator && a.status === 'DISMISSED' ? '<button class="secondary small" data-reopen="' + esc(a.id) + '">' + ic('refresh', 'sm') + 'Open again</button>' : '') +
        '</div></td></tr>';
    }).join('') : '<tr><td colspan="7" class="empty">' + ic('check') + ' No alerts</td></tr>';
    document.querySelectorAll('[data-dismiss], [data-reopen]').forEach(function (b) {
      b.onclick = function () {
        var id = b.dataset.dismiss || b.dataset.reopen;
        b.disabled = true;
        api('POST', 'api/v1/admin/alerts/' + encodeURIComponent(id) + (b.dataset.dismiss ? '/dismiss' : '/reopen')).then(function () {
          toast(b.dataset.dismiss ? 'Warning dismissed' : 'Warning open again');
          loadAlerts();
        }).catch(function (e) { b.disabled = false; toast(e.message, true); });
      };
    });
    document.querySelectorAll('[data-ack]').forEach(function (b) {
      b.onclick = function () {
        b.disabled = true;
        api('POST', 'api/v1/me/alerts/' + encodeURIComponent(b.dataset.ack) + '/ack').then(function () { toast('Acknowledged'); loadAlerts(); })
          .catch(function (e) { b.disabled = false; toast(e.message, true); });
      };
    });
    document.querySelectorAll('[data-explain]').forEach(function (b) {
      b.onclick = function () {
        var out = $('ex-' + b.dataset.explain);
        out.classList.remove('hidden');
        out.textContent = 'Explaining...';
        api('POST', 'api/v1/ai/explain/' + encodeURIComponent(b.dataset.explain)).then(function (r) { showAiAnswer(out, r); }).catch(function (e) { out.textContent = e.message; });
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
