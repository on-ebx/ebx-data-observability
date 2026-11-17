/* Known issues view: rules and proposals. */
import { $, api, chip, esc, ic, state, time, toast } from './core.js';

// ------------------------------------------------------------------ known issues
export function loadKnown() {
  api('GET', 'api/v1/ignore-rules?q=' + encodeURIComponent($('kSearch').value)).then(function (r) {
    var counts = r.absorbed24h || {};
    $('kRows').innerHTML = r.rules.length ? r.rules.map(function (k) {
      return '<tr><td>' + chip(k.state) + '</td><td class="msg">' + esc(k.text) + '<div class="hint">' + esc(k.type) + ' · ' + esc(k.id) + '</div></td>' +
        '<td>' + esc(k.scope) + '<div class="hint">' + esc(k.source || 'any source') + '</div></td><td>' + esc(k.action) + '</td>' +
        '<td>' + esc(k.owner) + '<div class="hint">' + esc(k.reason) + '</div></td><td>' + esc(k.expires) + '</td><td class="right">' + esc(counts[k.id] || 0) + '</td>' +
        '<td>' + (state.me.admin ? '<button class="danger small" data-rm="' + esc(k.id) + '">' + ic('trash', 'sm') + '</button>' : '') + '</td></tr>';
    }).join('') : '<tr><td colspan="8" class="empty">No known-issue rules</td></tr>';
    document.querySelectorAll('[data-rm]').forEach(function (b) {
      b.onclick = function () { api('DELETE', 'api/v1/ignore-rules/' + encodeURIComponent(b.dataset.rm)).then(function () { toast('Rule removed'); loadKnown(); }).catch(function (e) { toast(e.message, true); }); };
    });
  }).catch(function (e) { toast(e.message, true); });
  if (state.me.admin) loadProposals();
}
function ruleForm() {
  return { text: $('kText').value, type: $('kType').value, action: $('kAction').value, scope: $('kScope').value,
    source: $('kSource').value, owner: $('kOwner').value, reason: $('kReason').value, expires: $('kExpires').value };
}
function loadProposals() {
  api('GET', 'api/v1/proposals').then(function (rows) {
    $('pRows').innerHTML = rows.length ? rows.map(function (p) {
      var r = {}; try { r = JSON.parse(p.payload); } catch (e) { }
      return '<tr><td>' + time(p.ts) + '</td><td>' + esc(p.client) + '</td><td class="msg">' + esc(r.match && r.match.text) + '<div class="hint">' + esc(r.action) + ' · scope ' + esc(r.scope) + ' · until ' + esc(r.expires) + ' · ' + esc(r.reason) + '</div></td>' +
        '<td style="white-space:nowrap"><button class="small" data-ap="' + esc(p.id) + '">Approve</button> <button class="secondary small" data-rj="' + esc(p.id) + '">Reject</button></td></tr>';
    }).join('') : '<tr><td colspan="4" class="empty">No pending proposals</td></tr>';
    document.querySelectorAll('[data-ap]').forEach(function (b) { b.onclick = function () { api('POST', 'api/v1/proposals/' + b.dataset.ap + '/approve').then(function () { toast('Approved'); loadKnown(); }).catch(function (e) { toast(e.message, true); }); }; });
    document.querySelectorAll('[data-rj]').forEach(function (b) { b.onclick = function () { api('POST', 'api/v1/proposals/' + b.dataset.rj + '/reject').then(function () { toast('Rejected'); loadKnown(); }).catch(function (e) { toast(e.message, true); }); }; });
  }).catch(function () { });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('kSearch').addEventListener('input', function () { clearTimeout(loadKnown.h); loadKnown.h = setTimeout(loadKnown, 250); });
  $('kAdd').onclick = function () {
    api('POST', 'api/v1/ignore-rules', ruleForm()).then(function (r) { toast('Rule ' + r.id + ' added'); $('kText').value = ''; $('kReason').value = ''; $('kMsg').textContent = ''; loadKnown(); })
      .catch(function (e) { $('kMsg').textContent = e.message; toast('Rule not added', true); });
  };
  $('kTryBtn').onclick = function () {
    api('POST', 'api/v1/ignore-rules/test', { text: $('kTry').value, source: $('kSource').value, instance: $('kScope').value === '*' ? '' : $('kScope').value })
      .then(function (r) { $('kMsg').textContent = r.matched ? 'Matched by rule ' + r.rule + ' (' + r.action + ')' : 'No active rule matches this text.'; })
      .catch(function (e) { $('kMsg').textContent = e.message; });
  };
  (function () { var d = new Date(); d.setDate(d.getDate() + 90); $('kExpires').value = d.toISOString().substring(0, 10); })();
}
