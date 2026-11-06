# Full edition (branch `full`)

`main` is the Lite edition. It is tagged `lite-x.y.z` and gives the best time to value. The `full` branch adds the features below. Full releases are tagged `full-x.y.z`. Changes are merged from `main` into `full` only, never the other way.

Both editions read the same `ebx-data-observability.properties`. The file names the edition with `obs.edition=lite|full`. Full-only keys are ignored by Lite. Each Full feature is a separate Maven module behind an extension point:

| Extension point | Full-edition modules |
|---|---|
| `DatabaseDialect` | Deeper repository checks per database (sessions, locks, replication lag, table growth) for PostgreSQL, Oracle, SQL Server and Azure SQL |
| `MetricSink` | Archive of metrics and events in an EBX-supported database, next to the local DuckDB store |
| `Notifier` | PagerDuty, Opsgenie, ServiceNow; on-call schedules |
| `InstanceLauncher` | Failover: starts a standby EBX (`ebx.repository.ownership.mode=failoverstandby`) when the main one is down |
| `Integration` | Companion mode with Datadog, Dynatrace, Splunk, Monte Carlo, Soda, Bigeye, Acceldata |
| (in-EBX add-on) | Optional EBX module for in-process metrics and theme reading through the EBX API |
