/* History charts: lazy loading, time axis, batched painting, the chart modal. */
import { $, RANGES, api, state } from './core.js';
import { drag } from './layout.js';
import { CHARTS, renderDetail } from './detail.js';

// Charts: on a refresh only the charts on screen ask the server for points; the others are marked and load when
// they are scrolled into view. The charts that need points ask in ONE request, and a chart is asked again only when
// a new point is due: a range has about 300 points, so 1 day gets one every 4.8 min and 1 month one every 2.4 h; in
// between the browser redraws what it has. Fewer requests, same picture.
function nearView(el) {
  var r = el.getBoundingClientRect();
  return r.width > 0 && r.bottom > -150 && r.top < window.innerHeight + 150;
}
export function loadCharts(id, all) {
  var want = [];
  CHARTS.forEach(function (c) {
    var svg = $('c-' + c[1]);
    if (!svg) return;
    if (all || nearView(svg)) { svg._stale = false; want.push(c); } else svg._stale = true;
  });
  loadSome(id, want);
}
/** How long the points of a range stay current: one point of about 300 (at least the 5 s of a refresh). */
function freshFor(minutes) {
  return Math.max(5000, minutes * 60000 / 300);
}
// ------------------------------------------------------------------ charts: time axis always ends at "now", so the line scrolls
// fit: the vertical axis spans the values seen (a record count of 120 000 that grows by 40 shows its growth) instead of
// starting at 0
function drawChart(svg, pts, minutes, unit, big, fit) {
  var W = svg._w || svg.clientWidth || 300, H = svg._h || svg.clientHeight || 76;
  svg._w = svg._h = 0;
  var padL = big ? 52 : 4, padB = big ? 26 : 4, padT = 6, padR = big ? 14 : 4;
  var now = Date.now(), x0 = now - minutes * 60000;
  var main = drawChart.main || getComputedStyle(document.documentElement).getPropertyValue('--main').trim() || '#7F17FF';
  svg.setAttribute('viewBox', '0 0 ' + W + ' ' + H);
  if (!pts || !pts.length) { svg.innerHTML = '<text x="' + W / 2 + '" y="' + H / 2 + '" text-anchor="middle" style="fill:var(--label)" font-size="11">no data in this window</text>'; return; }
  var ys = pts.map(function (p) { return p[1]; });
  var yMin = 0, yMax = Math.max.apply(null, ys) * 1.15 || 1;
  if (fit) {
    var lo = Math.min.apply(null, ys), hi = Math.max.apply(null, ys), pad = (hi - lo) * 0.15 || Math.max(1, Math.abs(hi) * 0.01);
    yMin = Math.max(0, lo - pad); yMax = hi + pad;
  }
  var X = function (t) { return padL + (t - x0) / (now - x0) * (W - padL - padR); };
  var Y = function (v) { return H - padB - (v - yMin) / (yMax - yMin) * (H - padB - padT); };
  var line = pts.filter(function (p) { return p[0] >= x0; }).map(function (p, i) { return (i ? 'L' : 'M') + X(p[0]).toFixed(1) + ' ' + Y(p[1]).toFixed(1); }).join(' ');
  var first = pts.filter(function (p) { return p[0] >= x0; })[0];
  var last = pts[pts.length - 1];
  var g = '';
  if (big) {
    for (var k = 0; k <= 4; k++) {
      var v = yMin + (yMax - yMin) * k / 4, y = Y(v);
      g += '<line x1="' + padL + '" x2="' + (W - padR) + '" y1="' + y + '" y2="' + y + '" style="stroke:var(--k-eeeef2)"/><text x="' + (padL - 6) + '" y="' + (y + 4) + '" text-anchor="end" font-size="11" style="fill:var(--label)">' + (v >= 100 ? Math.round(v) : v.toFixed(1)) + '</text>';
    }
    for (var m = 0; m <= 6; m++) {
      var tt = x0 + (now - x0) * m / 6, xx = X(tt), dt = new Date(tt);
      var lab = minutes > 1440 ? dt.toLocaleDateString() : dt.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
      g += '<text x="' + xx + '" y="' + (H - 6) + '" text-anchor="middle" font-size="11" style="fill:var(--label)">' + lab + '</text>';
    }
  }
  svg.innerHTML = g + (first ? '<path d="' + line + ' L' + X(last[0]).toFixed(1) + ' ' + (H - padB) + ' L' + X(first[0]).toFixed(1) + ' ' + (H - padB) + ' Z" fill="' + main + '" fill-opacity=".10"/>' : '') +
    '<path d="' + line + '" fill="none" stroke="' + main + '" stroke-width="' + (big ? 2 : 1.6) + '"/>' +
    '<circle cx="' + X(last[0]).toFixed(1) + '" cy="' + Y(last[1]).toFixed(1) + '" r="3" fill="' + main + '"/>';
  svg._pts = pts; svg._X = X; svg._Y = Y; svg._unit = unit;
}
// chart repaints are gathered and done in one animation frame: every size is read first, then every chart drawn,
// so the browser lays the page out once instead of once per chart
var paintQueue = {};
function paintChart(metric, pts, unit) {
  if (!$('c-' + metric)) return;
  var first = !Object.keys(paintQueue).length;
  paintQueue[metric] = [pts, unit];
  if (first) requestAnimationFrame(flushPaints);
}
function flushPaints() {
  var q = paintQueue; paintQueue = {};
  var jobs = Object.keys(q).map(function (metric) { return { metric: metric, svg: $('c-' + metric), pts: q[metric][0], unit: q[metric][1] }; })
    .filter(function (j) { return j.svg; });
  jobs.forEach(function (j) { j.svg._w = j.svg.clientWidth; j.svg._h = j.svg.clientHeight; });   // reads
  drawChart.main = getComputedStyle(document.documentElement).getPropertyValue('--main').trim();
  jobs.forEach(function (j) {                                                                     // writes
    drawChart(j.svg, j.pts, state.range, j.unit, false);
    if (j.pts && j.pts.length) { var v = $('v-' + j.metric), t = (Math.round(j.pts[j.pts.length - 1][1] * 10) / 10) + j.unit; if (v.textContent !== t) v.textContent = t; }
  });
  drawChart.main = null;
}
export function redrawCharts() {
  CHARTS.forEach(function (c) { var hit = state.cache[state.selected + '|' + c[1] + '|' + state.range]; if (hit) paintChart(c[1], hit.pts, c[2]); });
}
// paints what the browser has, then asks in one request for the charts whose points are no longer current
function loadSome(id, list) {
  var range = state.range, now = Date.now(), ask = [];
  list.forEach(function (c) {
    var hit = state.cache[id + '|' + c[1] + '|' + range];
    if (hit) paintChart(c[1], hit.pts, c[2]);
    if (!hit || now - hit.at >= freshFor(range) - 500) ask.push(c);
  });
  if (!ask.length) return;
  api('GET', 'api/v1/instances/' + encodeURIComponent(id) + '/charts?minutes=' + range + '&metrics=' + ask.map(function (c) { return c[1]; }).join(',')).then(function (all) {
    var at = Date.now();
    ask.forEach(function (c) {
      var pts = (all && all[c[1]]) || [];
      state.cache[id + '|' + c[1] + '|' + range] = { at: at, pts: pts };
      if (!drag && state.selected === id && state.range === range) paintChart(c[1], pts, c[2]);
    });
  }).catch(function () { });
}
/** The chart of one measure, enlarged; subject: one table of Business data health; fit: the axis spans the values seen. */
// ------------------------------------------------------------------ Business data health: the record count of each table over time
// One request for every table of the environment, asked again only when a new point is due (as the live trends).
function paintDataCharts(id, all) {
  requestAnimationFrame(function () {
    var svgs = Array.prototype.slice.call(document.querySelectorAll('svg[data-dsub]'));
    svgs.forEach(function (svg) { svg._w = svg.clientWidth; svg._h = svg.clientHeight; });   // reads, then writes
    svgs.forEach(function (svg) {
      var pts = (all && all[svg.dataset.dsub]) || [];
      drawChart(svg, pts, state.range, '', false, true);
      var v = $('dv-' + svg.dataset.dn);
      if (v && pts.length) { var t = Math.round(pts[pts.length - 1][1]).toLocaleString(); if (v.textContent !== t) v.textContent = t; }
    });
  });
}
export function loadDataCharts(id) {
  if (!document.querySelector('svg[data-dsub]')) return;
  var range = state.range, key = id + '|data|' + range, hit = state.cache[key];
  if (hit) paintDataCharts(id, hit.all);
  if (hit && Date.now() - hit.at < freshFor(range) - 500) return;
  api('GET', 'api/v1/instances/' + encodeURIComponent(id) + '/data-series?minutes=' + range).then(function (all) {
    state.cache[key] = { at: Date.now(), all: all || {} };
    if (!drag && state.selected === id && state.range === range) paintDataCharts(id, all);
  }).catch(function () { });
}
export function openModal(id, metric, title, unit, subject, fit) {
  var m = $('modal');
  m.classList.remove('hidden');
  $('mTitle').textContent = title + ' · ' + id;
  var draw = function (again) {
    // the refresh asks nothing while the tab is hidden or the chart closed
    if (again === true && (document.hidden || m.classList.contains('hidden'))) return;
    api('GET', 'api/v1/instances/' + encodeURIComponent(id) + '/series?minutes=' + state.range + '&metric=' + metric + (subject ? '&subject=' + encodeURIComponent(subject) : ''))
      .then(function (pts) { drawChart($('mChart'), pts, state.range, unit, true, fit); });
  };
  $('mRanges').innerHTML = RANGES.map(function (r) { return '<button data-r="' + r[0] + '" class="' + (state.range === r[0] ? 'on' : '') + '">' + r[1] + '</button>'; }).join('');
  document.querySelectorAll('#mRanges [data-r]').forEach(function (b) {
    b.onclick = function () { state.range = Number(b.dataset.r); document.querySelectorAll('#mRanges button').forEach(function (x) { x.classList.toggle('on', x === b); }); draw(); };
  });
  draw();
  clearInterval(state.modalTimer);
  state.modalTimer = setInterval(function () { draw(true); }, Math.max(3000, ((state.fleet && state.fleet.interval) || 5) * 1000));
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  window.addEventListener('scroll', function () {
    if (loadCharts.h || !state.selected) return;
    loadCharts.h = setTimeout(function () {
      loadCharts.h = null;
      loadSome(state.selected, CHARTS.filter(function (c) { var svg = $('c-' + c[1]); if (svg && svg._stale && nearView(svg)) { svg._stale = false; return true; } return false; }));
    }, 200);
  }, { passive: true });
  $('mClose').onclick = function () { $('modal').classList.add('hidden'); clearInterval(state.modalTimer); $('tip').classList.add('hidden'); if (state.selected) renderDetail(state.selected, false); };
  $('mChart').addEventListener('mousemove', function (e) {
    var svg = $('mChart'), pts = svg._pts;
    if (!pts || !pts.length) return;
    var r = svg.getBoundingClientRect(), x = (e.clientX - r.left) * (svg.viewBox.baseVal.width / r.width);
    var best = pts[0];
    pts.forEach(function (p) { if (Math.abs(svg._X(p[0]) - x) < Math.abs(svg._X(best[0]) - x)) best = p; });
    var tip = $('tip');
    tip.classList.remove('hidden');
    tip.textContent = new Date(best[0]).toLocaleString() + '  ·  ' + (Math.round(best[1] * 10) / 10) + svg._unit;
    tip.style.left = (e.clientX + 12) + 'px';
    tip.style.top = (e.clientY - 30) + 'px';
  });
  $('mChart').addEventListener('mouseleave', function () { $('tip').classList.add('hidden'); });
}
