/* The Control tab, EBX logs: two panes side by side, the last 100 (up to 1000) lines of each. By default the
 * application server's console log and EBX's kernel.log of one environment; "Side by side with" shows the same log of
 * two environments instead (production and DR during a failover). Off by default: nothing is read until a person turns
 * them on, and turning them off stops following and frees the lines. New lines come as they are written
 * (ctllogfeed.js); finding lines is ctllogfind.js; Download zips the logs of a period (ctllogzip.js). A run of the
 * control plane started here pins the logs to its environment, and following pauses when the run is over
 * (control.js). The bar between the panes and the edge under them resize them; the sizes are remembered. */
import { $, esc, ic, state, store, toast } from './core.js';
import { zipDialog } from './ctllogzip.js';
import { canChange, canSee } from './access.js';
import { feedPushed, startFeed, stopFeed } from './ctllogfeed.js';
import { filtering, find, goToTime, lineHtml, resetStep, searchFiles, setLocal, shown, stepMatch } from './ctllogfind.js';

/** How many lines each pane shows and follows: chosen in Lines (remembered), 100 by default to keep the page light. */
var LINE_CHOICES = [100, 250, 500, 1000], LINES_KEY = 'obs.logLines';
var keep = LINE_CHOICES.indexOf(Number(store(LINES_KEY))) >= 0 ? Number(store(LINES_KEY)) : 100;
var SPLIT_KEY = 'obs.logSplit', HEIGHT_KEY = 'obs.logHeight', WRAP_KEY = 'obs.logWrap';
/** The two panes: a on the left, b on the right. */
var SLOTS = ['a', 'b'];
/** env2: the environment side by side (then both panes show the log "which"); run: the run the logs are pinned to. */
var logs = { on: false, paused: false, env: null, env2: '', which: 'kernel', server: 'Application server', names: {}, run: null, runOver: false };
/** Per pane: what the service last said (known) and the lines shown. */
var panes = { a: { known: null, lines: [] }, b: { known: null, lines: [] } };
/** Per pane: kept at the newest line (until scrolled up, and again once scrolled back to the end). */
var pinned = { a: true, b: true };

function toEnd(s) { var box = $('ctlLog_' + s); if (pinned[s]) box.scrollTop = box.scrollHeight; }

/** What each pane shows: {a: {env, which}, b: {env, which}}. */
function sources() {
  if (logs.env2) return { a: { env: logs.env, which: logs.which }, b: { env: logs.env2, which: logs.which } };
  return { a: { env: logs.env, which: 'server' }, b: { env: logs.env, which: 'kernel' } };
}

/** One stream per environment: both of its logs, or one log each when two environments are side by side. */
function groups(src) {
  if (!logs.env2) return [{ env: logs.env, which: ['server', 'kernel'], slots: { server: 'a', kernel: 'b' } }];
  return SLOTS.map(function (s) { var slots = {}; slots[src[s].which] = s; return { env: src[s].env, which: [src[s].which], slots: slots }; });
}

function paneName(src) {
  var log = src.which === 'kernel' ? 'kernel.log' : logs.server;
  return logs.env2 ? (logs.names[src.env] || src.env) + ' · ' + log : log;
}

function showNames() {
  var src = sources();
  SLOTS.forEach(function (s) {
    $('ctlLogName_' + s).textContent = paneName(src[s]);
    $('ctlLogIcon_' + s).innerHTML = ic(src[s].which === 'kernel' ? 'file' : 'server', 'sm');
  });
}

/** With a level or a search: how many lines of each pane pass. */
function showHits() {
  SLOTS.forEach(function (s) {
    var n = filtering() ? panes[s].lines.filter(shown).length : 0;
    $('ctlLogHits_' + s).innerHTML = filtering() ? '<b translate="no">' + n + '</b> <span>matching lines</span>' : '';
  });
  $('ctlLogFindAll').classList.toggle('hidden', find.q.length < 2);
}

/** Draws both panes again (a new search, level or time display): only their lines, nothing read again. */
function redraw() {
  resetStep();
  SLOTS.forEach(function (s) { $('ctlLog_' + s).innerHTML = panes[s].lines.map(function (l) { return lineHtml(l); }).join(''); pinned[s] = true; toEnd(s); });
  showHits();
}

