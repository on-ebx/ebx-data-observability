/* Configuration > AI: the status line (on or off, main model, backup model, last answer, last error) and the meter of
 * today's token budget. One small request (GET /api/v1/ai/status), when the tab is shown and after a save or a test. */
import { $, ago, api, esc, num } from './core.js';

function aiStatusHtml(s) {
  if (!s.enabled) return '<span class="chip">off</span> <span>AI summaries are off: the dashboard shows its built-in summaries.</span>';
  var pct = s.tokenBudget ? Math.min(100, Math.round(100 * s.tokensUsedToday / s.tokenBudget)) : 0;
  var backup = s.backupProvider
    ? '<span>Backup:</span> <span translate="no">' + esc(s.backupProvider + ' · ' + (s.backupModel || '?')) + '</span>' + (s.backupReady ? '' : ' <span class="chip WARN">not ready</span>')
    : '<span class="muted">No backup model.</span>';
  return '<div class="aistline"><span class="chip OK">on</span> <span translate="no">' + esc(s.provider + ' · ' + s.model) + '</span>' +
    '<span> · </span><span>' + (s.lastAnswerAt ? 'last answer ' + ago(s.lastAnswerAt) : 'no answer yet') + '</span>' +
    (s.lastAnsweredBy === 'backup' ? ' <span class="chip WARN">by the backup model</span>' : '') + '</div>' +
    '<div class="aistline">' + backup + '</div>' +
    '<div class="aistline"><span class="aibudget" title="' + esc(num(s.tokensUsedToday) + ' / ' + num(s.tokenBudget)) + '"><i class="' + (pct >= 90 ? 'hot' : '') +
    '" style="width:' + pct + '%"></i></span> <span>' + pct + ' % of today\'s budget</span> <span class="muted" translate="no">' +
    esc(num(s.tokensUsedToday) + ' / ' + num(s.tokenBudget)) + '</span></div>' +
    (s.lastError ? '<div class="pathbad"><span>Last error:</span> <span translate="no">' + esc(s.lastError) + '</span></div>' : '');
}

/** Asks for the status and draws it in #aiStatus. */
export function loadAiStatus() {
  return api('GET', 'api/v1/ai/status').then(function (s) { $('aiStatus').innerHTML = aiStatusHtml(s); return s; })
    .catch(function () { $('aiStatus').innerHTML = ''; });
}
