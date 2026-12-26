/* Configuration > Control plane (administrators): on or off, time limits, and the actions operators may run: start,
 * stop or restart an EBX (command, ssh, Windows service, Kubernetes) or run a CI/CD pipeline (Azure DevOps, Jenkins,
 * GitLab, GitHub). Tokens are never shown; an empty token keeps the one saved. */
import { $, api, esc, ic, toast } from './core.js';
import { nBadge } from './uikit.js';
import { openActionForm } from './actionform.js';

var setup = null;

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
  $('ctlSetup').innerHTML = '<div class="panel"><h2>' + ic('zap') + 'Control plane</h2>' +
    '<p class="hint" style="margin-top:-8px">Operators start, stop or restart EBX and run CI/CD pipelines from the Control tab, with the actions defined here only. Every run asks why, and is kept in the audit trail.</p>' +
    '<div class="grid3"><label class="plain"><input type="checkbox" id="ctlOn"> <span>Control plane on</span></label>' +
    '<div class="field"><label for="ctlTimeout">Time limit of an action</label><input id="ctlTimeout" placeholder="10m"></div>' +
    '<div class="field"><label for="ctlWait">Wait for EBX to answer again</label><input id="ctlWait" placeholder="10m"></div></div>' +
    '<div class="row"><div class="auto"><button type="button" id="ctlSave">' + ic('check', 'sm') + 'Save</button></div></div></div>' +
    '<div class="panel"><h2>' + ic('list') + 'Actions</h2><div class="row"><div class="auto"><button type="button" id="ctlAdd">' + ic('plus', 'sm') + 'Add an action</button></div></div>' +
    '<div class="ncards" id="ctlList"></div></div>';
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