/** Following (pushed or every 3 s) or paused, and when the last new line came. */
function showState(newLines) {
  if (newLines) $('ctlLogAt').textContent = new Date().toLocaleTimeString();
  $('ctlLogState').innerHTML = logs.paused ? '<span class="logdot off"></span><span>Paused</span>'
    : '<span class="logdot"></span><span>Following</span> <span class="hint">' + (feedPushed() ? '<span>as written</span>' : '<span>every 3 s</span>') + '</span>';
  $('ctlLogAtBox').classList.toggle('hidden', !$('ctlLogAt').textContent);
  $('ctlLogPause').innerHTML = logs.paused ? ic('refresh', 'sm') + 'Resume' : ic('clock', 'sm') + 'Pause';
}

/** Applies one pane's answer to its lines and its box: nothing, an append (trimmed to the chosen lines), or a replace. */
function applyTail(s, t) {
  var p = panes[s], box = $('ctlLog_' + s);
  if (t.server && t.server !== logs.server && t.log === 'server') { logs.server = t.server; showNames(); }
  $('ctlLogFile_' + s).textContent = t.file && t.file !== 'kernel.log' ? t.file : '';
  if (t.missing) { p.known = null; p.lines = []; box.innerHTML = '<div class="tinfo">' + esc(t.missing) + '</div>'; return false; }
  if (t.unchanged) return false;
  var lines = t.lines.slice();
  if (t.append && p.known) {
    if (t.continues && lines.length && p.lines.length) {
      // the last line shown was not finished: its end comes first
      p.lines[p.lines.length - 1] += lines.shift();
      box.lastElementChild.outerHTML = lineHtml(p.lines[p.lines.length - 1]);
    }
    p.lines = p.lines.concat(lines);
    box.insertAdjacentHTML('beforeend', lines.map(function (l) { return lineHtml(l); }).join(''));
    var extra = p.lines.length - keep;
    if (extra > 0) {
      p.lines = p.lines.slice(extra);
      var r = document.createRange();
      r.setStartBefore(box.firstElementChild);
      r.setEndAfter(box.children[extra - 1]);
      r.deleteContents();
    }
  } else {
    p.lines = lines.slice(-keep);
    box.innerHTML = p.lines.map(function (l) { return lineHtml(l); }).join('');
  }
  p.known = t.known;
  toEnd(s);
  return true;
}

/** Follows the logs while they are on, not paused and the Control tab is shown; stops otherwise. */
export function loadEbxLogs() {
  if (!logs.on || logs.paused || !logs.env || state.tab !== 'control' || document.hidden) { stopFeed(); return; }
  var src = sources();
  startFeed({ groups: groups(src), lines: keep, known: function (s) { return panes[s].known; }, onTail: applyTail,
    onAny: function (changed) {
      if (state.tab !== 'control') { stopFeed(); return; }
      if (changed && filtering()) showHits();
      showState(changed);
    },
    onError: function (msg) { $('ctlLog_a').innerHTML = '<div class="terr">' + esc(msg) + '</div>'; } }, JSON.stringify([src, keep]));
  showState(false);
}

function resetPanes() {
  SLOTS.forEach(function (s) { panes[s] = { known: null, lines: [] }; pinned[s] = true; $('ctlLog_' + s).innerHTML = ''; $('ctlLogFile_' + s).textContent = ''; });
}

/** Everything again (another environment, side by side, lines): the whole tails at the new choice. */
function restart() {
  stopFeed();
  resetPanes();
  showNames();
  showHits();
  $('ctlLogAt').textContent = '';
  loadEbxLogs();
}

/** Turns the logs on (shown and followed) or off (hidden, not followed, lines let go). */
function showLogs(on) {
  // a zip of the logs only for the roles allowed to download logs (Users and permissions; the server refuses the others)
  $('ctlLogZip').classList.toggle('hidden', !canChange('log-download'));
  logs.on = on;
  $('ctlLogOn').checked = on;
  ['ctlLogBody', 'ctlLogTools', 'ctlLogFind'].forEach(function (id) { $(id).classList.toggle('hidden', !on); });
  $('ctlLogOff').classList.toggle('hidden', on);
  logs.paused = false;
  if (!on) { logs.run = null; showRun(); }
  restart();
}

