// Control panel page: reads /api/status every few seconds and shows Start (stopped) or Stop first (running).
// No inline scripts: the page's content security policy allows only this file.
const $ = id => document.getElementById(id);
const VERBS = { start: 'Starting', stop: 'Stopping', restart: 'Restarting', update: 'Updating' };
const NOUNS = { start: 'Start', stop: 'Stop', restart: 'Restart', update: 'Update and restart' };
let timer = null;

function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

function duration(sec) {
  if (sec == null) return null;
  const d = Math.floor(sec / 86400), h = Math.floor(sec % 86400 / 3600), m = Math.floor(sec % 3600 / 60);
  if (d) return `${d}d ${h}h`;
  if (h) return `${h}h ${m}m`;
  return m ? `${m} min` : 'less than a minute';
}

function when(iso) {
  if (!iso) return '';
  const t = new Date(iso);
  const day = t.toDateString() === new Date().toDateString() ? '' : t.toLocaleDateString([], { month: 'short', day: 'numeric' }) + ' ';
  return day + t.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

function isRunning(s) {
  return s.state === 'running' || s.state === 'unhealthy';
}

function button(cls, label, action, opts = {}) {
  const b = document.createElement(opts.href ? 'a' : 'button');
  b.className = cls + (opts.href ? ' btn' : '');
  b.innerHTML = label;
  if (opts.href) { b.href = opts.href; b.target = '_blank'; b.rel = 'noopener'; }
  else b.addEventListener('click', () => act(action));
  if (opts.disabled) b.disabled = true;
  return b;
}

function stateText(s) {
  const busy = s.busy;
  if (busy) return [VERBS[busy] + '…', busy === 'stop' ? 'Finishing writes, then stopping.'
    : 'Building first if the code changed (with tests this takes a few minutes).'];
  if (s.state === 'running') return ['Running', `Healthy · up ${duration(s.uptimeSeconds) || '–'} · port ${s.port}`];
  if (s.state === 'unhealthy') return ['Running, not healthy', `The health check answers ${s.health || 'nothing'}. See the log below.`];
  if (s.state === 'stopped') return ['Stopped', 'EBX Observability is not running.'];
  return ['Unknown', s.statusText || 'The status script gave no answer.'];
}

function renderHero(s) {
  const [title, detail] = stateText(s);
  $('appName').textContent = s.edition === 'full' ? 'EBX Data Observability' : 'EBX Observability';
  $('dot').className = 'dot ' + (s.busy ? 'busy' : s.state);
  $('stateTitle').textContent = title;
  $('stateDetail').textContent = detail;
  const box = $('buttons');
  box.innerHTML = '';
  if (s.busy) {
    box.append(button(s.busy === 'stop' ? 'stop big' : 'start big', `<span class="spinner"></span> ${VERBS[s.busy]}…`, null, { disabled: true }));
  } else if (isRunning(s)) {
    box.append(button('stop big', '■ Stop', 'stop'), button('ghost big', '↻ Restart', 'restart'));
    if (s.url) box.append(button('ghost big', 'Open dashboard ↗', null, { href: s.url }));
  } else {
    box.append(button('start big', '▶ Start', 'start'));
  }
}

function renderDetails(s) {
  const on = isRunning(s);
  $('dUrl').innerHTML = s.url && on ? `<a href="${esc(s.url)}" target="_blank" rel="noopener">${esc(s.url)}</a>`
    : `<span class="muted">http://localhost:${esc(s.port)}/ebx-observability/</span>`;
  $('dHealth').innerHTML = !on ? '<span class="pill off">off</span>'
    : s.health === '200' ? '<span class="pill ok">OK (200)</span>' : `<span class="pill warn">${esc(s.health || 'no answer')}</span>`;
  $('dUptime').textContent = on ? (duration(s.uptimeSeconds) || '–') : '–';
  $('dPid').textContent = on ? (s.pid || '–') : '–';
  $('dEdition').textContent = s.edition === 'full' ? 'Full (EBX Data Observability)' : 'Lite (EBX Observability)';
  $('dVersion').innerHTML = s.commit ? `<span class="mono">${esc(s.commit)}</span> · ${esc(when(s.commitDate))}`
    + `<div class="muted">${esc(s.commitSubject)}</div>` : '–';
  $('dSettings').textContent = s.settings || '–';
  $('dData').textContent = s.data || '–';
  $('pport').textContent = s.panelPort;
}

function renderUpdates(s) {
  const n = s.behind;
  let title = 'Not checked yet';
  if (s.fetching && n == null) title = 'Checking GitHub…';
  else if (s.fetchError) title = 'Could not reach GitHub';
  else if (n === 0) title = 'Up to date with main on GitHub';
  else if (n > 0) title = `${n} new commit${n > 1 ? 's' : ''} on GitHub`;
  $('uTitle').textContent = title;
  $('uMeta').textContent = s.fetchError || (s.lastFetch ? `Checked ${when(s.lastFetch)}${s.fetching ? ' · checking again…' : ''}` : '');
  $('uList').innerHTML = (n > 0 ? s.newCommits : [])
    .map(c => `<li><span class="mono">${esc(c.slice(0, 7))}</span> ${esc(c.slice(8))}</li>`).join('');
  const upd = $('uUpdate');
  upd.classList.toggle('hidden', !(n > 0));
  upd.textContent = isRunning(s) ? 'Update and restart' : 'Update and start';
  upd.disabled = !!s.busy;
  $('uCheck').disabled = !!s.fetching;
  $('uCheck').innerHTML = s.fetching ? '<span class="spinner"></span> Checking…' : 'Check now';
}

function renderOutput(s) {
  if (s.lastAction) {
    $('outCard').classList.remove('hidden');
    $('outTitle').textContent = (s.busy ? 'Running: ' : 'Last action: ') + NOUNS[s.lastAction];
    let meta = 'started ' + when(s.actionStarted);
    if (!s.busy && s.actionFinished) meta += ` · finished ${when(s.actionFinished)} · ` + (s.lastExit === 0 ? '✓ done' : `✗ failed (exit ${s.lastExit})`);
    $('outMeta').textContent = meta;
    const pre = $('out');
    const atEnd = pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 8;
    pre.textContent = (s.actionOut || []).join('\n') || '…';
    if (atEnd || s.busy) pre.scrollTop = pre.scrollHeight;
  }
  const lg = $('log');
  lg.textContent = (s.logTail || []).join('\n') || 'No log yet.';
  if ($('logBox').open) lg.scrollTop = lg.scrollHeight;
}

function render(s) {
  $('banner').classList.add('hidden');
  renderHero(s);
  renderDetails(s);
  renderUpdates(s);
  renderOutput(s);
  schedule(s.busy ? 1000 : 4000);
}

async function refresh() {
  try {
    const r = await fetch('api/status', { cache: 'no-store' });
    if (!r.ok) throw new Error('HTTP ' + r.status);
    render(await r.json());
  } catch (e) {
    const b = $('banner');
    b.textContent = `The control service on this machine does not answer (${e.message}). It restarts by itself within a few seconds; if not, run the installer of tools/control-panel again.`;
    b.classList.remove('hidden');
    schedule(5000);
  }
}

function schedule(ms) {
  clearTimeout(timer);
  timer = setTimeout(refresh, ms);
}

async function act(name) {
  try {
    const r = await fetch('api/' + name, { method: 'POST', headers: { 'X-Control-Panel': '1' } });
    if (!r.ok) {
      const j = await r.json().catch(() => ({}));
      $('banner').textContent = j.error || ('HTTP ' + r.status);
      $('banner').classList.remove('hidden');
    }
  } catch (e) {
    $('banner').textContent = 'Could not reach the control service: ' + e.message;
    $('banner').classList.remove('hidden');
  }
  refresh();
}

function init() {
  $('uUpdate').addEventListener('click', () => act('update'));
  $('uCheck').addEventListener('click', () => act('check-updates'));
  $('logBox').addEventListener('toggle', () => { $('log').scrollTop = $('log').scrollHeight; });
  const tick = () => { $('clock').textContent = new Date().toLocaleString([], { weekday: 'short', hour: '2-digit', minute: '2-digit' }); };
  tick();
  setInterval(tick, 10000);
  refresh();
}

init();
