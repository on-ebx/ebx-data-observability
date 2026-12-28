/* Configuration > Control plane (administrators): on or off, time limits (Advanced), and the actions operators may run: start,
 * stop or restart an EBX (command, ssh, Windows service, Kubernetes) or run a CI/CD pipeline (Azure DevOps, Jenkins,
 * GitLab, GitHub). Tokens are never shown; an empty token keeps the one saved. */
import { $, api, esc, ic, toast } from './core.js';
import { accDone, accSummary, nBadge, viewPane } from './uikit.js';
import { openActionForm } from './actionform.js';

var setup = null;
var ctlView = null;     // Standard or Advanced (uikit.js viewPane)

function actionRow(a) {
  var env = (setup.environments.filter(function (e) { return e.id === a.environment; })[0] || {}).name || a.environment;
  return '<div class="ncard"><div class="nhead">' + nBadge(a.kind === 'pipeline' ? 'flow' : 'zap', a.problems.length ? 'rose' : 'blue') +
    '<div class="nfill"><b>' + esc(a.label || a.id) + '</b><div class="hint"><span translate="no">' + esc(env) + '</span> · <span translate="no">' + esc(a.type) + '</span></div></div></div>' +
    (a.problems.length ? '<div class="ndetail bad">' + esc(a.problems.join(' ')) + '</div>' : '') +
    '<div class="nacts"><button type="button" class="secondary small" data-cedit="' + esc(a.id) + '">' + ic('edit', 'sm') + 'Edit</button>' +
    '<button type="button" class="secondary small" data-cdup="' + esc(a.id) + '" title="Duplicate this action" aria-label="Duplicate this action">' + ic('copy', 'sm') + 'Duplicate</button>' +
    '<button type="button" class="danger small" data-cdel="' + esc(a.id) + '" title="Remove this action" aria-label="Remove this action">' + ic('trash', 'sm') + '</button></div></div>';
}

function drawSetup(d) {
  setup = d;
  $('ctlOn').checked = d.enabled;
  $('ctlTimeout').value = d.timeout || '';
  $('ctlWait').value = d.healthWait || '';
  $('ctlList').innerHTML = d.actions.length ? d.actions.map(actionRow).join('')
    : '<div class="nnone hint">No actions yet. Add one for each start, stop, restart or pipeline operators may run.</div>';
  ctlView.refresh();
}

/** The one-line summary of each section. */
function summaries() {
  var on = $('ctlOn').checked, n = setup ? setup.actions.length : 0, bad = setup ? setup.actions.filter(function (a) { return a.problems.length; }).length : 0;
  accSummary('ctlSum-on', on ? '<span class="chip OK">on</span>' : '<span class="chip off">off</span>');
  accSummary('ctlSum-actions', '<span translate="no">' + n + '</span> <span>' + (n === 1 ? 'action' : 'actions') + '</span>' +
    (bad ? ' · <span class="nbad"><span translate="no">' + bad + '</span> <span>to fix</span></span>' : ''));
  var list = $('ctlSetup').querySelector('.nacclist');
  accDone(list, 'on', on);
  accDone(list, 'actions', n > 0 && !bad);
}

function sec(key, icon, color, title, body) {
  return '<details class="nacc" data-sec="' + key + '" name="ctlacc" data-group="ctlacc"><summary><span class="nnum"></span>' + nBadge(icon, color, true) +
    '<b class="ntitle">' + title + '</b><span class="nsum" id="ctlSum-' + key + '"></span>' + ic('chevd', 'sm nchev') + '</summary><div class="naccbody">' + body + '</div></details>';
}

/** Loads the settings and actions of the control plane. */
export function loadControlSetup() {
  api('GET', 'api/v1/admin/control').then(drawSetup).catch(function (e) { toast(e.message, true); });
}

/** a: the action to edit; none: a new one; copyOf: a new one filled from that action (its token kept by the server). */
function editAction(a, copyOf) {
  openActionForm(a, copyOf, setup, drawSetup);
}

function saveSettings() {
  api('PUT', 'api/v1/admin/control', { enabled: $('ctlOn').checked, timeout: $('ctlTimeout').value, healthWait: $('ctlWait').value })
    .then(function (d) { drawSetup(d); toast('Saved: operators see it at their next page load'); }).catch(function (e) { toast(e.message, true); });
}

/** Wiring done once at start (the frame, event handlers); main.js calls it. */
export function init() {
  $('ctlSetup').innerHTML = '<div class="nacclist">' +
    sec('on', 'zap', 'blue', 'Control plane on',
      '<p class="hint">Operators start, stop or restart EBX and run CI/CD pipelines from the Control tab, with the actions defined here only. Every run asks why, and is kept in the audit trail.</p>' +
      '<label class="ntog"><input type="checkbox" id="ctlOn"><span>Control plane on</span></label>' +
      '<div class="lgrid nadv"><div class="field"><label for="ctlTimeout">Time limit of an action</label><input id="ctlTimeout" placeholder="10m"></div>' +
      '<div class="field"><label for="ctlWait">Wait for EBX to answer again</label><input id="ctlWait" placeholder="10m"></div></div>' +
      '<div class="nacts"><button type="button" id="ctlSave">' + ic('check', 'sm') + 'Save</button></div>' +
      '<div class="nnext"><button type="button" class="secondary" data-nnext>Continue' + ic('chevd', 'sm') + '</button></div>') +
    sec('actions', 'list', 'violet', 'Actions',
      '<div class="nacts left"><button type="button" id="ctlAdd">' + ic('plus', 'sm') + 'Add an action</button></div>' +
      '<div class="ncards" id="ctlList"></div>') + '</div>';
  // Standard on each visit: on or off and the actions; Advanced adds the time limits
  ctlView = viewPane($('ctlSetup'), { name: 'control', summaries: summaries,
    std: 'On or off, and the actions operators may run.', adv: 'Adds the time limit of an action and the wait for EBX.' });
  $('ctlSave').onclick = saveSettings;
  $('ctlAdd').onclick = function () { editAction(null); };
  $('ctlList').addEventListener('click', function (e) {
    var b = e.target.closest('button');
    if (!b) return;
    var a = setup && setup.actions.filter(function (x) { return x.id === (b.dataset.cedit || b.dataset.cdel || b.dataset.cdup); })[0];
    if (b.dataset.cedit && a) editAction(a);
    if (b.dataset.cdup) {
      var src = setup.actions.filter(function (x) { return x.id === b.dataset.cdup; })[0];
      if (src) editAction(Object.assign({}, src, { label: src.label ? src.label + ' (copy)' : '', token: src.token }), src.id);
    }
    if (b.dataset.cdel && confirm('Remove action ' + b.dataset.cdel + '? Operators can no longer run it.')) {
      api('DELETE', 'api/v1/admin/control/actions/' + encodeURIComponent(b.dataset.cdel)).then(function (d) { drawSetup(d); toast('Removed'); })
        .catch(function (x) { toast(x.message, true); });
    }
  });
}