/** Pause keeps what is shown and stops following; Resume asks only for what was written meanwhile. */
function setPaused(paused) {
  logs.paused = paused;
  if (paused) stopFeed();
  if (!paused && logs.runOver) { logs.run = null; showRun(); }
  showState(false);
  if (!paused) loadEbxLogs();
}

// ------------------------------------------------------------------ pinned to a run of the control plane
function showRun() {
  var box = $('ctlLogRun');
  box.classList.toggle('hidden', !logs.run);
  if (!logs.run) { logs.runOver = false; return; }
  box.innerHTML = ic('zap', 'sm') + (logs.runOver ? '<span>The run is over: following paused.</span>' : '<span>Following the run</span>') +
    ' <b translate="no">' + esc(logs.run) + '</b><button type="button" class="secondary small" id="ctlLogRunOff" title="Close" aria-label="Close">' + ic('x', 'sm') + '</button>';
  $('ctlLogRunOff').onclick = function () { logs.run = null; showRun(); };
}

/** A run started (or asked for from its row): the logs on, its environment alone, followed. */
export function followRun(env, label) {
  if (!canSee('logs') || !env) return;
  logs.run = label; logs.runOver = false; logs.env = env; logs.env2 = '';
  $('ctlLogEnv').value = env; $('ctlLogEnv2').value = ''; $('ctlLogWhich').classList.add('hidden');
  showRun();
  if (!logs.on) showLogs(true); else { logs.paused = false; restart(); }
}

/** The pinned run is over (EBX answers again, or it failed): following pauses so its lines stay in view. */
export function runEnded() {
  if (!logs.run || logs.runOver) return;
  logs.runOver = true;
  showRun();
  setPaused(true);
}

/**
 * One log over the whole screen, with the tools above it (search, Pause, Lines): the panel goes full screen and the
 * other log is hidden. Again, or Esc, ends it.
 */
function logFullScreen(s) {
  var panel = $('ctlLogPanel');
  if (document.fullscreenElement) { document.exitFullscreen(); return; }
  if (!panel.requestFullscreen) return;
  panel.classList.add('solo-' + s);
  panel.requestFullscreen().catch(function () { panel.classList.remove('solo-' + s); });
}

function setWrap(wrap) {
  $('ctlLogSplit').classList.toggle('nowrap', !wrap);
  $('ctlLogWrap').classList.toggle('on', wrap);
  $('ctlLogWrap').setAttribute('aria-pressed', String(wrap));
}

