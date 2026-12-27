#!/usr/bin/env node
/* A fake EBX for performance tests of EBX Observability: answers the health, repository and data calls the service
 * makes, and keeps a kernel.log and a Tomcat catalina.out per environment growing, as a busy EBX does. It also writes
 * the obs.instances lines to add to a test settings file. Never point it at, or run it next to, a real EBX.
 *
 *   node fake-ebx.js --port 18080 --envs 10 --dir ./perf-env --log-mb 20 --lines-per-second 20
 */
'use strict';
const http = require('http');
const fs = require('fs');
const path = require('path');

function arg(name, def) {
  const i = process.argv.indexOf('--' + name);
  return i > 0 && process.argv[i + 1] !== undefined ? process.argv[i + 1] : def;
}
const PORT = Number(arg('port', 18080));
const ENVS = Number(arg('envs', 10));
const DIR = path.resolve(arg('dir', './perf-env'));
const LOG_MB = Number(arg('log-mb', 20));
const RATE = Number(arg('lines-per-second', 20));
const DELAY_MS = Number(arg('delay-ms', 20));

const LEVELS = ['INFO', 'INFO', 'INFO', 'INFO', 'WARN', 'ERROR'];
function line(n) {
  const lvl = LEVELS[n % LEVELS.length];
  return new Date().toISOString() + ' ' + lvl + ' [http-nio-8080-exec-' + (n % 40) + '] com.orchestranetworks.Perf - request ' + n +
    ' handled for dataspace BCustomerMaster, dataset Customer, table root/Customer in ' + (n % 900) + ' ms';
}

/** Creates the folders and fills each log to LOG_MB, once. */
function prepare() {
  const props = [];
  for (let e = 0; e < ENVS; e++) {
    const ebx = path.join(DIR, 'env' + e, 'ebx-logs');
    const tomcat = path.join(DIR, 'env' + e, 'tomcat-logs');
    fs.mkdirSync(ebx, { recursive: true });
    fs.mkdirSync(tomcat, { recursive: true });
    // a busy Tomcat log folder: many rotated files the console-log lookup has to skip
    for (let d = 0; d < 200; d++) {
      const f = path.join(tomcat, 'localhost_access_log.2026-' + String(1 + d % 12).padStart(2, '0') + '-' + String(1 + d % 28).padStart(2, '0') + '-' + d + '.txt');
      if (!fs.existsSync(f)) fs.writeFileSync(f, 'old\n');
    }
    for (const f of [path.join(ebx, 'kernel.log'), path.join(tomcat, 'catalina.out')]) {
      if (fs.existsSync(f) && fs.statSync(f).size >= LOG_MB * 1024 * 1024) continue;
      const fd = fs.openSync(f, 'w');
      let n = 0, size = 0;
      while (size < LOG_MB * 1024 * 1024) {
        const chunk = [];
        for (let i = 0; i < 1000; i++) chunk.push(line(n++));
        const s = chunk.join('\n') + '\n';
        fs.writeSync(fd, s);
        size += Buffer.byteLength(s);
      }
      fs.closeSync(fd);
    }
    const p = 'obs.instances[' + e + '].';
    props.push(p + 'id=perf' + e, p + 'label=Perf ' + e, p + 'environment=' + (e === 0 ? 'production' : 'test'),
      p + 'base-url=http://127.0.0.1:' + PORT, p + 'user=obs-reader', p + 'password=reader-secret',
      p + 'logs=shared-folder', p + 'log-dir=' + ebx.replace(/\\/g, '/'), p + 'server.type=tomcat', p + 'server.log-dir=' + tomcat.replace(/\\/g, '/'),
      p + 'database.enabled=false', p + 'jmx.enabled=false');
  }
  fs.writeFileSync(path.join(DIR, 'instances.properties'), props.join('\n') + '\n');
  return props.length;
}

/** Appends RATE lines a second to every log, as a busy EBX does. */
function grow() {
  let n = 0;
  const every = Math.max(50, Math.round(1000 / Math.max(1, RATE)));
  setInterval(function () {
    for (let e = 0; e < ENVS; e++) {
      fs.appendFileSync(path.join(DIR, 'env' + e, 'ebx-logs', 'kernel.log'), line(n++) + '\n');
      fs.appendFileSync(path.join(DIR, 'env' + e, 'tomcat-logs', 'catalina.out'), line(n++) + '\n');
    }
  }, every);
}

function answer(req) {
  const u = req.url;
  if (u.startsWith('/ebx-dataservices/rest/health/')) return [200, 'text/plain', 'OK'];
  if (u.startsWith('/ebx/?')) return [200, 'text/plain', 'repositoryId=PERF\nrepositoryLabel=Perf\nebxVersion=6.2.3'];
  if (u.includes(':count')) return [200, 'application/json', '{"content":1250}'];
  if (u.startsWith('/ebx-dataservices/rest/data/')) {
    return [200, 'application/json', '{"rows":[{"content":{"id":{"content":1}},"ebx-metadata":{"content":{"system":{"content":' +
      '{"update_time":{"content":"' + new Date(Date.now() - 300000).toISOString().slice(0, 19) + '"}}}}}}]}'];
  }
  return [404, 'application/json', '{"message":"not found"}'];
}

const lines = prepare();
grow();
http.createServer(function (req, rsp) {
  const [status, type, body] = answer(req);
  setTimeout(function () { rsp.writeHead(status, { 'Content-Type': type }); rsp.end(body); }, DELAY_MS);
}).listen(PORT, '127.0.0.1', function () {
  console.log('Fake EBX on http://127.0.0.1:' + PORT + ', ' + ENVS + ' environments, logs of ' + LOG_MB + ' MB growing ' + RATE + ' lines/s in ' + DIR);
  console.log('Add the ' + lines + ' lines of ' + path.join(DIR, 'instances.properties') + ' to the test settings file.');
});
