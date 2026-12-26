/* Configuration > Control plane, the action form (add, edit, duplicate): one screen without scrolling. What it does and
 * how it runs are picked from icon tiles (only the ways that fit what it does are offered), the name, environment and
 * id sit on one line, the fields of the chosen way follow in three columns with examples (Tab takes one), and the
 * rarely changed options (confirmation, time limit, parameters) fold under More options. */
import { $, api, esc, ic, toast } from './core.js';
import { formDialog, options } from './uikit.js';

/** What an action does: [value, icon, label]. */
var AF_KINDS = [['restart', 'refresh', 'Restart EBX'], ['start', 'zap', 'Start EBX'], ['stop', 'eyeoff', 'Stop EBX'], ['pipeline', 'flow', 'Run a pipeline']];
/** How it runs: [value, icon, label, one-line explanation, kinds it fits]. */
var AF_TYPES = [
  ['command', 'monitor', 'Command', 'A program on this machine with its arguments, without a shell. Exit code 0 is success.', 'any'],
  ['ssh', 'plug', 'SSH', 'A command on another machine through ssh, with a key; its host key must be known.', 'any'],
  ['windows-service', 'server', 'Windows service', 'The Windows service of the application server, with sc.exe; a restart stops, waits, then starts it.', 'ebx'],
  ['kubernetes', 'layers', 'Kubernetes', 'A rolling restart of the deployment, or scaling it to 0 pods (stop) and back (start).', 'ebx'],
  ['azure-devops', 'flow', 'Azure DevOps', 'Runs a pipeline on a branch and follows it to the end. Token: a personal access token (Build: Read & execute).', 'pipeline'],
  ['jenkins', 'flow', 'Jenkins', 'Builds a job with an API token and follows it to the end.', 'pipeline'],
  ['gitlab', 'flow', 'GitLab', 'Creates a pipeline on a branch and follows it to the end.', 'pipeline'],
  ['github', 'flow', 'GitHub Actions', 'Dispatches a workflow on a branch and follows its run to the end.', 'pipeline']];
/** The fields of each way: [name, label, example]; parameters are under More options. */
var AF_FIELDS = {
  command: [['command', 'Command', 'C:/tomcat/bin/shutdown.bat'], ['workingDir', 'Working folder (optional)', '']],
  ssh: [['host', 'Host', 'ebx-prod-01'], ['user', 'User', 'ebxadmin'], ['port', 'Port', '22'], ['command', 'Command', 'sudo systemctl restart tomcat'],
    ['keyFile', 'Private key file (optional)', 'C:/keys/ebx_ed25519'], ['knownHostsFile', 'Known hosts file (optional)', '']],
  'windows-service': [['service', 'Service name', 'Tomcat9'], ['host', 'Host (optional)', '']],
  kubernetes: [['url', 'API server', 'https://k8s.company.com:6443'], ['namespace', 'Namespace', 'default'], ['deployment', 'Deployment', 'ebx'],
    ['token', 'Token', ''], ['replicas', 'Pods when started', '1']],
  'azure-devops': [['url', 'Organization', 'https://dev.azure.com/company'], ['project', 'Project', 'EBX'], ['pipeline', 'Pipeline id', '12'],
    ['ref', 'Branch', 'main'], ['token', 'Token', '']],
  jenkins: [['url', 'Jenkins address', 'https://jenkins.company.com'], ['pipeline', 'Job', 'ebx/deploy-prod'], ['user', 'User', 'ci'], ['token', 'Token', '']],
  gitlab: [['url', 'GitLab address', 'https://gitlab.com'], ['project', 'Project', 'company/ebx'], ['ref', 'Branch', 'main'], ['token', 'Token', '']],
  github: [['url', 'API address', 'https://api.github.com'], ['project', 'Repository', 'company/ebx'], ['pipeline', 'Workflow file', 'deploy.yml'],
    ['ref', 'Branch', 'main'], ['token', 'Token', '']]
};
var AF_CONFIRMS = [['', 'check', 'Default'], ['click', 'check', 'A click'], ['type-name', 'edit', 'Type the name']];
var PIPELINE_TYPES = ['azure-devops', 'jenkins', 'gitlab', 'github'];

