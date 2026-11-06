# ebx-data-observability (Lite edition)

A standalone Spring Boot service that watches one or many TIBCO EBX environments (dev, test, stage, uat, prod and others). It tells the team when a platform, data or database problem starts, before users notice. Nothing is installed inside EBX: the service uses the EBX REST services, the EBX log folder and a read-only database ping.

| What it watches | How |
|---|---|
| EBX up / down / slow | `/ebx-dataservices/rest/health/v1/check` (no login needed) |
| Repository database up / slow | JDBC connect + `SELECT 1`, using the same connection as `ebx.properties` (PostgreSQL, Oracle, SQL Server, Azure SQL, H2; SAP HANA is not supported) |
| Repository heartbeat slowness | `Long heartbeat update of N ms` in `persistence.log` |
| Scheduler state and failed runs | EBX scheduler REST service |
| Workflow service | EBX workflow REST service |
| Business-critical tables | Row count (`:count`) and last change time (`ebx-metadata.system.update_time`) through the data REST service |
| Errors in the logs | Follows `ebxLog/*.log`, groups errors per file, applies known-issue rules |

The Lite edition provides:

- a live report with the EBX look;
- email and Teams/Slack alerts with de-duplication, repeats, escalation and "resolved" messages;
- known-issue rules that you can add, search and remove;
- Prometheus and OTLP metrics for Grafana, Datadog, Dynatrace, Splunk or Elastic;
- an **MCP server**, so AI assistants (Claude, Copilot, ChatGPT and others) can ask about EBX health;
- optional AI incident summaries.

The Full edition lives on the `full` branch (see `FULL-EDITION.md`).

## Build

You need Java 21 and Maven 3.9 or later.

```
mvn package
```

This produces `target/ebx-data-observability.jar` and runs the unit tests.

## Configure

All settings are in `ebx-data-observability.properties`, in the folder you start from. To use another file, set `OBS_CONFIG=/path/to/file`. The Configuration screen edits the same file. It keeps your comments and writes a `.bak` file next to it. Warnings about the configuration appear on every screen.

Secrets are never written in the file. Use references instead:

- `env:NAME` reads an environment variable;
- `file:/path` reads the first line of a file;
- `vault:secret/path#field` reads HashiCorp Vault KV v2, using `VAULT_ADDR` and `VAULT_TOKEN`.

The minimum to set before the first start (Windows example):

```
set OBS_ADMIN_PASSWORD=choose-one
set EBX_DEV_OBS_PASSWORD=password-of-obs-reader
set OBS_MCP_TOKEN_CLAUDE=long-random-token
```

In EBX, create a user such as `obs-reader` with **read-only** access to the dataspaces you check. The user needs no write rights and no admin role. If no admin password is set, the service prints a one-time password in its log.

Add an environment by adding one `obs.instances[n]` block, or use **Configuration → Add environment**. The wizard has 3 steps: Connect, Test, Key tables.

## Start, stop, restart

| | Windows | Linux / macOS |
|---|---|---|
| Start | `scripts\start.cmd` | `scripts/start.sh` |
| Stop | `scripts\stop.cmd` | `scripts/stop.sh` |
| Restart | `scripts\restart.cmd` | `scripts/restart.sh` |
| As a service | `service/ebx-data-observability.xml` (WinSW) | `service/ebx-data-observability.service` (systemd) |

During development you can also run `mvn spring-boot:run`.

Once it is running, open http://localhost:8090/ and sign in as `admin` or `viewer`.

## Endpoints

| Path | Who | Purpose |
|---|---|---|
| `/` | viewer | Live report, alerts, events, known issues, configuration |
| `/api/v1/...` | viewer (GET) / admin (changes) | Same data as JSON |
| `/actuator/prometheus` | open (set `obs.metrics.prometheus.public=false` to require admin) | Prometheus scrape; metrics start with `ebx_obs_` |
| `/actuator/health` | open | Liveness of the module itself |
| `/mcp` | MCP client token | MCP server (Streamable HTTP, JSON responses) |

