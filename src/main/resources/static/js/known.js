/* Known issues view: rules and proposals. */
import { $, api, chip, esc, ic, state, time, toast } from './core.js';

// ------------------------------------------------------------------ known issues
// saved rules that matched the last message tried, highlighted in the table
var knownHits = [];
export function loadKnown() {
  api('GET', 'api/v1/ignore-rules?q=' + encodeURIComponent($('kSearch').value)).then(function (r) {
    var counts = r.absorbed24h || {};
    $('kRows').innerHTML = r.rules.length ? r.rules.map(function (k) {
      return '<tr data-rule="' + esc(k.id) + '"' + (knownHits.indexOf(k.id) >= 0 ? ' class="hit"' : '') + '><td>' + chip(k.state) + '</td><td class="msg">' + esc(k.text) + '<div class="hint">' + esc(k.type) + ' · ' + esc(k.id) + '</div></td>' +
        '<td>' + esc(k.scope) + '<div class="hint">' + esc(k.source || 'any source') + '</div></td><td>' + esc(k.action) + '</td>' +
        '<td>' + esc(k.owner) + '<div class="hint">' + esc(k.reason) + '</div></td><td>' + esc(k.expires) + '</td><td class="right">' + esc(counts[k.id] || 0) + '</td>' +
        '<td>' + (state.me.operator ? '<button class="danger small" data-rm="' + esc(k.id) + '">' + ic('trash', 'sm') + '</button>' : '') + '</td></tr>';
    }).join('') : '<tr><td colspan="8" class="empty">No known-issue rules</td></tr>';
    document.querySelectorAll('[data-rm]').forEach(function (b) {
      b.onclick = function () { api('DELETE', 'api/v1/ignore-rules/' + encodeURIComponent(b.dataset.rm)).then(function () { toast('Rule removed'); loadKnown(); }).catch(function (e) { toast(e.message, true); }); };
    });
  }).catch(function (e) { toast(e.message, true); });
  if (state.me.operator) loadProposals();
}
function ruleForm() {
  return { text: $('kText').value, type: $('kType').value, action: $('kAction').value, scope: $('kScope').value,
    source: $('kSource').value, owner: $('kOwner').value, reason: $('kReason').value, expires: $('kExpires').value };
}
/**
 * Test: the rule being written (not added yet) and the saved rules, against the message in "Try it on a message".
 * Saved rules that match are listed and highlighted in the table, so a duplicate is seen before it is added.
 */
function tryRule() {
  var msg = $('kTry').value;
  if (!msg.trim()) { $('kMsg').innerHTML = '<span class="twarn">Paste a message in Try it on a message first.</span>'; return; }
  var scope = $('kScope').value;
  api('POST', 'api/v1/ignore-rules/test', { text: msg, source: $('kSource').value, instance: scope === '*' ? '' : scope, rule: ruleForm() }).then(function (r) {
    var out = [];
    if (r.draftProblem) out.push('<div class="tcrit">' + ic('warn', 'sm') + '<span translate="no">' + esc(r.draftProblem) + '</span></div>');
    else if (r.draftMatches === true) out.push('<div class="tok">' + ic('check', 'sm') + '<span>Your rule matches this message.</span></div>');
    else if (r.draftMatches === false) out.push('<div class="twarn">' + ic('warn', 'sm') + '<span>Your rule does not match this message.</span></div>');
    var hits = r.existing || [];
    knownHits = hits.map(function (h) { return h.id; });
    if (hits.length) {
      out.push('<div class="tinfo"><span>' + (hits.length === 1 ? 'A saved rule already matches this message:' : 'Saved rules already match this message:') + '</span></div>' +
        '<ul class="khits">' + hits.map(function (h) {
          return '<li><a href="#" data-hit="' + esc(h.id) + '" translate="no">' + esc(h.id) + '</a> <span translate="no">' + esc(h.text) + '</span> ' +
            '<span class="muted" translate="no">' + esc(h.type || 'contains') + ' · ' + esc(h.action) + ' · ' + esc(h.scope || '*') + (h.source ? ' · ' + esc(h.source) : '') + '</span>' +
            (h.state === 'expired' ? ' ' + chip('expired', 'WARNING') : '') + '</li>';
        }).join('') + '</ul>');
    } else {
      out.push('<div class="muted"><span>No saved rule matches this message.</span></div>');
    }
    $('kMsg').innerHTML = out.join('');
    document.querySelectorAll('#kRows tr[data-rule]').forEach(function (tr) { tr.classList.toggle('hit', knownHits.indexOf(tr.dataset.rule) >= 0); });
    $('kMsg').querySelectorAll('[data-hit]').forEach(function (a) {
      a.onclick = function (e) {
        e.preventDefault();
        var tr = document.querySelector('#kRows tr[data-rule="' + a.dataset.hit + '"]');
        if (tr) tr.scrollIntoView({ block: 'center', behavior: 'smooth' });
      };
    });
  }).catch(function (e) { $('kMsg').textContent = e.message; });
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
  $('kTryBtn').onclick = tryRule;
  $('kTry').addEventListener('keydown', function (e) { if (e.key === 'Enter') tryRule(); });
  (function () { var d = new Date(); d.setDate(d.getDate() + 90); $('kExpires').value = d.toISOString().substring(0, 10); })();
}
