/* First-run setup: three steps (the same look as the wizards of Configuration), then the settings file is written by the service. */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var st = { status: null, envs: [], found: [] };
  var SERVERS = { tomcat: 'Tomcat', jboss: 'JBoss', liberty: 'Liberty' };

  function esc(v) { return v === null || v === undefined ? '' : String(v).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); }
  function ic(n) { return '<svg class="i sm"><use href="#i-' + n + '"/></svg>'; }
  function toast(m, err) { var t = $('toast'); t.textContent = m; t.className = 'toast' + (err ? ' err' : ''); clearTimeout(toast.h); toast.h = setTimeout(function () { t.className = 'toast hidden'; }, err ? 7000 : 3500); }
  // a one-time setup token from the start script (setup?token=...), for a server set up from another machine
  var setupToken = (location.search.match(/[?&]token=([A-Za-z0-9_-]{16,128})/) || [])[1] || '';
  function api(method, url, body) {
    var o = { method: method, credentials: 'same-origin', headers: { 'Accept': 'application/json', 'X-Obs-Setup': '1' } };
    if (setupToken) o.headers['X-Obs-Setup-Token'] = setupToken;
    if (body !== undefined) { o.headers['Content-Type'] = 'application/json'; o.body = JSON.stringify(body); }
    return fetch(url, o).then(function (r) {
      return r.text().then(function (t) { var d = null; try { d = t ? JSON.parse(t) : null; } catch (e) { d = { error: t }; } if (!r.ok) throw new Error((d && d.error) || 'HTTP ' + r.status); return d; });
    });
  }

  /** EBX health only (lite), or with business data (full): only business data signs in to EBX */
  function edition() { var r = document.querySelector('input[name="sEd"]:checked'); return r ? r.value : 'lite'; }
  function step(n) {
    document.querySelectorAll('.sstep').forEach(function (s) { s.classList.toggle('hidden', Number(s.dataset.step) !== n); });
    document.querySelectorAll('#steps .step').forEach(function (l) { var k = Number(l.dataset.s); l.className = 'step' + (k === n ? ' active' : k < n ? ' done' : ''); });
    window.scrollTo(0, 0);
  }
  document.querySelectorAll('[data-back]').forEach(function (b) { b.onclick = function () { step(Number(b.dataset.back)); }; });
  document.querySelectorAll('input[name="sEd"]').forEach(function (r) {
    r.onchange = function () {
      document.querySelectorAll('.modes .mode').forEach(function (m) { m.classList.toggle('on', m.querySelector('input').checked); });
      // the product name follows the chosen edition
      var name = r.value === 'full' && r.checked ? 'EBX Data Observability' : 'EBX Observability';
      if (r.checked) { $('setupName').textContent = name; document.title = 'Set up ' + name; }
      // the EBX user and password are asked only for business data
      if (r.checked && st.envs.length) { readEnvs(); renderEnvs(); }
    };
  });

  // ---------------------------------------------------------------- start
  api('GET', 'api/v1/setup/status').then(function (s) {
    st.status = s;
    if (!s.allowed) {
      $('blocked').classList.remove('hidden');
      $('blocked').innerHTML = s.signIn
        // an admin account already exists: only a signed-in admin may use the setup
        ? '<h2>' + ic('warn') + 'Sign in as admin first</h2><p>An admin account already exists.</p><p><a href="signin">Sign in</a></p>'
        : s.needed
        ? '<h2>' + ic('warn') + 'Open the setup on the server</h2><p>For safety, the first setup only works in a browser on the machine where the service runs: open <code>http://localhost:' + esc(location.port || '80') + esc(location.pathname.replace(/\/[^\/]*$/, '')) + '/</code> there.</p>'
        : '<h2>Already set up</h2><p><a href="./">Open the dashboard</a>. To add environments, sign in to the dashboard as admin first, then come back here.</p>';
      $('setupWizard').classList.add('hidden');
      return;
    }
    if (s.adminConfigured) {
      // the admin password is already in the settings (or given to the service at start): say so, rather than hide it silently
      $('adminKeptUser').textContent = s.adminUser || 'admin';
      $('adminKept').classList.remove('hidden');
      $('adminBox0').classList.add('hidden');
      $('adminBox').classList.add('hidden');
      $('adminBox2').classList.add('hidden');
    }
    step(1);
    // the search starts now, while step 1 is filled in: its result is ready on step 2
    discover();
  }).catch(function (e) { toast(e.message, true); });

  $('go2').onclick = function () {
    var p = $('sAdmin').value;
    if (!st.status.adminConfigured) {
      if (!$('sAdminUser').value.trim()) { toast('Choose an admin user name, for example admin', true); return; }
      if (!p) { toast('Choose an admin password', true); return; }
      if (p !== $('sAdmin2').value) { toast('The two passwords differ', true); return; }
    }
    step(2);
    if (!st.found.length && !st.envs.length && !st.searching) discover();
    else focusTodo();
  };

  // ---------------------------------------------------------------- step 2: find and test EBX
  function discover() {
    $('findMsg').textContent = 'Looking for EBX running on this machine...';
    $('found').innerHTML = '<div class="spin"></div>';
    st.searching = true;
    api('GET', 'api/v1/setup/discover').then(function (list) {
      st.searching = false;
      st.found = list;
      if (!list.length) {
        $('findMsg').innerHTML = '<span>' + (st.status.canDiscover ? 'No running EBX was found on this machine' : 'No running EBX was found on this machine (the service runs on a Java without the attach module)') +
          '.</span> <span>' + (edition() === 'full' ? 'Add yours by hand: you only need its address, an EBX user and its password.' : 'Add yours by hand: you only need its address.') +
          '</span> <span>An EBX that runs under another account than this service is not found here.</span>';
        $('found').innerHTML = '';
        if (!st.envs.length) addEnv({});
        return;
      }
      renderFound();
      // one EBX, nothing added yet: it is the one to watch, so it is added and tested at once
      var fresh = list.filter(function (f) { return !foundUsed(f); });
      if (list.length === 1 && fresh.length === 1 && !st.envs.length) {
        useFound(0);
        $('findMsg').textContent = 'Found your EBX on this machine and added it below: it is being tested for you.';
      } else if (!fresh.length) {
        $('findMsg').textContent = 'Every EBX found on this machine is added below.';
      } else {
        $('findMsg').textContent = 'Found ' + list.length + ' EBX on this machine. Click Watch this on each one to watch: it is tested for you.';
      }
    }).catch(function (e) {
      st.searching = false;
      $('found').innerHTML = ''; $('findMsg').textContent = 'Could not look for EBX (' + e.message + '). Add yours by hand.'; if (!st.envs.length) addEnv({});
    });
  }
  function foundUsed(f) {
    var addrs = f.addresses && f.addresses.length ? f.addresses : [f.baseUrl];
    return st.envs.some(function (e) { return addrs.indexOf(e.baseUrl) >= 0; });
  }
  /** Watch this: the EBX found is added with everything known about it, then tested */
  function useFound(i) {
    var f = st.found[i];
    var sel = document.querySelector('select[data-addr="' + i + '"]');
    var url = sel && sel.value ? sel.value : f.baseUrl;
    var m = /:(\d+)(?:\/|$)/.exec(url || '');
    var port = url === f.baseUrl ? f.httpPort : (m ? Number(m[1]) : f.httpPort);
    var e = addEnv({ id: f.id, label: f.id, environment: f.environment, baseUrl: url, user: 'admin', logDir: f.logDir, ebxProperties: f.ebxProperties,
      serverLogDir: f.serverLogDir, serverType: f.serverType, jmxEnabled: true, jmxLocal: true, jmxLocalMatch: f.jmxLocalMatch, jmxLocalHttpPort: port,
      databaseEnabled: !f.databaseEmbedded, embedded: f.databaseEmbedded });
    renderFound();
    if (e.baseUrl) test(e);
  }
  /** the EBX found and not added yet (an added one shows as its box below, not twice) */
  function renderFound() {
    $('found').innerHTML = st.found.map(function (f, i) {
      if (foundUsed(f)) return '';
      var addrs = f.addresses && f.addresses.length ? f.addresses : [f.baseUrl];
      // HTTP and HTTPS: the address to watch is chosen on the card, HTTP first
      var head = addrs.length > 1 ? '<label class="plain addrpick">Address <select data-addr="' + i + '">' + addrs.map(function (a) {
          return '<option value="' + esc(a) + '">' + esc(a) + (/^https:/i.test(a) ? ' (HTTPS)' : ' (HTTP)') + '</option>'; }).join('') + '</select></label>' :
        '<b>' + esc(f.baseUrl || 'EBX (port unknown)') + '</b>';
      return '<div class="fcard"><div class="fi">' + ic('server') + '</div><div>' + head + '<div class="hint">' + esc(f.folder || '') +
        (f.serverType ? ' · ' + esc(SERVERS[f.serverType] || f.serverType) : '') + (f.javaVersion ? ' · Java ' + esc(f.javaVersion) : '') + '</div></div>' +
        '<div class="auto"><button class="small" data-use="' + i + '">' + ic('plus') + 'Watch this</button></div></div>';
    }).join('');
    document.querySelectorAll('[data-use]').forEach(function (b) {
      b.onclick = function () { useFound(Number(b.dataset.use)); };
    });
  }
  $('refind').onclick = discover;
  $('addEnv').onclick = function () { addEnv({}); };

  function addEnv(e) {
    readEnvs(); // keep what was already typed in the other cards
    e.key = 'e' + Math.random().toString(36).slice(2, 8);
    if (!e.label) e.label = e.id || (st.envs.length ? 'EBX ' + (st.envs.length + 1) : 'EBX');
    if (!e.environment) e.environment = 'dev';
    if (!e.user) e.user = 'admin';
    st.envs.push(e);
    renderEnvs();
    focusTodo();
    return e;
  }
  /** the cursor goes where something is still to type: an empty address, else an empty EBX password (business data) */
  function focusTodo() {
    var todo = Array.prototype.filter.call(document.querySelectorAll('#envList [data-f="baseUrl"], #envList [data-f="password"]'),
      function (x) { return !x.value && x.offsetParent !== null; })[0];
    if (todo) todo.focus();
  }
  function readEnvs() {
    document.querySelectorAll('#envList .ecard').forEach(function (card) {
      var e = st.envs.filter(function (x) { return x.key === card.dataset.key; })[0];
      card.querySelectorAll('[data-f]').forEach(function (inp) { e[inp.dataset.f] = inp.type === 'checkbox' ? inp.checked : inp.value.trim(); });
    });
  }
  function renderEnvs() {
    $('envList').innerHTML = st.envs.map(function (e) {
      var f = function (name, label, val, extra) { return '<div class="field"><label>' + label + '</label><input data-f="' + name + '" value="' + esc(val || '') + '"' + (extra || '') + '></div>'; };
      return '<fieldset class="fsec ecard" data-key="' + e.key + '"><legend>' + ic('server') + (e.baseUrl ? '<span translate="no">' + esc(e.baseUrl) + '</span>' : '<span>New EBX</span>') + '</legend>' +
        '<div class="ehead"><span class="tstate" id="s-' + e.key + '">' + stateChip(e) + '</span><span style="flex:1"></span>' +
        '<button class="secondary small" data-test="' + e.key + '">' + ic('zap') + 'Test again</button> <button class="danger small" data-rm="' + e.key + '" title="Remove">' + ic('trash') + '</button></div>' +
        '<div class="grid3">' +
        f('label', 'Name (shown in alerts)', e.label, ' placeholder="Production EU" maxlength="80" translate="no"') +
        '<div class="field"><label>Type</label><input data-f="environment" list="envTypes" value="' + esc(e.environment) + '"></div>' +
        f('baseUrl', 'EBX address', e.baseUrl, ' placeholder="http://localhost:8080"') +
        (edition() === 'full' ? f('user', 'EBX user', e.user, '') +
          f('password', 'EBX password', e.password, ' type="password" autocomplete="new-password"') : '') +
        '<div class="field"><label class="plain"><input type="checkbox" data-f="databaseEnabled"' + (e.databaseEnabled === false ? '' : ' checked') + '> Check its database</label>' +
        (e.embedded ? '<div class="hint">Off: EBX keeps its embedded H2 file locked.</div>' : '') + '</div>' +
        '</div><details><summary>Folders and memory monitoring' + (e.logDir || e.jmxLocalMatch ? ' <span class="muted">(filled in for you)</span>' : '') + '</summary><div class="grid3" style="margin-top:8px">' +
        f('logDir', 'EBX log folder', e.logDir, ' placeholder=".../ebxLog"') +
        f('ebxProperties', 'ebx.properties file', e.ebxProperties, '') +
        f('serverLogDir', (SERVERS[e.serverType] || 'Application server') + ' log folder', e.serverLogDir, ' placeholder="Tomcat logs, JBoss standalone/log or Liberty logs"') +
        '<div class="field"><label class="plain"><input type="checkbox" data-f="jmxEnabled"' + (e.jmxEnabled ? ' checked' : '') + '> Memory and threads (JMX, this machine)</label></div>' +
        f('jmxLocalMatch', 'Its project folder (optional)', e.jmxLocalMatch, '') +
        f('jmxLocalHttpPort', 'Its HTTP or HTTPS port (optional)', e.jmxLocalHttpPort, ' inputmode="numeric"') +
        '</div></details><div class="tres" id="t-' + e.key + '">' + (e.res || '') + '</div></fieldset>';
    }).join('') + '<datalist id="envTypes"><option>dev</option><option>test</option><option>stage</option><option>uat</option><option>prod</option><option>dr</option></datalist>';
    if (window.OBSF) OBSF.enhance($('envList'));
    document.querySelectorAll('[data-rm]').forEach(function (b) {
      b.onclick = function () { readEnvs(); st.envs = st.envs.filter(function (x) { return x.key !== b.dataset.rm; }); renderEnvs(); renderFound(); };
    });
    document.querySelectorAll('[data-test]').forEach(function (b) {
      b.onclick = function () { readEnvs(); test(st.envs.filter(function (x) { return x.key === b.dataset.test; })[0]); };
    });
    // a change to what the connection depends on asks for a new test (the name and type do not)
    document.querySelectorAll('#envList .ecard').forEach(function (card) {
      var again = function (ev) {
        var f = ev.target.dataset && ev.target.dataset.f;
        if (!f || f === 'label' || f === 'environment') return;
        var e = st.envs.filter(function (x) { return x.key === card.dataset.key; })[0];
        if (!e) return;
        e.rev = (e.rev || 0) + 1;
        if (e.tested !== undefined) { e.tested = undefined; showState(e); }
        autoTest(e);
      };
      card.addEventListener('input', again);
      card.addEventListener('change', again);
    });
    gate();
  }
  // ---------------------------------------------------------------- testing each EBX before going on
  /** a test of its own, once typing has paused, when the address looks complete */
  function autoTest(e) {
    clearTimeout(e.autoT);
    e.autoT = setTimeout(function () {
      readEnvs();
      if (st.envs.indexOf(e) >= 0 && /^https?:\/\/[^\/\s:]+/i.test(e.baseUrl || '')) test(e);
    }, 1200);
  }
  function stateChip(e) {
    if (e.testing) return '<span class="chip INFO">Testing...</span>';
    if (e.tested === true) return '<span class="chip OK">Works</span>';
    if (e.tested === false) return '<span class="chip CRITICAL">Did not answer</span>';
    return '<span class="chip WARN">Not tested</span>';
  }
  /** the card's state and its Test button, then whether Next may be used */
  function showState(e) {
    var s = $('s-' + e.key), b = document.querySelector('[data-test="' + e.key + '"]');
    if (s) s.innerHTML = stateChip(e);
    if (b) b.disabled = !!e.testing;
    gate();
  }
  /** Next only once every EBX has been tested since its connection settings last changed */
  function gate() {
    var ready = st.envs.length > 0 && st.envs.every(function (e) { return e.tested !== undefined && !e.testing; });
    $('go3').disabled = !ready;
    $('go3Hint').classList.toggle('hidden', ready);
  }
  function form(e) {
    // the id is made by the service from the name (spaces and dots are fine in the name)
    return { id: e.id || null, label: e.label, environment: e.environment, baseUrl: e.baseUrl,
      user: edition() === 'full' ? e.user : null, password: edition() === 'full' ? e.password : null, logDir: e.logDir || null,
      ebxProperties: e.ebxProperties || null, serverLogDir: e.serverLogDir || null, serverType: e.serverType || 'auto', databaseEnabled: e.databaseEnabled !== false,
      jmxEnabled: !!e.jmxEnabled, jmxLocal: !!e.jmxEnabled, jmxLocalMatch: e.jmxLocalMatch || null,
      jmxLocalHttpPort: e.jmxLocalHttpPort ? Number(e.jmxLocalHttpPort) : null, tlsCertificate: e.tlsCertificate || null };
  }
  // HTTPS with a certificate the Java of the monitor does not trust: show it, and let it be trusted for this EBX only
  function certBox(e, box) {
    var div = document.createElement('div'); div.className = 'certbox warn'; div.innerHTML = '<span class="muted">Reading the certificate...</span>'; box.appendChild(div);
    api('POST', 'api/v1/setup/certificate', { url: e.baseUrl }).then(function (c) {
      var cn = function (x) { var m = /CN=([^,]+)/.exec(x || ''); return m ? m[1] : (x || '?'); };
      div.innerHTML = '<div class="certhead">' + ic('lock') + '<b>The HTTPS certificate of this EBX is not trusted by the Java that runs the monitor</b></div>' +
        '<table class="kv"><tbody><tr><td>Issued to</td><td>' + esc(cn(c.subject)) + (c.names && c.names.length ? ' <span class="muted">(' + esc(c.names.join(', ')) + ')</span>' : '') + '</td></tr>' +
        '<tr><td>Issued by</td><td>' + esc(c.selfSigned ? 'itself (self-signed)' : cn(c.issuer)) + '</td></tr>' +
        '<tr><td>Valid until</td><td>' + esc(new Date(c.validUntil).toLocaleDateString()) + (c.valid ? '' : ' (expired)') + '</td></tr>' +
        '<tr><td>SHA-256</td><td><code style="overflow-wrap:anywhere">' + esc(c.fingerprint) + '</code></td></tr></tbody></table>' +
        '<div class="hint">Compare the fingerprint with the one of the EBX server. Trusting it lets the monitor connect to this EBX only while it shows exactly this certificate.</div>' +
        (c.valid ? '<div style="text-align:right;margin-top:8px"><button class="small" type="button">' + ic('check') + 'Trust this certificate</button></div>' : '');
      var b = div.querySelector('button');
      if (b) b.onclick = function () { readEnvs(); e.tlsCertificate = c.fingerprint; test(e); };
    }).catch(function (err) { div.innerHTML = '<span>' + esc(err.message) + '</span>'; });
  }
  /** what a failed line means and what to do (r.advice from the service), under that line, as in the environment wizard */
  function fix(r, key) { var a = key && r.advice && r.advice[key]; return a ? '<tr class="tfix"><td></td><td colspan="2">' + esc(a) + '</td></tr>' : ''; }
  function chip(v) { return '<span class="chip ' + esc(v) + '">' + esc(v) + '</span>'; }
  function line(r, name, v, extra, key) {
    return '<tr><td>' + esc(name) + '</td><td>' + (v ? chip(v.status) : chip('skipped')) + '</td><td>' + esc(extra || (v && v.error) || '') + '</td></tr>' + fix(r, key);
  }
  function test(e) {
    var box = $('t-' + e.key);
    box.innerHTML = e.res = '<span class="muted">Testing ' + esc(e.baseUrl) + '...</span>';
    e.testing = true; showState(e);
    var rev = e.rev;
    return api('POST', 'api/v1/setup/test', form(e)).then(function (r) {
      e.testing = false;
      // the boxes may have been drawn again meanwhile: the result goes in the one on screen
      box = $('t-' + e.key) || box;
      // changed while it was tested: this result is for the old values (a new test follows)
      if (e.rev !== rev) { showState(e); return false; }
      var up = r.health && r.health.status === 'UP';
      e.tested = up;
      showState(e);
      // the same lines as the Test step of Configuration > Environments
      box.innerHTML = '<table><tbody>' +
        line(r, 'EBX health check (no login needed)', r.health, up ? r.health.latencyMs + ' ms' : null, 'health') +
        (r.signIn && r.signIn.status !== 'OFF' ? line(r, 'Sign-in with the EBX user (for Data health)', r.signIn, r.signIn.status === 'OK' ? r.signIn.latencyMs + ' ms' : null, 'signIn') : '') +
        line(r, 'Repository database', r.database, r.database && r.database.status === 'UP' ? r.database.product + ', ' + r.database.latencyMs + ' ms' : null, 'database') +
        line(r, 'JVM over JMX', r.jmx, r.jmx && r.jmx.status === 'OK' ? Math.round(r.jmx.heapPercent) + ' % heap used' : null, 'jmx') +
        '<tr><td>EBX log folder</td><td colspan="2">' + esc(r.logs || 'not configured') + '</td></tr>' + fix(r, 'logs') +
        '<tr><td>' + esc((r.serverName || 'Application server') + ' log folder') + '</td><td colspan="2">' + esc(r.serverLogs || 'not configured') + '</td></tr>' + fix(r, 'serverLogs') +
        '</tbody></table>';
      // kept, so the lines stay when the boxes are drawn again (another EBX added or removed, the edition changed)
      e.res = box.innerHTML;
      if (/^https:/i.test(e.baseUrl || '') && r.health && /PKIX|certification path|SSLHandshake|CertificateException|not trusted/i.test(r.health.error || '')) certBox(e, box);
      else if (e.tlsCertificate && up) box.querySelector('tbody').insertAdjacentHTML('beforeend', '<tr><td>HTTPS certificate</td><td>' + chip('OK') + '</td><td>trusted for this EBX (SHA-256 ' + esc(e.tlsCertificate.slice(0, 17)) + '…)</td></tr>');
      return up;
    }).catch(function (err) {
      // not a test result (the form was refused): fix what it says, then test again
      e.testing = false; e.tested = undefined; showState(e);
      box = $('t-' + e.key) || box;
      box.innerHTML = '<span class="pathbad">' + esc(err.message) + '</span>';
      e.res = box.innerHTML;
      return false;
    });
  }

  $('go3').onclick = function () {
    readEnvs();
    if (!st.envs.length) { toast('Add at least one EBX', true); return; }
    var bad = st.envs.filter(function (e) { return !e.baseUrl || !/^https?:\/\//i.test(e.baseUrl); })[0];
    if (bad) { toast('Give each EBX its address, starting with http:// or https://', true); return; }
    var untested = st.envs.filter(function (e) { return e.tested === undefined || e.testing; });
    if (untested.length) {
      toast('Wait for the test of each EBX to finish.', true);
      untested.forEach(function (e) { if (!e.testing) test(e); });
      return;
    }
    var down = st.envs.filter(function (e) { return e.tested === false; });
    if (down.length && !confirm(down.map(function (e) { return e.label; }).join(', ') + ' did not answer. Continue anyway? (It is watched from now on and shows as down until it answers.)')) return;
    summary();
    step(3);
  };

  // ---------------------------------------------------------------- step 3: who gets email, and the mail server
  var EMAILS = /^\s*[^@\s,]+@[^@\s,]+\.[^@\s,]+\s*(,\s*[^@\s,]+@[^@\s,]+\.[^@\s,]+\s*)*,?\s*$/;
  var PRESETS = {
    m365: { host: 'smtp.office365.com', port: '587', login: true, hint: 'Microsoft 365: sign in with the mailbox that sends the alerts (the sender address); its administrator may need to allow SMTP for it.' },
    google: { host: 'smtp.gmail.com', port: '587', login: true, hint: 'Google Workspace: sign in with the mailbox that sends the alerts and an app password (Google account, Security, App passwords).' },
    relay: { host: '', port: '25', login: false, hint: 'Company mail relay: type its name; it usually needs no user or password from inside the company network.' }
  };
  function firstEmail(v) { var m = /[^@\s,]+@[^@\s,]+\.[^@\s,]+/.exec(v || ''); return m ? m[0] : ''; }
  function addresses() { return [$('sCrit').value.trim(), ($('sSame').checked ? '' : $('sWarn').value.trim())].filter(Boolean); }
  // each address box is checked as it is left (and before going on), so a typo shows next to it, not later
  function checkEmail(inp) {
    var v = inp.value.trim(), bad = !!v && !EMAILS.test(v);
    inp.classList.toggle('invalid', bad);
    inp.setAttribute('aria-invalid', bad ? 'true' : 'false');
    return !bad;
  }
  // warnings to the same address: the box follows the first one and cannot be typed in
  function syncSame() {
    var same = $('sSame').checked;
    $('sWarn').disabled = same;
    if (same) { $('sWarn').value = $('sCrit').value; $('sWarn').classList.remove('invalid'); }
    $('sWarn').placeholder = same ? 'Same as serious problems' : 'ebx-team@company.com';
    mailState();
  }
  // the sender and the user follow the first address until they are typed in themselves
  function suggest() {
    var to = firstEmail($('sCrit').value), domain = to.split('@')[1];
    if (!$('sFrom').dataset.typed) $('sFrom').value = domain ? 'ebx-observability@' + domain : '';
    var preset = PRESETS[$('mailPresets').dataset.on || ''];
    if (preset && preset.login && !$('sMUser').dataset.typed) $('sMUser').value = $('sFrom').value;
  }
  // what the mail server box says: not needed yet, needed, or ready to test
  function mailState() {
    var need = addresses().length > 0, host = $('sHost').value.trim();
    // no address, no email: the mail server is not asked
    $('mailBox').classList.toggle('hidden', !need);
    $('mailBox').classList.toggle('needed', need && !host);
    $('mailNeed').textContent = host ? 'Send a test email to check it before going on.' : 'Needed to send the emails above. Ask your IT team, or pick the service your company uses:';
    $('mailTest').disabled = !need || !host;
    summary();
  }
  $('sCrit').addEventListener('input', function () { if ($('sSame').checked) $('sWarn').value = $('sCrit').value; suggest(); mailState(); });
  $('sWarn').addEventListener('input', mailState);
  ['sCrit', 'sWarn', 'sFrom'].forEach(function (id) { $(id).addEventListener('blur', function () { checkEmail($(id)); }); });
  $('sSame').onchange = function () { syncSame(); if (!$('sSame').checked) { $('sWarn').value = ''; $('sWarn').focus(); } };
  $('sFrom').addEventListener('input', function () { $('sFrom').dataset.typed = $('sFrom').value ? '1' : ''; suggest(); });
  $('sMUser').addEventListener('input', function () { $('sMUser').dataset.typed = $('sMUser').value ? '1' : ''; });
  $('sHost').addEventListener('input', mailState);
  document.querySelectorAll('[data-preset]').forEach(function (b) {
    b.onclick = function () {
      var p = PRESETS[b.dataset.preset];
      $('mailPresets').dataset.on = b.dataset.preset;
      document.querySelectorAll('[data-preset]').forEach(function (x) { x.classList.toggle('on', x === b); });
      $('sHost').value = p.host;
      $('sPort').value = p.port;
      if (!p.login) { $('sMUser').value = ''; $('sMPwd').value = ''; $('sMUser').dataset.typed = ''; }
      $('presetHint').textContent = p.hint;
      suggest(); mailState();
      (p.host ? (p.login ? $('sMPwd') : $('mailTest')) : $('sHost')).focus();
    };
  });
  $('mailTest').onclick = function () {
    var to = firstEmail($('sCrit').value) || firstEmail($('sWarn').value);
    $('mailTest').disabled = true;
    $('mailRes').innerHTML = '<span class="muted">Sending a test email to <span translate="no">' + esc(to) + '</span>...</span>';
    api('POST', 'api/v1/setup/mail-test', { host: $('sHost').value.trim(), port: $('sPort').value ? Number($('sPort').value) : null, from: $('sFrom').value.trim() || null,
      user: $('sMUser').value.trim() || null, password: $('sMPwd').value || null, to: to }).then(function (r) {
      $('mailRes').innerHTML = '<span class="' + (r.ok ? 'pathok' : 'pathbad') + '">' + ic(r.ok ? 'check' : 'warn') + '<span>' + esc(r.message) + '</span></span>';
    }).catch(function (e) { $('mailRes').innerHTML = '<span class="pathbad">' + ic('warn') + '<span>' + esc(e.message) + '</span></span>'; })
      .then(function () { mailState(); });
  };
  syncSame();
  // the usual port is chosen until another one is (587, with STARTTLS)
  if (!$('sPort').value) $('sPort').value = '587';

  // ---------------------------------------------------------------- step 3: what is saved, then save
  /** what Save writes, above its button; follows what is typed */
  function summary() {
    if (!st.status) return;
    var line = function (k, v, warn) { return '<span class="ic"' + (warn ? ' style="color:var(--warn)"' : '') + '>' + ic(warn ? 'warn' : 'check') + '</span><span class="k">' + k + '</span><span class="v">' + v + '</span>'; };
    var mails = [$('sCrit').value.trim(), $('sWarn').value.trim()].filter(function (m, i, all) { return m && all.indexOf(m) === i; });
    $('summary').innerHTML = line('Watching', edition() === 'full' ? 'EBX health and business data' : 'EBX health') +
      st.envs.map(function (e) { return line('<span translate="no">' + esc(e.label) + '</span> <span class="muted">(' + esc(e.environment) + ')</span>', '<span translate="no">' + esc(e.baseUrl) + '</span>'); }).join('') +
      line('Alerts', mails.length ? '<span translate="no">' + esc(mails.join(', ')) + '</span>' : '<span class="muted">on screen only</span>') +
      (mails.length && !$('sHost').value.trim() ? line('Mail server', '<span class="pathbad">not set yet: email waits until it is</span>', true) : '') +
      line('Sign in', st.status.adminConfigured ? 'unchanged' : '<span>' + esc($('sAdminUser').value.trim()) + ' + your password</span>' + ($('sViewer').value ? '<br><span>viewer (read-only)</span>' : ''));
  }
  $('finish').onclick = function () {
    syncSame();
    var bad = ['sCrit', 'sWarn', 'sFrom'].filter(function (id) { return !checkEmail($(id)); })[0];
    if (bad) { toast('Check the email address: name@company.com, several separated by commas.', true); $(bad).focus(); return; }
    $('finish').disabled = true;
    var body = {
      adminPassword: st.status.adminConfigured ? null : $('sAdmin').value,
      viewerPassword: $('sViewer').value || null,
      edition: document.querySelector('input[name="sEd"]:checked').value,
      environments: st.envs.map(form),
      criticalEmail: $('sCrit').value || null, warningEmail: $('sWarn').value || null,
      mailHost: $('sHost').value || null, mailPort: $('sPort').value ? Number($('sPort').value) : null,
      mailFrom: $('sFrom').value || null, mailUser: $('sMUser').value || null, mailPassword: $('sMPwd').value || null,
      encrypt: $('sEnc').checked,
      adminUser: st.status.adminConfigured ? null : $('sAdminUser').value.trim()
    };
    api('POST', 'api/v1/setup/complete', body).then(function (r) {
      // every environment of the first setup is new: the Overview highlights the cards and says how they open
      try { localStorage.setItem('obs.newEnvs', '["*"]'); } catch (e) { /* storage off: no highlight */ }
      $('doneFile').textContent = r.saved;
      $('doneUser').textContent = r.admin || 'admin';
      step(4);
      document.querySelectorAll('#steps .step').forEach(function (l) { l.className = 'step done'; });
    }).catch(function (e) { toast(e.message, true); $('finish').disabled = false; });
  };
})();
