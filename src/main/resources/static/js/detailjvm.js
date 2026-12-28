/* The JVM details tile of an environment's Overview (Full edition): what only matters when tuning Java, folded under one
 * summary line (heap, non-heap, time spent collecting, classes, threads). Open, it shows the memory pools (the three
 * code caches as one) and the garbage collectors side by side. The real memory pressure stays in the Memory tile. */
import { esc, gb, level, num, pct } from './core.js';
import { hbars } from './minicharts.js';
import { gcTip, tipAttr } from './tips.js';

var jvmOpen = false; // kept while the page lives, so a refresh never folds it back
var POOL_ORDER = ['eden', 'survivor', 'old', 'tenured', 'metaspace', 'compressed class', 'code'];
function poolRank(name) {
  var n = name.toLowerCase();
  for (var i = 0; i < POOL_ORDER.length; i++) { if (n.indexOf(POOL_ORDER[i]) >= 0) return i; }
  return POOL_ORDER.length;
}
function poolLabel(name) {
  var n = String(name || ''), l = n.toLowerCase();
  if (l.indexOf('eden') >= 0) return 'Eden (new objects)';
  if (l.indexOf('survivor') >= 0) return 'Survivor';
  if (l.indexOf('old') >= 0 || l.indexOf('tenured') >= 0) return 'Old generation';
  if (l.indexOf('codeheap') >= 0 || l.indexOf('code cache') >= 0) return 'Code cache';
  if (l.indexOf('compressed class') >= 0) return 'Class space';
  return n.replace(/^(G1|PS|ZGC|Shenandoah) /, '');
}
/** The pools by name as people read them: the code caches (three on recent Java) added up into one. */
function poolRows(pools) {
  var by = {};
  pools.forEach(function (m) {
    var label = poolLabel(m.name), r = by[label];
    if (!r) { by[label] = { label: label, name: m.name, type: m.type, usedMb: m.usedMb || 0, maxMb: m.maxMb || 0, open: !m.maxMb }; return; }
    r.usedMb += m.usedMb || 0; r.maxMb += m.maxMb || 0; r.open = r.open || !m.maxMb; r.name += ', ' + m.name;
  });
  return Object.keys(by).map(function (k) {
    var r = by[k];
    r.percent = !r.open && r.maxMb ? 100 * r.usedMb / r.maxMb : null;
    return r;
  }).sort(function (a, b) { return poolRank(a.label) - poolRank(b.label); });
}
function poolsHtml(pools) {
  if (!pools.length) return '<div class="muted">not available</div>';
  return poolRows(pools).map(function (m) {
    var bar = m.percent !== null ? '<span class="meter ' + level(m.percent) + '"><i style="width:' + Math.min(100, Math.max(1, m.percent)) + '%"></i></span>' : '<span class="nolimit">no limit</span>';
    return '<div class="mrow"><span class="mname"' + tipAttr(m.label, m.label === m.name ? null : m.name) + '>' + esc(m.label) + '</span>' + bar +
      '<span class="mpct">' + (m.percent !== null ? pct(m.percent) : '') + '</span><span class="mval">' + gb(m.usedMb) + (m.maxMb && !m.open ? '<small>of ' + gb(m.maxMb) + '</small>' : '') + '</span></div>';
  }).join('');
}
function used(pools, type) {
  return pools.filter(function (m) { return (m.type || '').toUpperCase().replace('-', '_') === type; }).reduce(function (t, m) { return t + (m.usedMb || 0); }, 0);
}
/** The folded tile: one line of figures, and the pools and collectors when opened. */
export function jvmBody(d) {
  var pools = d.pools || [], gcs = d.collectors || [];
  var gcMs = gcs.reduce(function (t, g) { return t + (g.timeMs || 0); }, 0);
  var line = '<span><span>Heap</span> <b>' + gb(used(pools, 'HEAP')) + '</b></span><span><span>Non-heap</span> <b>' + gb(used(pools, 'NON_HEAP')) + '</b></span>' +
    '<span><span>Collecting since start</span> <b translate="no">' + num(Math.round(gcMs / 1000)) + ' s</b></span>' +
    '<span><span>Classes loaded</span> <b>' + num(d.classesLoaded) + '</b></span>' +
    '<span><span>Peak / daemon threads</span> <b>' + esc((d.peakThreads || '-') + ' / ' + (d.daemonThreads || '-')) + '</b></span>' +
    (d.openFiles !== null && d.openFiles !== undefined ? '<span><span>Open files</span> <b>' + num(d.openFiles) + (d.maxFiles ? ' / ' + num(d.maxFiles) : '') + '</b></span>' : '') +
    '<span><span>Active web sessions</span> <b>' + num(d.activeSessions) + '</b></span>';
  var gcHtml = gcs.length ? hbars(gcs.map(function (g) {
    return { label: g.name.replace(/^G1 /, ''), value: g.timeMs || 0, color: 'var(--nb-cyan)', tip: gcTip(g.name), note: g.name, text: num(g.timeMs) + ' ms <span class="muted">· ' + num(g.count) + ' runs</span>' };
  })) : '<div class="muted">not available</div>';
  return '<div class="jvmline">' + line + '</div><details class="jvmfold"' + (jvmOpen ? ' open' : '') + '><summary>Memory pools and garbage collectors</summary>' +
    '<div class="jvmcols"><div><div class="dxsub2">Memory pools</div>' + poolsHtml(pools) + '</div>' +
    '<div><div class="dxsub2">Time spent collecting</div>' + gcHtml + '</div></div></details>';
}
/** Remembers whether the fold is open (plain assignment: wiring again never doubles it). */
export function wireJvm(box) {
  box.querySelectorAll('details.jvmfold').forEach(function (x) { x.ontoggle = function () { jvmOpen = x.open; }; });
}
