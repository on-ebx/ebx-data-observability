/* The Control tab, EBX logs: the application server's console log and EBX's kernel.log side by side, the last 1000
 * lines of each, followed every 3 s while the tab is shown. One request brings both, and only what changed: nothing,
 * the new lines (appended to the pane), or the whole tail after a rotation. The bar between the panes and the edge
 * under them resize them (dragged, or with the arrow keys; double-click shares equally); the sizes are remembered. */
import { $, api, esc, ic, state, store, toast } from './core.js';

var LOG_KEEP = 1000;
var SPLIT_KEY = 'obs.logSplit', HEIGHT_KEY = 'obs.logHeight';
var PANES = ['server', 'kernel'];
var logs = { env: null, timer: null, pending: false, server: 'Application server' };
/** Per pane: what the server last said (known) and the lines shown, for Copy. */
var panes = { server: { known: null, lines: [] }, kernel: { known: null, lines: [] } };
/** Per pane: kept at the newest line (until scrolled up, and again once scrolled back to the end). */
var pinned = { server: true, kernel: true };

function toEnd(which) { var box = $('ctlLog_' + which); if (pinned[which]) box.scrollTop = box.scrollHeight; }

function lineHtml(l) {
  var cls = /\b(ERROR|SEVERE|FATAL)\b|Exception\b/.test(l) ? 'terr' : /\b(WARN|WARNING)\b/.test(l) ? 'tinfo' : '';
  return '<div' + (cls ? ' class="' + cls + '"' : '') + '>' + (l ? esc(l) : '&#8203;') + '</div>';
}

/** Applies one pane's answer to its lines and its box: nothing, an append (with a trim to 1000), or a replace. */
function applyTail(which, t) {
  var p = panes[which], box = $('ctlLog_' + which);
  $('ctlLogFile_' + which).textContent = t.file && t.file !== $('ctlLogName_' + which).textContent ? t.file : '';
  if (t.missing) { p.known = null; p.lines = []; box.innerHTML = '<div class="tinfo">' + esc(t.missing) + '</div>'; return; }
  if (t.unchanged) return;
  var lines = t.lines.slice();
  if (t.append && p.known) {
    if (t.continues && lines.length && p.lines.length) {
      // the last line shown was not finished: its end comes first
      p.lines[p.lines.length - 1] += lines.shift();
      box.lastElementChild.outerHTML = lineHtml(p.lines[p.lines.length - 1]);
    }
    p.lines = p.lines.concat(lines);
    box.insertAdjacentHTML('beforeend', lines.map(lineHtml).join(''));
    var extra = p.lines.length - LOG_KEEP;
    if (extra > 0) {
      p.lines = p.lines.slice(extra);
      var r = document.createRange();
      r.setStartBefore(box.firstElementChild);
      r.setEndAfter(box.children[extra - 1]);
      r.deleteContents();
    }
  } else {
    p.lines = lines.slice(-LOG_KEEP);
    box.innerHTML = p.lines.map(lineHtml).join('');
  }
  p.known = t.known;
  toEnd(which);
}

/** Both logs in one request, every 3 s while the Control tab is shown; never two requests at once. */
export function loadEbxLogs() {
  clearTimeout(logs.timer);
  if (!logs.env || state.tab !== 'control' || document.hidden || logs.pending) return;
  var env = logs.env;
  var q = '?lines=' + LOG_KEEP + (panes.server.known ? '&knownServer=' + encodeURIComponent(panes.server.known) : '') +
    (panes.kernel.known ? '&knownKernel=' + encodeURIComponent(panes.kernel.known) : '');
  logs.pending = true;
  api('GET', 'api/v1/control/logs/' + encodeURIComponent(env) + q).then(function (r) {
    if (env !== logs.env) return;
    if (r.server && r.server.server && r.server.server !== logs.server) { logs.server = r.server.server; $('ctlLogName_server').textContent = logs.server; }
    PANES.forEach(function (w) { applyTail(w, r[w]); });
  }).catch(function (e) { $('ctlLog_server').innerHTML = '<div class="terr">' + esc(e.message) + '</div>'; })
    .then(function () { logs.pending = false; logs.timer = setTimeout(loadEbxLogs, 3000); });
}

function resetPanes() {
  PANES.forEach(function (w) { panes[w] = { known: null, lines: [] }; pinned[w] = true; $('ctlLog_' + w).innerHTML = ''; });
}

/** The environments to choose from (id, name); the preferred one (a running action's) is chosen the first time. */
export function setLogEnvironments(envs, preferred) {
  var first = !logs.env;
  if (!logs.env || !envs.some(function (e) { return e[0] === logs.env; })) logs.env = preferred || (envs.length ? envs[0][0] : null);
  $('ctlLogEnv').innerHTML = envs.map(function (e) { return '<option value="' + esc(e[0]) + '"' + (e[0] === logs.env ? ' selected' : '') + ' translate="no">' + esc(e[1]) + '</option>'; }).join('');
  if (first) loadEbxLogs();
}

// ------------------------------------------------------------------ resizing
function setSplit(pct) {
  pct = Math.max(15, Math.min(85, pct));
  $('ctlLogSplit').style.setProperty('--left', pct + '%');
  $('ctlLogDivider').setAttribute('aria-valuenow', Math.round(pct));
  return pct;
}
function setHeight(px) {
  px = Math.round(Math.max(160, Math.min(1400, px)));
  $('ctlLogSplit').style.setProperty('--h', px + 'px');
  return px;
}