function typeOf(v) { return AF_TYPES.filter(function (t) { return t[0] === v; })[0]; }
function fits(t, kind) { return t[4] === 'any' || (t[4] === 'pipeline') === (kind === 'pipeline'); }

function tiles(name, list, value, extra) {
  return '<div class="aftiles" role="radiogroup">' + list.map(function (x) {
    return '<label class="aftile' + (extra && !extra(x) ? ' hidden' : '') + '" title="' + esc(x[3] || x[2]) + '"><input type="radio" name="' + name + '" value="' + esc(x[0]) + '"' +
      (x[0] === value ? ' checked' : '') + '>' + ic(x[1], 'sm') + '<span>' + esc(x[2]) + '</span></label>';
  }).join('') + '</div>';
}

function picked(name) { var c = document.querySelector('input[name="' + name + '"]:checked'); return c ? c.value : ''; }

function field(f, a) {
  var v = a[f[0]];
  var input = f[0] === 'token'
    ? '<input id="af_token" type="password" autocomplete="new-password" placeholder="' + esc(a.token ? 'keep ' + a.token : 'paste the token') + '">'
    : '<input id="af_' + f[0] + '" value="' + esc(v === null || v === undefined ? '' : v) + '" placeholder="' + esc(f[2]) + '">';
  return '<div class="field"><label for="af_' + f[0] + '">' + esc(f[1]) + '</label>' + input + '</div>';
}

/** Shows the ways that fit what it does (choosing another if needed), then the fields of the chosen way. */
function refresh(a) {
  var kind = picked('afKind');
  document.querySelectorAll('input[name="afType"]').forEach(function (r) { r.closest('.aftile').classList.toggle('hidden', !fits(typeOf(r.value), kind)); });
  if (!fits(typeOf(picked('afType')) || AF_TYPES[0], kind)) {
    document.querySelector('input[name="afType"][value="' + (kind === 'pipeline' ? 'azure-devops' : 'command') + '"]').checked = true;
  }
  var t = typeOf(picked('afType'));
  $('afHow').innerHTML = ic('info', 'sm') + '<span>' + esc(t[3]) + '</span>';
  $('afFields').innerHTML = (AF_FIELDS[t[0]] || []).map(function (f) { return field(f, a); }).join('');
  $('afParams').classList.toggle('hidden', PIPELINE_TYPES.indexOf(t[0]) < 0);
}

function values() {
  var type = picked('afType');
  var v = { label: $('af_label').value, environment: $('af_env').value, kind: picked('afKind'), type: type, confirm: picked('afConfirm'),
    timeout: $('af_timeout').value, parameters: {} };
  (AF_FIELDS[type] || []).forEach(function (f) { v[f[0]] = $('af_' + f[0]).value; });
  if (PIPELINE_TYPES.indexOf(type) >= 0) {
    $('af_parameters').value.split('\n').forEach(function (l) { var i = l.indexOf('='); if (i > 0) v.parameters[l.slice(0, i).trim()] = l.slice(i + 1).trim(); });
  }
  return v;
}

/** A new id for a copy: restart-prod-copy, restart-prod-copy-2... */
function copyId(id, taken) {
  var n = 1, c = id + '-copy';
  while (taken.indexOf(c) >= 0) c = id + '-copy-' + (++n);
  return c;
}

/**
 * Opens the form. a: the action to edit, or null for a new one; copyOf: the id of the action it duplicates (its token
 * is copied by the server); setup: the Control plane settings (environments, actions); saved(settings) after a save.
 */
