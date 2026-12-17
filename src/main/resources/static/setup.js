/* First-run setup: four steps, then the settings file is written by the service. */
(function () {
  'use strict';
  var $ = function (id) { return document.getElementById(id); };
  var st = { status: null, envs: [], found: [] };
  var SERVERS = { tomcat: 'Tomcat', jboss: 'JBoss', liberty: 'Liberty' };

  function esc(v) { return v === null || v === undefined ? '' : String(v).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); }
  function ic(n) { return '<svg class="i sm"><use href="#i-' + n + '"/></svg>'; }
  function toast(m, err) { var t = $('toast'); t.textContent = m; t.className = 'toast' + (err ? ' err' : ''); clearTimeout(toast.h); toast.h = setTimeout(function () { t.className = 'toast hidden'; }, err ? 7000 : 3500); }
  // a one-time setup token from the start script (setup.html?token=...), for a server set up from another machine
  var setupToken = (location.search.match(/[?&]token=([A-Za-z0-9_-]{16,128})/) || [])[1] || '';
  function api(method, url, body) {
    var o = { method: method, credentials: 'same-origin', headers: { 'Accept': 'application/json', 'X-Obs-Setup': '1' } };
    if (setupToken) o.headers['X-Obs-Setup-Token'] = setupToken;
    if (body !== undefined) { o.headers['Content-Type'] = 'application/json'; o.body = JSON.stringify(body); }
    return fetch(url, o).then(function (r) {
      return r.text().then(function (t) { var d = null; try { d = t ? JSON.parse(t) : null; } catch (e) { d = { error: t }; } if (!r.ok) throw new Error((d && d.error) || 'HTTP ' + r.status); return d; });
    });
  }

  function step(n) {
    document.querySelectorAll('.sstep').forEach(function (s) { s.classList.toggle('hidden', Number(s.dataset.step) !== n); });
    document.querySelectorAll('#steps li').forEach(function (l) { var k = Number(l.dataset.s); l.className = k === n ? 'on' : k < n ? 'done' : ''; });
    window.scrollTo(0, 0);
  }
  document.querySelectorAll('[data-back]').forEach(function (b) { b.onclick = function () { step(Number(b.dataset.back)); }; });
  document.querySelectorAll('input[name="sEd"]').forEach(function (r) {
    r.onchange = function () {
      document.querySelectorAll('.modes .mode').forEach(function (m) { m.classList.toggle('on', m.querySelector('input').checked); });
      // the product name follows the chosen edition
      var name = r.value === 'full' && r.checked ? 'EBX Data Observability' : 'EBX Observability';
      if (r.checked) { $('setupName').textContent = name; document.title = 'Set up ' + name; }
    };
  });

  // ---------------------------------------------------------------- start
  api('GET', 'api/v1/setup/status').then(function (s) {
    st.status = s;
    if (!s.allowed) {
      $('blocked').classList.remove('hidden');
      $('blocked').innerHTML = s.needed
        ? '<h2>' + ic('warn') + 'Open the setup on the server</h2><p>For safety, the first setup only works in a browser on the machine where the service runs: open <code>http://localhost:' + esc(location.port || '80') + esc(location.pathname.replace(/\/[^\/]*$/, '')) + '/</code> there.</p>'
        : '<h2>Already set up</h2><p><a href="./">Open the dashboard</a>. To add environments, sign in to the dashboard as admin first, then come back here.</p>';
      document.querySelectorAll('.sstep').forEach(function (x) { x.classList.add('hidden'); });
      $('steps').classList.add('hidden');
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
  }).catch(function (e) { toast(e.message, true); });

  $('go2').onclick = function () {
    var p = $('sAdmin').value;
    if (!st.status.adminConfigured) {
      if (!$('sAdminUser').value.trim()) { toast('Choose an admin user name, for example admin', true); return; }
      if (!p) { toast('Choose an admin password', true); return; }
      if (p !== $('sAdmin2').value) { toast('The two passwords differ', true); return; }
    }
    step(2);
    if (!st.found.length && !st.envs.length) discover();
  };

  // ---------------------------------------------------------------- step 2: find and test EBX
  function discover() {
    $('findMsg').textContent = 'Looking for EBX running on this machine...';
    $('found').innerHTML = '<div class="spin"></div>';
    api('GET', 'api/v1/setup/discover').then(function (list) {
      st.found = list;
      if (!list.length) {
        $('findMsg').innerHTML = 'No running EBX was found on this machine' + (st.status.canDiscover ? '' : ' (the service runs on a Java without the attach module)') + '. Add yours by hand: you only need its address, an EBX user and its password.';
        $('found').innerHTML = '';
        if (!st.envs.length) addEnv({});
        return;
      }
      $('findMsg').textContent = 'Found ' + list.length + ' EBX on this machine. Pick the ones to watch, then type the EBX user and password for each.';
      renderFound();
    }).catch(function (e) { $('found').innerHTML = ''; $('findMsg').textContent = 'Could not look for EBX (' + e.message + '). Add yours by hand.'; if (!st.envs.length) addEnv({}); });
  }
  function renderFound() {
    $('found').innerHTML = st.found.map(function (f, i) {
      var addrs = f.addresses && f.addresses.length ? f.addresses : [f.baseUrl];
      var used = st.envs.some(function (e) { return addrs.indexOf(e.baseUrl) >= 0; });
      // HTTP and HTTPS: the address to watch is chosen on the card, HTTP first
      var head = addrs.length > 1 && !used ? '<label class="plain addrpick">Address <select data-addr="' + i + '">' + addrs.map(function (a) {
          return '<option value="' + esc(a) + '">' + esc(a) + (/^https:/i.test(a) ? ' (HTTPS)' : ' (HTTP)') + '</option>'; }).join('') + '</select></label>' :
        '<b>' + esc(f.baseUrl || 'EBX (port unknown)') + '</b>';
      return '<div class="fcard' + (used ? ' used' : '') + '"><div class="fi">' + ic('server') + '</div><div>' + head + '<div class="hint">' + esc(f.folder || '') +
        (f.serverType ? ' · ' + esc(SERVERS[f.serverType] || f.serverType) : '') + (f.javaVersion ? ' · Java ' + esc(f.javaVersion) : '') + '</div></div>' +
        '<div class="auto">' + (used ? '<span class="chip OK">added</span>' : '<button class="small" data-use="' + i + '">' + ic('plus') + 'Watch this</button>') + '</div></div>';
    }).join('');
    document.querySelectorAll('[data-use]').forEach(function (b) {
      b.onclick = function () {
        var f = st.found[Number(b.dataset.use)];
        var sel = document.querySelector('select[data-addr="' + b.dataset.use + '"]');
        var url = sel && sel.value ? sel.value : f.baseUrl;
        var m = /:(\d+)(?:\/|$)/.exec(url || '');
        var port = url === f.baseUrl ? f.httpPort : (m ? Number(m[1]) : f.httpPort);
        addEnv({ id: f.id, label: f.id, environment: f.environment, baseUrl: url, user: 'admin', logDir: f.logDir, ebxProperties: f.ebxProperties,
          serverLogDir: f.serverLogDir, serverType: f.serverType, jmxEnabled: true, jmxLocal: true, jmxLocalMatch: f.jmxLocalMatch, jmxLocalHttpPort: port,
          databaseEnabled: !f.databaseEmbedded, embedded: f.databaseEmbedded });
        renderFound();
      };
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
    var last = document.querySelector('#envList .ecard:last-child [data-f="password"]');
    if (last) last.focus();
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
      return '<div class="ecard" data-key="' + e.key + '"><div class="ehead"><b>' + ic('server') + esc(e.baseUrl || 'New EBX') + '</b><span style="flex:1"></span>' +
        '<span class="tstate" id="s-' + e.key + '">' + stateChip(e) + '</span>' +
        '<button class="test' + (e.tested === undefined ? ' due' : '') + '" data-test="' + e.key + '">' + ic('zap') + 'Test</button> <button class="danger small" data-rm="' + e.key + '">' + ic('trash') + '</button></div>' +
        '<div class="grid3">' +
        f('label', 'Name (shown in alerts)', e.label, ' placeholder="Production EU" maxlength="80" translate="no"') +
        '<div class="field"><label>Type</label><input data-f="environment" list="envTypes" value="' + esc(e.environment) + '"></div>' +
        f('baseUrl', 'EBX address', e.baseUrl, ' placeholder="http://localhost:8080"') +
        f('user', 'EBX user', e.user, '') +
        f('password', 'EBX password', e.password, ' type="password" autocomplete="new-password"') +
        '<div class="field"><label class="plain"><input type="checkbox" data-f="databaseEnabled"' + (e.databaseEnabled === false ? '' : ' checked') + '> Check its database</label>' +
        (e.embedded ? '<div class="hint">Off: EBX keeps its embedded H2 file locked.</div>' : '') + '</div>' +
        '</div><details><summary>Folders and memory monitoring' + (e.logDir || e.jmxLocalMatch ? ' <span class="muted">(filled in for you)</span>' : '') + '</summary><div class="grid3" style="margin-top:8px">' +
        f('logDir', 'EBX log folder', e.logDir, ' placeholder=".../ebxLog"') +
        f('ebxProperties', 'ebx.properties file', e.ebxProperties, '') +
        f('serverLogDir', (SERVERS[e.serverType] || 'Application server') + ' log folder', e.serverLogDir, ' placeholder="Tomcat logs, JBoss standalone/log or Liberty logs"') +
        '<div class="field"><label class="plain"><input type="checkbox" data-f="jmxEnabled"' + (e.jmxEnabled ? ' checked' : '') + '> Memory and threads (JMX, this machine)</label></div>' +
        f('jmxLocalMatch', 'Its project folder (optional)', e.jmxLocalMatch, '') +
        f('jmxLocalHttpPort', 'Its HTTP or HTTPS port (optional)', e.jmxLocalHttpPort, ' inputmode="numeric"') +
        '</div></details><div class="tres" id="t-' + e.key + '"></div></div>';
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
        if (e && e.tested !== undefined) { e.tested = undefined; showState(e); }
      };
      card.addEventListener('input', again);
      card.addEventListener('change', again);
    });
    gate();
  }
  // ---------------------------------------------------------------- testing each EBX before going on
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
    if (b) { b.classList.toggle('due', e.tested === undefined && !e.testing); b.disabled = !!e.testing; }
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
    return { id: e.id || null, label: e.label, environment: e.environment, baseUrl: e.baseUrl, user: e.user, password: e.password, logDir: e.logDir || null,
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
  // the log folders line: a tick when the folders are found, a warning when one is not (with the folder looked for), the grey
  // mark of a skipped check only when none is set; values in their own elements so each is translated whole
  function folderState(v) { return !v || v === 'not configured' ? 'skip' : v === 'folder found' ? 'ok' : 'bad'; }
  function logRow(r) {
    var states = [folderState(r.logs), folderState(r.serverLogs)];
    var cls = states.indexOf('bad') >= 0 ? 'bad' : states.indexOf('ok') >= 0 ? 'ok' : 'skip';
    var part = function (name, v) { return '<span translate="no">' + esc(name) + '</span>: <span>' + esc(v || 'not configured') + '</span>'; };
    return '<div class="trow ' + cls + '">' + ic(cls === 'ok' ? 'check' : cls === 'bad' ? 'warn' : 'chev') + '<span>Log folders</span><span class="muted">' +
      part('EBX', r.logs) + ' · ' + part(r.serverName || 'Server', r.serverLogs) + '</span></div>';
  }
  function test(e) {
    var box = $('t-' + e.key);
    box.innerHTML = '<span class="muted">Testing ' + esc(e.baseUrl) + '...</span>';
    e.testing = true; showState(e);
    return api('POST', 'api/v1/setup/test', form(e)).then(function (r) {
      e.testing = false;
      var row = function (name, v, ok, extra) {
        var good = v && ok(v);
        return '<div class="trow ' + (v ? (good ? 'ok' : 'bad') : 'skip') + '">' + ic(v ? (good ? 'check' : 'warn') : 'chev') + '<span>' + name + '</span><span class="muted">' + esc(extra || (v && (v.error || v.status)) || 'skipped') + '</span></div>';
      };
      var up = r.health && r.health.status === 'UP';
      e.tested = up;
      showState(e);
      box.innerHTML = row('EBX answers', r.health, function (v) { return v.status === 'UP'; }, up ? r.health.latencyMs + ' ms' : null) +
        (r.signIn && r.signIn.status !== 'OFF' ? row('Sign-in with this user (for Data health)', r.signIn, function (v) { return v.status === 'OK'; }) : '') +
        row('Database', r.database, function (v) { return v.status === 'UP' || v.status === 'OFF'; }, r.database && r.database.status === 'UP' ? r.database.product : null) +
        row('Memory (JMX)', r.jmx, function (v) { return v.status === 'OK'; }, r.jmx && r.jmx.status === 'OK' ? Math.round(r.jmx.heapPercent) + ' % heap used' : null) +
        logRow(r);
      if (/^https:/i.test(e.baseUrl || '') && r.health && /PKIX|certification path|SSLHandshake|CertificateException|not trusted/i.test(r.health.error || '')) certBox(e, box);
      else if (e.tlsCertificate && up) box.insertAdjacentHTML('beforeend', '<div class="trow ok">' + ic('check') + '<span>HTTPS certificate</span><span class="muted">trusted for this EBX (SHA-256 ' + esc(e.tlsCertificate.slice(0, 17)) + '…)</span></div>');
      return up;
    }).catch(function (err) {
      // not a test result (the form was refused): fix what it says, then test again
      e.testing = false; e.tested = undefined; showState(e);
      box.innerHTML = '<span class="pathbad">' + esc(err.message) + '</span>';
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
      toast('Test each EBX first, with its Test button.', true);
      var b = document.querySelector('[data-test="' + untested[0].key + '"]');
      if (b) { b.scrollIntoView({ block: 'center' }); b.focus(); }
      return;
    }
    var down = st.envs.filter(function (e) { return e.tested === false; });
    if (down.length && !confirm(down.map(function (e) { return e.label; }).join(', ') + ' did not answer. Continue anyway? (It is watched from now on and shows as down until it answers.)')) return;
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
    $('mailBox').classList.toggle('needed', need && !host);
    $('mailNeed').textContent = !need ? 'Only needed to send email. Ask your IT team, or pick the service your company uses:'
      : host ? 'Send a test email to check it before going on.' : 'Needed to send the emails above. Ask your IT team, or pick the service your company uses:';
    $('mailTest').disabled = !need || !host;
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

  // ---------------------------------------------------------------- steps 3 and 4
  $('go4').onclick = function () {
    syncSame();
    var bad = ['sCrit', 'sWarn', 'sFrom'].filter(function (id) { return !checkEmail($(id)); })[0];
    if (bad) { toast('Check the email address: name@company.com, several separated by commas.', true); $(bad).focus(); return; }
    var ed = document.querySelector('input[name="sEd"]:checked').value;
    var line = function (k, v) { return '<span class="ic">' + ic('check') + '</span><span class="k">' + k + '</span><span class="v">' + v + '</span>'; };
    $('summary').innerHTML = line('Watching', ed === 'full' ? 'EBX health and business data' : 'EBX health') +
      st.envs.map(function (e) { return line(esc(e.label) + ' <span class="muted">(' + esc(e.environment) + ')</span>', esc(e.baseUrl)); }).join('') +
      line('Serious problems', $('sCrit').value ? esc($('sCrit').value) : '<span class="muted">on screen only</span>') +
      line('Warnings', $('sWarn').value ? esc($('sWarn').value) : '<span class="muted">on screen only</span>') +
      ($('sCrit').value || $('sWarn').value ? line('Mail server', $('sHost').value ? esc($('sHost').value) : '<span class="pathbad">not set yet: email waits until it is</span>') : '') +
      line('Sign in', st.status.adminConfigured ? 'unchanged' : esc($('sAdminUser').value.trim()) + ' + your password' + ($('sViewer').value ? '; viewer (read-only)' : ''));
    step(4);
  };
  $('finish').onclick = function () {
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
      step(5);
      document.querySelectorAll('#steps li').forEach(function (l) { l.className = 'done'; });
    }).catch(function (e) { toast(e.message, true); $('finish').disabled = false; });
  };
})();
