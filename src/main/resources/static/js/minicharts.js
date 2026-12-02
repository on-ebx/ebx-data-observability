/* Small inline SVG charts (donut, bars, legend), no library. */
import { esc, num } from './core.js';
import { tipFor } from './tips.js';

// ------------------------------------------------------------------ small charts (inline SVG, no library)
export var COL = { OK: 'var(--ok)', WARNING: '#E3A008', CRITICAL: 'var(--crit)', UNKNOWN: 'var(--off)', DOWN: 'var(--crit)', STARTING: 'var(--info)' };
export function donut(segs, center, sub, size) {
  size = size || 116;
  var total = segs.reduce(function (t, x) { return t + (x[1] || 0); }, 0);
  var r = 42, c = 2 * Math.PI * r, off = 0;
  var arcs = total ? segs.filter(function (x) { return x[1] > 0; }).map(function (x) {
    var len = c * x[1] / total, gap = segs.filter(function (y) { return y[1] > 0; }).length > 1 ? 2 : 0;
    var a = '<circle cx="60" cy="60" r="' + r + '" fill="none" stroke="' + x[2] + '" stroke-width="14" stroke-dasharray="' + Math.max(0, len - gap).toFixed(2) + ' ' + (c - Math.max(0, len - gap)).toFixed(2) + '" stroke-dashoffset="' + (-off).toFixed(2) + '" transform="rotate(-90 60 60)"><title>' + esc(x[0]) + ': ' + x[1] + '</title></circle>';
    off += len;
    return a;
  }).join('') : '';
  return '<svg class="donut" viewBox="0 0 120 120" width="' + size + '" height="' + size + '" role="img" aria-label="' + esc(center + ' ' + sub) + '">' +
    '<circle cx="60" cy="60" r="' + r + '" fill="none" stroke="var(--off-bg)" stroke-width="14"/>' + arcs +
    '<text x="60" y="58" text-anchor="middle" class="dc">' + esc(center) + '</text><text x="60" y="76" text-anchor="middle" class="ds">' + esc(sub) + '</text></svg>';
}
export function legend(segs) {
  return '<div class="legend">' + segs.map(function (x) {
    return '<span class="li' + (x[1] ? '' : ' zero') + '"><i style="background:' + x[2] + '"></i><span>' + esc(x[0]) + '</span><b>' + num(x[1]) + '</b></span>';
  }).join('') + '</div>';
}
export function hbars(rows, max, marks) {
  max = max || Math.max.apply(null, rows.map(function (r) { return r.value || 0; }).concat([1]));
  return '<div class="hbars">' + rows.map(function (r) {
    var w = r.value === null || r.value === undefined ? 0 : Math.min(100, 100 * r.value / max);
    return '<div class="hb"><span class="hl"' + (r.tip || r.note ? tipFor(r.tip, r.note) : ' title="' + esc(r.label) + '"') + '>' + esc(r.label) + '</span><span class="ht">' +
      '<i style="width:' + (r.value ? Math.max(1.5, w) : 0) + '%;background:' + (r.color || 'var(--main)') + '"></i>' +
      (r.sub !== undefined && r.sub !== null ? '<em style="width:' + Math.min(100, Math.max(r.sub ? 1.5 : 0, 100 * r.sub / max)) + '%"></em>' : '') +
      (marks || []).map(function (m) { return '<u style="left:' + Math.min(100, 100 * m[0] / max) + '%" title="' + esc(m[1]) + '"></u>'; }).join('') +
      '</span><span class="hv">' + r.text + '</span></div>';
  }).join('') + '</div>';
}
export function stackbar(segs, unit) {
  var total = segs.reduce(function (t, x) { return t + (x[1] || 0); }, 0) || 1;
  return '<div class="stack">' + segs.filter(function (x) { return x[1] > 0; }).map(function (x) {
    return '<i style="width:' + (100 * x[1] / total).toFixed(2) + '%;background:' + x[2] + '" title="' + esc(x[0]) + ': ' + (unit ? unit(x[1]) : num(x[1])) + '"></i>';
  }).join('') + '</div>';
}
export function changeBar(rows, base) {
  if (rows === null || rows === undefined || !base) return '<span class="muted">-</span>';
  var ch = 100 * (rows - base) / base, w = Math.min(50, Math.abs(ch) / 2);
  var col = Math.abs(ch) >= 20 ? COL.WARNING : 'var(--ok)';
  return '<span class="chg" title="' + (ch >= 0 ? '+' : '') + ch.toFixed(1) + ' %"><span class="cbar"><i style="' + (ch >= 0 ? 'left:50%' : 'right:50%') + ';width:' + Math.max(ch ? 1 : 0, w) + '%;background:' + col + '"></i><u></u></span>' +
    '<b style="color:' + (Math.abs(ch) >= 20 ? 'var(--warn)' : 'var(--muted)') + '">' + (ch >= 0 ? '+' : '') + (Math.abs(ch) < 10 ? ch.toFixed(1) : Math.round(ch)) + ' %</b></span>';
}