### Grafana / Prometheus

```yaml
scrape_configs:
  - job_name: ebx-observability
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ['obs-host:8090']
```

Useful series include:

- `ebx_obs_up`;
- `ebx_obs_health_latency_ms`;
- `ebx_obs_db_latency_ms`;
- `ebx_obs_db_heartbeat_ms`;
- `ebx_obs_table_rows`;
- `ebx_obs_table_age_seconds`;
- `ebx_obs_log_errors`;
- `ebx_obs_alerts_open`.

Each one is labelled with `instance` and `environment`.

For OTLP (Grafana Cloud, Datadog, Dynatrace, Elastic, Splunk), set `obs.metrics.otlp.enabled=true` and `obs.metrics.otlp.endpoint=...`.

### AI assistants (MCP)

The MCP server offers these tools:

- `list_instances`
- `get_fleet_status`
- `get_instance_health`
- `list_alerts`
- `explain_alert`
- `search_events`
- `get_table_checks`
- `list_ignore_rules`
- `summarize_status`
- `propose_ignore_rule`: available only when `obs.ai.mcp.write-tools=true`. A proposal does nothing until an admin approves it.

It also offers one resource per environment and the prompt `daily-health-brief`.

Each client has its own token (`obs.ai.mcp.tokens[n]`). Claude Desktop example, using the `mcp-remote` bridge:

```json
{
  "mcpServers": {
    "ebx-observability": {
      "command": "npx",
      "args": ["-y", "mcp-remote", "http://localhost:8090/mcp", "--header", "Authorization: Bearer ${OBS_MCP_TOKEN_CLAUDE}"],
      "env": { "OBS_MCP_TOKEN_CLAUDE": "same-token-as-the-service" }
    }
  }
}
```

AI summaries (`obs.ai.llm.provider=anthropic|openai|azure-openai|ollama`) send only alert and event text, with emails and secrets masked. They are limited by `obs.ai.summary.daily-token-budget`. With `none`, a built-in summary is used.

## Known issues (ignore rules)

When a message matches a rule, it is still stored and counted, but it does not alert. Each rule has an action:

- `ignore`: no alert;
- `downgrade`: the alert is sent as a warning;
- `count-only`: the message is counted but never alerts.

Every rule needs:

- an owner;
- a reason;
- an expiry date, at most 180 days ahead.

When a rule expires, it stops matching and a warning appears. Rules that would match everything are refused. So are rules that hide "EBX down" or "database down" in production.

You can add, search, test and remove rules on the **Known issues** screen. You can also add a rule from any event with the **Known issue** button. To match an alert rather than a log line, set the rule's source to `alert:<rule>`, for example `alert:table-stale`.

## Notes on EBX REST details

- **Table freshness** first asks EBX to sort on the technical update time. If this EBX version refuses that sort, the service reads the latest `update_time` from a sample of records instead and marks the age as *estimated*. In that case a stale table raises a warning, not a critical alert. You can set `obs.checks[n].date-field` to use a business date field.
- **Scheduler path.** The default is `/ebx-dataservices/rest/scheduler/v1/state`. If your EBX version answers on another path, set `obs.instances[n].scheduler-path`.

## Project layout

```
src/main/java/com/onebx/observability
  config/   properties model, loader/writer, secret references, validation
  ebx/      EBX REST client and response readers
  collect/  probes (health, database, scheduler, workflow, tables), log follower, collection loop
  alert/    alert engine and known-issue rules
  notify/   email and webhook
  metrics/  Micrometer metrics (Prometheus / OTLP)
  store/    DuckDB store (samples, events, alerts, proposals)
  ai/       AI summaries
  mcp/      MCP server
  api/      REST API for the screens
  security/ viewer and admin roles
src/main/resources/static   live report and configuration screens
scripts/, service/          start / stop / restart and service definitions
```
