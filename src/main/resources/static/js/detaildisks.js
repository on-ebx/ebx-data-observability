/* The Disks tile of an environment's Overview: one card per folder (the EBX repository and log folders may be on
 * different file systems), each with a small 3D pie of the share used, in a colour that changes with it,
 * the use and free space large, then filling, read and write times. */
import { chip, dur, esc, gb, pct } from './core.js';
import { pie3d, shareHue } from './uikit.js';
import { fact } from './detail.js';

var DISK_NAMES = { repository: 'EBX repository folder', logs: 'EBX log folder' };
/** A disk time: 0.42 ms, 3.1 ms, 45 ms. */
function diskMs(v) { return v === null || v === undefined ? null : (v < 1 ? v.toFixed(2) : v < 10 ? v.toFixed(1) : String(Math.round(v))) + ' ms'; }
function filling(d) {
  var r = d.fillMbPerHour;
  if (r === null || r === undefined) return 'measured after 30 minutes';
  if (Math.abs(r) < 1) return 'stable';
  if (r < 0) return 'not filling';
  return '+' + gb(r * 24) + ' a day' + (d.freeMb ? ' · full in about ' + dur(Math.round(d.freeMb / r * 3600)).replace(' ', '\u00a0') : '');
}
/** EBX 6 keeps its search indexes in indexes* folders of the repository: their size, and their share of the disk. */
function indexesText(ix, d) {
  var t = (ix.approximate ? 'at least ' : '') + gb(ix.sizeMb);
  if (d.totalMb) t += ' · ' + pct(100 * ix.sizeMb / d.totalMb) + ' of the disk';
  return t;
}
function diskCard(d, ix) {
  var name = '<b class="dkname">' + esc(DISK_NAMES[d.kind] || d.kind) + '</b>';
  if (d.status !== 'OK') return '<div class="dkcard">' + pie3d(0) + '<div class="dktext">' + name + ' ' + chip('ERROR') + '<div class="hint tcrit">' + esc(d.error || '') + '</div></div></div>';
  var write = d.writeTest ? (d.writeMs === null || d.writeMs === undefined ? 'failed' : diskMs(d.writeMs)) : 'off';
  return '<div class="dkcard">' + pie3d(d.usedPercent) + '<div class="dktext">' + name +
    '<div class="dkuse"><span class="dkpct" style="color:hsl(' + shareHue(d.usedPercent) + ',65%,36%)">' + pct(d.usedPercent) + '</span> <span>used</span></div>' +
    '<div class="hint">' + esc(gb(d.freeMb) + ' free of ' + gb(d.totalMb)) + '</div></div>' +
    '<div class="facts dkfacts">' + fact('chart', 'Filling', filling(d)) + fact('file', 'Read time', diskMs(d.readMs)) + fact('zap', 'Write time', write) +
    (ix && d.kind === 'repository' ? fact('layers', 'Indexes', indexesText(ix, d)) : '') + '</div>' +
    (d.error ? '<div class="hint twarn dkwide">' + esc(d.error) + '</div>' : '') +
    (d.slowInARow > 0 ? '<div class="hint twarn dkwide"><span>Slow</span> <span translate="no">' + esc(d.slowInARow) + '</span> <span>checks in a row</span></div>' : '') + '</div>';
}
/** The cards; ix: the EBX 6 index folders of the repository (null for other versions or before the first measure). */
export function disksBody(disks, ix) {
  var off = disks.some(function (d) { return d.status === 'OK' && !d.writeTest; });
  return '<div class="dkgrid">' + disks.map(function (d) { return diskCard(d, ix); }).join('') + '</div>' +
    (off ? '<div class="hint" style="margin-top:8px"><span>The disk test is off for this environment (Configuration, Environments, Edit).</span></div>' : '');
}
