/* Shared state and small helpers used everywhere: escaping, chips and icons, durations and sizes, toasts, the API call. */

export var state = { cache: {}, fleet: null, me: { admin: false }, selected: null, detailTab: 'overview', tab: 'overview', range: 5, cfg: null, editingId: null, timer: null,
  pick: { env: null, space: null, set: null, chosen: {} } };
export var $ = function (id) { return document.getElementById(id); };
/** The address of this service as the browser sees it, with its path (obs.server.context-path), without a trailing /. */
export function appBase() { return location.origin + location.pathname.replace(/\/[^\/]*$/, ''); }
export var RANGES = [[5, '5 min'], [60, '1 h'], [120, '2 h'], [300, '5 h'], [720, '12 h'], [1440, '1 day'], [10080, '7 days'], [43200, '1 month']];
// ------------------------------------------------------------------ helpers
export function esc(v) {
  if (v === null || v === undefined) return '';
  return String(v).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; });
}
/**
 * A link address for an href attribute, already escaped: http(s) addresses and same-site paths only. Anything else
 * (javascript:, data:, vbscript:...) becomes "#", so a settings value can never run script when a link is clicked.
 */
export function safeUrl(u) {
  var s = String(u === null || u === undefined ? '' : u).trim();
  if (/^https?:\/\//i.test(s) || (/^\/(?!\/)/.test(s)) || (/^[\w.-]+(\/|\?|$)/.test(s) && s.indexOf(':') < 0)) return esc(s);
  return '#';
}
// environment names: the label people chose (spaces and dots allowed); the id stays the internal key
var NAMES = {};
export function learnNames(list) { (list || []).forEach(function (x) { if (x && x.id) NAMES[x.id] = x.label || x.id; }); }
export function nm(id) { return NAMES[id] || id; }
export function envOpt(i) { return '<option value="' + esc(i.id) + '" translate="no">' + esc(i.label || i.id) + '</option>'; }
// each icon also gets the class i-<name>: app.css colours icons by what they stand for (memory, CPU, database...)
export function ic(name, cls) { return '<svg class="i i-' + name + (cls ? ' ' + cls : '') + '"><use href="#i-' + name + '"/></svg>'; }
/** The Hide button of a tile, chart or frame: layout.js takes it off the screen (Show all brings it back). */
export function hider(title) { return '<span class="hider" role="button" tabindex="0" data-hide data-hide-title="' + esc(title) + '" title="Hide" aria-label="Hide">' + ic('eyeoff', 'sm') + '</span>'; }
export function grip() { return '<span class="grip" role="button" tabindex="0" title="Drag to move (or focus and use the arrow keys)" aria-label="Move">' + ic('grip', 'sm') + '</span>'; }
export function chip(v, cls) { return '<span class="chip ' + esc(cls || v) + '">' + esc(v) + '</span>'; }
export function ago(ts) {
  if (!ts) return '-';
  var s = Math.round((Date.now() - new Date(ts).getTime()) / 1000);
  if (s < 60) return Math.max(s, 0) + ' s ago';
  if (s < 3600) return Math.round(s / 60) + ' min ago';
  if (s < 172800) return Math.round(s / 3600) + ' h ago';
  return Math.round(s / 86400) + ' days ago';
}
export function durSeconds(t) {
  var m = String(t || '').trim().match(/^(\d+)\s*(ms|s|m|h|d)?$/i);
  if (!m) return null;
  var n = Number(m[1]), u = (m[2] || 's').toLowerCase();
  return u === 'ms' ? n / 1000 : u === 's' ? n : u === 'm' ? n * 60 : u === 'h' ? n * 3600 : n * 86400;
}
/**
 * The EBX license from kernel.log (Snapshot.License) as a short coloured text: days left (or expired, no key, no end
 * date) and the end date. Each sentence in its own text node, the date untranslated.
 */
export function licenseHtml(l) {
  if (!l) return '';
  var cls = l.status === 'OK' ? 'OK' : l.status === 'WARNING' ? 'WARNING' : 'CRITICAL';
  var left = l.status === 'MISSING' ? 'No license key' : l.status === 'EXPIRED' ? 'Expired'
    : l.daysLeft === null || l.daysLeft === undefined ? 'No end date in the log'
    : l.daysLeft === 0 ? 'Expires today' : l.daysLeft === 1 ? '1 day left' : l.daysLeft + ' days left';
  return '<span class="lic ' + cls + '"><span>' + esc(left) + '</span></span>' + (l.expires ? ' <span class="muted" translate="no">' + esc(l.expires) + '</span>' : '');
}
/**
 * The EBX license as a large badge for the bar of an environment's details: a coloured circle (green, orange, red)
 * with the days left, and beside it only what the circle does not say: when it ends (the date, large), and the kind of license.
 */
export function licenseBadge(l) {
  if (!l) return '';
  var cls = l.status === 'OK' ? 'OK' : l.status === 'WARNING' ? 'WARNING' : 'CRITICAL';
  var n = l.daysLeft, known = n !== null && n !== undefined;
  var big = l.status === 'MISSING' ? ic('key') : l.status === 'EXPIRED' ? '<span class="licnum">!</span>'
    : known ? '<span class="licnum" translate="no">' + esc(n) + '</span><span class="licunit">' + (n === 1 ? 'day' : 'days') + '</span>' : ic('check');
  var end = l.expires ? new Date(l.expires + 'T12:00:00').toLocaleDateString(document.documentElement.lang || undefined, { day: 'numeric', month: 'short', year: 'numeric' }) : null;
  var label = l.status === 'MISSING' || !end ? 'License' : l.status === 'EXPIRED' ? 'License ended' : 'License ends';
  var main = l.status === 'MISSING' ? '<span>No license key</span>' : end ? '<span translate="no">' + esc(end) + '</span>' : '<span>No end date in the log</span>';
  var kind = l.text && l.status !== 'MISSING' ? '<div class="licsub" translate="no">' + esc(l.text) + '</div>' : '';
  return '<div class="licbadge ' + cls + '" role="status"><div class="licring">' + big + '</div><div class="licinfo">' +
    '<div class="liclabel">' + label + '</div><div class="licstate">' + main + '</div>' + kind + '</div></div>';
}
/**
 * A start-up time as people say it: 8.5 s, 45 s, 1 min 50 s, 3 min, 1 h 5 min. about: rounded to the largest unit
 * (45 s, 4 min, 1 h 5 min), for "usually ready in about ...".
 */
export function startupText(sec, about) {
  if (sec === null || sec === undefined) return null;
  if (sec < 10 && !about) return sec.toFixed(1) + ' s';
  var s = Math.round(sec);
  if (s < 60) return s + ' s';
  if (s < 3600) {
    if (about) return Math.round(s / 60) + ' min';
    return Math.floor(s / 60) + ' min' + (s % 60 ? ' ' + (s % 60) + ' s' : '');
  }
  var m = Math.round((s % 3600) / 60), h = Math.floor(s / 3600) + (m === 60 ? 1 : 0);
  m = m === 60 ? 0 : m;
  return h + ' h' + (m ? ' ' + m + ' min' : '');
}
export function dur(sec) {
  if (sec === null || sec === undefined) return '-';
  if (sec < 120) return sec + ' s';
  if (sec < 7200) return Math.round(sec / 60) + ' min';
  if (sec < 172800) return Math.round(sec / 3600) + ' h';
  return Math.round(sec / 86400) + ' d';
}
export function time(ts) { return ts ? new Date(ts).toLocaleString() : '-'; }
export function pct(v) { return v === null || v === undefined ? '-' : Math.round(v) + ' %'; }
export function gb(mb) { return mb === null || mb === undefined ? '-' : (mb >= 1024 ? (mb / 1024).toFixed(1) + ' GB' : Math.round(mb) + ' MB'); }
export function num(v) { return v === null || v === undefined ? '-' : Number(v).toLocaleString(); }
export function level(p, w, c) { return p === null || p === undefined ? '' : p >= (c || 95) ? 'crit' : p >= (w || 85) ? 'warn' : ''; }
export function meter(p, w, c) { return '<span class="meter ' + level(p, w, c) + '"><i style="width:' + Math.min(100, Math.max(0, p || 0)) + '%"></i></span>'; }
export function toast(msg, err) {
  var t = $('toast');
  t.textContent = msg;
  t.className = 'toast' + (err ? ' err' : '');
  clearTimeout(toast.h);
  toast.h = setTimeout(function () { t.className = 'toast hidden'; }, err ? 7000 : 3500);
}
/** A call that saves settings (not a test, a preview or a question): fields stop showing as changed after it. */
function savedBy(method, url) {
  return method === 'PUT' || method === 'DELETE' || (method === 'POST' && !/(test|check|sample|models|preview|summary|explain|collect|discover|encrypt|run)(\/|\?|$)/.test(url));
}
export function api(method, url, body) {
  var opts = { method: method, headers: { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest' }, credentials: 'same-origin' };
  if (body !== undefined) { opts.headers['Content-Type'] = 'application/json'; opts.body = JSON.stringify(body); }
  return fetch(url, opts).then(function (r) {
    return r.text().then(function (t) {
      var data = null;
      try { data = t ? JSON.parse(t) : null; } catch (e) { data = { error: t }; }
      // single sign-on session ended: reload, which signs in again through the identity provider
      if (r.status === 401 && state.me && state.me.sso) { location.reload(); }
      if (!r.ok) throw new Error((data && data.error) || ('HTTP ' + r.status));
      if (savedBy(method, url)) document.dispatchEvent(new CustomEvent('obs:saved'));
      return data;
    });
  });
}
export function store(k, v) { try { if (v === undefined) return localStorage.getItem(k); localStorage.setItem(k, v); } catch (e) { return null; } return null; }
// Environments just added in this browser, highlighted on the Overview until their card is clicked:
// a list of ids, or ["*"] for all of them (written by the first-run setup, which does not know the ids yet).
var NEW_ENVS = 'obs.newEnvs';
export function newEnvs() { try { var v = JSON.parse(store(NEW_ENVS) || '[]'); return Array.isArray(v) ? v : []; } catch (e) { return []; } }
export function isNewEnv(id) { var l = newEnvs(); return l.indexOf('*') >= 0 || l.indexOf(id) >= 0; }
export function markNewEnv(id) { var l = newEnvs(); if (l.indexOf(id) < 0) l.push(id); store(NEW_ENVS, JSON.stringify(l)); }
/** id null: no environment is new any more; otherwise that one is not (a "*" becomes the other ids shown). */
export function clearNewEnv(id, shownIds) {
  if (!id) { store(NEW_ENVS, '[]'); return; }
  var l = newEnvs();
  if (l.indexOf('*') >= 0) l = (shownIds || []).slice();
  store(NEW_ENVS, JSON.stringify(l.filter(function (x) { return x !== id; })));
}
var isFull = function () { return state.fleet && state.fleet.edition === 'full'; };
