/* About this service: the version in the top bar, and (administrators) Configuration > Server and storage > About
 * this service: version, where it runs from, the settings file, the folders, and the support details to copy. */
import { $, api, dur, esc, ic, state, toast } from './core.js';

var about = null;

/** Asks the server once (again after a save on Server and storage: the folders may have changed). */
export function loadAbout() {
  return api('GET', 'api/v1/about').then(function (a) { about = a; showVersion(); renderAbout(); return a; }).catch(function () { });
}

// the version next to the product name: a hover says more; administrators go to the About panel with a click
function showVersion() {
  var b = $('appVer');
  if (!b || !about) return;
  b.textContent = about.version === 'development build' ? 'dev' : 'v' + about.version;
  b.title = about.product + ' ' + about.version + ' · ' + about.edition;
  b.classList.remove('hidden');
  b.classList.toggle('link', !!state.me.admin);
}

// a long path is shortened in the middle, so its start (the drive) and its end (the file) stay readable
function middle(p, max) {
  if (!p || p.length <= max) return p || '';
  var keep = Math.floor((max - 1) / 2);
  return p.slice(0, keep) + '…' + p.slice(p.length - keep);
}

function row(icon, label, value, extra) {
  return '<span class="ic">' + ic(icon, 'sm') + '</span><span class="k">' + label + '</span><span class="v aboutv">'
    + '<code title="' + esc(value) + '">' + esc(middle(value, 64)) + '</code>'
    + '<button type="button" class="secondary small" data-copy="' + esc(value) + '" title="Copy">' + ic('copy', 'sm') + '</button>'
    + (extra || '') + '</span>';
}

/** Fills the About panel (administrators get the folders; nothing to show for viewers). */
export function renderAbout() {
  var box = $('aboutFacts');
  if (!box || !about || !about.installedIn) return;
  var ports = [about.httpPort ? 'HTTP ' + about.httpPort : '', about.httpsPort ? 'HTTPS ' + about.httpsPort : ''].filter(Boolean).join(' · ');
  // translated piece by piece: the words apart from the values
  $('aboutHead').innerHTML = '<b>' + esc(about.product + ' ' + about.version) + '</b> · <span>' + (about.edition === 'Full' ? 'Full edition' : 'Lite edition')
    + '</span> · <span>running for</span> ' + esc(dur(about.upSeconds));
  box.innerHTML =
    row('folder', 'Installed in', about.installedIn) +
    row('file', 'Settings file', about.settingsFile, ' <a href="#config" data-goto="file" class="small">Edit</a>') +
    row('db', 'Data and logs', about.dataFolder) +
    (about.workingFolder && about.workingFolder !== about.installedIn ? row('folder', 'Working folder', about.workingFolder) : '') +
    '<span class="ic">' + ic('cpu', 'sm') + '</span><span class="k">Runs on</span><span class="v aboutv">Java ' + esc(about.java) + ' · ' + esc(about.os) + '</span>' +
    '<span class="ic">' + ic('key', 'sm') + '</span><span class="k">Runs as</span><span class="v aboutv">' + esc(about.runsAs) + ' · PID ' + esc(about.pid)
    + (ports ? ' · ' + esc(ports) : '') + '</span>';
}

/** One block of plain text for a support request: no passwords, no addresses of the EBX servers. */
export function supportText() {
  if (!about) return '';
  return [
    about.product + ' ' + about.version + ' (' + about.edition + ' edition)',
    'Started: ' + about.startedAt + ' (running for ' + dur(about.upSeconds) + ')',
    'Java: ' + (about.java || ''), 'OS: ' + (about.os || ''), 'Runs as: ' + (about.runsAs || '') + ', PID ' + (about.pid || ''),
    'Installed in: ' + (about.installedIn || ''), 'Working folder: ' + (about.workingFolder || ''),
    'Settings file: ' + (about.settingsFile || ''), 'Data and logs: ' + (about.dataFolder || ''),
    'Ports: ' + [about.httpPort ? 'HTTP ' + about.httpPort : '', about.httpsPort ? 'HTTPS ' + about.httpsPort : ''].filter(Boolean).join(', '),
    'Browser: ' + navigator.userAgent
  ].join('\n');
}

// the clipboard API needs HTTPS or this machine; elsewhere a hidden text box is copied instead
function copy(text) {
  var done = function () { toast('Copied'); };
  var fallback = function () {
    var t = document.createElement('textarea');
    t.value = text; t.setAttribute('readonly', ''); t.style.position = 'fixed'; t.style.opacity = '0';
    document.body.appendChild(t); t.select();
    var ok = false;
    try { ok = document.execCommand('copy'); } catch (e) { ok = false; }
    t.remove();
    if (ok) done(); else toast('Select the text and copy it', true);
  };
  try { if (navigator.clipboard && window.isSecureContext) { navigator.clipboard.writeText(text).then(done, fallback); return; } } catch (e) { /* below */ }
  fallback();
}

/** Wiring done once at start (event handlers); main.js calls it. */
export function init() {
  $('appVer').onclick = function () {
    if (!state.me.admin) return;
    state.cfgPane = 'server';
    if (location.hash === '#config') { var b = document.querySelector('#cfgNav [data-cfg="server"]'); if (b) b.click(); } else location.hash = '#config';
  };
  $('aboutCopy').onclick = function () { copy(supportText()); };
  $('aboutFacts').addEventListener('click', function (e) { var b = e.target.closest('[data-copy]'); if (b) copy(b.dataset.copy); });
}
