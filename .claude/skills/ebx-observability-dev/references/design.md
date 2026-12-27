# Design rules

## Product principles

1. **No false alarms.** A warning or alert is raised only for something a person should act on. Expected work is not a
   problem: long EBX add-on tasks (Match and Merge, data exchange, data quality) are shown as Expected, not counted;
   `obs.thresholds.expected-long-work` lists more. Information that needs no action (a memory forecast, a hint) is shown
   as information, never as a warning. When in doubt, show it in the screen and do not alert.
2. **No load on EBX.** The service watches from the outside: REST, log files, JMX, a read-only database check. Nothing
   is installed inside EBX, the EBX account is read-only, and every check is cheap: batched JMX reads, bounded log reads,
   pools read without being started, thread dumps in two phases (cheap first, details only when needed).
3. **Nothing waits for ever.** Every outside call has a time limit: HTTP bodies with `config/HttpCalls`, JDBC read
   timeouts from `config/ConnectionRules`, file reads on shares with `collect/FileReads` (30 s), JMX with RMI timeouts
   and a watchdog. A slow server makes one check late and says so; it never blocks the others or the screens.
4. **Say what to do.** Every message (alert, advice, validation, error, script output) says what happened and what to
   do, in plain words, with the setting or screen to use.
5. **Simple first.** Screens with many settings open in **Standard** (what most people need, good defaults) with
   **Advanced** for the rest; the Overview starts with the environments only.
6. **Two editions, one code base.** `obs.edition=lite|full`; Full adds business data health, deeper database checks,
   archive and on-call. Check `ObsConfig.isFullEdition()`; never fork code paths by copy.

## Architecture

- Dependencies point one way: `api` / `setup` / `mcp` → services (`collect`, `alert`, `notify`, `store`, `diag`, `ai`)
  → `config`. A controller never calls another controller; shared logic goes into a service (`api/EnvironmentForms`
  and `collect/EnvironmentCheck` serve both the environment wizard and the first-run setup).
- The settings live in one properties file, bound to `config/ObsConfig`; screens change it through
  `config/PropertiesFileEditor` (keeps comments and order). Live changes are picked up through `ConfigService.onChange`.
- History, events, alerts and preferences live in DuckDB (`store/ObsStore`): writes are buffered and flushed in batches;
  reads that the screens need together are done in one query (`ObsStore.seriesOf`).
- One environment's problems never stop the others: each check runs in its own task with a deadline; removed
  environments are cleaned out of every per-environment map (JMX, forecasts, connections, disks, file reads).
- New screens or areas are new small modules (Java controller + page module), not additions to big ones; no file over
  800 lines, no method over 80 (`CodeSizeTest`, `tools/js-check`).

## Alerts and notifications

- One alert per environment and rule key (`AlertEngine.Candidate.ruleKey`). The same problem seen again only raises its
  count; it is not sent again. Rule keys for logs are per file (`log-errors:<file>`), never per line.
- Log errors alert when one check finds at least `obs.thresholds.log-errors` ERRORs in a file; FATAL and
  `OutOfMemoryError` are critical. Log-based alerts close after `obs.alerts.log-quiet-period` without errors.
- Messages follow "fewer, better messages" (README "Alerts and Notifications"): one message per problem (EBX down
  carries its database, memory, logs and data alerts; the same problem in several environments is one message), a wait
  before sending per kind (`obs.notify.wait.<kind>`), grouping (`obs.notify.group-window`), repeats spaced out
  (`obs.notify.repeat-backoff`), an hourly limit per recipient, flapping told once, maintenance windows, acknowledge
  and mute. Where alerts go: destinations and routes (`obs.notify.destinations`, `obs.notify.routes`), per kind of
  alert at once, in the digest (`obs.alerts.warning.digest`) or dashboard only.
- A new kind of alert uses one of the existing kinds (`ebx`, `database`, `memory`, `threads`, `disk`, `license`, `logs`,
  `data`, `failover`, `other`) and its message says what to do and why it matters, in the three languages.
