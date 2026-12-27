/* The Control tab (operators): the actions an administrator defined (start, stop, restart EBX, CI/CD pipelines),
 * running one with a reason (and the environment's name for production), and following the runs: each has a terminal
 * with what the action prints, received line by line every second while it runs (only the new lines each time). */
import { $, api, ago, esc, ic, safeUrl, state, time, toast } from './core.js';
import { formDialog, nBadge } from './uikit.js';
import { canSee, controlPlane } from './access.js';
import { followRun, loadEbxLogs, logsFrame, runEnded, setLogEnvironments, wireEbxLogs } from './ctllogs.js';

var CTL_KINDS = { start: ['zap', 'green', 'Start'], stop: ['eyeoff', 'rose', 'Stop'], restart: ['refresh', 'amber', 'Restart'], pipeline: ['flow', 'blue', 'Pipeline'] };
var STATES = { RUNNING: 'Running', WAITING: 'Waiting for EBX', DONE: 'Done', FAILED: 'Failed', TIMED_OUT: 'Timed out' };
var ctlTimer = null;
var actions = [];
/** The run the EBX logs are pinned to (started from this page), until it is over. */
var pinnedRun = null;

function kindOf(k) { return CTL_KINDS[k] || ['zap', 'blue', k]; }

function actionCard(a) {
  var k = kindOf(a.kind), broken = a.problems && a.problems.length;
  return '<div class="ncard"><div class="nhead">' + nBadge(k[0], k[1]) + '<div class="nfill"><b>' + esc(a.label) + '</b>' +
    '<div class="hint"><span translate="no">' + esc(a.environmentName) + '</span> · <span translate="no">' + esc(a.type) + '</span></div></div></div>' +
    (broken ? '<div class="ndetail bad">' + esc(a.problems.join(' ')) + '</div>' : '') +
    '<div class="nacts">' + (a.busy ? '<span class="hint">Another run on this environment is not over.</span>' : '') +
    '<button type="button" data-run="' + esc(a.id) + '"' + (a.busy || broken ? ' disabled' : '') + '>' + ic(k[0], 'sm') + '<span>Run</span></button></div></div>';
}

/** The terminal of each run seen: the lines received so far ({total, lines}), by run id. */
var terms = {};
var runsShown = [];
var TERM_KEEP = 2000;

function active(r) { return r.state === 'RUNNING' || r.state === 'WAITING'; }

function runRow(r, open) {
  return '<div class="ctlrun"><div class="nhead"><span class="ctlstate ' + esc(r.state) + '">' + esc(STATES[r.state] || r.state) + '</span>' +
    '<b class="nfill">' + esc(r.label) + '</b><span class="hint" title="' + esc(time(r.started)) + '">' + esc(ago(r.started)) + '</span></div>' +
    '<div class="hint"><span>By</span> <b translate="no">' + esc(r.by) + '</b> · <span translate="no">' + esc(r.reason) + '</span> · <span translate="no">' + esc(r.seconds) + ' s</span></div>' +
    (r.message ? '<div translate="no">' + esc(r.message) + '</div>' : '') +
    (canSee('logs') ? '<div><button type="button" class="link small" data-runlogs="' + esc(r.id) + '">' + ic('file', 'sm') + 'Follow its EBX logs</button></div>' : '') +
    (r.link ? '<div><a href="' + safeUrl(r.link) + '" target="_blank" rel="noopener noreferrer">' + ic('ext', 'sm') + 'Open the pipeline run</a></div>' : '') +
    '<details class="termbox" data-run="' + esc(r.id) + '"' + (open ? ' open' : '') + '><summary>' + ic('monitor', 'sm') + '<span>Terminal output</span>' +
    (active(r) ? ' <span class="termlive">live</span>' : '') + '</summary>' +
    '<div class="termbar"><button type="button" class="secondary small" data-copyterm="' + esc(r.id) + '">' + ic('copy', 'sm') + 'Copy</button></div>' +
    '<pre class="term" translate="no" tabindex="0" aria-label="Terminal output"></pre></details></div>';
}

