# Load test (tools/perf)

Measures how fast a running EBX Observability answers while people use it. Node 18 or later, no libraries. Only
GET calls; use it on a test service, never on production.

## 1. A fake EBX

```
node tools/perf/fake-ebx.js --port 18080 --envs 10 --dir ./perf-env --log-mb 20 --lines-per-second 20
```

It answers the health, repository and data calls of each environment (after `--delay-ms`, 20 by default), keeps a
`kernel.log` and a Tomcat `catalina.out` per environment growing, and puts 200 rotated files in each Tomcat log
folder, as on a busy server. It writes `perf-env/instances.properties`: the `obs.instances` lines to add to the
settings file of the service under test (with `obs.interval=10s` for a busy run).

## 2. The load

```
node tools/perf/perf.js --url http://127.0.0.1:48090/ebx-observability --user operator --password '...' --users 20 --seconds 60
```

Each virtual person signs in once (as a browser does; `--basic` sends HTTP basic on every call, as scripts do) and
follows the screens: the Overview every turn, then in turn an environment's charts, Alerts, Events, Configuration and
the Control tab with its logs on. Endpoints the role may not use are left out and listed. The report gives, per
endpoint, the number of calls, the median, the 95th and 99th percentile and the slowest call, then the calls per
second and the errors. `--budget-p95 300` ends with exit code 1 when an endpoint's 95th percentile is over 300 ms.

To see the cost of the service itself, compare its CPU time (`ps -o time= -p <pid>`) before and after a quiet minute.

## Reference run

10 environments checked every 10 s, logs of 20 MB, 20 people for 45 s, a 4-core build machine, `-Xmx512m`:

| endpoint | median | p95 | p99 (ms) |
|---|---|---|---|
| fleet | 4.4 | 18.9 | 45.6 |
| charts | 1.3 | 5.4 | 12.5 |
| alerts | 7.3 | 32.9 | 88.3 |
| events | 11.4 | 30.3 | 76.1 |
| config | 2.7 | 9.6 | 18.1 |
| control | 1.0 | 4.7 | 11.1 |
| control logs, first look | 42.5 | 139.0 | 415.2 |
| control logs, new lines | 4.8 | 14.1 | 34.3 |

About 370 calls a second, no errors; heap in use about 70 to 110 MB; about 5% of one processor while idle.

HTTP basic on every call costs a bcrypt check each time (by design: it slows down password guessing): under the same
load the median was about 450 ms. Scripts that call often should sign in once and keep the session cookie, or use the
metrics token for `/actuator/prometheus`.
