/* The Control tab, EBX logs: how a line looks and how to find lines. Level (all, warnings and errors, errors only) and
 * quick search keep only the lines that pass both, with the matches marked; the arrows (or Enter, Shift+Enter) go from
 * one match to the next; "Search the whole file" asks the service for the older lines of the current files; Local time
 * shows the times that say their zone in this browser's time zone; Go to a time scrolls to the first line at or after
 * it. */
import { $, api, esc, ic, store, toast } from './core.js';

var LOCAL_KEY = 'obs.logLocalTime';
/** What is looked for: words (lower case), level, local time, the current match. */
export var find = { q: '', level: 'all', local: store(LOCAL_KEY) === 'yes', cur: -1 };
var MIN_LEVEL = { all: 0, warn: 1, error: 2 };

/** 2: an error, 1: a warning, 0: anything else. */
export function levelOf(l) { return /\b(ERROR|SEVERE|FATAL)\b|Exception\b/.test(l) ? 2 : /\b(WARN|WARNING)\b/.test(l) ? 1 : 0; }
/** Whether a line passes the level and the search. */
export function shown(l) { return levelOf(l) >= MIN_LEVEL[find.level] && (!find.q || l.toLowerCase().indexOf(find.q) >= 0); }
export function filtering() { return !!find.q || find.level !== 'all'; }

// ------------------------------------------------------------------ times at the start of a line
var ZONES = { UTC: 0, GMT: 0, EST: -300, EDT: -240, CST: -360, CDT: -300, MST: -420, MDT: -360, PST: -480, PDT: -420,
  CET: 60, CEST: 120, BST: 60, IST: 330 };
var MONTHS = { Jan: 0, Feb: 1, Mar: 2, Apr: 3, May: 4, Jun: 5, Jul: 6, Aug: 7, Sep: 8, Oct: 9, Nov: 10, Dec: 11 };
var ISO = /^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:[.,](\d{1,3}))?(Z|[+-]\d{2}:?\d{2}| [A-Z]{3,4}(?= ))?/;
var TOMCAT = /^(\d{2})-([A-Z][a-z]{2})-(\d{4}) (\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,3}))?/;

function zoneMinutes(z) {
  if (!z) return null;
  z = z.trim();
  if (z === 'Z') return 0;
  if (/^[+-]/.test(z)) return (z[0] === '-' ? -1 : 1) * (Number(z.slice(1, 3)) * 60 + Number(z.slice(-2)));
  return z in ZONES ? ZONES[z] : null;
}

/**
 * The time a line starts with (ISO, EBX kernel.log with its zone, Tomcat's 25-Dec-2026 12:12:32.966): ms, whether the
 * line says its zone (otherwise read as this browser's time), and the length of that text; null without a time.
 */
export function stampOf(l) {
  var m = ISO.exec(l), p, zone = null, len;
  if (m) {
    p = [+m[1], m[2] - 1, +m[3], +m[4], +m[5], +m[6], +(m[7] || '0').padEnd(3, '0')];
    zone = zoneMinutes(m[8]);
    len = m[0].length - (m[8] && zone === null ? m[8].length : 0);
  } else {
    m = TOMCAT.exec(l);
    if (!m || !(m[2] in MONTHS)) return null;
    p = [+m[3], MONTHS[m[2]], +m[1], +m[4], +m[5], +m[6], +(m[7] || '0').padEnd(3, '0')];
    len = m[0].length;
  }
  var ms = zone === null ? new Date(p[0], p[1], p[2], p[3], p[4], p[5], p[6]).getTime() : Date.UTC(p[0], p[1], p[2], p[3], p[4], p[5], p[6]) - zone * 60000;
  return { ms: ms, zoned: zone !== null, len: len };
}

function two(n) { return String(n).padStart(2, '0'); }
function localText(ms) {
  var d = new Date(ms);
  return d.getFullYear() + '-' + two(d.getMonth() + 1) + '-' + two(d.getDate()) + ' ' + two(d.getHours()) + ':' + two(d.getMinutes()) + ':' +
    two(d.getSeconds()) + '.' + String(d.getMilliseconds()).padStart(3, '0');
}

// ------------------------------------------------------------------ a line
export function marked(l, q) {
  if (!q) return esc(l);
  var low = l.toLowerCase(), out = '', i = 0, j;
  while ((j = low.indexOf(q, i)) >= 0) { out += esc(l.slice(i, j)) + '<mark>' + esc(l.slice(j, j + q.length)) + '</mark>'; i = j + q.length; }
  return out + esc(l.slice(i));
}

/** One line: coloured by level, hidden when it does not pass (one element per line is kept), matches marked. */
export function lineHtml(l, all) {
  var lv = levelOf(l), cls = lv === 2 ? 'terr' : lv === 1 ? 'tinfo' : '';
  if (!all && !shown(l)) cls += (cls ? ' ' : '') + 'hidden';
  var head = '', rest = l, st = find.local ? stampOf(l) : null;
  if (st && st.zoned) { head = '<span class="tstamp" title="' + esc(l.slice(0, st.len)) + '">' + localText(st.ms) + '</span>'; rest = l.slice(st.len); }
  return '<div' + (cls ? ' class="' + cls + '"' : '') + '>' + (l ? head + marked(rest, find.q) : '&#8203;') + '</div>';
}