/** One line of the terminal: commands ($ ...) and the control plane's own lines stand out. */
function termLine(l) {
  var cls = /^\$ /.test(l) ? 'tcmd' : /^\(/.test(l) || /: (done|failed|timed out) after /.test(l) || / started .* \(reason: /.test(l) ? 'tinfo' : '';
  return cls ? '<span class="' + cls + '">' + esc(l) + '</span>' : esc(l);
}

function paint(id) {
  var box = document.querySelector('.termbox[data-run="' + id + '"] pre');
  var t = terms[id];
  if (!box || !t) return;
  var follow = box.scrollHeight - box.scrollTop - box.clientHeight < 40;
  box.innerHTML = (t.gap ? '<span class="tinfo">(earlier lines are no longer kept)</span>\n' : '') + t.lines.map(termLine).join('\n');
  if (follow) box.scrollTop = box.scrollHeight;
}

/** Fetches the lines a run's terminal does not have yet; true when the run is still going. */
function pull(id) {
  var t = terms[id] = terms[id] || { total: 0, lines: [], gap: false };
  // one request at a time per run: two at once would both add the same new lines
  if (t.pending) return t.pending;
  t.pending = api('GET', 'api/v1/control/runs/' + encodeURIComponent(id) + '/output?since=' + t.total).then(function (o) {
    if (o.gap && t.total === 0) t.gap = true;
    t.lines = t.lines.concat(o.lines).slice(-TERM_KEEP);
    t.total = o.total;
    paint(id);
    return o.state === 'RUNNING' || o.state === 'WAITING';
  }).finally(function () { t.pending = null; });
  return t.pending;
}

function drawRuns(list) {
  runsShown = list;
  var pinned = pinnedRun && list.filter(function (r) { return r.id === pinnedRun; })[0];
  if (pinned && !active(pinned)) { pinnedRun = null; runEnded(); }
  var open = {};
  document.querySelectorAll('#ctlRuns .termbox:not([open])').forEach(function (d) { open[d.dataset.run] = false; });
  // every terminal is shown, except the ones closed by hand
  $('ctlRuns').innerHTML = list.length ? list.map(function (r) { return runRow(r, open[r.id] !== false); }).join('')
    : '<div class="nnone hint">No runs since EBX Observability started.</div>';
  list.forEach(function (r) {
    paint(r.id);
    // only what the terminal does not have yet: nothing when the run wrote nothing new
    if (!terms[r.id] || terms[r.id].total < r.total) pull(r.id);
  });
}

/** While a run goes on and the tab is shown: its terminal every second, the list when it ends. */
function follow() {
  clearTimeout(ctlTimer);
  var going = runsShown.filter(active);
  if (!going.length || state.tab !== 'control' || document.hidden) return;
  ctlTimer = setTimeout(function () {
    Promise.all(going.map(function (r) { return pull(r.id); })).then(function (still) {
      if (still.some(function (x) { return !x; })) loadControl(); else follow();
    }).catch(function () { follow(); });
  }, 1000);
}

/** The environments of the log panes: the monitored ones (and the actions'), a running action's first. */
function logEnvironments() {
  var envs = (state.fleet && state.fleet.instances || []).map(function (i) { return [i.id, i.label || i.id]; });
  actions.forEach(function (a) { if (!envs.some(function (e) { return e[0] === a.environment; })) envs.push([a.environment, a.environmentName]); });
  var going = runsShown.filter(active)[0];
  setLogEnvironments(envs, going ? going.environment : null);
}

function drawControl(c) {
  actions = c.actions || [];
  $('ctlActions').innerHTML = actions.length ? actions.map(actionCard).join('')
    : '<div class="nnone hint">No actions yet. An administrator adds them in Configuration, Control plane.</div>';
  drawRuns(c.runs || []);
  follow();
  logEnvironments();
}

/** Loads the actions and the runs (one request); the terminals then fetch only their new lines. */
export function loadControl() {
  if (!$('ctlActions')) return;
  // administrators without the operator role see the EBX logs only; the control plane is the operators'
  var plane = controlPlane();
  $('ctlPlane').classList.toggle('hidden', !plane);
  $('ctlRunsPanel').classList.toggle('hidden', !plane);
  $('ctlLogPanel').classList.toggle('hidden', !canSee('logs'));
  loadEbxLogs();
  if (!plane) { logEnvironments(); return; }
  api('GET', 'api/v1/control').then(drawControl).catch(function (e) { toast(e.message, true); });
}

function runDialog(a) {
  var typed = a.confirm === 'type-name';
  formDialog({ title: a.label, icon: kindOf(a.kind)[0], color: kindOf(a.kind)[1], ok: 'Run',
    body: '<p class="hint"><span>Environment</span> <b translate="no">' + esc(a.environmentName) + '</b></p>' +
      '<div class="field"><label for="ctlWhy">Why do you run it?</label><input id="ctlWhy" maxlength="300" placeholder="Change 4711, memory leak after the deployment"></div>' +
      (typed ? '<div class="field"><label for="ctlName">Type the name of the environment to confirm</label><input id="ctlName" autocomplete="off"></div>' : '') +
      '<p class="hint">' + (a.kind === 'pipeline' ? 'The pipeline runs in its CI/CD service; this page follows it.'
        : 'Its alerts are paused while it runs; then this page waits for EBX to answer again.') + '</p>',
    onOk: function (dlg) {
      api('POST', 'api/v1/control/actions/' + encodeURIComponent(a.id) + '/run', { reason: $('ctlWhy').value, confirm: typed ? $('ctlName').value : 'yes' })
        .then(function (r) {
          dlg.close(); toast('Started'); terms[r.id] = { total: 0, lines: [], gap: false };
          // the EBX logs of its environment, followed until the run is over
          pinnedRun = r.id; followRun(a.environment, a.label);
          loadControl();
        }).catch(function (e) { toast(e.message, true); });
      return false;
    } });
}

/** Copies text: the clipboard on HTTPS or this machine, a hidden text box elsewhere. */
function copyText(text) {
  if (navigator.clipboard && window.isSecureContext) { navigator.clipboard.writeText(text).then(function () { toast('Copied'); }); return; }
  var a = document.createElement('textarea'); a.value = text; document.body.appendChild(a); a.select(); document.execCommand('copy'); a.remove(); toast('Copied');
}

/** Wiring done once at start (the frame, event handlers); main.js calls it. */
export function init() {
  $('ctlView').innerHTML = '<div class="panel hidden" id="ctlPlane"><h2>' + ic('zap') + 'EBX control plane</h2>' +
    '<p class="hint" style="margin-top:-8px">Start, stop or restart EBX and run CI/CD pipelines. Every run asks why, and is kept in the audit trail.</p>' +
    '<div class="ncards" id="ctlActions"></div></div>' +
    logsFrame() +
    '<div class="panel hidden" id="ctlRunsPanel"><h2>' + ic('list') + 'Runs</h2><div id="ctlRuns"></div></div>';
  wireEbxLogs();
  $('ctlActions').addEventListener('click', function (e) {
    var b = e.target.closest('button[data-run]');
    var a = b && actions.filter(function (x) { return x.id === b.dataset.run; })[0];
    if (a) runDialog(a);
  });
  $('ctlRuns').addEventListener('toggle', function (e) {
    var d = e.target;
    if (d.classList && d.classList.contains('termbox') && d.open) { paint(d.dataset.run); pull(d.dataset.run); }
  }, true);
  $('ctlRuns').addEventListener('click', function (e) {
    var l = e.target.closest('button[data-runlogs]');
    var run = l && runsShown.filter(function (r) { return r.id === l.dataset.runlogs; })[0];
    if (run) { pinnedRun = active(run) ? run.id : null; followRun(run.environment, active(run) ? run.label : null); }
    var b = e.target.closest('button[data-copyterm]');
    if (!b) return;
    var t = terms[b.dataset.copyterm];
    copyText(t ? t.lines.join('\n') : '');
  });
  document.addEventListener('visibilitychange', function () { if (!document.hidden && state.tab === 'control') loadControl(); });
}
