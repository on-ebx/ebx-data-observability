/* My views: the user's own screens of charts, each comparing several EBX environments on one measure. */
import { $, RANGES, api, esc, ic, nm, state, store, toast } from './core.js';
import { CHARTS } from './detail.js';

// Saved for the signed-in user on the server (/api/v1/me/views), with a copy in this browser.
// { v: 1, current: '<view id>', views: [{ id, name, range, panels: [{ id, metric, envs: [ids], mode: 'lines'|'split', w: 1|2 }] }] }
var V = { v: 1, current: null, views: [] };
var viewsLoaded = false;
var MAX_PANELS = 24, MAX_ENVS = 20;
// line colours: told apart in colour and in the legend, readable on white
var VCOLORS = ['#7F17FF', '#1F6FB2', '#C2570C', '#0E8A5F', '#C8283C', '#0B7F95', '#B6247A', '#4B5563', '#8A6D00', '#5B3FD1'];

function vid() { return Date.now().toString(36) + Math.random().toString(36).slice(2, 6); }
function current() { return V.views.filter(function (v) { return v.id === V.current; })[0] || V.views[0] || null; }
function measure(metric) { return CHARTS.filter(function (c) { return c[1] === metric; })[0] || [metric, metric, '']; }
function clean(saved) {
  var out = { v: 1, current: null, views: [] };
  if (!saved || !Array.isArray(saved.views)) return out;
  out.views = saved.views.filter(function (v) { return v && v.id && Array.isArray(v.panels); }).map(function (v) {
    return { id: String(v.id), name: String(v.name || 'View'), range: Number(v.range) || 60,
      panels: v.panels.filter(function (p) { return p && p.metric && Array.isArray(p.envs); }).map(function (p) {
        return { id: String(p.id || vid()), metric: String(p.metric), envs: p.envs.map(String).slice(0, MAX_ENVS), mode: p.mode === 'split' ? 'split' : 'lines', w: p.w === 2 ? 2 : 1 };
      }) };
  });
  out.current = saved.current;
  return out;
}
function saveViews() {
  store('obs.views', JSON.stringify(V));
  clearTimeout(saveViews.h);
  saveViews.h = setTimeout(function () {
    api('PUT', 'api/v1/me/views', V).then(function () { $('vwSaved').textContent = 'Saved to your account'; })
      .catch(function (e) { $('vwSaved').textContent = 'Saved in this browser'; toast(e.message, true); });
  }, 500);
}

/** Opens the My views screen: the saved views are read once, then drawn. */
export function loadViews() {
  if (viewsLoaded) { renderViews(); return; }
  try { V = clean(JSON.parse(store('obs.views') || 'null')); } catch (e) { V = clean(null); }
  renderViews();
  api('GET', 'api/v1/me/views').then(function (saved) {
    viewsLoaded = true;
    if (saved && saved.views) { V = clean(saved); store('obs.views', JSON.stringify(V)); $('vwSaved').textContent = 'Saved to your account'; }
    renderViews();
  }).catch(function () { viewsLoaded = true; });
}

/** Every check (fleet.js): the charts of the open view get their new points. */
export function refreshViews() { if (state.tab === 'views') loadPanels(); }