// ------------------------------------------------------------------ going from match to match
/** The next (dir 1) or previous (-1) match shown, in both panes in turn; scrolled to the middle and outlined. */
export function stepMatch(dir) {
  var marks = Array.prototype.filter.call(document.querySelectorAll('#ctlLogSplit .logterm mark'), function (m) { return m.offsetParent !== null; });
  document.querySelectorAll('#ctlLogSplit mark.cur').forEach(function (m) { m.classList.remove('cur'); });
  if (!marks.length) { $('ctlLogPos').textContent = ''; return; }
  find.cur = find.cur < 0 || find.cur >= marks.length ? (dir > 0 ? 0 : marks.length - 1) : (find.cur + dir + marks.length) % marks.length;
  var m = marks[find.cur];
  m.classList.add('cur');
  m.scrollIntoView({ block: 'center' });
  $('ctlLogPos').textContent = (find.cur + 1) + ' / ' + marks.length;
}
export function resetStep() { find.cur = -1; $('ctlLogPos').textContent = ''; }

// ------------------------------------------------------------------ going to a time
/**
 * Scrolls each pane to its first line shown at or after hh:mm, on the day of its newest line (the day before when that
 * time is still to come). panes: [{box, lines}].
 */
export function goToTime(hhmm, panes) {
  if (!/^\d{2}:\d{2}$/.test(hhmm || '')) return;
  var found = false;
  panes.forEach(function (p) {
    var stamps = p.lines.map(function (l) { var s = stampOf(l); return s ? s.ms : null; });
    var newest = stamps.filter(function (s) { return s !== null; }).pop();
    if (newest === undefined) return;
    var day = new Date(newest), target = new Date(day.getFullYear(), day.getMonth(), day.getDate(), +hhmm.slice(0, 2), +hhmm.slice(3)).getTime();
    if (target > newest) target -= 86400000;
    for (var i = 0, last = null; i < p.lines.length; i++) {
      last = stamps[i] !== null ? stamps[i] : last;
      var row = p.box.children[i];
      if (last !== null && last >= target && row && !row.classList.contains('hidden')) { row.scrollIntoView({ block: 'start' }); found = true; return; }
    }
  });
  if (!found) toast('No line at or after that time in the lines shown.', true);
}

// ------------------------------------------------------------------ the older lines, searched by the service
/** Searches the whole current files of the panes (sources [{env, which, name}]) and shows what it found. */
export function searchFiles(sources) {
  var box = $('ctlLogFound');
  if (find.q.length < 2) { toast('Type at least 2 characters to search.', true); return; }
  box.classList.remove('hidden');
  box.innerHTML = '<div class="hint"><span>Searching the files...</span></div>';
  Promise.all(sources.map(function (s) {
    return api('GET', 'api/v1/control/logs/' + encodeURIComponent(s.env) + '/search?which=' + s.which + '&max=200&q=' + encodeURIComponent(find.q))
      .then(function (r) { return { s: s, r: r }; }, function (e) { return { s: s, err: e.message }; });
  })).then(function (all) {
    box.innerHTML = '<div class="logfoundhead">' + ic('search', 'sm') + '<b>Search the whole file</b><span class="nfill"></span>' +
      '<button type="button" class="secondary small" id="ctlLogFoundClose" title="Close" aria-label="Close">' + ic('x', 'sm') + '</button></div>' +
      all.map(function (x) {
        var head = '<div class="hint"><b translate="no">' + esc(x.s.name) + '</b> ';
        if (x.err || x.r.missing) return head + '<span translate="no">' + esc(x.err || x.r.missing) + '</span></div>';
        return head + (x.r.file === 'kernel.log' ? '' : '<span translate="no">' + esc(x.r.file) + '</span> · ') + '<b translate="no">' + x.r.total + '</b> <span>matching lines</span>' +
          (x.r.wholeFile ? '' : ' <span>(the last 32 MB of the file)</span>') + (x.r.total > x.r.lines.length ? ' <span>(the newest 200 shown)</span>' : '') + '</div>' +
          '<div class="term logterm foundterm" translate="no" tabindex="0">' + x.r.lines.map(function (l) { return lineHtml(l, true); }).join('') + '</div>';
      }).join('');
    $('ctlLogFoundClose').onclick = function () { box.classList.add('hidden'); box.innerHTML = ''; };
  });
}

/** Local time on or off (remembered). */
export function setLocal(on) {
  find.local = on;
  store(LOCAL_KEY, on ? 'yes' : 'no');
  $('ctlLogLocal').classList.toggle('on', on);
  $('ctlLogLocal').setAttribute('aria-pressed', String(on));
}
