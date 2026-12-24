/* Overview "at a glance" charts and the environment cards. */
import { alertsOffText, wouldRaiseText } from './alerting.js';
import { $, ago, chip, clearNewEnv, esc, gb, grip, hider, ic, isNewEnv, level, licenseHtml, meter, nm, num, pct, safeUrl, startupText, state } from './core.js';
import { patch } from './layout.js';
import { statusChip, why } from './fleet.js';
import { COL, donut, hbars, legend, stackbar } from './minicharts.js';
import { busyThreads, renderDetail, srvVersion } from './detail.js';
import { serverCards } from './servers.js';
import { tipAttr } from './tips.js';

// ------------------------------------------------------------------ at a glance (overview charts)
export function renderGlance(f) {
  var box = $('glance');
  if (!box) return;
  var inst = (f.instances || []).filter(function (s) { return s.overall !== 'DISABLED'; });
  if (!inst.length) { patch(box, ''); return; }
  var cards = [];
  function card(key, icon, title, body, span) {
    cards.push('<section class="panel gcard' + (span ? ' wide' : '') + '" data-key="' + key + '"><div class="th"><h3>' + ic(icon, 'sm') + esc(title) + '</h3>' + hider(title) + grip() + '</div>' + body + '</section>');
  }
  // 1. environment status
  var cnt = { OK: 0, WARNING: 0, CRITICAL: 0, STARTING: 0, UNKNOWN: 0 };
  inst.forEach(function (s) { var o = s.overall in cnt ? s.overall : 'UNKNOWN'; cnt[o]++; });
  var st = [['Healthy', cnt.OK, COL.OK], ['Warning', cnt.WARNING, COL.WARNING], ['Critical', cnt.CRITICAL, COL.CRITICAL], ['Starting', cnt.STARTING, COL.STARTING], ['Not checked yet or stuck', cnt.UNKNOWN, COL.UNKNOWN]];
  card('g-status', 'server', 'Environment status', '<div class="dwrap">' + donut(st, cnt.OK + ' / ' + inst.length, 'healthy') + legend(st) + '</div>');
  // 2. open alerts
  var crit = 0, warn = 0, per = {};
  (f.openAlerts || []).forEach(function (a) {
    if (a.severity === 'CRITICAL') crit++; else warn++;
    var k = a.instance || '-'; per[k] = per[k] || [0, 0]; per[k][a.severity === 'CRITICAL' ? 0 : 1]++;
  });
  var al = [['Critical', crit, COL.CRITICAL], ['Warning', warn, COL.WARNING]];
  var top = Object.keys(per).sort(function (a, b) { return (per[b][0] * 100 + per[b][1]) - (per[a][0] * 100 + per[a][1]); }).slice(0, 4);
  card('g-alerts', 'siren', 'Open alerts', '<div class="dwrap">' + donut(crit + warn ? al : [['None', 1, COL.OK]], String(crit + warn), crit + warn ? 'open' : 'all clear') +
    '<div>' + legend(al) + (top.length ? '<div class="perenv">' + top.map(function (k) {
      return '<div class="pe"><span translate="no">' + esc(nm(k)) + '</span>' + stackbar([['Critical', per[k][0], COL.CRITICAL], ['Warning', per[k][1], COL.WARNING]]) + '<b>' + (per[k][0] + per[k][1]) + '</b></div>';
    }).join('') + '</div>' : '') + '</div></div>');
  // 3. response times
  var lat = inst.map(function (s) {
    var h = s.health || {}, d = s.database || {};
    var up = h.status === 'UP', sb = h.status === 'STANDBY', go = h.status === 'STARTING';
    return { label: nm(s.id), value: up ? h.latencyMs : null, sub: d.status === 'UP' ? d.latencyMs : null,
      color: !up ? COL.CRITICAL : h.latencyMs > 2000 ? COL.WARNING : 'var(--main)',
      text: up ? num(h.latencyMs) + ' ms' : sb ? '<span class="muted" title="DR environment waiting in standby">standby</span>' :
        go ? '<b class="tinfo" title="' + esc(h.error || '') + '">starting</b>' : '<b class="tcrit">' + esc(h.status || 'DOWN') + '</b>' };
  });
  card('g-latency', 'globe', 'Response time', hbars(lat, null, []) + '<div class="legend mini"><span class="li"><i style="background:var(--main)"></i><span>EBX</span></span><span class="li"><i style="background:var(--blue);opacity:.45"></i><span>Database</span></span></div>');
  // 4. memory after GC
  var memRows = inst.filter(function (s) { return s.jvm && s.jvm.status === 'OK'; }).map(function (s) {
    var j = s.jvm, v = j.oldGenAfterGcPercent !== null && j.oldGenAfterGcPercent !== undefined ? j.oldGenAfterGcPercent : j.heapPercent;
    return { label: nm(s.id), value: v, color: level(v) === 'crit' ? COL.CRITICAL : level(v) === 'warn' ? COL.WARNING : 'var(--ok)', text: '<span title="of ' + gb(j.heapMaxMb) + '">' + pct(v) + '</span>' };
  });
  card('g-memory', 'mem', 'Memory after GC', memRows.length ? hbars(memRows, 100, [[85, 'Warning at 85 %'], [95, 'Critical at 95 %']]) : '<div class="muted">JMX not configured</div>');
  // 4b. the machines: memory, CPU, disks and the applications using them (servers.js)
  serverCards(f).forEach(function (c) { card(c.key, 'monitor', 'Server', c.body, true); });
  // 5. business data (Full)
  if (f.edition === 'full') {
    var ok = 0, att = 0, err = 0;
    inst.forEach(function (s) { (s.checks || []).forEach(function (c) { if (c.status === 'OK') ok++; else if (c.status === 'ERROR' || c.status === 'CRITICAL') err++; else att++; }); });
    var dd = [['As expected', ok, COL.OK], ['Needs a look', att, COL.WARNING], ['Failed', err, COL.CRITICAL]];
    card('g-data', 'shield', 'Business data checks', ok + att + err ? '<div class="dwrap">' + donut(dd, ok + ' / ' + (ok + att + err), 'OK') + legend(dd) + '</div>'
      : '<div class="muted">No data chosen yet. <a href="#config" data-goto="data">Choose data</a>.</div>');
  }
  patch(box, cards.join(''), function (el) {
    el.querySelectorAll('[data-goto]').forEach(function (a) { a.onclick = function () { state.cfgPane = a.dataset.goto; }; });
  });
}
export function renderEnvs(list) {
  if (!list.length) {
    patch($('envs'), '<div class="panel empty">No EBX environment yet. Open <a href="#config">Configuration</a> and add one.</div>');
    return;
  }
  var order = { prod: 0, dr: 1, uat: 2, stage: 3, test: 4, dev: 5 };
  var rank = function (e) { e = (e || '').toLowerCase(); return e in order ? order[e] : 9; };
  list = list.slice().sort(function (a, b) { return rank(a.environment) - rank(b.environment); });
  var ids = list.map(function (s) { return s.id; });
  // a card added a moment ago is highlighted; the first one also says how cards work
  var tipFor = (list.filter(function (s) { return isNewEnv(s.id) && state.selected !== s.id; })[0] || {}).id;
  patch($('envs'), list.map(function (s) {
    var h = s.health || {}, d = s.database || {}, lg = s.logs || {}, jv = s.jvm || {}, tc = s.tomcat || {}, p = s.platform || {};
    var heap = jv.oldGenAfterGcPercent !== null && jv.oldGenAfterGcPercent !== undefined ? jv.oldGenAfterGcPercent : jv.heapPercent;
    var rows = [
      ['globe', 'EBX', statusChip(h.status, s, 'ebx') + (h.status === 'UP' ? ' <span class="muted">' + esc(h.latencyMs) + ' ms</span>' : '') +
        (h.status === 'STANDBY' ? ' <span class="muted" title="' + esc(h.error || '') + '">DR, ready to take over</span>' : '') +
        (h.status === 'STARTING' && s.ebx && s.ebx.startups ? ' <span class="muted">Usually ready in about ' + esc(startupText(s.ebx.startups.averageSeconds, true)) + '</span>' : '') + (p.ebxVersion ? ' <span class="muted">v' + esc(p.ebxVersion) + '</span>' : '')],
      ['db', 'Database', statusChip(d.status, s, 'database') + (d.status === 'UP' ? ' <span class="muted">' + esc(d.product) + ' · ' + esc(d.latencyMs) + ' ms</span>' : '')]
    ];
    // the disks of EBX: the fullest one on the meter, each by name after it
    var dks = (s.disks || []).filter(function (x) { return x.status === 'OK' && x.usedPercent !== null && x.usedPercent !== undefined; });
    var worst = dks.reduce(function (m, x) { return m === null || x.usedPercent > m ? x.usedPercent : m; }, null);
    if (dks.length) rows.push(['db', 'Disk', '<span class="inline">' + meter(worst) + '<span>' + dks.map(function (x) { return (x.kind === 'logs' ? 'Logs ' : 'Repository ') + pct(x.usedPercent); }).join(' · ') + '</span></span>' + why(s, 'disk')]);
    else if ((s.disks || []).length) rows.push(['db', 'Disk', statusChip('ERROR', s, 'disk')]);
    // the EBX license from kernel.log, when this service can read the EBX log folder
    var lic = s.ebx && s.ebx.license;
    if (lic) rows.push(['key', 'License', licenseHtml(lic) + why(s, 'license')]);
    if (jv.status === 'OK') rows.push(['mem', 'Heap', '<span class="inline">' + meter(heap) + '<span>' + pct(heap) + ' of ' + gb(jv.heapMaxMb) + '</span></span>' + why(s, 'jvm')]);
    else if (jv.status && jv.status !== 'OFF') rows.push(['mem', 'JVM', statusChip('ERROR', s, 'jvm')]);
    if (tc.enabled) rows.push(['server', 'App Server', esc(srvVersion(s)) + ' · ' + esc(tc.requests) + ' req · ' + (tc.errors5xx ? '<b style="color:var(--crit)">' + esc(tc.errors5xx) + ' 5xx</b>' : '0 5xx') + (busyThreads(jv) ? ' · threads ' + esc(busyThreads(jv)) : '') + why(s, 'tomcat')]);
    if (lg.enabled) rows.push(['file', 'Logs', esc(lg.errors) + ' errors · ' + esc(lg.warnings) + ' warnings · ' + esc(lg.ignored) + ' known' + why(s, 'logs')]);
    if (s.edition === 'full' && s.dataNote) rows.push(['shield', 'Data', '<span class="muted" title="' + esc(s.dataNote) + '">' + (s.ebx5 ? 'Not supported on EBX 5' : h.status === 'STANDBY' ? 'Not checked in standby' : esc(s.dataNote)) + '</span>']);
    else if (s.edition === 'full' && (s.checks || []).length) {
      var bad = s.checks.filter(function (c) { return c.status !== 'OK'; }).length;
      rows.push(['shield', 'Data', (bad ? chip(bad + ' to check', 'WARNING') : chip('OK')) + ' <span class="muted">' + s.checks.length + ' data sets</span>' + why(s, 'data')]);
    }
    var off = s.alertsOff;
    var fresh = isNewEnv(s.id) && state.selected !== s.id;
    return '<div class="env ' + esc(s.overall) + (off ? ' alerts-off' : '') + (fresh ? ' is-new' : '') + (state.selected === s.id ? ' selected' : '') + '" data-id="' + esc(s.id) + '" data-key="' + esc(s.id) + '">' +
      (tipFor === s.id ? '<div class="newtip" role="status">' + ic('info', 'sm') + '<span><b>New environment.</b></span> <span>Click this card to see its details, and click it again to hide them.</span>' +
        '<button type="button" class="linkbtn" data-newok>Got it</button></div>' : '') +
      '<div class="head"><a class="name" href="' + safeUrl(s.ebxUrl || s.baseUrl) + '" target="_blank" rel="noopener noreferrer" title="Open EBX in a new tab"><span translate="no">' + esc(nm(s.id)) + '</span>' + ic('ext', 'sm') + '</a>' + chip(s.environment, 'envtag') + '<span style="flex:1"></span>' +
        (off ? '<span class="chip mutechip" title="' + esc(alertsOffText(off)) + '">' + ic('mute', 'sm') + 'Alerts off</span>' : '') + chip(s.overall) + grip() + '</div>' +
      '<div class="url">' + esc(s.baseUrl) + '</div>' +
      // the check of this environment is stuck: what is shown below is the last result, possibly old
      (s.stuck ? '<div class="stuck">' + ic('warn', 'sm') + '<span>' + esc(s.stuck) + '</span></div>' : '') +
      // alerts switched off by an administrator: still checked, nothing raised or sent
      (off ? '<div class="offnote">' + ic('mute', 'sm') + '<span>' + esc(alertsOffText(off)) + '</span></div>' : '') +
      '<div class="lines">' + rows.map(function (r) { return '<span class="ic">' + ic(r[0], 'sm') + '</span><span class="k"' + tipAttr(r[1]) + '>' + r[1] + '</span><span>' + r[2] + '</span>'; }).join('') + '</div>' +
      '<div class="hint" style="margin-top:8px">' + (off ? 'No alerts: ' + esc(wouldRaiseText(off)) : esc(s.openCritical || 0) + ' critical · ' + esc(s.openWarning || 0) + ' warning') + ' · checked ' + ago(s.collectedAt) + '</div></div>';
  }).join(''), function (el) {
    el.addEventListener('click', function (e) {
      if (e.target.closest('[data-newok]')) { clearNewEnv(null); renderEnvs(state.fleet.instances); return; }
      if (e.target.closest('a') || e.target.closest('[data-why]') || e.target.closest('.grip') || e.target.closest('.rsz')) return;
      if (isNewEnv(el.dataset.id)) clearNewEnv(el.dataset.id, ids);
      state.selected = state.selected === el.dataset.id ? null : el.dataset.id;
      renderEnvs(state.fleet.instances);
      renderDetail(state.selected, true);
    });
  });
}