function renderViews() {
  var v = current();
  if (v) V.current = v.id;
  $('vwSel').innerHTML = V.views.length ? V.views.map(function (x) { return '<option value="' + esc(x.id) + '"' + (v && x.id === v.id ? ' selected' : '') + '>' + esc(x.name) + '</option>'; }).join('')
    : '<option value="">No view yet</option>';
  $('vwSel').disabled = !V.views.length;
  ['vwName', 'vwDelete', 'vwFull'].forEach(function (id) { $(id).disabled = !v; });
  $('vwName').value = v ? v.name : '';
  $('vwRanges').innerHTML = v ? RANGES.map(function (r) { return '<button type="button" data-vr="' + r[0] + '" class="' + (v.range === r[0] ? 'on' : '') + '">' + r[1] + '</button>'; }).join('') : '';
  $('vwAddBox').classList.toggle('hidden', !v);
  renderAddForm();
  renderPanels();
}
function renderAddForm() {
  if (!$('vwMetric').options.length) {
    $('vwMetric').innerHTML = CHARTS.map(function (c) { return '<option value="' + esc(c[1]) + '">' + esc(c[0]) + '</option>'; }).join('');
  }
  var list = (state.fleet && state.fleet.instances) || [];
  var was = {};
  $('vwEnvs').querySelectorAll('input:checked').forEach(function (c) { was[c.value] = true; });
  var html = list.map(function (s) {
    return '<label class="plain"><input type="checkbox" value="' + esc(s.id) + '"' + (was[s.id] ? ' checked' : '') + '> <span translate="no">' + esc(nm(s.id)) + '</span></label>';
  }).join('') || '<span class="muted">No environment yet.</span>';
  if ($('vwEnvs')._src !== html) { $('vwEnvs').innerHTML = html; $('vwEnvs')._src = html; }
}
function renderPanels() {
  var v = current(), box = $('vwPanels');
  if (!v) {
    box.innerHTML = '<div class="panel empty"><span>No view yet.</span> <span>A view puts charts from several EBX environments on one screen, for example the heap of every production server.</span> ' +
      '<button type="button" class="small" data-vwnew>' + ic('plus', 'sm') + 'New view</button></div>';
    return;
  }
  if (!v.panels.length) {
    box.innerHTML = '<div class="panel empty"><span>This view has no chart yet.</span> <span>Choose a measure and environments above, then Add chart.</span></div>';
    return;
  }
  var known = {};
  ((state.fleet && state.fleet.instances) || []).forEach(function (s) { known[s.id] = true; });
  box.innerHTML = v.panels.map(function (p, i) {
    var m = measure(p.metric), gone = p.envs.filter(function (e) { return state.fleet && !known[e]; });
    var envs = p.envs.filter(function (e) { return !state.fleet || known[e]; });
    var body = p.mode === 'split'
      ? '<div class="vsplit">' + envs.map(function (e, k) {
        return '<div class="vcell"><div class="vlabel"><i style="background:' + VCOLORS[k % VCOLORS.length] + '"></i><span translate="no">' + esc(nm(e)) + '</span> <b data-vlast="' + esc(p.id + '|' + e) + '"></b></div>' +
          '<svg class="vchart small" data-vchart="' + esc(p.id) + '" data-venv="' + esc(e) + '"></svg></div>';
      }).join('') + '</div>'
      : '<svg class="vchart" data-vchart="' + esc(p.id) + '"></svg><div class="legend vlegend">' + envs.map(function (e, k) {
        return '<span class="li"><i style="background:' + VCOLORS[k % VCOLORS.length] + '"></i><span translate="no">' + esc(nm(e)) + '</span> <b data-vlast="' + esc(p.id + '|' + e) + '"></b></span>';
      }).join('') + '</div>';
    return '<section class="panel vpanel' + (p.w === 2 ? ' w2' : '') + '" data-pid="' + esc(p.id) + '"><div class="th"><h3>' + ic('chart', 'sm') + '<span>' + esc(m[0]) + '</span></h3>' +
      '<span class="vtools">' +
      '<button type="button" class="secondary small" data-vmove="-1"' + (i ? '' : ' disabled') + ' title="Move earlier" aria-label="Move earlier">‹</button>' +
      '<button type="button" class="secondary small" data-vmove="1"' + (i < v.panels.length - 1 ? '' : ' disabled') + ' title="Move later" aria-label="Move later">›</button>' +
      '<button type="button" class="secondary small" data-vwide>' + (p.w === 2 ? 'Narrower' : 'Wider') + '</button>' +
      '<button type="button" class="danger small" data-vdel title="Remove this chart" aria-label="Remove this chart">' + ic('trash', 'sm') + '</button></span></div>' +
      (gone.length ? '<div class="hint twarn"><span>Environment removed:</span> <span translate="no">' + esc(gone.join(', ')) + '</span></div>' : '') +
      (envs.length ? body : '<div class="muted">No environment left in this chart.</div>') + '</section>';
  }).join('');
  loadPanels();
}

