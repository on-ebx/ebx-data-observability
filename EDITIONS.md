# Editions

One code base. The edition is a setting, not a separate build:

```
# lite | full
obs.edition=lite
```

| | **EBX Observability** (`lite`) | **EBX Data Observability** (`full`) |
|---|---|---|
| EBX health check and response time | yes | yes |
| Repository database ping and heartbeat (can be turned off) | yes | yes |
| Workflow service | yes | yes |
| EBX and Tomcat logs, known-issue rules | yes | yes |
| JVM over JMX: heap, GC, threads, Tomcat threads | yes | yes, plus memory pools, collectors, sessions and connection pools |
| Platform facts: EBX, Tomcat and Java versions, max heap, machine RAM | yes | yes |
| Standby failover | yes | yes |
| Alerts, email per environment, webhooks, metrics, MCP, AI | yes | yes |
| Business data health (`obs.checks`): freshness, record counts, picker | no | yes |
| `obs.full.*` features below | no | yes |

The application name follows the edition. Switch with `obs.edition` or **Configuration → Monitoring**; the change applies at the next check, without a restart.

## Intervals and load on EBX

- `obs.interval` (default `5s`): EBX and application-server checks. The workflow service is polled at most every 30 s.
- `obs.data-interval` (default `300s`, 30 s minimum advised): business data checks, full edition only.
- Every call has a time limit, an environment never gets overlapping checks, and any single check slower than `obs.thresholds.slow-check` (default `10s`) raises a `slow-check` warning.
- **Check now** forces every check at once.

## Failover (both editions)

Keys `obs.failover.*`. When the main environment's health check fails `after-failures` times in a row (default 5), the standby is not already up, and (by default) the repository database answers, it runs `start-command` once per `cooldown`. Output goes to `obs.home/logs/failover-*.log`, with a critical notification. It never stops anything. The standby EBX should run with `ebx.repository.ownership.mode=failoverstandby`.

## Full-edition features

| Feature | Keys | What it does |
|---|---|---|
| Deeper database checks | `obs.full.database.*` | Every `interval` (default 5 min), read-only statistics. PostgreSQL uses `pg_stat_activity`; Oracle uses `v$session` and `v$parameter` (needs SELECT on those views); SQL Server and Azure SQL use `sys.dm_exec_*`; H2 uses `INFORMATION_SCHEMA.SESSIONS`. It measures connections against the limit, queries running longer than `long-query`, blocked sessions and database size. Alerts: `db-connections`, `db-long-queries`, `db-blocking`. It is skipped for environments whose database monitoring is off. |
| Archive | `obs.full.archive.*` | Every `interval`, copies new samples, events and alerts from the local DuckDB store into `<prefix>SAMPLES`, `<prefix>EVENTS` and `<prefix>ALERTS` in the given database. The target can be PostgreSQL, Oracle, SQL Server, Azure SQL or H2. Tables are created on first use. |
| On-call | `obs.full.oncall.*` | Critical alerts in the listed `environments` are sent to the on-call tool, and resolved there when they clear. PagerDuty uses Events v2 with a dedup key per alert; Opsgenie opens and closes alerts by alias; ServiceNow creates an incident and resolves the same incident later. |
| Detailed JVM view | `obs.full.jmx.*` | Every `interval` (default 30 s), memory pools, garbage collectors, loaded classes, open files, web sessions, Tomcat request processors and JDBC pools. |
| Companion tools | `obs.full.integrations.*` | Each alert change (opened, escalated, repeated, resolved) is also sent as a Datadog event and/or a Splunk HEC event. Metrics already reach those tools through Prometheus or OTLP. |

Every secret is a reference: `env:`, `vault:` or `file:`. The Configuration screen shows the state of each Full feature, and the validator reports missing or invalid Full settings when `obs.edition=full`.
