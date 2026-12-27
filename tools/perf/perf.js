#!/usr/bin/env node
/* Load test of a running EBX Observability: virtual people follow the screens (Overview, Alerts, Events,
 * Configuration, Control with its logs on) for a while, and the time of each call is reported per endpoint (median,
 * 95th and 99th percentile, slowest), with the calls per second and the errors. Read-only: only GET calls.
 *
 *   node perf.js --url http://127.0.0.1:48090/ebx-observability --user admin --password '...' --users 20 --seconds 60
 *   options: --budget-p95 300   exit 1 when an endpoint's 95th percentile is over 300 ms
 *            --think-ms 500     pause of each person between two calls
 *            --basic            HTTP basic on every call (as scripts do) instead of one sign-in per person (as browsers do)
 * Endpoints the role may not use (403) are left out and listed, not counted as errors.
 */
'use strict';

function arg(name, def) {
  const i = process.argv.indexOf('--' + name);
  return i > 0 && process.argv[i + 1] !== undefined ? process.argv[i + 1] : def;
}
const BASE = String(arg('url', 'http://127.0.0.1:48090/ebx-observability')).replace(/\/$/, '');
const USER = arg('user', 'admin');
const PASSWORD = arg('password', process.env.OBS_PERF_PASSWORD || '');
const USERS = Number(arg('users', 10));
const SECONDS = Number(arg('seconds', 30));
const THINK = Number(arg('think-ms', 200));
const BUDGET = Number(arg('budget-p95', 0));
const BASIC = process.argv.includes('--basic');
const AUTH = 'Basic ' + Buffer.from(USER + ':' + PASSWORD).toString('base64');

/** The charts the environment page opens with. */
const CHARTS = 'health_latency_ms,db_latency_ms,jvm_cpu_percent,jvm_gc_time_percent,http_requests_per_min,http_5xx_per_min,disk_repository_used_percent';
const times = {};
const refused = new Set();
let errors = 0, firstError = '';

/** Signs in through the sign-in page, as a browser does: the session cookie, or null. */
async function signIn() {
  const rsp = await fetch(BASE + '/login/direct', { method: 'POST', redirect: 'manual',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded', Origin: new URL(BASE).origin },
    body: new URLSearchParams({ username: USER, password: PASSWORD }) });
  const cookie = (rsp.headers.getSetCookie ? rsp.headers.getSetCookie() : [rsp.headers.get('set-cookie') || ''])
    .map((c) => c.split(';')[0]).filter(Boolean).join('; ');
  const where = rsp.headers.get('location') || '';
  return cookie && !/error/.test(where) ? cookie : null;
}

async function getAs(name, path, who) {
  if (refused.has(name)) return null;
  const t0 = performance.now();
  let rsp;
  try {
    rsp = await fetch(BASE + path, { headers: Object.assign({ Accept: 'application/json' }, who && who.cookie ? { Cookie: who.cookie } : { Authorization: AUTH }) });
    const text = await rsp.text();
    if (rsp.status === 403) { refused.add(name); return null; }
    (times[name] = times[name] || []).push(performance.now() - t0);
    if (!rsp.ok) { errors++; firstError = firstError || name + ': HTTP ' + rsp.status + ' ' + text.slice(0, 160); return null; }
    return text.startsWith('{') || text.startsWith('[') ? JSON.parse(text) : text;
  } catch (e) {
    errors++; firstError = firstError || name + ': ' + e.message;
    return null;
  }
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** One person: the Overview every turn, then one other screen in turn; the Control logs followed as the page does. */
async function person(n, until) {
  const who = { cookie: BASIC ? null : await signIn() };
  if (!BASIC && !who.cookie) { errors++; firstError = firstError || 'sign-in refused for ' + USER; return; }
  const get = (name, path) => getAs(name, path, who);
  const fleet = await get('fleet', '/api/v1/fleet');
  const ids = (fleet && fleet.instances || []).map((i) => i.id);
  const known = {};
  let turn = n;
  while (Date.now() < until) {
    await get('fleet', '/api/v1/fleet');
    const id = ids.length ? ids[turn % ids.length] : null;
    switch (turn++ % 6) {
      case 0: if (id) await get('charts', '/api/v1/instances/' + encodeURIComponent(id) + '/charts?minutes=60&metrics=' + CHARTS); break;
      case 1: await get('alerts', '/api/v1/alerts'); break;
      case 2: await get('events', '/api/v1/events/page'); break;
      case 3: await get('me', '/api/v1/me'); await get('config', '/api/v1/config'); break;
      case 4: await get('control', '/api/v1/control'); break;
      default:
        if (id) {
          const k = known[id] || {};
          const q = '?lines=1000' + (k.s ? '&knownServer=' + encodeURIComponent(k.s) : '') + (k.k ? '&knownKernel=' + encodeURIComponent(k.k) : '');
          const r = await get(k.s ? 'control-logs (new lines)' : 'control-logs (first)', '/api/v1/control/logs/' + encodeURIComponent(id) + q);
          if (r && r.server) known[id] = { s: r.server.known, k: r.kernel.known };
        }
    }
    await sleep(THINK);
  }
}

function pct(sorted, p) { return sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * p))]; }

(async function main() {
  if (!PASSWORD) { console.error('Give the password with --password or OBS_PERF_PASSWORD.'); process.exit(2); }
  const check = await getAs('me', '/api/v1/me', null);
  times.me = [];
  if (!check) { console.error('Cannot sign in to ' + BASE + ': ' + firstError); process.exit(2); }
  const start = Date.now(), until = start + SECONDS * 1000;
  await Promise.all(Array.from({ length: USERS }, (_, i) => person(i, until)));
  const secs = (Date.now() - start) / 1000;
  let total = 0, over = [];
  console.log('\n' + USERS + ' people (' + USER + ', ' + (BASIC ? 'HTTP basic on every call' : 'signed in once') + ') for ' + secs.toFixed(0) + ' s against ' + BASE + '\n');
  console.log('endpoint'.padEnd(28) + 'calls'.padStart(7) + 'median'.padStart(9) + 'p95'.padStart(9) + 'p99'.padStart(9) + 'max'.padStart(9) + '  (ms)');
  Object.keys(times).sort().forEach(function (k) {
    const s = times[k].slice().sort((a, b) => a - b);
    total += s.length;
    const p95 = pct(s, 0.95);
    if (BUDGET && p95 > BUDGET) over.push(k);
    console.log(k.padEnd(28) + String(s.length).padStart(7) + pct(s, 0.5).toFixed(1).padStart(9) + p95.toFixed(1).padStart(9) +
      pct(s, 0.99).toFixed(1).padStart(9) + s[s.length - 1].toFixed(1).padStart(9));
  });
  console.log('\n' + total + ' calls, ' + (total / secs).toFixed(1) + ' per second, ' + errors + ' errors' + (firstError ? ' (first: ' + firstError + ')' : ''));
  if (refused.size) console.log('Not allowed for ' + USER + ' (left out): ' + Array.from(refused).join(', '));
  if (over.length) { console.log('Over the 95th-percentile budget of ' + BUDGET + ' ms: ' + over.join(', ')); process.exit(1); }
  if (errors) process.exit(1);
})();