/** Drags a handle: move(event) during the drag (at most once a frame), done() at the end. */
function dragHandle(handle, move, done) {
  handle.addEventListener('pointerdown', function (e) {
    e.preventDefault();
    handle.setPointerCapture(e.pointerId);
    document.body.classList.add('log-resizing');
    var last = null, frame = 0;
    function onMove(ev) { last = ev; if (!frame) frame = requestAnimationFrame(function () { frame = 0; move(last); }); }
    function onUp() {
      // the last move not drawn yet is applied before the size is kept
      if (frame) { cancelAnimationFrame(frame); frame = 0; move(last); }
      handle.removeEventListener('pointermove', onMove);
      handle.removeEventListener('pointerup', onUp);
      handle.removeEventListener('pointercancel', onUp);
      document.body.classList.remove('log-resizing');
      done();
    }
    handle.addEventListener('pointermove', onMove);
    handle.addEventListener('pointerup', onUp);
    handle.addEventListener('pointercancel', onUp);
  });
}

/** Pinned panes stay at their newest line when new lines come or the panes are resized. */
function wirePinning() {
  PANES.forEach(function (w) {
    var box = $('ctlLog_' + w);
    box.addEventListener('scroll', function () { pinned[w] = box.scrollHeight - box.scrollTop - box.clientHeight < 24; }, { passive: true });
    if (window.ResizeObserver) new ResizeObserver(function () { toEnd(w); }).observe(box);
  });
}

function wireResize() {
  var split = $('ctlLogSplit'), divider = $('ctlLogDivider'), grip = $('ctlLogGrip');
  var pct = setSplit(Number(store(SPLIT_KEY)) || 50), h = setHeight(Number(store(HEIGHT_KEY)) || 420);
  dragHandle(divider, function (e) { var r = split.getBoundingClientRect(); pct = setSplit((e.clientX - r.left) / r.width * 100); },
    function () { store(SPLIT_KEY, String(Math.round(pct))); });
  dragHandle(grip, function (e) { h = setHeight(e.clientY - split.getBoundingClientRect().top); }, function () { store(HEIGHT_KEY, String(h)); });
  divider.addEventListener('dblclick', function () { pct = setSplit(50); store(SPLIT_KEY, '50'); });
  divider.addEventListener('keydown', function (e) {
    if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;
    e.preventDefault();
    pct = setSplit(pct + (e.key === 'ArrowLeft' ? -5 : 5)); store(SPLIT_KEY, String(Math.round(pct)));
  });
  grip.addEventListener('keydown', function (e) {
    if (e.key !== 'ArrowUp' && e.key !== 'ArrowDown') return;
    e.preventDefault();
    h = setHeight(h + (e.key === 'ArrowUp' ? -40 : 40)); store(HEIGHT_KEY, String(h));
  });
}

function copyLog(which) {
  var text = panes[which].lines.join('\n');
  if (navigator.clipboard && window.isSecureContext) { navigator.clipboard.writeText(text).then(function () { toast('Copied'); }); return; }
  var a = document.createElement('textarea'); a.value = text; document.body.appendChild(a); a.select(); document.execCommand('copy'); a.remove(); toast('Copied');
}

function pane(which, icon, name) {
  return '<section class="logpane"><div class="logpanehead">' + ic(icon, 'sm') + '<b id="ctlLogName_' + which + '" translate="no">' + esc(name) + '</b>' +
    '<span class="hint" id="ctlLogFile_' + which + '" translate="no"></span><span class="nfill"></span>' +
    '<button type="button" class="secondary small" data-copylog="' + which + '" title="Copy" aria-label="Copy">' + ic('copy', 'sm') + '</button></div>' +
    '<div class="term logterm" id="ctlLog_' + which + '" translate="no" tabindex="0" role="log" aria-label="' + esc(name) + '"></div></section>';
}

/** The panel's frame, put into the Control tab by control.js. */
export function logsFrame() {
  return '<div class="panel"><h2>' + ic('file') + 'EBX logs</h2>' +
    '<div class="row logrow"><select id="ctlLogEnv" aria-label="Environment"></select><div class="nfill"></div><div class="auto"><span class="termlive">live</span></div></div>' +
    '<p class="hint">The last 1000 lines of each, followed while this tab is open. Drag the bar between them or the edge below to resize; double-click the bar to share equally.</p>' +
    '<div class="logsplit" id="ctlLogSplit">' + pane('server', 'server', logs.server) +
    '<div class="logdivider" id="ctlLogDivider" role="separator" aria-orientation="vertical" aria-valuemin="15" aria-valuemax="85" tabindex="0" title="Drag to resize; double-click to share equally" aria-label="Resize the two logs"></div>' +
    pane('kernel', 'file', 'kernel.log') +
    '<div class="loggrip" id="ctlLogGrip" role="separator" aria-orientation="horizontal" tabindex="0" title="Drag to change the height" aria-label="Change the height of the logs"></div></div></div>';
}

/** Wiring after logsFrame is in the page; control.js calls it from its init(). */
export function wireEbxLogs() {
  wireResize();
  wirePinning();
  $('ctlLogEnv').onchange = function () { logs.env = this.value; resetPanes(); clearTimeout(logs.timer); logs.pending = false; loadEbxLogs(); };
  $('ctlLogSplit').addEventListener('click', function (e) { var b = e.target.closest('button[data-copylog]'); if (b) copyLog(b.dataset.copylog); });
  document.addEventListener('visibilitychange', function () { if (!document.hidden && state.tab === 'control') loadEbxLogs(); });
}
