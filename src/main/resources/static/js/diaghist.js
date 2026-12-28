/* The Class histogram tile of the Diagnostics tab: the classes that fill the memory most, and what grew by 1 MB or
 * more since the previous histogram of the same environment, the quickest sign of a leak. Shown once a histogram is
 * taken, hidden like any tile; the full list is the downloaded file. */
import { ago, esc, num, time } from './core.js';
import { hbars } from './minicharts.js';
import { size } from './server.js';
import { nTile } from './uikit.js';

var JVM_ARRAYS = { B: 'byte', C: 'char', I: 'int', J: 'long', S: 'short', Z: 'boolean', F: 'float', D: 'double' };
/**
 * A class as people read it: the simple name (HashMap$Node, byte[], Object[]); the full name with its package stays
 * in the tool tip. The JVM writes arrays as [B or [Ljava.util.HashMap$Node; .
 */
function histName(cls) {
  var dims = 0, n = cls;
  while (n.charAt(0) === '[') { dims++; n = n.slice(1); }
  if (dims) n = n.charAt(0) === 'L' ? n.slice(1).replace(/;$/, '') : (JVM_ARRAYS[n] || n);
  var dot = n.lastIndexOf('.');
  return n.slice(dot + 1) + new Array(dims + 1).join('[]');
}
function histBars(rows, value, color, text) {
  return hbars(rows.map(function (x) {
    return { label: histName(x.cls), note: x.cls, value: value(x), color: color, text: text(x) };
  }));
}
/** The tile, from the last histogram job (null when none is ready). */
export function histTile(j) {
  var r = j.result, top = r.top || [], grew = r.growth || [];
  var largest = histBars(top, function (x) { return x.bytes; }, 'var(--nb-violet)', function (x) { return esc(size(x.bytes)); });
  var growth = !r.previousAt ? '<div class="hint">Take another histogram later to see which classes grew.</div>'
    : grew.length ? histBars(grew, function (x) { return x.delta; }, 'var(--nb-rose)', function (x) { return '+' + esc(size(x.delta)); })
      : '<div class="allgood"><span>No class grew by 1 MB or more since the previous histogram.</span></div>';
  var when = '<span class="muted dxsub"><span title="' + esc(time(j.endedAt)) + '">' + esc(ago(j.endedAt)) + '</span> · <span translate="no">' +
    esc(size(r.totalBytes) + ', ' + num(r.classes)) + '</span> <span>classes</span></span>';
  return nTile('dxhist', 12, 'layers', 'violet', 'Class histogram', '',
    '<div class="dxhcols"><div><div class="dxsub2">Largest classes</div>' + largest + '</div>' +
    '<div><div class="dxsub2"><span>Grew since</span>' + (r.previousAt ? ' <span title="' + esc(time(r.previousAt)) + '">' + esc(ago(r.previousAt)) + '</span>' : '') +
    '</div>' + growth + '</div></div>', when);
}
