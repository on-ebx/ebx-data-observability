/* ebx-data-observability live report and configuration screens (no build step, no external libraries) */
(function () {
  'use strict';

  var state = { fleet: null, me: { admin: false }, selected: null, tab: 'overview', editingId: null };
  var $ = function (id) { return document.getElementById(id); };

  function esc(v) {
    if (v === null || v === undefined) return '';
    return String(v).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function chip(v, cls) { return '<span class="chip ' + esc(cls || v) + '">' + esc(v) + '</span>'; }
  function ago(ts) {
    if (!ts) return '-';
    var s = Math.round((Date.now() - new Date(ts).getTime()) / 1000);
    if (s < 60) return s + ' s ago';
    if (s < 3600) return Math.round(s / 60) + ' min ago';
    if (s < 172800) return Math.round(s / 3600) + ' h ago';
    return Math.round(s / 86400) + ' days ago';
  }
  function dur(sec) {
    if (sec === null || sec === undefined) return '-';
    if (sec < 120) return sec + ' s';
    if (sec < 7200) return Math.round(sec / 60) + ' min';
    if (sec < 172800) return Math.round(sec / 3600) + ' h';
    return Math.round(sec / 86400) + ' d';
  }
  function time(ts) { return ts ? new Date(ts).toLocaleString() : '-'; }
  function toast(msg, err) {
    var t = $('toast');
    t.textContent = msg;
    t.className = 'toast' + (err ? ' err' : '');
    clearTimeout(toast.h);
    toast.h = setTimeout(function () { t.className = 'toast hidden'; }, err ? 7000 : 3500);
  }

  function api(method, url, body) {
    var opts = { method: method, headers: { 'Accept': 'application/json' }, credentials: 'same-origin' };
    if (body !== undefined) {
      opts.headers['Content-Type'] = 'application/json';
      opts.body = JSON.stringify(body);
    }
    return fetch(url, opts).then(function (r) {
      return r.text().then(function (t) {
        var data = null;
        try { data = t ? JSON.parse(t) : null; } catch (e) { data = { error: t }; }
        if (!r.ok) throw new Error((data && data.error) || ('HTTP ' + r.status));
        return data;
      });
    });
  }

  // ------------------------------------------------------------------ theme
  api('GET', 'api/v1/theme').then(function (t) {
    var root = document.documentElement.style;
    root.setProperty('--main', t.main);
    root.setProperty('--sub', t.subHeader);
    root.setProperty('--btn', t.button);
    root.setProperty('--btn-border', t.buttonBorder);
  }).catch(function () { /* defaults in css */ });

  // ------------------------------------------------------------------ navigation
  function show(tab) {
    state.tab = tab;
    document.querySelectorAll('.sub a.tab').forEach(function (a) { a.classList.toggle('active', a.dataset.tab === tab); });
    ['overview', 'alerts', 'events', 'known', 'config'].forEach(function (v) { $('view-' + v).classList.toggle('hidden', v !== tab); });
    if (tab === 'alerts') loadAlerts();
    if (tab === 'events') loadEvents();
    if (tab === 'known') loadKnown();
    if (tab === 'config') loadConfig();
  }
  window.addEventListener('hashchange', function () { show(location.hash.replace('#', '') || 'overview'); });

  // ------------------------------------------------------------------ fleet
  function loadFleet() {
    return api('GET', 'api/v1/fleet').then(function (f) {
      state.fleet = f;
      $('edition').textContent = (f.edition || 'lite');
      $('cycle').textContent = f.lastCycle ? 'Checked ' + ago(f.lastCycle) + ' · every ' + f.interval + ' s' : 'Waiting for first check';
      renderWarnings(f.warnings || []);
      renderKpis(f);
      renderEnvs(f.instances || []);
      fillInstanceSelects(f.instances || []);
      if (state.selected) renderDetail(state.selected);
    }).catch(function (e) { $('cycle').textContent = 'Report unavailable: ' + e.message; });
  }

  function renderWarnings(ws) {
    var important = ws.filter(function (w) { return w.level !== 'INFO'; });
    if (!important.length) { $('warnings').innerHTML = ''; return; }
    var lvl = important.some(function (w) { return w.level === 'ERROR'; }) ? 'ERROR' : 'WARNING';
    $('warnings').innerHTML = '<div class="banner ' + lvl + '"><b>Configuration needs attention (' + important.length + ')</b><ul>' +
      important.slice(0, 8).map(function (w) { return '<li><code>' + esc(w.key) + '</code> ' + esc(w.message) + '</li>'; }).join('') +
      (important.length > 8 ? '<li>... see Configuration</li>' : '') + '</ul></div>';
  }

  function renderKpis(f) {
    var inst = f.instances || [];
    var up = inst.filter(function (s) { return s.health && s.health.status === 'UP'; }).length;
    var crit = 0, warn = 0;
    (f.openAlerts || []).forEach(function (a) { if (a.severity === 'CRITICAL') crit++; else warn++; });
    var tables = 0, tablesOk = 0;
    inst.forEach(function (s) { (s.checks || []).forEach(function (c) { tables++; if (c.status === 'OK') tablesOk++; }); });
    $('kpis').innerHTML = [
      ['EBX environments up', up + ' / ' + inst.length],
      ['Critical alerts', crit],
      ['Warnings', warn],
      ['Key tables healthy', tables ? tablesOk + ' / ' + tables : '-']
    ].map(function (k) { return '<div class="kpi"><div class="l">' + esc(k[0]) + '</div><div class="v">' + esc(k[1]) + '</div></div>'; }).join('');
  }

  function renderEnvs(list) {
    if (!list.length) {
      $('envs').innerHTML = '<div class="panel empty">No EBX environment yet. Open <a href="#config">Configuration</a> and add one.</div>';
      return;
    }
    var order = { prod: 0, uat: 1, stage: 2, test: 3, dev: 4, custom: 5 };
    var rank = function (e) { return e in order ? order[e] : 9; };
    list = list.slice().sort(function (a, b) { return rank(a.environment) - rank(b.environment); });
    $('envs').innerHTML = list.map(function (s) {
      var h = s.health || {}, d = s.database || {}, sc = s.scheduler || {}, wf = s.workflow || {}, lg = s.logs || {};
      var tables = (s.checks || []).map(function (c) { return chip(c.status === 'OK' ? 'OK' : c.status); }).join(' ');
      return '<div class="env ' + esc(s.overall) + (state.selected === s.id ? ' selected' : '') + '" data-id="' + esc(s.id) + '">' +
        '<div class="head"><span class="name">' + esc(s.id) + '</span>' + chip(s.environment, 'envtag') + '<span style="flex:1"></span>' + chip(s.overall) + '</div>' +
        '<div class="url">' + esc(s.baseUrl) + '</div><div style="height:8px"></div>' +
        '<div class="lines">' +
        '<span class="k">EBX</span><span>' + chip(h.status) + ' ' + (h.status === 'UP' ? esc(h.latencyMs) + ' ms' : esc(h.error || '')) + '</span>' +
        '<span class="k">Database</span><span>' + chip(d.status) + ' ' + (d.status === 'UP' ? esc(d.product) + ' · ' + esc(d.latencyMs) + ' ms' : '') + '</span>' +
        '<span class="k">Scheduler</span><span>' + chip(sc.state || sc.status) + (sc.failedExecutions ? ' ' + esc(sc.failedExecutions) + ' failed runs' : '') + '</span>' +
        '<span class="k">Workflow</span><span>' + chip(wf.status) + '</span>' +
        (lg.enabled ? '<span class="k">Logs</span><span>' + esc(lg.errors) + ' errors · ' + esc(lg.warnings) + ' warnings · ' + esc(lg.ignored) + ' known</span>' : '') +
        (tables ? '<span class="k">Key tables</span><span>' + tables + '</span>' : '') +
        '<span class="k">Alerts</span><span>' + esc(s.openCritical || 0) + ' critical · ' + esc(s.openWarning || 0) + ' warning</span>' +
        '</div></div>';
    }).join('');
    document.querySelectorAll('.env').forEach(function (el) {
      el.addEventListener('click', function () { state.selected = el.dataset.id; renderEnvs(state.fleet.instances); renderDetail(el.dataset.id); });
    });
  }

  function renderDetail(id) {
    var s = (state.fleet.instances || []).filter(function (x) { return x.id === id; })[0];
    var box = $('detail');
    if (!s) { box.classList.add('hidden'); return; }
    box.classList.remove('hidden');
    var checks = (s.checks || []).map(function (c) {
      return '<tr><td>' + esc(c.dataspace) + ' / ' + esc(c.dataset) + '</td><td>' + esc(c.table) + '</td><td>' + chip(c.status) + (c.error ? ' <span class="muted">' + esc(c.error) + '</span>' : '') + '</td>' +
        '<td class="right">' + (c.rows === null ? '-' : esc(Number(c.rows).toLocaleString())) + '</td>' +
        '<td>' + (c.ageSeconds === null ? '-' : dur(c.ageSeconds) + (c.ageApproximate ? ' (est.)' : '')) + (c.freshnessLimitSeconds ? ' / ' + dur(c.freshnessLimitSeconds) : '') + '</td>' +
        '<td class="right">' + (c.baseline ? Math.round(c.baseline).toLocaleString() : '-') + '</td></tr>';
    }).join('');
    box.innerHTML = '<div class="row" style="align-items:center"><div><h2 style="margin:0">' + esc(s.id) + ' ' + chip(s.environment, 'envtag') + '</h2>' +
      '<div class="hint">Last check ' + ago(s.collectedAt) + ' · took ' + esc(s.cycleMs) + ' ms</div></div>' +
      '<div class="auto"><button class="secondary" id="aiOne">AI summary</button></div></div>' +
      '<div id="aiOneOut" class="ai hidden" style="margin-top:12px"></div>' +
      '<h3>Last 6 hours</h3><div class="charts">' +
      chartBox('EBX response', 'health_latency_ms', ' ms') + chartBox('Database response', 'db_latency_ms', ' ms') +
      chartBox('Workflow service', 'workflow_latency_ms', ' ms') + chartBox('Repository heartbeat', 'db_heartbeat_ms', ' ms') + '</div>' +
      (checks ? '<h3>Business-critical tables</h3><table><thead><tr><th>Dataspace / dataset</th><th>Table</th><th>Status</th><th class="right">Rows</th><th>Last change / limit</th><th class="right">24 h average</th></tr></thead><tbody>' + checks + '</tbody></table>' : '') +
      (s.logs && s.logs.lastError ? '<h3>Last error in the logs</h3><div class="mono" style="white-space:pre-wrap">' + esc(s.logs.lastError) + '</div>' : '');
    $('aiOne').onclick = function () { aiSummary(s.id, $('aiOneOut')); };
    ['health_latency_ms', 'db_latency_ms', 'workflow_latency_ms', 'db_heartbeat_ms'].forEach(function (m) { loadChart(s.id, m); });
  }

  function chartBox(title, metric, unit) {
    return '<div class="chart"><div class="t">' + esc(title) + '<b id="v-' + metric + '">-</b></div><svg id="c-' + metric + '" data-unit="' + esc(unit) + '" viewBox="0 0 300 70" preserveAspectRatio="none"></svg></div>';
  }

  function loadChart(id, metric) {
    api('GET', 'api/v1/instances/' + encodeURIComponent(id) + '/series?hours=6&metric=' + metric).then(function (pts) {
      var svg = $('c-' + metric);
      if (!svg) return;
      if (!pts || pts.length < 2) { svg.innerHTML = '<text x="150" y="40" text-anchor="middle" fill="#909090" font-size="11">no data yet</text>'; return; }
      var xs = pts.map(function (p) { return p[0]; }), ys = pts.map(function (p) { return p[1]; });
      var x0 = Math.min.apply(null, xs), x1 = Math.max.apply(null, xs), y1 = Math.max.apply(null, ys) * 1.15 || 1;
      var path = pts.map(function (p, i) {
        var x = (p[0] - x0) / ((x1 - x0) || 1) * 296 + 2, y = 66 - p[1] / y1 * 60;
        return (i ? 'L' : 'M') + x.toFixed(1) + ' ' + y.toFixed(1);
      }).join(' ');
      var main = getComputedStyle(document.documentElement).getPropertyValue('--main').trim() || '#7F17FF';
      svg.innerHTML = '<path d="' + path + ' L298 68 L2 68 Z" fill="' + main + '" fill-opacity=".10"></path><path d="' + path + '" fill="none" stroke="' + main + '" stroke-width="1.6" vector-effect="non-scaling-stroke"></path>';
      $('v-' + metric).textContent = Math.round(ys[ys.length - 1]) + svg.dataset.unit;
    }).catch(function () { });
  }

  function aiSummary(instance, out) {
    out.classList.remove('hidden');
    out.textContent = 'Preparing summary...';
    api('GET', 'api/v1/ai/summary' + (instance ? '?instance=' + encodeURIComponent(instance) : '')).then(function (r) {
      out.textContent = r.summary + '\n\n— ' + (r.source === 'built-in' ? 'built-in summary (no AI provider configured or budget reached)' : r.source);
    }).catch(function (e) { out.textContent = 'Summary failed: ' + e.message; });
  }

  function fillInstanceSelects(list) {
    ['alertInstance', 'evInstance'].forEach(function (sid) {
      var sel = $(sid), cur = sel.value;
      sel.innerHTML = '<option value="">All</option>' + list.map(function (s) { return '<option>' + esc(s.id) + '</option>'; }).join('');
      sel.value = cur;
    });
  }

  // ------------------------------------------------------------------ alerts
  function loadAlerts() {
    var q = 'api/v1/alerts?status=' + $('alertStatus').value + ($('alertInstance').value ? '&instance=' + encodeURIComponent($('alertInstance').value) : '');
    api('GET', q).then(function (rows) {
      $('alertRows').innerHTML = rows.length ? rows.map(function (a) {
        return '<tr><td>' + chip(a.severity) + (a.status !== 'OPEN' ? ' ' + chip(a.status) : '') + '</td><td>' + esc(a.instance) + '</td>' +
          '<td><b>' + esc(a.title) + '</b><div class="muted">' + esc(a.detail) + '</div><div class="hint">' + esc(a.ruleKey) + ' · ' + esc(a.id) + (a.suppressedBy ? ' · known issue ' + esc(a.suppressedBy) : '') + '</div>' +
          '<div class="ai hidden" id="ex-' + esc(a.id) + '" style="margin-top:8px"></div></td>' +
          '<td>' + time(a.firstSeen) + '</td><td>' + ago(a.lastSeen) + '</td><td>' + esc(a.occurrences) + '</td>' +
          '<td><button class="secondary small" data-explain="' + esc(a.id) + '">Explain</button></td></tr>';
      }).join('') : '<tr><td colspan="7" class="empty">No alerts</td></tr>';
      document.querySelectorAll('[data-explain]').forEach(function (b) {
        b.onclick = function () {
          var out = $('ex-' + b.dataset.explain);
          out.classList.remove('hidden');
          out.textContent = 'Explaining...';
          api('GET', 'api/v1/ai/explain/' + encodeURIComponent(b.dataset.explain)).then(function (r) { out.textContent = r.summary || r.error; })
            .catch(function (e) { out.textContent = e.message; });
        };
      });
    }).catch(function (e) { toast(e.message, true); });
  }
  $('alertStatus').onchange = loadAlerts;
  $('alertInstance').onchange = loadAlerts;
  $('aiFleet').onclick = function () { aiSummary($('alertInstance').value, $('aiFleetOut')); };

  // ------------------------------------------------------------------ events
  function loadEvents() {
    var p = new URLSearchParams({ q: $('evQ').value, instance: $('evInstance').value, level: $('evLevel').value, hours: $('evHours').value, includeIgnored: $('evIgnored').checked, limit: 300 });
    api('GET', 'api/v1/events?' + p.toString()).then(function (rows) {
      $('evRows').innerHTML = rows.length ? rows.map(function (e) {
        return '<tr><td style="white-space:nowrap">' + time(e.ts) + '</td><td>' + esc(e.instance) + '</td><td>' + chip(e.level) + (e.ignoredBy ? '<div class="hint">known ' + esc(e.ignoredBy) + '</div>' : '') + '</td>' +
          '<td>' + esc(e.source) + '<div class="hint">' + esc(e.category) + '</div></td><td class="msg">' + esc(e.message) + '</td>' +
          '<td>' + (state.me.admin && !e.ignoredBy ? '<button class="secondary small" data-known="' + esc(e.id) + '">Known issue</button>' : '') + '</td></tr>';
      }).join('') : '<tr><td colspan="6" class="empty">No events in this window</td></tr>';
      document.querySelectorAll('[data-known]').forEach(function (b) {
        b.onclick = function () {
          var ev = rows.filter(function (r) { return String(r.id) === b.dataset.known; })[0];
          var first = (ev.message || '').split('\n')[0];
          $('kText').value = first.length > 120 ? first.substring(0, 120) : first;
          $('kSource').value = ev.source && ev.source.indexOf('alert:') === 0 ? ev.source : (ev.source || '');
          $('kScope').value = ev.instance || '*';
          location.hash = '#known';
        };
      });
    }).catch(function (e) { toast(e.message, true); });
  }
  $('evSearch').onclick = loadEvents;
  $('evQ').addEventListener('keydown', function (e) { if (e.key === 'Enter') loadEvents(); });

  // ------------------------------------------------------------------ known issues
  function loadKnown() {
    api('GET', 'api/v1/ignore-rules?q=' + encodeURIComponent($('kSearch').value)).then(function (r) {
      var counts = r.absorbed24h || {};
      $('kRows').innerHTML = r.rules.length ? r.rules.map(function (k) {
        return '<tr><td>' + chip(k.state) + '</td><td class="msg">' + esc(k.text) + '<div class="hint">' + esc(k.type) + ' · ' + esc(k.id) + '</div></td>' +
          '<td>' + esc(k.scope) + '<div class="hint">' + esc(k.source || 'any source') + '</div></td><td>' + esc(k.action) + '</td>' +
          '<td>' + esc(k.owner) + '<div class="hint">' + esc(k.reason) + '</div></td><td>' + esc(k.expires) + '</td><td class="right">' + esc(counts[k.id] || 0) + '</td>' +
          '<td>' + (state.me.admin ? '<button class="danger small" data-rm="' + esc(k.id) + '">Remove</button>' : '') + '</td></tr>';
      }).join('') : '<tr><td colspan="8" class="empty">No known-issue rules</td></tr>';
      document.querySelectorAll('[data-rm]').forEach(function (b) {
        b.onclick = function () {
          api('DELETE', 'api/v1/ignore-rules/' + encodeURIComponent(b.dataset.rm)).then(function () { toast('Rule removed'); loadKnown(); })
            .catch(function (e) { toast(e.message, true); });
        };
      });
    }).catch(function (e) { toast(e.message, true); });
    if (state.me.admin) loadProposals();
  }
  function ruleForm() {
    return { text: $('kText').value, type: $('kType').value, action: $('kAction').value, scope: $('kScope').value,
      source: $('kSource').value, owner: $('kOwner').value, reason: $('kReason').value, expires: $('kExpires').value };
  }
  $('kSearch').addEventListener('input', function () { clearTimeout(loadKnown.h); loadKnown.h = setTimeout(loadKnown, 250); });
  $('kAdd').onclick = function () {
    api('POST', 'api/v1/ignore-rules', ruleForm()).then(function (r) {
      toast('Rule ' + r.id + ' added'); $('kText').value = ''; $('kReason').value = ''; $('kMsg').textContent = ''; loadKnown();
    }).catch(function (e) { $('kMsg').textContent = e.message; toast('Rule not added', true); });
  };
  $('kTryBtn').onclick = function () {
    api('POST', 'api/v1/ignore-rules/test', { text: $('kTry').value, source: $('kSource').value, instance: $('kScope').value === '*' ? '' : $('kScope').value })
      .then(function (r) { $('kMsg').textContent = r.matched ? 'Matched by rule ' + r.rule + ' (' + r.action + ')' : 'No active rule matches this text.'; })
      .catch(function (e) { $('kMsg').textContent = e.message; });
  };
  (function defaultExpiry() { var d = new Date(); d.setDate(d.getDate() + 90); $('kExpires').value = d.toISOString().substring(0, 10); })();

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

  // ------------------------------------------------------------------ configuration
  function loadConfig() {
    api('GET', 'api/v1/config').then(function (c) {
      state.config = c;
      $('cfgFile').textContent = 'File: ' + c.file + ' · store: ' + c.store;
      $('cfgEnvs').innerHTML = c.instances.length ? c.instances.map(function (i) {
        return '<tr><td><b>' + esc(i.id) + '</b>' + (i.enabled ? '' : ' ' + chip('disabled')) + '</td><td>' + chip(i.environment, 'envtag') + '</td><td>' + esc(i.baseUrl) + '</td>' +
          '<td>' + esc(i.user || '-') + '<div class="hint">' + esc(i.password) + '</div></td><td>' + esc(i.logs) + '<div class="hint">' + esc(i.logDir || '') + '</div></td>' +
          '<td>' + esc(i.databaseSource) + '<div class="hint">' + esc(i.databaseUrl || i.ebxProperties || '') + '</div></td>' +
          '<td style="white-space:nowrap">' + (state.me.admin ? '<button class="secondary small" data-edit="' + esc(i.id) + '">Edit</button> <button class="danger small" data-del="' + esc(i.id) + '">Remove</button>' : '') + '</td></tr>';
      }).join('') : '<tr><td colspan="7" class="empty">No environments configured</td></tr>';
      $('cfgChecks').innerHTML = c.checks.length ? c.checks.map(function (k) {
        var vol = [k.volumeDeviation ? '±' + Math.round(k.volumeDeviation * 100) + ' %' : '', k.minRows ? 'min ' + k.minRows : '', k.maxRows ? 'max ' + k.maxRows : ''].filter(Boolean).join(', ');
        return '<tr><td>' + esc(k.dataspace) + ' / ' + esc(k.dataset) + '</td><td>' + esc(k.table) + '</td><td>' + esc(k.freshness || '-') + '</td><td>' + esc(vol || '-') + '</td><td>' + esc(k.instances) + '</td>' +
          '<td>' + (state.me.admin ? '<button class="danger small" data-delcheck="' + k.index + '">Remove</button>' : '') + '</td></tr>';
      }).join('') : '<tr><td colspan="6" class="empty">No table checks yet</td></tr>';
      var envs = Object.keys(c.alerts.environments || {}).map(function (k) { var e = c.alerts.environments[k]; return '<div>' + chip(k, 'envtag') + ' critical: ' + esc(e.critical) + ' · warning: ' + esc(e.warning) + '</div>'; }).join('');
      $('cfgAlerts').innerHTML = '<div>Critical to <b>' + esc(c.alerts.criticalEmail || 'not set') + '</b></div><div>Warnings to <b>' + esc(c.alerts.warningEmail || c.alerts.criticalEmail || 'not set') + '</b></div>' +
        '<div>SMTP: ' + esc(c.alerts.smtpHost || 'not set') + '</div><div>Webhook: ' + esc(c.alerts.webhook) + '</div><div style="margin-top:8px">' + envs + '</div>';
      var mcpUrl = location.origin + (c.ai.mcpPath || '/mcp');
      $('cfgAi').innerHTML = '<div>MCP server: ' + (c.ai.mcpEnabled ? chip('on', 'OK') + ' <code>' + esc(mcpUrl) + '</code>' : chip('off')) + '</div>' +
        '<div>Clients: ' + esc((c.ai.mcpClients || []).join(', ') || 'none') + '</div><div>Assistants may propose known issues: ' + (c.ai.writeTools ? 'yes (admin approves)' : 'no') + '</div>' +
        '<div>AI summaries: ' + esc(c.ai.provider || 'none') + (c.ai.model ? ' · ' + esc(c.ai.model) : '') + '</div>';
      $('cfgMetrics').innerHTML = '<div>Prometheus: ' + (c.metrics.prometheus ? chip('on', 'OK') + ' <code>' + esc(location.origin) + '/actuator/prometheus</code>' : chip('off')) + '</div>' +
        '<div>OTLP push: ' + (c.metrics.otlp ? chip('on', 'OK') : chip('off')) + '</div><div class="hint">Works with Grafana, Datadog, Dynatrace, Splunk and Elastic.</div>';
      document.querySelectorAll('[data-edit]').forEach(function (b) { b.onclick = function () { openWizard(c.instances.filter(function (i) { return i.id === b.dataset.edit; })[0]); }; });
      document.querySelectorAll('[data-del]').forEach(function (b) {
        b.onclick = function () {
          if (!confirm('Remove environment ' + b.dataset.del + ' from monitoring? Its history stays in the store.')) return;
          api('DELETE', 'api/v1/config/instances/' + encodeURIComponent(b.dataset.del)).then(function () { toast('Removed'); loadConfig(); loadFleet(); }).catch(function (e) { toast(e.message, true); });
        };
      });
      document.querySelectorAll('[data-delcheck]').forEach(function (b) {
        b.onclick = function () { api('DELETE', 'api/v1/config/checks/' + b.dataset.delcheck).then(function () { toast('Removed'); loadConfig(); }).catch(function (e) { toast(e.message, true); }); };
      });
      renderWarnings(c.warnings || []);
    }).catch(function (e) { toast(e.message, true); });
  }

  // wizard
  function step(n) {
    document.querySelectorAll('#wizard .step').forEach(function (s) {
      var k = Number(s.dataset.step);
      s.className = 'step' + (k === n ? ' active' : k < n ? ' done' : '');
    });
    document.querySelectorAll('#wizard [data-pane]').forEach(function (p) { p.classList.toggle('hidden', Number(p.dataset.pane) !== n); });
  }
  function openWizard(i) {
    i = i || {};
    state.editingId = i.id || null;
    $('wId').value = i.id || ''; $('wId').disabled = !!i.id;
    $('wEnv').value = i.environment || 'prod';
    $('wUrl').value = i.baseUrl || '';
    $('wUser').value = i.user || '';
    $('wPwd').value = '';
    $('wPwd').placeholder = i.password && i.password !== '(not set)' ? 'keep ' + i.password : 'env:EBX_PROD_OBS_PASSWORD';
    $('wLogDir').value = i.logDir || '';
    $('wProps').value = i.ebxProperties || '';
    $('wDbUrl').value = i.databaseUrl || '';
    $('wDbUser').value = ''; $('wDbPwd').value = '';
    $('cInst').value = i.id || '*';
    $('wizard').classList.remove('hidden');
    step(1);
    $('wizard').scrollIntoView({ behavior: 'smooth' });
  }
  function instanceForm() {
    return { id: $('wId').value, environment: $('wEnv').value, baseUrl: $('wUrl').value, user: $('wUser').value, password: $('wPwd').value,
      logDir: $('wLogDir').value, ebxProperties: $('wProps').value, databaseSource: $('wDbUrl').value ? 'url' : 'auto',
      databaseUrl: $('wDbUrl').value, databaseUser: $('wDbUser').value, databasePassword: $('wDbPwd').value };
  }
  function runTest() {
    $('wTest').innerHTML = '<span class="muted">Testing ' + esc($('wUrl').value) + '...</span>';
    api('POST', 'api/v1/config/instances/test', instanceForm()).then(function (r) {
      function line(name, v, extra) { return '<tr><td>' + esc(name) + '</td><td>' + (v ? chip(v.status) : chip('skipped')) + '</td><td>' + esc(extra || (v && v.error) || '') + '</td></tr>'; }
      $('wTest').innerHTML = '<table><tbody>' +
        line('EBX health check (no login needed)', r.health, r.health && r.health.status === 'UP' ? r.health.latencyMs + ' ms' : null) +
        line('Login with the monitoring user (workflow service)', r.workflow) +
        line('Scheduler', r.scheduler, r.scheduler && r.scheduler.state ? 'state ' + r.scheduler.state : null) +
        line('Repository database', r.database, r.database && r.database.status === 'UP' ? r.database.product + ', ' + r.database.latencyMs + ' ms' : null) +
        '<tr><td>Log folder</td><td colspan="2">' + esc(r.logs) + '</td></tr></tbody></table>';
    }).catch(function (e) { $('wTest').textContent = e.message; });
  }
  $('addEnv').onclick = function () { openWizard(null); };
  $('wCancel').onclick = function () { $('wizard').classList.add('hidden'); };
  $('wNext1').onclick = function () { if (!$('wId').value || !$('wUrl').value) { toast('Id and EBX URL are required', true); return; } step(2); runTest(); };
  $('wBack2').onclick = function () { step(1); };
  $('wRetest').onclick = runTest;
  $('wNext2').onclick = function () {
    api('POST', 'api/v1/config/instances', instanceForm()).then(function (r) { toast('Environment ' + r.saved + ' saved'); step(3); loadConfig(); loadFleet(); })
      .catch(function (e) { toast(e.message, true); });
  };
  $('cAdd').onclick = function () {
    var body = { dataspace: $('cDs').value, dataset: $('cDset').value, table: $('cTable').value, freshness: $('cFresh').value || null,
      volumeDeviation: $('cDev').value ? Number($('cDev').value) : null, minRows: $('cMin').value ? Number($('cMin').value) : null,
      maxRows: $('cMax').value ? Number($('cMax').value) : null, instances: $('cInst').value || '*' };
    api('POST', 'api/v1/config/checks', body).then(function (r) {
      toast('Table ' + r.saved + ' added'); ['cDs', 'cDset', 'cTable', 'cFresh', 'cDev', 'cMin', 'cMax'].forEach(function (k) { $(k).value = ''; }); loadConfig();
    }).catch(function (e) { toast(e.message, true); });
  };
  $('wDone').onclick = function () { $('wizard').classList.add('hidden'); loadConfig(); };
  $('testNotify').onclick = function () { api('POST', 'api/v1/notify/test').then(function (r) { toast(r.results.join(' | ')); }).catch(function (e) { toast(e.message, true); }); };
  $('rawLoad').onclick = function () { api('GET', 'api/v1/admin/config-file').then(function (r) { $('raw').value = r.text; $('rawMsg').textContent = r.file; }).catch(function (e) { toast(e.message, true); }); };
  $('rawSave').onclick = function () {
    api('PUT', 'api/v1/admin/config-file', { text: $('raw').value }).then(function (r) {
      var ws = (r.warnings || []).filter(function (w) { return w.level !== 'INFO'; });
      $('rawMsg').textContent = (r.saved ? 'Saved. ' : 'Not saved: fix the errors first. ') + ws.map(function (w) { return w.key + ': ' + w.message; }).join('  |  ');
      if (r.saved) { toast('Configuration saved'); loadConfig(); loadFleet(); }
    }).catch(function (e) { $('rawMsg').textContent = e.message; });
  };

  $('checkNow').onclick = function () {
    $('checkNow').disabled = true;
    api('POST', 'api/v1/collect').then(function () { toast('Checks finished'); return loadFleet(); })
      .catch(function (e) { toast(e.message, true); }).then(function () { $('checkNow').disabled = false; });
  };

  // ------------------------------------------------------------------ start
  api('GET', 'api/v1/me').then(function (me) {
    state.me = me;
    $('user').textContent = me.user + (me.admin ? ' · admin' : ' · viewer');
    $('checkNow').classList.toggle('hidden', !me.admin);
    document.querySelectorAll('.admin-only').forEach(function (el) { el.classList.toggle('hidden', !me.admin); });
  }).catch(function () { }).then(function () {
    show(location.hash.replace('#', '') || 'overview');
    loadFleet();
    setInterval(function () { if (state.tab === 'overview') loadFleet(); }, 10000);
  });
})();
