/* Two parts of a data source's block in the Database connections tile: the daily peak of the last 7 days as a small
 * column chart (the value above each day, the day under it, the pool limit as a dashed line across the columns), and
 * the sessions per client machine, folded under one line that says how many machines. */
import { esc, num } from './core.js';
import { tipAttr } from './tips.js';

var DAY = 86400000;
function dayName(back) {
  return new Date(Date.now() - back * DAY).toLocaleDateString(document.documentElement.lang || undefined, { weekday: 'short' });
}
function dayFull(back) {
  return new Date(Date.now() - back * DAY).toLocaleDateString(document.documentElement.lang || undefined, { weekday: 'long', day: 'numeric', month: 'short' });
}
/** days: the peak of each day, oldest first, today last (null = no figure); limit: the pool's maximum, or null. */
export function peaksHtml(days, limit) {
  var vals = days.map(function (v) { return v === null || v === undefined ? null : Math.round(v); });
  var high = Math.max.apply(null, vals.map(function (v) { return v || 0; }).concat([0]));
  var top = Math.max(high, 1, limit ? limit * 1.1 : 0); // room above the limit line, so it shows
  var mark = limit ? '<u style="bottom:' + (100 * limit / top).toFixed(1) + '%"></u>' : '';
  var cols = vals.map(function (v, i) {
    var back = vals.length - 1 - i, today = back === 0;
    var h = v === null ? 0 : Math.max(v > 0 ? 6 : 2, 100 * v / top);
    return '<div class="pcol' + (today ? ' today' : '') + (v !== null && v === high && high > 0 ? ' high' : '') + '" title="' + esc(dayFull(back) + ': ' + (v === null ? '-' : v)) + '">' +
      '<b translate="no">' + (v === null ? '-' : esc(num(v))) + '</b><span class="pbar' + (v === null ? ' none' : '') + '"><i style="height:' + h.toFixed(0) + '%"></i>' + mark + '</span>' +
      (today ? '<small>Today</small>' : '<small translate="no">' + esc(dayName(back)) + '</small>') + '</div>';
  }).join('');
  return '<div class="peaks2"><div class="phead"><span class="k"' + tipAttr('Daily peak (7 days)') + '>Daily peak (7 days)</span>' +
    '<span class="pkv"><span>Highest</span> <b translate="no">' + esc(num(high)) + '</b>' +
    (limit ? ' <span class="muted">·</span> <span>Pool limit</span> <b translate="no">' + esc(num(limit)) + '</b>' : '') + '</span></div>' +
    '<div class="pchart">' + cols + '</div></div>';
}
/** Sessions per client machine (only sent when there are several): one line, the list on demand. */
export function hostsHtml(byHost) {
  var hosts = Object.keys(byHost || {}).sort(function (a, b) { return byHost[b] - byHost[a] || (a < b ? -1 : 1); });
  if (hosts.length < 2) return '';
  var rows = hosts.map(function (h) {
    return '<div class="hrow"><span translate="no">' + esc(h) + '</span><b translate="no">' + esc(num(byHost[h])) + '</b></div>';
  }).join('');
  return '<details class="hostfold"><summary><span>Sessions per machine:</span> <b translate="no">' + esc(num(hosts.length)) + '</b> <span>machines</span></summary>' +
    '<div class="hlist">' + rows + '</div></details>';
}