export function openActionForm(a, copyOf, setup, saved) {
  var isNew = !a || !!copyOf;
  a = a || { kind: 'restart', type: 'command', parameters: {} };
  var taken = setup.actions.map(function (x) { return x.id; });
  var params = Object.keys(a.parameters || {}).map(function (k) { return k + '=' + a.parameters[k]; }).join('\n');
  var dlg = formDialog({ title: copyOf ? 'Duplicate an action' : isNew ? 'Add an action' : 'Edit an action', icon: copyOf ? 'copy' : 'zap', color: 'blue', ok: 'Save',
    body: (copyOf ? '<p class="hint">A copy of every setting, the token included. Change what differs, such as the environment, then Save.</p>' : '') +
      '<div class="afrow">' +
      '<div class="field"><label for="af_label">Name on the button</label><input id="af_label" value="' + esc(a.label || '') + '" placeholder="Restart production"></div>' +
      '<div class="field"><label for="af_env">Environment</label><select id="af_env">' + options(setup.environments.map(function (e) { return [e.id, e.name]; }), a.environment) + '</select></div>' +
      (isNew ? '<div class="field"><label for="af_id">Id</label><input id="af_id" value="' + esc(copyOf ? copyId(copyOf, taken) : '') + '" placeholder="restart-prod"></div>' : '') +
      '</div>' +
      '<div class="afgroup"><div class="aflabel">What it does</div>' + tiles('afKind', AF_KINDS, a.kind) + '</div>' +
      '<div class="afgroup"><div class="aflabel">How it runs</div>' + tiles('afType', AF_TYPES, a.type) + '<div class="hint afhow" id="afHow"></div></div>' +
      '<div class="afrow afields" id="afFields"></div>' +
      '<details class="afmore"><summary>' + ic('gear', 'sm') + '<span>More options</span></summary><div class="afrow">' +
      '<div class="field"><label>Confirmation</label>' + tiles('afConfirm', AF_CONFIRMS, a.confirm || '') + '<div class="hint">Default: production asks for its name, other environments a click.</div></div>' +
      '<div class="field"><label for="af_timeout">Time limit (optional)</label><input id="af_timeout" value="' + esc(a.timeout || '') + '" placeholder="10m"></div>' +
      '<div class="field" id="afParams"><label for="af_parameters">Parameters (optional)</label><textarea id="af_parameters" rows="2" placeholder="name=value, one per line">' + esc(params) + '</textarea></div>' +
      '</div></details>',
    onOk: function () {
      var id = isNew ? $('af_id').value.trim() : a.id;
      if (isNew && !id) { toast('Give the action an id: letters, digits, . _ or -.', true); $('af_id').focus(); return false; }
      if (isNew && taken.indexOf(id) >= 0) { toast('An action with this id already exists: choose another id.', true); return false; }
      var v = values();
      if (copyOf) v.copyOf = copyOf;
      api('PUT', 'api/v1/admin/control/actions/' + encodeURIComponent(id), v)
        .then(function (d) { dlg.close(); saved(d); toast('Saved'); }).catch(function (e) { toast(e.message, true); });
      return false;
    } });
  dlg.classList.add('afdlg');
  dlg.addEventListener('close', function () { dlg.classList.remove('afdlg'); }, { once: true });
  document.querySelectorAll('input[name="afKind"]').forEach(function (r) {
    r.addEventListener('change', function () {
      // to a pipeline: Azure DevOps (the default CI/CD) unless a pipeline service is already chosen; back: a command
      var type = picked('afType'), toPipeline = r.value === 'pipeline';
      if (toPipeline && PIPELINE_TYPES.indexOf(type) < 0) document.querySelector('input[name="afType"][value="azure-devops"]').checked = true;
      if (!toPipeline && PIPELINE_TYPES.indexOf(type) >= 0) document.querySelector('input[name="afType"][value="command"]').checked = true;
      refresh(a);
    });
  });
  document.querySelectorAll('input[name="afType"]').forEach(function (r) { r.addEventListener('change', function () { refresh(a); }); });
  refresh(a);
  // a new action: the id follows the name until it is typed in
  if (isNew && !copyOf) {
    var typed = false;
    $('af_id').addEventListener('input', function () { typed = true; });
    $('af_label').addEventListener('input', function () {
      if (!typed) $('af_id').value = $('af_label').value.toLowerCase().replace(/[^a-z0-9._-]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 64);
    });
  }
}
