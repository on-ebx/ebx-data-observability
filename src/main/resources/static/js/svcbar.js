/* The status bar of this monitoring service, at the bottom right of every screen, for administrators and operators
 * (never viewers: the server refuses them too). One line: Java heap, history database, disk of the data folder, other
 * Java memory, threads, running time and version; the exact figures in each tool tip. The box icon downloads the
 * service's own log files as a zip (for the roles allowed to download logs); the first button folds the bar to one icon (remembered). Read every 15 s while the
 * page is shown (the server keeps the figures 5 s), nothing while the page is hidden. */
import { $, api, dur, esc, gb, ic, level, store, toast } from './core.js';

var EVERY = 15000, FOLD_KEY = 'obs.svcbarFolded';
var bar = { on: false, timer: null, gen: 0 };
var PERIODS = [[1, 'Last 24 hours'], [7, 'Last 7 days'], [30, 'Last 30 days'], [0, 'All']];

function url(path) { return 'api/v1/service/' + path; }

/** One figure: an icon, a short value, and the whole sentence as its tool tip. */
function item(icon, value, tip, cls) {
  return '<span class="svcit' + (cls ? ' ' + cls : '') + '" title="' + esc(tip) + '" tabindex="0">' + ic(icon, 'sm') + '<b translate="no">' + esc(value) + '</b></span>';
}

function share(used, max) { return used !== null && used !== undefined && max ? 100 * used / max : null; }
function pctText(p) { return p === null ? '-' : Math.round(p) + '%'; }

function draw(st) {
  var heap = share(st.heapUsedMb, st.heapMaxMb), db = share(st.storeUsedMb, st.storeLimitMb);
  var disk = st.diskTotalMb ? share(st.diskTotalMb - st.diskFreeMb, st.diskTotalMb) : null;
  $('svcItems').innerHTML =
    item('mem', pctText(heap), 'Java heap: ' + gb(st.heapUsedMb) + ' / ' + gb(st.heapMaxMb), level(heap)) +
    (st.storeUsedMb !== null && st.storeUsedMb !== undefined
      ? item('db', pctText(db), 'History database, in memory and on disk: ' + gb(st.storeUsedMb) + (st.storeLimitMb ? ' / ' + gb(st.storeLimitMb) : '') +
        (st.storeFileMb ? ' · ' + gb(st.storeFileMb) : ''), level(db)) : '') +
    (disk !== null ? item('folder', pctText(disk), 'Disk of the data folder, free: ' + gb(st.diskFreeMb) + ' / ' + gb(st.diskTotalMb), level(disk, 85, 95)) : '') +
    item('layers', gb(st.nonHeapUsedMb), 'Other Java memory, no limit: ' + gb(st.nonHeapUsedMb), 'opt') +
    item('flow', String(st.threads), 'Threads: ' + st.threads, 'opt') +
    item('clock', dur(st.uptimeSeconds), 'Running for: ' + dur(st.uptimeSeconds), 'opt') +
    (st.version ? item('info', 'v' + st.version, 'Version and process: ' + st.version + ' · PID ' + st.pid, 'opt') : '');
  // folded: a coloured dot on the icon when a figure needs a look
  var worst = [heap, db].concat(disk === null ? [] : [disk]).map(function (p) { return level(p); });
  $('svcBar').dataset.level = worst.indexOf('crit') >= 0 ? 'crit' : worst.indexOf('warn') >= 0 ? 'warn' : '';
}

function load() {
  clearTimeout(bar.timer);
  // a newer load (the tab shown again during a request) ends this one: never two loops
  var gen = ++bar.gen;
  if (!bar.on) return;
  if (document.hidden) return;
  api('GET', url('status')).then(function (st) { if (gen === bar.gen) draw(st); }).catch(function () { })
    .then(function () { if (gen === bar.gen) bar.timer = setTimeout(load, EVERY); });
}

function fold(folded) {
  $('svcBar').classList.toggle('folded', folded);
  $('svcFold').setAttribute('aria-expanded', String(!folded));
  if (folded) $('svcMenu').classList.add('hidden');
}

/** The service logs of a period: their count first (none: say so), then a plain link streams the zip to disk. */
function download(days) {
  $('svcMenu').classList.add('hidden');
  api('GET', url('logs/info?days=' + days)).then(function (i) {
    if (!i.files) { toast('No log file in this period.', true); return; }
    var a = document.createElement('a');
    a.href = url('logs?days=' + days); a.download = '';
    document.body.appendChild(a); a.click(); a.remove();
  }).catch(function (e) { toast(e.message, true); });
}

/** Shows the bar to administrators and operators once the person is known (main.js). */
export function startServiceBar(me) {
  bar.on = !!(me && (me.admin || me.operator));
  $('svcBar').classList.toggle('hidden', !bar.on);
  document.body.classList.toggle('has-svcbar', bar.on);
  // the service logs only for the roles allowed to download logs (Users and permissions)
  var logsAllowed = !!(me && me.areas && me.areas['log-download'] === 'rw');
  $('svcLogs').classList.toggle('hidden', !logsAllowed);
  document.body.classList.toggle('svc-nologs', !logsAllowed);
  if (bar.on) { fold(store(FOLD_KEY) === 'yes'); load(); }
}

/** The bar's frame and wiring, once at start; hidden until startServiceBar. */
export function init() {
  var el = document.createElement('div');
  el.id = 'svcBar'; el.className = 'svcbar hidden'; el.setAttribute('role', 'status'); el.setAttribute('aria-label', 'This service');
  el.innerHTML = '<button type="button" class="svcbtn" id="svcFold" title="EBX Observability (this service): fold or unfold" aria-expanded="true">' +
    ic('cpu', 'sm') + '<span class="svclbl">Service</span></button><span class="svcitems" id="svcItems"></span>' +
    '<button type="button" class="svcbtn" id="svcLogs" title="Download the service logs" aria-label="Download the service logs" aria-haspopup="true">' + ic('box', 'sm') + '</button>';
  var menu = document.createElement('div');
  menu.id = 'svcMenu'; menu.className = 'svcmenu hidden'; menu.setAttribute('role', 'menu');
  menu.innerHTML = '<div class="svcmenuhead">' + ic('box', 'sm') + '<span>Service logs</span></div>' +
    PERIODS.map(function (p) { return '<button type="button" class="svcbtn" role="menuitem" data-days="' + p[0] + '">' + p[1] + '</button>'; }).join('');
  document.body.appendChild(el);
  document.body.appendChild(menu);
  $('svcFold').onclick = function () { var f = !el.classList.contains('folded'); fold(f); store(FOLD_KEY, f ? 'yes' : 'no'); };
  $('svcLogs').onclick = function (e) { e.stopPropagation(); menu.classList.toggle('hidden'); };
  menu.onclick = function (e) { var b = e.target.closest('button[data-days]'); if (b) download(Number(b.dataset.days)); };
  document.addEventListener('click', function (e) { if (!menu.contains(e.target)) menu.classList.add('hidden'); });
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape') menu.classList.add('hidden'); });
  document.addEventListener('visibilitychange', function () { if (!document.hidden) load(); });
}