// ------------------------------------------------------------------ data: one request per chart, for all its environments
function loadPanels() {
  var v = current();
  if (!v) return;
  v.panels.forEach(function (p) {
    var envs = p.envs.filter(function (e) { return !state.fleet || (state.fleet.instances || []).some(function (s) { return s.id === e; }); });
    if (!envs.length) return;
    api('GET', 'api/v1/series?metric=' + encodeURIComponent(p.metric) + '&minutes=' + v.range + '&instances=' + envs.map(encodeURIComponent).join(',')).then(function (data) {
      if (current() !== v) return;
      paintPanel(p, envs, data || {}, v.range);
    }).catch(function () { });
  });
}
function lastText(pts, unit) { return pts && pts.length ? (Math.round(pts[pts.length - 1][1] * 10) / 10) + unit : '-'; }
function paintPanel(p, envs, data, minutes) {
  var unit = measure(p.metric)[2];
  var box = Array.prototype.filter.call($('vwPanels').querySelectorAll('[data-pid]'), function (s) { return s.dataset.pid === p.id; })[0];
  if (!box) return;
  box.querySelectorAll('[data-vlast]').forEach(function (b) {
    var e = b.dataset.vlast.slice(p.id.length + 1);
    if (envs.indexOf(e) >= 0) b.textContent = lastText(data[e], unit);
  });
  box.querySelectorAll('svg[data-vchart]').forEach(function (svg) {
    var only = svg.dataset.venv;
    var series = envs.map(function (e, k) { return { env: e, color: VCOLORS[k % VCOLORS.length], pts: data[e] || [] }; })
      .filter(function (s) { return !only || s.env === only; });
    drawMulti(svg, series, minutes, unit);
  });
}
/** Several lines on one time axis that ends now; a shared value axis from 0. */
function drawMulti(svg, series, minutes, unit) {
  var W = svg.clientWidth || 400, H = svg.clientHeight || 180;
  var padL = 48, padB = 22, padT = 8, padR = 12;
  var now = Date.now(), x0 = now - minutes * 60000;
  svg.setAttribute('viewBox', '0 0 ' + W + ' ' + H);
  var all = [];
  series.forEach(function (s) { s.pts.forEach(function (p) { if (p[0] >= x0) all.push(p[1]); }); });
  if (!all.length) { svg.innerHTML = '<text x="' + W / 2 + '" y="' + H / 2 + '" text-anchor="middle" style="fill:var(--label)" font-size="11">no data in this window</text>'; svg._series = null; return; }
  var yMax = Math.max.apply(null, all) * 1.15 || 1;
  var X = function (t) { return padL + (t - x0) / (now - x0) * (W - padL - padR); };
  var Y = function (val) { return H - padB - val / yMax * (H - padB - padT); };
  var g = '';
  for (var k = 0; k <= 3; k++) {
    var val = yMax * k / 3, y = Y(val);
    g += '<line x1="' + padL + '" x2="' + (W - padR) + '" y1="' + y.toFixed(1) + '" y2="' + y.toFixed(1) + '" stroke="#EEEEF2"/>' +
      '<text x="' + (padL - 6) + '" y="' + (y + 4).toFixed(1) + '" text-anchor="end" font-size="10" style="fill:var(--label)">' + (val >= 100 ? Math.round(val) : Math.round(val * 10) / 10) + '</text>';
  }
  var ticks = W < 360 ? 3 : 5;
  for (var m = 0; m <= ticks; m++) {
    var tt = x0 + (now - x0) * m / ticks, dt = new Date(tt);
    var lab = minutes > 1440 ? dt.toLocaleDateString() : dt.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    g += '<text x="' + X(tt).toFixed(1) + '" y="' + (H - 6) + '" text-anchor="' + (m === 0 ? 'start' : m === ticks ? 'end' : 'middle') + '" font-size="10" style="fill:var(--label)">' + lab + '</text>';
  }
  series.forEach(function (s) {
    var pts = s.pts.filter(function (p) { return p[0] >= x0; });
    if (!pts.length) return;
    var d = pts.map(function (p, i) { return (i ? 'L' : 'M') + X(p[0]).toFixed(1) + ' ' + Y(p[1]).toFixed(1); }).join(' ');
    var last = pts[pts.length - 1];
    g += '<path d="' + d + '" fill="none" stroke="' + s.color + '" stroke-width="1.8" stroke-linejoin="round"/>' +
      '<circle cx="' + X(last[0]).toFixed(1) + '" cy="' + Y(last[1]).toFixed(1) + '" r="3" fill="' + s.color + '"/>';
  });
  svg.innerHTML = g;
  svg._series = series; svg._X = X; svg._unit = unit; svg._x0 = x0;
}
// the value of every line at the time under the pointer
function vtip(e) {
  var svg = e.target.closest && e.target.closest('svg.vchart');
  var tip = $('tip');
  if (!svg || !svg._series) { tip.classList.add('hidden'); return; }
  var r = svg.getBoundingClientRect(), x = (e.clientX - r.left) * (svg.viewBox.baseVal.width / r.width);
  var rows = [], when = null;
  svg._series.forEach(function (s) {
    var best = null;
    s.pts.forEach(function (p) { if (p[0] >= svg._x0 && (!best || Math.abs(svg._X(p[0]) - x) < Math.abs(svg._X(best[0]) - x))) best = p; });
    if (best) { rows.push(nm(s.env) + ': ' + (Math.round(best[1] * 10) / 10) + svg._unit); when = when || best[0]; }
  });
  if (!rows.length) { tip.classList.add('hidden'); return; }
  tip.classList.remove('hidden');
  tip.textContent = new Date(when).toLocaleString() + '  ·  ' + rows.join('  ·  ');
  tip.style.left = Math.min(e.clientX + 12, window.innerWidth - 260) + 'px';
  tip.style.top = (e.clientY - 30) + 'px';
}

