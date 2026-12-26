/* Environment wizard: connect, test, save; find EBX on this machine. */
import { $, api, chip, esc, gb, ic, markNewEnv, pct, state, toast } from './core.js';
import { loadConfig, val } from './config.js';
import { loadFleet } from './fleet.js';

// environment wizard
// a database password found on this machine (Use this EBX): only a reference to it, kept on the server for this
// session; the password itself never reaches the page, so it cannot be shown. A typed password replaces it.
var foundDbPwd = null;
var FOUND_PWD_HINT = 'found on this machine, hidden';
function setFoundDbPwd(ref) {
  foundDbPwd = ref || null;
  var f = fieldOf('wDbPwd');
  f.classList.toggle('secret-found', !!foundDbPwd);
  if (foundDbPwd) { $('wDbPwd').value = ''; $('wDbPwd').placeholder = FOUND_PWD_HINT; $('wDbPwd').dataset.foundHint = '1'; }
  else if ($('wDbPwd').dataset.foundHint) { $('wDbPwd').placeholder = ''; delete $('wDbPwd').dataset.foundHint; }
}
/** Closing or reopening the wizard: the found passwords kept on the server for it are dropped too. */
function forgetFound() {
  if (!foundDbPwd) return;
  setFoundDbPwd(null);
  api('POST', 'api/v1/config/instances/forget-found').catch(function () { /* it expires on its own */ });
}
function step(n) {
  document.querySelectorAll('#wizard .step').forEach(function (s) { var k = Number(s.dataset.step); s.className = 'step' + (k === n ? ' active' : k < n ? ' done' : ''); });
  document.querySelectorAll('#wizard [data-pane]').forEach(function (p) { p.classList.toggle('hidden', Number(p.dataset.pane) !== n); });
}
export function openWizard(i) {
  i = i || {};
  forgetFound();
  state.editingId = i.id || null;
  $('wLabel').value = i.label || i.id || '';
  $('wId').value = i.id || '';
  $('wEnv').value = i.environment || 'prod';
  $('wUrl').value = i.baseUrl || '';
  tlsPin = i.tlsCertificate || null;
  $('wUser').value = i.user || '';
  $('wPwd').value = '';
  $('wPwd').placeholder = i.password && i.password !== '(not set)' ? 'keep ' + i.password : 'not set';
  $('wLogDir').value = i.logDir || '';
  $('wProps').value = i.ebxProperties || '';
  $('wRepoDir').value = i.repositoryDir || '';
  $('wDiskTest').checked = i.diskTest !== false;
  var lic = i.license || {};
  $('wLicW').value = lic.warningDays === null || lic.warningDays === undefined ? '' : lic.warningDays;
  $('wLicC').value = lic.criticalDays === null || lic.criticalDays === undefined ? '' : lic.criticalDays;
  $('wLicTW').value = lic.trialWarningDays === null || lic.trialWarningDays === undefined ? '' : lic.trialWarningDays;
  $('wLicTC').value = lic.trialCriticalDays === null || lic.trialCriticalDays === undefined ? '' : lic.trialCriticalDays;
  $('wDbUrl').value = i.databaseUrl || '';
  $('wDbUser').value = i.databaseUser || ''; $('wDbPwd').value = '';
  $('wDbPwd').placeholder = i.databasePassword && i.databasePassword !== '(not set)' ? 'keep ' + i.databasePassword : '';
  $('wDbOn').checked = i.databaseMonitored !== false;
  $('wDbRow').classList.toggle('hidden', !$('wDbOn').checked);
  $('wServerLogs').value = i.serverLogDir || i.tomcatLogDir || '';
  $('wServerType').value = i.serverType || 'auto';
  $('wJmxClientJar').value = i.jmxClientJar || '';
  $('wJmxMatch').value = i.jmxLocalMatch || '';
  $('wJmxHttpPort').value = i.jmxLocalHttpPort || '';
  $('wJmxHost').value = i.jmxHost || ''; $('wJmxPort').value = i.jmxPort || ''; $('wJmxUrl').value = i.jmxUrl || '';
  jmxAlso = false;
  setJmxMode(i.jmxEnabled ? (i.jmxLocal ? 'local' : 'remote') : 'off');
  $('wJmxUser').value = i.jmxUser || ''; $('wJmxPwd').value = '';
  $('wJmxList').innerHTML = '';
  clearFound();
  $('wFound').innerHTML = '';
  $('wFilled').classList.add('hidden');
  $('wGaps').classList.add('hidden');
  $('wizard').classList.remove('hidden');
  step(1);
  document.querySelectorAll('#wizard details.fsec').forEach(function (d) { d.open = false; });
  secState();
  $('wizard').scrollIntoView({ behavior: 'smooth' });
  // a new environment: look for EBX on this machine at once, so it can be picked before typing anything
  if (!state.editingId) findEbx();
}
// the id shown under the name: a preview of what the service makes from it (it adds -2 when taken)
function slugId(label) {
  var x = String(label || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
  x = x.slice(0, 40).replace(/-+$/, '');
  return x || 'ebx';
}
/** A number of days from a license box, or null for the default. */
function days(id) { var v = val(id); return v === '' || v === null || v === undefined ? null : Number(v); }

function instanceForm() {
  return { id: state.editingId || null, label: val('wLabel'), environment: val('wEnv'), baseUrl: val('wUrl'), user: val('wUser'), password: val('wPwd'),
    logDir: val('wLogDir'), ebxProperties: val('wProps'), repositoryDir: val('wRepoDir'), diskTest: $('wDiskTest').checked, databaseEnabled: $('wDbOn').checked,
    license: { warningDays: days('wLicW'), criticalDays: days('wLicC'), trialWarningDays: days('wLicTW'), trialCriticalDays: days('wLicTC') },
    databaseSource: val('wDbUrl') ? 'url' : 'auto', serverLogDir: val('wServerLogs'), serverType: val('wServerType') || 'auto',
    jmxClientJar: val('wJmxClientJar'), tlsCertificate: tlsPin,
    jmxEnabled: jmxMode() !== 'off', jmxLocal: jmxMode() === 'local', jmxLocalMatch: val('wJmxMatch'),
    jmxLocalHttpPort: val('wJmxHttpPort') ? Number(val('wJmxHttpPort')) : null,
    jmxHost: val('wJmxHost'), jmxPort: val('wJmxPort') ? Number(val('wJmxPort')) : null, jmxUrl: val('wJmxUrl'),
    jmxUser: val('wJmxUser'), jmxPassword: val('wJmxPwd'),
    databaseUrl: val('wDbUrl'), databaseUser: val('wDbUser'), databasePassword: val('wDbPwd') || foundDbPwd || '' };
}
function showGaps() {
  var g = [];
  if (!val('wLogDir')) g.push('<b>No EBX log folder</b>: EBX errors and warnings from its logs are not followed (log alerts, error counts).');
  if (!val('wProps') && $('wDbOn').checked && !val('wDbUrl')) g.push('<b>No ebx.properties</b> (and no JDBC URL): the repository database is not found, so its availability, response time and heartbeat are not checked.');
  else if (!val('wProps')) g.push('<b>No ebx.properties</b>: the repository settings of EBX are not read from this machine.');
  if (!val('wServerLogs') && (val('wServerType') === 'auto' || !val('wServerType')) && jmxMode() !== 'local') g.push('<b>No server log folder</b>: application server errors, request rate and HTTP 5xx are not shown.');
  if (jmxMode() === 'off') g.push('<b>JMX off</b>: memory, GC and threads are not shown.');
  if (state.cfg && state.cfg.edition === 'full' && !val('wUser')) g.push('<b>No EBX user</b>: the Data health checks cannot read the tables of this environment.');
  $('wGaps').innerHTML = g.length ? ic('info', 'sm') + ' <b>Not all features can be observed</b> with these settings. You can save now and add them later (Configuration → Environments → Edit).<ul><li>' + g.join('</li><li>') + '</li></ul>' : '';
  $('wGaps').classList.toggle('hidden', !g.length);
}
// ---- HTTPS: a certificate that the Java of the monitor does not trust (self-signed, or a company CA it does not know)
var tlsPin = null;   // SHA-256 fingerprint of the certificate trusted for this environment
function hostPort(u) { var m = /^https?:\/\/([^\/]+)/i.exec(String(u || '').trim()); return m ? m[1].toLowerCase() : ''; }
function untrusted(h) { return h && h.error && /PKIX|certification path|SSLHandshake|CertificateException|not trusted/i.test(h.error); }
function shortFp(fp) { return String(fp || '').split(':').slice(0, 6).join(':') + '…'; }
function dn(x) { var m = /CN=([^,]+)/.exec(x || ''); return m ? m[1] : (x || '?'); }
function day(iso) { var d = new Date(iso); return isNaN(d) ? iso : d.toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' }); }
// onAny (standby only): accept any certificate from that address, without checking it
export function certificateBox(box, url, pinned, onTrust, onForget, path, onAny) {
  // what is trusted now; or, after a refused handshake, the certificate shown, for an administrator to trust
  if (pinned && !onTrust) {
    box.innerHTML = ic('check', 'sm') + '<span>HTTPS certificate trusted for this environment: <code translate="no" title="' + esc(pinned) + '">SHA-256 ' + esc(shortFp(pinned)) + '</code>. ' +
      'Only this exact certificate is accepted; when EBX gets a new one, trust it again.</span><button class="link small" type="button" data-certforget>Stop trusting it</button>';
    box.className = 'certbox ok'; box.querySelector('[data-certforget]').onclick = onForget;
    return;
  }
  box.className = 'certbox warn';
  box.innerHTML = '<span class="muted">Reading the certificate...</span>';
  api('POST', path || 'api/v1/admin/certificate', { url: url }).then(function (c) {
    var problems = [];
    if (!c.valid) problems.push('it has expired or is not valid yet');
    if (c.names && c.names.length && c.names.map(function (n) { return n.toLowerCase(); }).indexOf(String(c.host).toLowerCase()) < 0) problems.push('it is for ' + c.names.join(', ') + ', not ' + c.host);
    box.innerHTML = '<div class="certhead">' + ic('lock', 'sm') + '<b>The HTTPS certificate of this EBX is not trusted by the Java that runs the monitor</b></div>' +
      '<table class="kv"><tbody>' +
      '<tr><td>Issued to</td><td translate="no">' + esc(dn(c.subject)) + (c.names && c.names.length ? ' <span class="muted">(' + esc(c.names.join(', ')) + ')</span>' : '') + '</td></tr>' +
      '<tr><td>Issued by</td><td translate="no">' + esc(c.selfSigned ? 'itself (self-signed)' : dn(c.issuer)) + '</td></tr>' +
      '<tr><td>Valid until</td><td>' + esc(day(c.validUntil)) + (c.valid ? '' : ' ' + chip('expired', 'CRITICAL')) + '</td></tr>' +
      '<tr><td>SHA-256</td><td><code translate="no" style="overflow-wrap:anywhere">' + esc(c.fingerprint) + '</code></td></tr></tbody></table>' +
      '<div class="hint">Compare the fingerprint with the one of the EBX server (ask its administrator, or open the EBX address in a browser and view the certificate). ' +
      'Trusting it lets the monitor connect to this environment only while EBX shows exactly this certificate. The alternative: add it, or the company CA that signed it, to the Java trust store of the monitor.' +
      (problems.length ? ' <b>Be careful: ' + esc(problems.join('; ')) + '.</b>' : '') + '</div>' +
      (onAny ? '<div class="hint">Or accept any certificate from this address: the failover then goes ahead without checking it, and every test, event and failover message says so. ' +
        'Less safe: the activation key is sent to whoever answers there.</div>' : '') +
      '<div class="row" style="justify-content:flex-end;margin-top:8px">' +
      (onAny ? '<div class="auto"><button type="button" class="secondary" data-certany>' + ic('warn', 'sm') + 'Accept any certificate</button></div>' : '') +
      '<div class="auto"><button type="button" data-certtrust' + (c.valid ? '' : ' disabled') + '>' + ic('check', 'sm') + 'Trust this certificate</button></div></div>';
    var b = box.querySelector('[data-certtrust]'); if (b) b.onclick = function () { onTrust(c.fingerprint); };
    var y = box.querySelector('[data-certany]'); if (y) y.onclick = onAny;
  }).catch(function (e) { box.innerHTML = '<span>' + esc(e.message) + '</span>'; });
}
function showCert(h) {
  var box = $('wCert'), url = val('wUrl');
  var https = /^https:/i.test(url);
  if (!https) { box.className = 'certbox hidden'; return; }
  if (untrusted(h)) {
    certificateBox(box, url, null, function (fp) { tlsPin = fp; toast('Certificate trusted for this environment: save to keep it'); runTest(); });
  } else if (tlsPin) {
    certificateBox(box, url, tlsPin, null, function () { tlsPin = null; runTest(); });
  } else box.className = 'certbox hidden';
}
// Save is offered only once a test of what will be saved has finished; a newer test replaces an older one.
var testRun = 0;
function testState(running, done) {
  $('wRetest').disabled = running;
  $('wNext2').disabled = !done;
  $('wNext2').title = done ? '' : running ? 'Save is available once the test has finished.' : 'The test could not run: fix the settings, then test again.';
}
function runTest() {
  var mine = ++testRun;
  testState(true, false);
  showGaps();
  $('wCert').className = 'certbox hidden';
  $('wTest').innerHTML = '<span class="muted">Testing ' + esc(val('wUrl')) + '...</span>';
  api('POST', 'api/v1/config/instances/test', instanceForm()).then(function (r) {
    if (mine !== testRun) return;
    function line(name, v, extra, key) { return '<tr><td>' + esc(name) + '</td><td>' + (v ? chip(v.status) : chip('skipped')) + '</td><td>' + esc(extra || (v && v.error) || '') + '</td></tr>' + fix(key); }
    // what a failed line means and what to do, in plain words (from the service), under that line
    function fix(key) { var a = key && r.advice && r.advice[key]; return a ? '<tr class="tfix"><td></td><td colspan="2">' + esc(a) + '</td></tr>' : ''; }
    $('wTest').innerHTML = '<table><tbody>' +
      line('EBX health check (no login needed)', r.health, r.health && r.health.status === 'UP' ? r.health.latencyMs + ' ms' : null, 'health') +
      (r.ebx5 ? '<tr><td>Sign-in with the EBX user (for Data health)</td><td>' + chip('skipped') + '</td><td>' + esc('EBX 5 has no data health, so the EBX user is not needed') + '</td></tr>'
        : r.signIn && r.signIn.status === 'OFF' ? '<tr><td>Sign-in with the EBX user (for Data health)</td><td>' + chip('skipped') + '</td><td>' + esc('No user given: only the Data health checks (EBX Data Observability) need one') + '</td></tr>'
        : line('Sign-in with the EBX user (for Data health)', r.signIn, r.signIn && r.signIn.status === 'OK' ? r.signIn.latencyMs + ' ms' : null, 'signIn')) +
      line('Repository database', r.database, r.database && r.database.status === 'UP' ? r.database.product + ', ' + r.database.latencyMs + ' ms' : null, 'database') +
      line('JVM over JMX', r.jmx, r.jmx && r.jmx.status === 'OK' ? 'heap ' + pct(r.jmx.heapPercent) + ' of ' + gb(r.jmx.heapMaxMb) + ', ' + r.jmx.threads + ' threads' : null, 'jmx') +
      '<tr><td>EBX log folder</td><td colspan="2">' + esc(r.logs) + '</td></tr>' + fix('logs') +
      '<tr><td>' + esc((r.serverName || 'Application server') + ' log folder') + '</td><td colspan="2">' + esc(r.serverLogs) + '</td></tr>' + fix('serverLogs') + '</tbody></table>';
    showCert(r.health);
    testState(false, true);
  }).catch(function (e) {
    if (mine !== testRun) return;
    $('wTest').textContent = e.message;
    testState(false, false);
  });
}
var SERVER_NAMES = { tomcat: 'Tomcat', jboss: 'JBoss', liberty: 'Liberty' };
function jmxMode() { var r = document.querySelector('input[name="wJmx"]:checked'); return r ? r.value : 'off'; }
// the optional sections are closed, each with what is set in it on the right; one opens by a click, or where Find
// filled something in or something is still to fill
// each folded section: a mark (ok: set and complete, todo: something to fill, off: not used, which is fine for an
// optional part) and what is set in it
var SEC_MARK = { ok: ['check', 'Set'], todo: ['warn', 'To fill'], off: ['', 'Not used'] };
function secState() {
  var put = function (id, v, mark) {
    var e = $(id); if (!e) return;
    // a field Find marked "to fill" makes its section one to fill, whatever else is set
    var d = e.closest('details');
    if (d && d.querySelector('.field.needs')) { mark = 'todo'; v = 'Fields marked to fill'; }
    var m = SEC_MARK[mark];
    e.className = 'sstate ' + mark;
    e.innerHTML = '<span>' + esc(v) + '</span><span class="smark" title="' + m[1] + '" aria-label="' + m[1] + '">' + (m[0] ? ic(m[0], 'sm') : '') + '</span>';
  };
  var set = function (ids) { return ids.filter(function (id) { return val(id); }).length; };
  // a password typed, kept from the settings ("keep ..."), or found on this machine
  var pwd = function (id) { var e = $(id); return !!(e.value || /^keep /.test(e.placeholder || '') || (e.closest('.field') || e).classList.contains('found')); };
  var full = state.cfg && state.cfg.edition === 'full';
  put('sSignin', val('wUser') ? val('wUser') + (pwd('wPwd') ? '' : ' · no password') : 'Not set',
    val('wUser') && pwd('wPwd') ? 'ok' : full ? 'todo' : 'off');
  var files = set(['wLogDir', 'wProps', 'wRepoDir']);
  put('sFiles', files ? files + ' of 3 set' : 'Not set', files ? 'ok' : 'off');
  // the database: from a JDBC URL (with its user and password), or read from ebx.properties
  var db = !$('wDbOn').checked ? ['Off', 'off']
    : val('wDbUrl') ? (val('wDbUser') && pwd('wDbPwd') ? ['JDBC URL', 'ok'] : ['JDBC URL · user or password missing', 'todo'])
    : val('wProps') ? ['From ebx.properties', 'ok'] : ['Needs ebx.properties or a JDBC URL', 'todo'];
  put('sDb', db[0], db[1]);
  var srv = $('wServerType'), type = srv.value === 'auto' ? 'Find out' : srv.options[srv.selectedIndex].text;
  put('sServer', type + (val('wServerLogs') ? ' · log folder set' : ''), val('wServerLogs') ? 'ok' : 'off');
  var m = jmxMode(), port = val('wJmxUrl') || (val('wJmxHost') && val('wJmxPort'));
  put('sJmx', m === 'off' ? 'Off' : m === 'local' ? 'This machine' : port ? 'JMX port' : 'JMX port · host and port missing',
    m === 'off' ? 'off' : m === 'remote' && !port ? 'todo' : 'ok');
  put('sLic', set(['wLicW', 'wLicC', 'wLicTW', 'wLicTC']) ? 'Custom limits' : 'Default limits', 'ok');
  // nothing filled in yet: Find EBX on this machine is the way to start, so it stands out
  $('wFindBtn').classList.toggle('due', !val('wLabel') && !val('wUrl'));
}
function openMarked() {
  document.querySelectorAll('#wizard details.fsec').forEach(function (d) { if (d.querySelector('.found, .needs, .segmented.found')) d.open = true; });
}
function setJmxMode(m) {
  document.querySelectorAll('input[name="wJmx"]').forEach(function (r) { r.checked = r.value === m; });
  $('wJmxLocal').classList.toggle('hidden', m !== 'local');
  // with "This machine", a JMX port is an extra (tried first): folded behind a link unless one is already set
  var port = m === 'remote' || (m === 'local' && (jmxAlso || ['wJmxHost', 'wJmxPort', 'wJmxUrl'].some(function (id) { return val(id); })));
  $('wJmxRemote').classList.toggle('hidden', !port);
  $('wJmxAlso').classList.toggle('hidden', m !== 'local' || port);
}
var jmxAlso = false;
// ---- find EBX on this machine and fill the form from it
var FIELD_NAMES = { wLabel: 'name', wUrl: 'EBX URL', wLogDir: 'EBX log folder', wProps: 'ebx.properties', wServerType: 'server',
  wServerLogs: 'server log folder', wJmxMatch: 'Java process', wJmxHttpPort: 'HTTP or HTTPS port', wDbOn: 'database monitoring', wJmx: 'JMX',
  wDbUrl: 'database JDBC URL', wDbUser: 'database user', wDbPwd: 'database password' };
var finder = { ebx: [], jvms: null };
function fieldOf(id) { var e = $(id); return e && e.closest('.field'); }
function badge(field, text, cls) {
  if (!field) return;
  var lab = field.querySelector('label'); if (!lab) return;
  var b = lab.querySelector('.fbadge'); if (!b) { b = document.createElement('span'); lab.appendChild(b); }
  b.className = 'fbadge' + (cls ? ' ' + cls : ''); b.textContent = text;
}
function unmark(field) {
  if (!field) return;
  field.classList.remove('found', 'needs');
  var b = field.querySelector('label .fbadge'); if (b) b.remove();
  var g = field.querySelector('.suggest'); if (g) g.remove();
}
function clearFound() {
  setFoundDbPwd(null);
  document.querySelectorAll('#wizard .field.found, #wizard .field.needs, #wizard .field .suggest').forEach(function (f) {
    if (f.classList.contains('suggest')) f.remove(); else unmark(f);
  });
  var seg = document.querySelector('#wizard .segmented'); if (seg) seg.classList.remove('found');
  document.querySelectorAll('#wFound .fcard.picked').forEach(function (c) { c.classList.remove('picked'); });
}
function offer(id, value, filled, kept) {
  if (value === null || value === undefined || value === '') return;
  var e = $(id), f = fieldOf(id), v = String(value);
  var cur = e.type === 'checkbox' ? null : String(e.value || '');
  var empty = cur === '' || (id === 'wServerType' && cur === 'auto');
  if (empty) {
    e.value = v; e.dispatchEvent(new Event('input')); e.dispatchEvent(new Event('change'));
    f.classList.add('found'); badge(f, 'found'); filled.push(FIELD_NAMES[id] || id);
  } else if (e.type !== 'password' && !e.hasAttribute('data-password') && cur.replace(/\\/g, '/').toLowerCase() !== v.replace(/\\/g, '/').toLowerCase()) {
    var g = document.createElement('div'); g.className = 'suggest';
    g.innerHTML = 'Found here: <code translate="no">' + esc(id === 'wServerType' ? (SERVER_NAMES[v] || v) : v) + '</code> <button class="link small" type="button">Use it</button>';
    g.querySelector('button').onclick = function () { e.value = v; e.dispatchEvent(new Event('input')); e.dispatchEvent(new Event('change')); unmark(f); f.classList.add('found'); badge(f, 'found'); };
    f.appendChild(g); kept.push(FIELD_NAMES[id] || id);
  }
}
function applyFound(f, card) {
  clearFound();
  if (card) card.classList.add('picked');
  var filled = [], kept = [];
  if (!val('wLabel')) offer('wLabel', f.label || f.id, filled, kept);   // a name already given is never offered over
  offer('wUrl', f.baseUrl, filled, kept);
  offer('wLogDir', f.logDir, filled, kept);
  offer('wProps', f.ebxProperties, filled, kept);
  offer('wServerType', f.serverType, filled, kept);
  offer('wServerLogs', f.serverLogDir, filled, kept);
  if (jmxMode() === 'off') {
    setJmxMode('local');
    var seg = document.querySelector('#wizard .segmented'); if (seg) seg.classList.add('found');
    filled.push('JMX: this machine');
  }
  if (jmxMode() === 'local') {
    offer('wJmxMatch', f.jmxLocalMatch || f.pid, filled, kept);
    offer('wJmxHttpPort', f.httpPort, filled, kept);
  }
  // the repository database: from ebx.properties (read when checking), from the JNDI datasource jdbc/EBX_REPOSITORY
  // of the server (filled in here), or to be typed in
  var dbTodo = false;
  if ($('wDbOn').checked && !f.databaseEmbedded) {
    if (f.databaseUrl) {
      offer('wDbUrl', f.databaseUrl, filled, kept);
      offer('wDbUser', f.databaseUser, filled, kept);
      // the password stays on the server: the box shows it was found, never its value, and has no Show button
      if (f.databasePasswordRef && !val('wDbPwd') && !/^keep /.test($('wDbPwd').placeholder || '')) {
        setFoundDbPwd(f.databasePasswordRef);
        var pf0 = fieldOf('wDbPwd'); pf0.classList.add('found'); badge(pf0, 'found'); filled.push(FIELD_NAMES.wDbPwd || 'database password');
      }
    } else if (!f.databaseFrom && !val('wDbUrl')) {
      ['wDbUrl', 'wDbUser', 'wDbPwd'].forEach(function (id) { var x = fieldOf(id); x.classList.add('needs'); badge(x, 'to fill', 'needs'); });
      dbTodo = true;
    }
  }
  // an embedded H2 repository is held open by EBX: it cannot be checked from here
  if (f.databaseEmbedded && $('wDbOn').checked) {
    $('wDbOn').checked = false; $('wDbOn').onchange();
    var df = fieldOf('wDbOn'); df.classList.add('found'); badge(df, 'off: embedded H2'); filled.push('database monitoring off (embedded H2)');
  }
  // what only a person can give: the read-only account
  var todo = [];
  var needsUser = state.cfg && state.cfg.edition === 'full';   // only data health signs in to EBX
  if (needsUser && !val('wUser')) { var uf = fieldOf('wUser'); uf.classList.add('needs'); badge(uf, 'to fill', 'needs'); todo.push('read-only EBX user'); }
  if (needsUser && !val('wPwd') && !/^keep /.test($('wPwd').placeholder || '')) { var pf = fieldOf('wPwd'); pf.classList.add('needs'); badge(pf, 'to fill', 'needs'); todo.push('its password'); }
  var missing = [];
  if (!f.logDir) missing.push('EBX log folder');
  if (!f.ebxProperties) missing.push('ebx.properties');
  if (dbTodo) todo.push('the database JDBC URL, user and password (ebx.properties has no ebx.persistence.url, and the JNDI datasource jdbc/EBX_REPOSITORY was not found in context.xml or server.xml; or untick the database check)');
  var dbNote = f.databaseUrl && f.databaseFrom ? ' Database connection read from ' + esc(f.databaseFrom) + ' (JNDI jdbc/EBX_REPOSITORY); it is used read-only.' : '';
  $('wFilled').innerHTML = ic('check', 'sm') + '<span><b>' + filled.length + ' field' + (filled.length === 1 ? '' : 's') + ' filled in</b> from ' +
    esc(f.baseUrl || ('process ' + (f.pid || ''))) + (filled.length ? ' (' + esc(filled.join(', ')) + ')' : '') + '. Check the highlighted fields.' +
    (kept.length ? ' Kept what you typed for ' + esc(kept.join(', ')) + ': the value found is offered under each.' : '') +
    (todo.length ? ' Still to fill: <b>' + esc(todo.join(' and ')) + '</b>.' : '') +
    (missing.length ? ' Not found: ' + esc(missing.join(' and ')) + ' (optional; you can save without them).' : '') + dbNote +
    '</span><span style="flex:1"></span><button class="link small" type="button" id="wClearFound">Clear highlights</button>';
  $('wFilled').classList.remove('hidden');
  $('wClearFound').onclick = function () { clearFound(); $('wFilled').classList.add('hidden'); };
  openMarked(); secState();
  var first = document.querySelector('#wizard .field.needs input') || document.querySelector('#wizard .field.found input');
  if (first) { first.scrollIntoView({ behavior: 'smooth', block: 'center' }); if (first.closest('.field.needs')) setTimeout(function () { first.focus({ preventScroll: true }); }, 400); }
}
// a Java process that is not EBX: only its JVM part (JMX, server type and logs) is used
function applyJvm(j, card) {
  clearFound();
  if (card) card.classList.add('picked');
  var filled = [], kept = [];
  if (jmxMode() === 'off') { setJmxMode('local'); var seg = document.querySelector('#wizard .segmented'); if (seg) seg.classList.add('found'); filled.push('JMX: this machine'); }
  if (jmxMode() === 'local') {
    offer('wJmxMatch', j.ebxHome || j.serverBase || j.pid, filled, kept);
    offer('wJmxHttpPort', (j.httpPorts || [])[0], filled, kept);
  }
  offer('wServerType', j.serverType, filled, kept);
  offer('wServerLogs', j.serverLogDir, filled, kept);
  $('wFilled').innerHTML = ic('check', 'sm') + '<span><b>' + filled.length + ' field' + (filled.length === 1 ? '' : 's') + ' filled in</b> from process ' + esc(j.pid) +
    ' (JVM only: it is not an EBX, so the EBX URL and folders are yours to give).</span>';
  $('wFilled').classList.remove('hidden');
  openMarked(); secState();
}
// "HTTP 8080 · HTTPS 8443": the web ports of a Java process
function portsText(j) {
  var all = j.httpPorts || [], sec = j.httpsPorts || [];
  var plain = all.filter(function (p) { return sec.indexOf(p) < 0; });
  return [plain.length ? 'HTTP ' + plain.join(', ') : null, sec.length ? 'HTTPS ' + sec.join(', ') : null].filter(Boolean).join(' · ');
}
// the port of an address: "https://localhost:8443/ebx" -> 8443 (the default port of the scheme when none is written)
function portOf(u) {
  var m = /^(https?):\/\/[^\/:]+(?::(\d+))?/i.exec(String(u || '').trim());
  return !m ? null : m[2] ? Number(m[2]) : (m[1].toLowerCase() === 'https' ? 443 : 80);
}
// the EBX found, with the address picked on its card (HTTP or HTTPS) when it serves on more than one
function withAddress(f, card) {
  var sel = card && card.querySelector('select[data-addr]');
  if (!sel || !sel.value || sel.value === f.baseUrl) return f;
  var g = Object.assign({}, f); g.baseUrl = sel.value; g.httpPort = portOf(sel.value); return g;
}
function shortProcess(t) {
  t = String(t || '');
  return t.length > 140 ? t.slice(0, 137) + '...' : t;
}
// the same EBX: same address (localhost, 127.0.0.1 and this host's name count as one), or the same Java process folder
function sameUrl(a, b) {
  function n(u) { return String(u || '').trim().toLowerCase().replace(/\/+$/, '').replace(/\/ebx$/, '')
    .replace(/\/\/(127\.0\.0\.1|\[::1\]|0\.0\.0\.0)(?=[:\/]|$)/, '//localhost').replace('//' + location.hostname.toLowerCase(), '//localhost'); }
  return !!a && !!b && n(a) === n(b);
}
function samePath(a, b) {
  function n(x) { return String(x || '').trim().replace(/\\/g, '/').replace(/\/+$/, '').toLowerCase(); }
  return !!a && !!b && n(a) === n(b);
}
function configuredAs(f) {
  var known = (state.cfg && state.cfg.instances) || [];
  return known.filter(function (i) {
    return i.id !== state.editingId && ((f.addresses && f.addresses.length ? f.addresses : [f.baseUrl]).some(function (a) { return sameUrl(a, i.baseUrl); }) ||
      (i.jmxLocal && samePath(f.jmxLocalMatch, i.jmxLocalMatch)));
  })[0];
}
function renderFound() {
  // EBX already configured as an environment are left out (the one being edited stays)
  var skipped = [];
  // one EBX can be found twice (HTTP and HTTPS, or two processes): each configured one is named once
  var fresh = finder.ebx.filter(function (f) { var c = configuredAs(f); if (c && skipped.indexOf(c.label || c.id) < 0) skipped.push(c.label || c.id); return !c; });
  finder.fresh = fresh;
  var html = fresh.map(function (f, n) {
    var meta = [f.folder || f.ebxHome, f.serverType ? (SERVER_NAMES[f.serverType] || f.serverType) : null, f.javaVersion ? 'Java ' + f.javaVersion : null,
      f.pid ? 'PID ' + f.pid : null, f.database ? 'database ' + f.database + (f.databaseUrl ? ' (JNDI)' : '') : (f.databaseFrom ? null : 'database: not found')].filter(Boolean);
    var addrs = f.addresses || [];
    // more than one web port (HTTP and HTTPS): the address to watch is chosen here, HTTP first
    var addr = addrs.length > 1 ? '<label class="plain addrpick">Address <select data-addr="' + n + '" translate="no">' +
      addrs.map(function (a) { return '<option value="' + esc(a) + '">' + esc(a) + (/^https:/i.test(a) ? ' (HTTPS)' : ' (HTTP)') + '</option>'; }).join('') + '</select></label>' :
      '<b translate="no">' + esc(f.baseUrl || 'EBX (HTTP or HTTPS port not found)') + '</b>';
    return '<div class="fcard" data-found="' + n + '"><div class="fi">' + ic('server') + '</div><div>' + addr +
      '<div class="hint" translate="no">' + esc(meta.join(' · ')) + '</div></div>' +
      '<div class="auto"><button type="button" data-use="' + n + '">' + ic('check', 'sm') + 'Use this EBX</button></div></div>';
  }).join('');
  if ($('wFindAll').checked && finder.jvms) {
    var others = finder.jvms.filter(function (j) { return !j.ebx && j.pid && !j.error; });
    html += others.map(function (j, n) {
      return '<div class="fcard other" data-jvm="' + n + '"><div class="fi">' + ic('cpu') + '</div><div><b>PID ' + esc(j.pid) + '</b> ' + chip('not EBX', 'off') +
        (j.serverType ? ' ' + chip(SERVER_NAMES[j.serverType] || j.serverType, 'envtag') : '') +
        '<div class="hint" translate="no">' + esc(shortProcess(j.displayName)) + (portsText(j) ? ' · ' + esc(portsText(j)) : '') + '</div></div>' +
        '<div class="auto"><button class="secondary small" type="button" data-usejvm="' + n + '">Use for JMX only</button></div></div>';
    }).join('') || '<div class="hint">No other Java process.</div>';
    finder.others = others;
  }
  var skippedNote = skipped.length ? '<div class="hint">Already configured, so not shown: <span translate="no">' + esc(skipped.join(', ')) + '</span>.</div>' : '';
  if (!fresh.length) {
    html = '<div class="hint">' + (skipped.length ? 'No other EBX is running on this machine.' :
      'No EBX is running on this machine (or it runs under another OS user).') + ' Start it and search again, or fill in the form below for an EBX elsewhere.</div>' + html;
  }
  html += skippedNote;
  $('wFound').innerHTML = html;
  $('wFound').querySelectorAll('[data-use]').forEach(function (b) {
    b.onclick = function () { var card = b.closest('.fcard'); applyFound(withAddress(finder.fresh[Number(b.dataset.use)], card), card); };
  });
  $('wFound').querySelectorAll('[data-usejvm]').forEach(function (b) {
    b.onclick = function () { applyJvm(finder.others[Number(b.dataset.usejvm)], b.closest('.fcard')); };
  });
}
function findEbx() {
  $('wFindBtn').disabled = true;
  $('wFound').innerHTML = '<div class="hint">Looking for EBX on this machine...</div>';
  var wantAll = $('wFindAll').checked;
  Promise.all([api('GET', 'api/v1/setup/discover'), wantAll ? api('GET', 'api/v1/jmx/local') : Promise.resolve(null)]).then(function (r) {
    finder.ebx = r[0] || []; finder.jvms = r[1];
    renderFound();
  }).catch(function (e) {
    $('wFound').innerHTML = '<div class="hint">' + esc(e.message) + ' Fill in the form below instead.</div>';
  }).then(function () { $('wFindBtn').disabled = false; });
}
// JMX section: Java processes on this machine, EBX ones first; others behind "show all"
var jmxShowAll = false;
function renderJmxList(list) {
  var shown = jmxShowAll ? list : list.filter(function (j) { return j.ebx; });
  var hidden = list.length - shown.length;
  $('wJmxList').innerHTML = (shown.length ? '<table><thead><tr><th>PID</th><th>Process</th><th>EBX</th><th></th></tr></thead><tbody>' + shown.map(function (j) {
      return '<tr><td>' + esc(j.pid || '-') + '</td><td>' + esc(shortProcess(j.displayName)) + '<div class="hint">' + esc(j.error || j.ebxHome || j.serverBase || j.workingDir || '') +
        (portsText(j) ? ' · ' + esc(portsText(j)) : '') + '</div></td><td>' + (j.ebx ? chip('EBX', 'OK') : '') + (j.serverType ? ' ' + chip(SERVER_NAMES[j.serverType] || j.serverType, 'envtag') : '') + '</td>' +
        '<td>' + (j.pid && !j.error ? '<button class="secondary small" data-pick="' + esc(j.ebxHome || j.serverBase || j.pid) + '" data-port="' + esc((j.httpPorts || [])[0] || '') +
          '" data-type="' + esc(j.serverType || '') + '" data-logs="' + esc(j.serverLogDir || '') + '">Use</button>' : '') + '</td></tr>';
    }).join('') + '</tbody></table>' : '<span class="muted">' + (list.length ? 'No EBX among the Java processes on this machine.' : 'No other Java process found.') + '</span>') +
    (hidden ? ' <button class="link small" type="button" id="wJmxAll">Show the ' + hidden + ' other Java process' + (hidden === 1 ? '' : 'es') + '</button>' :
      jmxShowAll && list.some(function (j) { return !j.ebx; }) ? ' <button class="link small" type="button" id="wJmxAll">EBX only</button>' : '');
  if ($('wJmxAll')) $('wJmxAll').onclick = function () { jmxShowAll = !jmxShowAll; renderJmxList(list); };
  document.querySelectorAll('[data-pick]').forEach(function (b) { b.onclick = function () {
    $('wJmxMatch').value = b.dataset.pick; $('wJmxHttpPort').value = b.dataset.port || '';
    // the server type and log folder come with it, unless already filled in
    if (b.dataset.type && val('wServerType') === 'auto') $('wServerType').value = b.dataset.type;
    if (b.dataset.logs && !val('wServerLogs')) $('wServerLogs').value = b.dataset.logs;
    secState();
  }; });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('wLabel').addEventListener('input', function () { if (!state.editingId) $('wId').value = val('wLabel') ? slugId(val('wLabel')) : ''; });
  document.querySelectorAll('input[name="wJmx"]').forEach(function (r) { r.onchange = function () { setJmxMode(jmxMode()); }; });
  $('wDbOn').onchange = function () { $('wDbRow').classList.toggle('hidden', !$('wDbOn').checked); };
  $('wJmxAlso').onclick = function () { jmxAlso = true; setJmxMode(jmxMode()); $('wJmxHost').focus(); };
  // the line of each optional section follows what is typed in it
  ['input', 'change'].forEach(function (ev) { document.querySelector('#wizard [data-pane="1"]').addEventListener(ev, secState); });
  // a highlight goes away as soon as the field is changed by hand
  ['wLabel', 'wUrl', 'wUser', 'wPwd', 'wLogDir', 'wProps', 'wServerType', 'wServerLogs', 'wJmxMatch', 'wJmxHttpPort', 'wDbOn', 'wDbUrl', 'wDbUser', 'wDbPwd'].forEach(function (id) {
    var e = $(id); if (!e) return;
    ['input', 'change'].forEach(function (ev) { e.addEventListener(ev, function (x) { if (x.isTrusted) unmark(fieldOf(id)); }); });
  });
  // the EBX address moved to another port (HTTP to HTTPS, say): the JMX port that followed the old address follows the new one
  var urlPort = null;
  $('wUrl').addEventListener('focus', function () { urlPort = portOf(val('wUrl')); });
  var urlHost = null;
  $('wUrl').addEventListener('focus', function () { urlHost = hostPort(val('wUrl')); });
  $('wUrl').addEventListener('change', function () {
    if (tlsPin && urlHost !== null && hostPort(val('wUrl')) !== urlHost) tlsPin = null;   // that certificate was for the former address
    var p = portOf(val('wUrl'));
    if (p && urlPort && p !== urlPort && Number(val('wJmxHttpPort')) === urlPort) $('wJmxHttpPort').value = p;
    urlPort = p;
  });
  $('wFindBtn').onclick = findEbx;
  $('wFindAll').onchange = function () {
    if ($('wFindAll').checked && !finder.jvms) {
      api('GET', 'api/v1/jmx/local').then(function (l) { finder.jvms = l; renderFound(); }).catch(function (e) { toast(e.message, true); });
    } else renderFound();
  };
  $('wJmxFind').onclick = function () {
    $('wJmxList').innerHTML = '<span class="muted">Looking for Java processes on this machine...</span>';
    api('GET', 'api/v1/jmx/local').then(renderJmxList).catch(function (e) { $('wJmxList').textContent = e.message; });
  };
  $('addEnv').onclick = function () { openWizard(null); };
  $('wCancel').onclick = function () { forgetFound(); $('wizard').classList.add('hidden'); };
  // typing a password replaces the found one; what is typed can be shown with the eye button
  $('wDbPwd').addEventListener('input', function () { if (foundDbPwd && $('wDbPwd').value) { forgetFound(); unmark(fieldOf('wDbPwd')); } });
  $('wNext1').onclick = function () {
    var miss = !val('wLabel') ? 'wLabel' : !val('wUrl') ? 'wUrl' : null;
    if (miss) { toast('Name and EBX URL are required', true); $(miss).focus(); return; }
    step(2); runTest();
  };
  $('wBack2').onclick = function () { step(1); };
  $('wRetest').onclick = runTest;
  $('wNext2').onclick = function () {
    if ($('wNext2').disabled) return;
    var known = ((state.fleet && state.fleet.instances) || []).map(function (i) { return i.id; });
    $('wNext2').disabled = true;
    api('POST', 'api/v1/config/instances', instanceForm()).then(function (r) {
      setFoundDbPwd(null);   // used by the save, and dropped on the server
      // a new environment (not an edit) is highlighted on the Overview until its card is clicked
      if (r.id && known.indexOf(r.id) < 0) markNewEnv(r.id);
      toast('Environment ' + r.saved + ' saved'); step(3); loadConfig(); loadFleet();
    }).catch(function (e) { $('wNext2').disabled = false; toast(e.message, true); });
  };
  $('wDone').onclick = function () { forgetFound(); $('wizard').classList.add('hidden'); };
}