/** The environments to choose from (id, name); the preferred one (a running action's) is chosen the first time. */
export function setLogEnvironments(envs, preferred) {
  if (!logs.env || !envs.some(function (e) { return e[0] === logs.env; })) logs.env = preferred || (envs.length ? envs[0][0] : null);
  envs.forEach(function (e) { logs.names[e[0]] = e[1]; });
  var opts = function (cur) { return envs.map(function (e) { return '<option value="' + esc(e[0]) + '"' + (e[0] === cur ? ' selected' : '') + ' translate="no">' + esc(e[1]) + '</option>'; }).join(''); };
  $('ctlLogEnv').innerHTML = opts(logs.env);
  $('ctlLogEnv2').innerHTML = '<option value="">Side by side with...</option>' + opts(logs.env2);
  $('ctlLogEnv2').classList.toggle('hidden', envs.length < 2);
  loadEbxLogs();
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
  SLOTS.forEach(function (w) {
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

function copyLog(s) {
  // with a level or a search, the lines that pass (what is shown)
  var text = panes[s].lines.filter(shown).join('\n');
  if (navigator.clipboard && window.isSecureContext) { navigator.clipboard.writeText(text).then(function () { toast('Copied'); }); return; }
  var a = document.createElement('textarea'); a.value = text; document.body.appendChild(a); a.select(); document.execCommand('copy'); a.remove(); toast('Copied');
}

function pane(s) {
  return '<section class="logpane" id="ctlPane_' + s + '"><div class="logpanehead"><span id="ctlLogIcon_' + s + '"></span><b id="ctlLogName_' + s + '" translate="no"></b>' +
    '<span class="hint" id="ctlLogFile_' + s + '" translate="no"></span><span class="hint loghits" id="ctlLogHits_' + s + '"></span><span class="nfill"></span>' +
    '<button type="button" class="secondary small" data-copylog="' + s + '" title="Copy" aria-label="Copy">' + ic('copy', 'sm') + '</button>' +
    '<button type="button" class="secondary small" data-fulllog="' + s + '" title="Full screen" aria-label="Full screen">' + ic('expand', 'sm') + '</button></div>' +
    '<div class="term logterm" id="ctlLog_' + s + '" translate="no" tabindex="0" role="log" aria-label="EBX logs"></div></section>';
}

/** The first row: on/off, which environments and logs, following or paused, Lines, Download. */
function toolsRow() {
  return '<div class="row logrow"><label class="logon"><span class="switch"><input type="checkbox" id="ctlLogOn"><span></span></span>' +
    '<span>Show logs</span></label><div class="logtools hidden" id="ctlLogTools">' +
    '<select id="ctlLogEnv" aria-label="Environment"></select>' +
    '<select id="ctlLogEnv2" class="hidden" aria-label="Side by side with" title="The same log of two environments side by side"></select>' +
    '<select id="ctlLogWhich" class="hidden" aria-label="Log"><option value="kernel">kernel.log</option><option value="server">Application server</option></select>' +
    '<span class="nfill"></span><span class="logstate" id="ctlLogState"></span>' +
    '<span class="hint hidden" id="ctlLogAtBox"><span>Last new line</span> <span id="ctlLogAt" translate="no"></span></span>' +
    '<button type="button" class="secondary small" id="ctlLogPause" title="Stop or go on following the logs"></button>' +
    '<label class="plain loglines"><span>Lines</span> <select id="ctlLogLines" aria-label="Lines">' +
    LINE_CHOICES.map(function (n) { return '<option value="' + n + '"' + (n === keep ? ' selected' : '') + '>' + n + '</option>'; }).join('') + '</select></label>' +
    '<button type="button" class="secondary small" id="ctlLogZip" title="A zip of the logs of a period, as in Diagnostics">' + ic('box', 'sm') + 'Download</button>' +
    '</div></div>';
}

/** The second row: level, quick search and its arrows, the whole file, a time, local time, wrap. */
function findRow() {
  return '<div class="row logrow logfind hidden" id="ctlLogFind">' +
    '<select id="ctlLogLevel" aria-label="Level"><option value="all">All lines</option><option value="warn">Warnings and errors</option><option value="error">Errors only</option></select>' +
    '<span class="logsearch">' + ic('search', 'sm') + '<input type="search" id="ctlLogQ" placeholder="Search the logs" aria-label="Search the logs" autocomplete="off"></span>' +
    '<button type="button" class="secondary small" id="ctlLogPrev" title="Previous match (Shift+Enter)" aria-label="Previous match (Shift+Enter)">' + ic('chevu', 'sm') + '</button>' +
    '<button type="button" class="secondary small" id="ctlLogNext" title="Next match (Enter)" aria-label="Next match (Enter)">' + ic('chevd', 'sm') + '</button>' +
    '<span class="hint" id="ctlLogPos" translate="no"></span>' +
    '<button type="button" class="secondary small hidden" id="ctlLogFindAll" title="The older lines of the current files, on the service">' + ic('search', 'sm') + 'Search the whole file</button>' +
    '<span class="nfill"></span>' +
    '<label class="plain loglines"><span>Go to</span> <input type="time" id="ctlLogTime" aria-label="Go to a time"></label>' +
    '<button type="button" class="secondary small logwrap" id="ctlLogLocal" aria-pressed="false" title="Times in this browser\'s time zone">' + ic('globe', 'sm') + 'Local time</button>' +
    '<button type="button" class="secondary small logwrap on" id="ctlLogWrap" aria-pressed="true" title="Wrap long lines">' + ic('list', 'sm') + 'Wrap</button></div>';
}

/** The panel's frame, put into the Control tab by control.js. */
export function logsFrame() {
  return '<div class="panel" id="ctlLogPanel"><h2>' + ic('file') + 'EBX logs</h2>' + toolsRow() + findRow() +
    '<div class="logrun hidden" id="ctlLogRun"></div><div id="ctlZip"></div><div class="logfound hidden" id="ctlLogFound"></div>' +
    '<p class="hint" id="ctlLogOff">Off: the logs are not read. Turn them on to follow the application server\'s console log and kernel.log.</p>' +
    '<div id="ctlLogBody" class="hidden">' +
    '<p class="hint">The last lines of each (Lines), followed while this tab is open. Drag the bar between them or the edge below to resize; double-click the bar to share equally. Full screen shows one log over the whole screen; Esc closes it.</p>' +
    '<div class="logsplit" id="ctlLogSplit">' + pane('a') +
    '<div class="logdivider" id="ctlLogDivider" role="separator" aria-orientation="vertical" aria-valuemin="15" aria-valuemax="85" tabindex="0" title="Drag to resize; double-click to share equally" aria-label="Resize the two logs"></div>' +
    pane('b') +
    '<div class="loggrip" id="ctlLogGrip" role="separator" aria-orientation="horizontal" tabindex="0" title="Drag to change the height" aria-label="Change the height of the logs"></div></div></div></div>';
}

function wireFind() {
  var typing;
  $('ctlLogQ').oninput = function () { clearTimeout(typing); typing = setTimeout(function () { find.q = $('ctlLogQ').value.trim().toLowerCase(); redraw(); }, 150); };
  $('ctlLogQ').onkeydown = function (e) {
    if (e.key === 'Enter') { e.preventDefault(); stepMatch(e.shiftKey ? -1 : 1); }
    if (e.key === 'Escape' && this.value) { e.preventDefault(); this.value = ''; find.q = ''; redraw(); }
  };
  $('ctlLogLevel').onchange = function () { find.level = this.value; redraw(); };
  $('ctlLogPrev').onclick = function () { stepMatch(-1); };
  $('ctlLogNext').onclick = function () { stepMatch(1); };
  $('ctlLogFindAll').onclick = function () {
    var src = sources();
    searchFiles(SLOTS.map(function (s) { return { env: src[s].env, which: src[s].which, name: paneName(src[s]) }; }));
  };
  $('ctlLogTime').onchange = function () { goToTime(this.value, SLOTS.map(function (s) { return { box: $('ctlLog_' + s), lines: panes[s].lines }; })); };
  setLocal(find.local);
  $('ctlLogLocal').onclick = function () { setLocal(!find.local); redraw(); };
}

function wireChoices() {
  $('ctlLogEnv').onchange = function () { logs.env = this.value; logs.paused = false; restart(); };
  $('ctlLogEnv2').onchange = function () { logs.env2 = this.value; $('ctlLogWhich').classList.toggle('hidden', !logs.env2); logs.paused = false; restart(); };
  $('ctlLogWhich').onchange = function () { logs.which = this.value; restart(); };
  $('ctlLogLines').onchange = function () { keep = Number(this.value); store(LINES_KEY, String(keep)); restart(); };
  $('ctlLogPause').onclick = function () { setPaused(!logs.paused); };
  $('ctlLogZip').onclick = function () { if (logs.env) zipDialog(logs.env, logs.names[logs.env] || logs.env); };
}

/** Wiring after logsFrame is in the page; control.js calls it from its init(). */
export function wireEbxLogs() {
  wireResize();
  wirePinning();
  wireFind();
  wireChoices();
  showNames();
  $('ctlLogOn').onchange = function () { showLogs(this.checked); };
  setWrap(store(WRAP_KEY) !== 'no');
  $('ctlLogWrap').onclick = function () { var wrap = !$('ctlLogSplit').classList.contains('nowrap'); setWrap(!wrap); store(WRAP_KEY, wrap ? 'no' : 'yes'); };
  $('ctlLogSplit').addEventListener('click', function (e) {
    var f = e.target.closest('button[data-fulllog]'), c = e.target.closest('button[data-copylog]');
    if (f) logFullScreen(f.dataset.fulllog);
    if (c) copyLog(c.dataset.copylog);
  });
  document.addEventListener('fullscreenchange', function () {
    var panel = $('ctlLogPanel');
    if (document.fullscreenElement !== panel) panel.classList.remove('solo-a', 'solo-b');
    SLOTS.forEach(function (s) { pinned[s] = true; toEnd(s); });
  });
  document.addEventListener('visibilitychange', function () { if (document.hidden) stopFeed(); else if (state.tab === 'control') loadEbxLogs(); });
}