// ------------------------------------------------------------------ changing the views
function newView() {
  var v = { id: vid(), name: 'View ' + (V.views.length + 1), range: 60, panels: [] };
  V.views.push(v); V.current = v.id;
  saveViews(); renderViews();
  $('vwName').focus(); $('vwName').select();
}
function addChart() {
  var v = current();
  if (!v) return;
  var envs = Array.prototype.map.call($('vwEnvs').querySelectorAll('input:checked'), function (c) { return c.value; });
  if (!envs.length) { toast('Choose at least one environment', true); return; }
  if (envs.length > MAX_ENVS) { toast('Choose at most ' + MAX_ENVS + ' environments', true); return; }
  if (v.panels.length >= MAX_PANELS) { toast('A view holds up to ' + MAX_PANELS + ' charts: start another view', true); return; }
  var mode = (document.querySelector('input[name="vwMode"]:checked') || {}).value === 'split' ? 'split' : 'lines';
  v.panels.push({ id: vid(), metric: $('vwMetric').value, envs: envs, mode: mode, w: mode === 'split' && envs.length > 2 ? 2 : 1 });
  saveViews(); renderPanels();
  toast('Chart added');
}
function panelOf(el) {
  var v = current(), sec = el.closest('[data-pid]');
  if (!v || !sec) return null;
  for (var i = 0; i < v.panels.length; i++) if (v.panels[i].id === sec.dataset.pid) return { v: v, i: i, p: v.panels[i] };
  return null;
}
function fullScreen() {
  var el = $('view-views');
  var go = el.requestFullscreen || el.webkitRequestFullscreen;
  if (go) { var r = go.call(el); if (r && r.catch) r.catch(function () { toast('Full screen is not allowed here', true); }); }
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('vwNew').onclick = newView;
  $('vwSel').onchange = function () { V.current = $('vwSel').value; saveViews(); renderViews(); };
  $('vwName').onchange = function () {
    var v = current(), name = $('vwName').value.trim();
    if (!v) return;
    if (!name) { $('vwName').value = v.name; toast('A view needs a name', true); return; }
    v.name = name.slice(0, 80); saveViews(); renderViews();
  };
  $('vwDelete').onclick = function () {
    var v = current();
    if (!v || !confirm('Delete the view "' + v.name + '"? Its charts are removed; the data itself stays.')) return;
    V.views = V.views.filter(function (x) { return x !== v; });
    V.current = V.views.length ? V.views[0].id : null;
    saveViews(); renderViews();
  };
  $('vwFull').onclick = fullScreen;
  $('vwAdd').onclick = addChart;
  $('vwRanges').addEventListener('click', function (e) {
    var b = e.target.closest('[data-vr]'), v = current();
    if (!b || !v) return;
    v.range = Number(b.dataset.vr); saveViews(); renderViews();
  });
  $('vwPanels').addEventListener('click', function (e) {
    if (e.target.closest('[data-vwnew]')) { newView(); return; }
    var b = e.target.closest('button');
    var x = b && panelOf(b);
    if (!x) return;
    if (b.hasAttribute('data-vdel')) { x.v.panels.splice(x.i, 1); }
    else if (b.hasAttribute('data-vwide')) { x.p.w = x.p.w === 2 ? 1 : 2; }
    else if (b.dataset.vmove) {
      var j = x.i + Number(b.dataset.vmove);
      if (j < 0 || j >= x.v.panels.length) return;
      x.v.panels.splice(j, 0, x.v.panels.splice(x.i, 1)[0]);
    } else return;
    saveViews(); renderPanels();
  });
  $('vwPanels').addEventListener('mousemove', vtip);
  $('vwPanels').addEventListener('mouseleave', function () { $('tip').classList.add('hidden'); });
  window.addEventListener('resize', function () { clearTimeout(loadPanels.h); loadPanels.h = setTimeout(function () { if (state.tab === 'views') loadPanels(); }, 200); });
  document.addEventListener('fullscreenchange', function () { if (state.tab === 'views') setTimeout(loadPanels, 100); });
}