- People control noise with Known issues rules (ignore, count only, downgrade, with an expiry), Dismiss (until worse),
  Hide in What needs attention (1, 3, 7 days or never; back early when worse), mutes, and Turn alerts off per
  environment. A new noise control reuses these instead of a new mechanism.
- Advice in What needs attention comes from `collect/Advisor`: whole sentences with a `ui.adv_*` key, values as `{0}`.

## Performance

- The browser: `/app.js` is joined, made smaller and gzipped once at start (`web/AppScript`, `web/ScriptMinifier`); a
  hidden tab stops refreshing; only charts on screen load; charts of one environment come in one request and are kept
  until a new point is due (`freshFor` in `charts.js`); fonts and images are cached for a week (`web/StaticCaching`).
- The server: short caches for what every browser asks at each refresh (`ApiController` series cache), no work per
  request that can be done once at start, bounded pools and queues, no unbounded maps keyed by user input.
- Measure before and after with realistic data (several environments, a month of history) and give the numbers:
  `tools/perf` (a fake busy EBX and people following the screens, per-endpoint percentiles) for the service, a
  `@Tag("performance")` test for one piece.

## Security

- **Act only when asked (2.0.0 and later):** watching never changes EBX. The control plane is the one place that
  acts (start, stop, restart, CI/CD pipelines): only actions an administrator defined, run by an Operator who asked,
  one at a time per environment, with a time limit, recorded in the audit trail. `obs.control.enabled=false` hides
  and refuses it entirely.
- **Least privilege:** every screen area and endpoint has a permission (read-write, read-only or hidden) checked by
  the server; the screen only follows it. At least one administrator always remains.
- Roles (`access/Role`): Administrator (settings, users, permissions), Operator (the control plane, `/api/v1/control/**`)
  and Viewer (looks). A person has exactly the roles given and may do what each allows (no implied viewer). The
  security chain checks the role of the path (`/api/v1/**` GET for any role, changes for admins, `/api/v1/admin/**`
  admin only); then `access/AreaFilter` checks the permission of the screen area (`access/Area`): hidden answers 403
  to every call, read-only to every change. A new endpoint goes into the paths of its `Area`; a new setting prefix
  into its settings (`ConfigController.writable`). Side effects are never GET.
- Shared answers follow the permissions too: what one call gives several screens (`GET /api/v1/config`) leaves out the
  parts of the areas hidden for the person's roles (`ConfigView.Overview.without`), not only the viewer fields.
- Cross-site changes refused (`SameOriginFilter`: Sec-Fetch-Site, Origin, Referer); session cookie `HttpOnly`,
  `SameSite=Strict`, cookie-only, `Secure` over HTTPS and behind listed proxies; CSP, `nosniff`, `Permissions-Policy`.
- Audit trail (`security/AuditTrail`, Events source `audit`): sign-ins, sign-outs, refused passwords, every change and
  download with account, call, result and address; never request bodies or secret values; kept for
  `obs.store.audit-retention` and never deleted from the screens. New sign-in paths record into it.
- Secrets: `ENC(...)` by default, references (`env:`, `file:`, `vault:`), never logged, returned or sent to the browser
  (a password found on this machine stays on the service); a password typed for a Test uses
  `SecretResolver.protectForCheck` (works before the master key exists); files with secrets are created owner-only
  (`SecureFiles`).
- Viewers and operators never see addresses, accounts, folders, secret references, sign-in settings or recipients.
- JMX to this machine connects through 127.0.0.1 (`collect/LoopbackRmiSockets`).
- The dashboard runs under a path (`obs.server.context-path`, default `/ebx-observability`): pages use relative
  addresses only (`StaticPathsTest`); full addresses shown to people come from `appBase()`.
- SOC 2: the README "SOC 2" section says what the service covers and what the team running it does; keep it true.
