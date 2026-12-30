# ebx-data-observability

An ON EBX accelerator: a standalone Spring Boot service that watches one or many ON EBX environments (dev, test, stage, uat, prod and others). It tells the team when a platform, data or database problem starts, before users notice. Nothing is installed inside EBX: the service uses the EBX REST services, the EBX and Tomcat log folders, JMX and a read-only database ping.

| What it watches | How |
|---|---|
| EBX up / down / slow | `/ebx-dataservices/rest/health/v1/check` (no login needed) |
| Repository database up / slow | JDBC connect + `SELECT 1` on a read-only connection, using the same connection as `ebx.properties`, or, when it has no `ebx.persistence.url`, the JNDI datasource `jdbc/EBX_REPOSITORY` of Tomcat (`conf/context.xml`, `conf/Catalina/<host>/*.xml` or `conf/server.xml`, found from the server log folder) (PostgreSQL, Oracle, SQL Server, Azure SQL, H2; SAP HANA is not supported) |
| Repository heartbeat slowness | `Long heartbeat update of N ms` in `persistence.log` |
| Business-critical tables | Row count (`:count`) and last change time (`ebx-metadata.system.update_time`) through the data REST service |
| Errors in the logs | Follows `ebxLog/*.log`, groups errors per file, applies known-issue rules |
| Application server errors, request rate, HTTP 5xx | Follows the server's log folder: Tomcat, JBoss EAP / WildFly or WebSphere Liberty (see [Application servers](#application-servers-tomcat-jboss-eap-liberty)) |
| JVM memory, GC, threads, CPU, restarts | JMX: heap and old generation after GC, GC time, deadlocked and stuck threads, a memory forecast, the server's request threads and connection pools; the database connections per data source. Local attach (like VisualVM) or a remote JMX connection |

Every edition provides:

- a live dashboard with the EBX look, in a System, Light or Dark theme chosen by each person;
- an environment's **Diagnostics** tab for administrators: stuck-thread analysis, a support bundle, thread dumps, a flight recording and a class histogram (see [Diagnostics](#diagnostics-administrators));
- email and Teams/Slack alerts with de-duplication, repeats, escalation and "resolved" messages;
- known-issue rules that you can add, search and remove;
- Prometheus and OTLP metrics for Grafana, Datadog, Dynatrace, Splunk or Elastic;
- an **MCP server**, so AI assistants (Claude, Copilot, ChatGPT and others) can ask about EBX health;
- optional AI incident summaries;
- three roles (administrator, operator, viewer), named users and per-screen permissions (see [Users, roles and permissions](#users-roles-and-permissions));
- a **control plane** for operators: start, stop or restart EBX and run CI/CD pipelines, with alerts paused and EBX's return followed (see [Control plane](#control-plane-operators)).

What changed in each version, and what to know before upgrading: [Release notes](#release-notes).

## Quick start

The latest version of this module is at [github.com/on-ebx/ebx-data-observability](https://github.com/on-ebx/ebx-data-observability). Developers clone and build it from the source code; platform admins download the ready-to-run release zip.

Both need Java 17 or later (21 recommended) on a machine that can reach your EBX servers, and one free port for the dashboard (48090 by default).

### For developers: clone and build

1. **You need** Java 17 or later (21 recommended) and Maven 3.9 or later. See [Build](#build).
2. **Get the code:** `git clone https://github.com/on-ebx/ebx-data-observability.git`.
3. **Start it:** double-click **Start EBX Observability.cmd** in the `launch` folder (macOS: **Start EBX Observability.command**; Linux: `scripts/start.sh`). The first start builds the application, then opens the browser. See [Start, stop, restart](#start-stop-restart).
4. **Follow the guided setup** at `http://localhost:48090/ebx-observability/setup`: admin password, your EBX servers (found and tested), optional email alerts, then save. It writes `ebx-data-observability.properties` for you. See [First start: guided setup](#first-start-guided-setup).
5. **Open the dashboard** at `http://localhost:48090/ebx-observability/` and sign in as `admin`.

After a `git pull`, **Restart EBX Observability.cmd** rebuilds and runs the new code. To change settings later, use the Configuration screen or edit the settings file (see [Configure](#configure)).

### For platform admins: download the release zip

No Maven and no build: the zip holds the application, the start and stop scripts, the user guide (PDF) and a documented example settings file.

1. **Download** `ebx-data-observability-<version>.zip` from the [releases page](https://github.com/on-ebx/ebx-data-observability/releases) (the latest release is at the top, under **Assets**).
2. **Extract it** where you want it; the zip holds one folder, `ebx-data-observability`. Then start it:

   | System | Extract to (example) | Start |
   |---|---|---|
   | Windows | Right-click the zip, **Extract All**, to `C:\` (gives `C:\ebx-data-observability`) | Double-click `start.bat` in `C:\ebx-data-observability\scripts` |
   | Linux | `unzip ebx-data-observability-<version>.zip -d /opt` | `cd /opt/ebx-data-observability` then `scripts/start.sh` |
   | macOS | `unzip ebx-data-observability-<version>.zip -d /opt` (or double-click the zip in Finder) | `scripts/start.sh`, or double-click **Start EBX Observability.command** in the `scripts` folder in Finder |

   On macOS, the first time, right-click the `.command` file and choose **Open**; if the system still blocks the scripts, run `xattr -dr com.apple.quarantine /opt/ebx-data-observability`.
3. **Follow the guided setup** that opens in the browser (`http://localhost:48090/ebx-observability/setup`), then sign in as `admin`. On a server without a browser, the first start prints a one-time setup address to open from another machine.
4. **Stop, restart, status:** every script is in the `scripts` folder of the package: `stop`, `restart` and `status` (`.bat` on Windows, `.sh` on Linux and macOS) sit next to `start`. To run it as a Windows, Linux (systemd) or macOS (launchd) service, see the `service` folder.

The settings (`ebx-data-observability.properties`) and the data (`observability-data/`) are created in that folder at the first start; to back up or move an installation, copy the whole folder. To upgrade, read the [Release notes](#release-notes), stop the service, replace `ebx-data-observability.jar`, `scripts/` and `service/` with those of the new zip (keep your `start-options.properties` if you changed it) and start again; your settings and data stay. From 1.x, delete the old scripts and `bin/` at the top of the folder: since 2.0.0 they are in `scripts/`. The package read-me (`README.md` in the zip, also at [src/main/dist/README.md](src/main/dist/README.md)) has the details: where Java is looked for, ports, HTTPS and services.

## Editions: one code base, one switch

`obs.edition` in `ebx-data-observability.properties` chooses the edition, and the application name follows it:

| `obs.edition` | Name | What runs |
|---|---|---|
| `lite` (default) | **EBX Observability** | EBX and application-server health: health check, database ping, EBX and server logs, JMX; alerts; standby failover (`obs.failover.*`) |
| `full` | **EBX Data Observability** | Everything in Lite, plus business data health (`obs.checks`, picked from a dataspace / dataset / table browser), the detailed JVM view, deeper database checks, archive, on-call and companion tools (`obs.full.*`) |

Platform checks run every `obs.interval` (default 5 s); data checks every `obs.data-interval`: 1 min, 5 min (default), 30 min, 1 h, 6 h or 24 h, chosen in **Configuration → Monitoring** (`1m`, `5m`, `30m`, `1h`, `6h`, `24h` in the file). Any check slower than `obs.thresholds.slow-check` (default 10 s) raises a warning. Switch the edition in **Configuration → Monitoring** or in the file; no restart needed.

### Full-edition features (`obs.full.*`)

| Feature | Keys | What it does |
|---|---|---|
| Deeper database checks | `obs.full.database.*` | Every `interval` (default 5 min), read-only statistics. PostgreSQL uses `pg_stat_activity`; Oracle uses `v$session` and `v$parameter` (needs SELECT on those views); SQL Server and Azure SQL use `sys.dm_exec_*`; H2 uses `INFORMATION_SCHEMA.SESSIONS`. It measures connections against the limit, queries running longer than `long-query`, blocked sessions and database size. Alerts: `db-connections`, `db-long-queries`, `db-blocking`. It is skipped for environments whose database monitoring is off. |
| Database space | `obs.full.database.reclaim-interval`, `reclaim-note-mb` | Every `reclaim-interval` (default 1 h), estimates how much space the EBX tables could give back, from read-only statistics. See [Database space](#database-space-full). |
| Archive | `obs.full.archive.*` | Every `interval`, copies new samples, events and alerts from the local DuckDB store into `<prefix>SAMPLES`, `<prefix>EVENTS` and `<prefix>ALERTS` in the given database. The target can be PostgreSQL, Oracle, SQL Server, Azure SQL or H2. Tables are created on first use. |
| On-call | `obs.full.oncall.*` | Critical alerts in the listed `environments` are sent to the on-call tool, and resolved there when they clear. PagerDuty uses Events v2 with a dedup key per alert; Opsgenie opens and closes alerts by alias; ServiceNow creates an incident and resolves the same incident later. |
| Detailed JVM view | `obs.full.jmx.*` | Every `interval` (default 30 s), memory pools, garbage collectors, loaded classes, open files, web sessions, Tomcat request processors and JDBC pools. |
| Companion tools | `obs.full.integrations.*` | Each alert change (opened, escalated, repeated, resolved) is also sent as a Datadog event and/or a Splunk HEC event. Metrics already reach those tools through Prometheus or OTLP. |

Every secret is a reference: `env:`, `vault:` or `file:`. The Configuration screen shows the state of each Full feature, and the validator reports missing or invalid Full settings when `obs.edition=full`.

### Dashboard

- KPI tiles: environments up, critical alerts, warnings, and business data health (Full) or JVMs monitored (Lite).
- Environment cards: the name opens EBX in a new tab; the ⓘ next to a status explains why it is not OK and how to fix it.
- Click a card to drill down: EBX, application server and Java versions, max heap, machine RAM, live charts (5 min by default; 1 h, 2 h, 5 h, 12 h, 1 day, 7 days, 1 month), and how long each check took. Click a chart to enlarge it. A-/A+ zoom the page.
- A card added a moment ago (by the first-run setup or **Add environment**) is highlighted on the Overview, the first one with a note saying that a click shows its details and a second click hides them. The highlight goes when the card is clicked or with **Got it**; it is remembered in the browser only.

### Alerts and Notifications: email, Teams, Slack and webhooks

**Configuration → Alerts and Notifications** says where alerts go. Email and webhooks are both optional: with no destination, alerts are shown on the dashboard only.

- **Where alerts go:** a card per destination with its kind, its address and its last result (**Works**, **Failed** with the reason, or **Not tested**). **Add destination** opens a short wizard: pick **Email**, **Microsoft Teams**, **Slack** or **Other webhook**, follow the steps it shows, paste the address, **Send a test**, then **Save** (offered once the test worked). **Test**, **Edit** and **Remove** are on each card.
- **Who gets what:** a row per environment type in use and a row for **All other environments**, with the destinations to tick for critical alerts and for warnings. A type left as it is follows **All other environments**; a cell with nothing ticked means the dashboard only. The first destination added gets everything to start with.
- **Delivery:** the warning digest (warnings sent by email are grouped), how often an alert still open is sent again, whether a message goes out when an alert clears, and the mail server (needed by email destinations only).

What each kind gets:

| Kind | Address | Message |
|---|---|---|
| Email | one or more addresses | the subject and the full text; warnings grouped in the digest |
| Microsoft Teams | a Teams **Workflows** address (*Post to a channel when a webhook request is received*): `…logic.azure.com/…` or `…powerplatform.com/…` | an Adaptive Card: the summary in red, amber or green, the text, and the environment, rule and alert id |
| Slack | an incoming webhook, `https://hooks.slack.com/services/…` | a message with a coloured bar, the text and a line with the environment, rule and alert id |
| Other webhook | any address that takes a JSON post (Google Chat, Mattermost, your own script) | `{"text": …, "subject", "severity", "kind", "environment", "rule", "alertId"}` |
| Teams (older connector) | `…webhook.office.com/…` | a MessageCard; these connectors are being retired by Microsoft, so prefer Workflows |

The kind is told from the address as it is pasted. Webhook addresses are kept like passwords (encrypted, or an `env:`, `file:` or `vault:` reference) and never shown again; viewers see the destinations and routes, without addresses. Every send has a time limit and runs on two sender threads with a bounded queue, so a slow or unreachable tool never holds the checks back; a webhook that answers 429 or 5xx is tried once more (after its `Retry-After`, at most 10 seconds). Each delivery and failure is in **Events** (source `notify`).

```
obs.notify.destinations[0].name=Ops email
obs.notify.destinations[0].type=email
obs.notify.destinations[0].to=ebx-oncall@company.com
obs.notify.destinations[1].name=Prod Slack
obs.notify.destinations[1].type=slack
obs.notify.destinations[1].webhook-url=ENC(...)
obs.notify.routes[0].environment-type=prod
obs.notify.routes[0].critical=Ops email, Prod Slack
obs.notify.routes[0].warning=Prod Slack
obs.notify.routes[1].environment-type=*
obs.notify.routes[1].critical=Ops email
```

| Setting | Meaning |
|---|---|
| `obs.notify.destinations[n].name` | Unique name, used by the routes (no commas) |
| `obs.notify.destinations[n].type` | `email`, `teams` (Workflows), `slack`, `webhook` or `teams-legacy`; empty = told from the address |
| `obs.notify.destinations[n].to` | Email: the addresses, comma separated |
| `obs.notify.destinations[n].webhook-url` | The webhook address; a secret (`ENC(...)`, `env:`, `file:`, `vault:`) |
| `obs.notify.routes[n].environment-type` | An environment type, or `*` for every other type |
| `obs.notify.routes[n].critical`, `.warning` | Destination names, comma separated; empty = dashboard only. With destinations and no route at all, each destination gets everything |
| `obs.alerts.warning.digest` | Warnings sent by email are grouped, at most this often (15m) |
| `obs.alerts.renotify` | An alert still open is sent again after this long (30m) |
| `obs.alerts.send-resolved` | Also send a message when an alert clears (true) |
| `obs.mail.host`, `.port`, `.from`, `.user`, `.password` | The mail server: 587 with STARTTLS by default, 465 uses SSL from the start, 25 for a company relay. With a user, STARTTLS is required and the server's certificate must name it, so the password never travels in plain text |

#### Standard and Advanced

The screen opens in **Standard**: where alerts go, who gets what and how often (digest, repeat, a message when an alert clears), on one page, with sensible defaults for everything else. **Advanced** (`obs.notify.mode=advanced`) adds people and on-call rotas, maintenance windows, delivery per kind of alert, the finer options, and the checking tools. The screen is a list of numbered sections in setup order (**Where alerts go**, **People and on-call**, **Who gets what**, **When and how often**, **Fewer, better messages**, **Check before it happens**): one is open at a time, each closed one shows a one-line summary, its number turns green once it is set up, **Continue** opens the next, and **Open all** shows everything at once. Who gets what is a compact table: a row per environment type, names to tap for critical alerts and for warnings. Switching back to Standard keeps the advanced choices in the settings file, unused, until Advanced is chosen again. People, rotas and the destinations' languages are edited as cards in a small dialog; routes are coloured chips to tap.

#### Fewer, better messages

Messages are built so a person can act on them, and so a bad hour does not fill an inbox:

- **One message per problem.** While EBX of an environment is down, its database, memory, threads, logs and data alerts are told inside the *EBX is down* message; one still open when EBX answers again is sent then. The same problem opening in several environments within the gathering time (`obs.notify.group-window`, 30 s) is one message per recipient, listing the others (`[CRITICAL] PROD Sales +2: …`). An address in two destinations gets one email.
- **Wait before sending** per kind of alert (`obs.notify.wait.<kind>`): an alert that clears within that time is never sent. Repeats of an open critical alert are spaced out (30 min, 1 h, 2 h, 4 h, then daily) and stop once someone acknowledges it.
- **What to do and why it matters** in every message, in English, French or Spanish (per destination or person), with links to the environment and the alert, and **Acknowledge** and **Mute for me** buttons when `obs.server.public-url` is set. The links open a page that asks to confirm after sign-in, so a mail scanner following them changes nothing. Emails are HTML with a plain-text part, threaded per alert (one conversation from open to cleared), with subjects like `[CRITICAL] PROD Sales: EBX Sales is down` and `X-EBX-Severity`, `X-EBX-Environment`, `X-EBX-Rule`, `X-EBX-Kind` and `X-EBX-Alert-Id` headers for mail rules. The warning digest is grouped by environment, each alert once with its latest state.
- **Per kind of alert, per environment type:** **At once**, **In the digest** or **Dashboard only** (**By kind of alert** in Who gets what). Ready-made setups (**Critical only**, **Production first**, **Everything to everyone**), **Copy from** another row, and mail server presets (Microsoft 365, Gmail, Amazon SES, SendGrid, a local relay).
- **Check before it happens** (administrators): **Who would get this?** for any environment and alert, a **Preview** of the message in each form and language, and **Send a sample** for real. The **Delivery log** lists every message of the last 48 hours; a destination that failed 3 times in a row is flagged on its card. The **Noise report** lists the kinds of alert that sent more than 20 messages in 7 days, with a fix in one click (digest, then dashboard only).
- **Ownership:** **Acknowledge** on the Alerts screen or from a message (every signed-in person). An alert that opens 4 times in an hour is *flapping*: one message says so, then it is quiet until it settles. Over 20 messages in an hour to one destination or person, the next ones come as one summary every 15 minutes. **Maintenance windows** (once, or weekly like `SUN 02:00-04:00`) send nothing for their environments; alerts still open at the end are sent then.
- **People and on-call:** a people list (`obs.people`) usable in the routes like destinations; **on-call rotas** (daily or weekly turns): a critical alert goes to the person on call and, not acknowledged within 15 minutes, to the next person, then to the manager. **My notifications** (the bell next to your name) shows what you get and lets you set your language, quiet hours (warnings wait; critical alerts still reach you unless you choose otherwise), the weekly health summary, and mutes for an environment, a rule or one alert. A **weekly health summary** (`obs.notify.weekly-summary`, Monday 08:00) goes to the destinations and people that ask for it. With `obs.notify.ai-summary=true` and AI set up, critical messages get a short AI summary within the daily token budget.

| Setting | Meaning |
|---|---|
| `obs.notify.mode` | `standard` (default: destinations, routes, digest and repeat; every other notification setting at its default) or `advanced` |
| `obs.server.public-url` | The address people open this service with, for the links in messages, with its path when `obs.server.context-path` is set; empty = no links |
| `obs.notify.routes[n].delivery.<kind>` | `now`, `digest` or `dashboard` for one kind of alert (`ebx`, `database`, `memory`, `threads`, `disk`, `license`, `logs`, `data`, `failover`, `other`) |
| `obs.notify.destinations[n].language`, `.weekly-summary` | The language of its messages (`en`, `fr`, `es`); gets the weekly summary |
| `obs.notify.wait.<kind>` | Wait before the first message of that kind of alert (0) |
| `obs.notify.group-window` | New alerts are gathered this long to group them (30s; 0 = at once) |
| `obs.notify.repeat-backoff` | Repeats spaced out, then daily (true) |
| `obs.notify.hourly-limit` | Most messages per destination or person in an hour, then a summary every 15 minutes (20; 0 = no limit) |
| `obs.notify.flapping` | Openings in an hour that make an alert flapping (4; 0 = off) |
| `obs.notify.maintenance[n].environments`, `.weekly`, `.start`, `.end`, `.reason` | Maintenance windows: ids or types (or `*`), weekly days and hours, or once from start to end (`yyyy-MM-ddTHH:mm`) |
| `obs.people[n].name`, `.email`, `.login`, `.language`, `.quiet-hours`, `.manager`, `.weekly-summary` | The people list; `login` is the sign-in name, for My notifications |
| `obs.notify.rotas[n].name`, `.people`, `.rotate`, `.start`, `.escalate-after`, `.manager` | On-call rotas: people in turn order, `daily` or `weekly`, the first turn's start, the wait before escalating (15m) |
| `obs.notify.weekly-summary`, `obs.notify.language`, `obs.notify.ai-summary` | The weekly summary time (`MON 08:00`, `off`), the default language of messages (`en`), the AI summary (false) |

**Older settings.** While no destination is set, `obs.environments.<type>.alerts.*`, `obs.alerts.critical.email`, `obs.alerts.warning.email` and `obs.alerts.webhook.*` are read the same way: one email destination per address list (**Email**, **Email 2**, …), **Webhook** for the webhook, and a route per environment type, so nothing changes until someone saves the screen; it then writes them in the form above and removes the older lines. The first-run setup has its own **Alerts** step, with ready settings for Microsoft 365, Google Workspace or a company relay, and **Send a test email** before anything is saved.

### Turning alerts off for one environment

Alerts are on for every environment by default. An administrator can turn them off for one environment, for example during maintenance or a known outage, with **Turn alerts off**. The button is on the environment's detail view and in **Configuration → Environments**.

- **Duration:** 1 hour, 4 hours, 8 hours, 24 hours, 3 days, 1 week, or until turned back on. After a timed period they come back on by themselves.
- **Reason:** optional.
- **While off:** the environment is still checked and its status still shows. No alert is opened or sent, and alerts already open are closed without a message.
- **On the card:** an **Alerts off** badge, a dashed frame, a note with who, until when and why, and what would have been raised.
- **History:** each change is written to Events.
- **In the settings file:** `obs.instances[n].alerting.enabled=false` with `alerting.off-until`, `off-by`, `off-at` and `off-reason`.

### Dismissing a warning

On the **Alerts** tab, an administrator can **Dismiss** an open warning, one at a time, for example a disk known to be nearly full that is already being dealt with.

- **While its problem lasts:** the warning stays dismissed. No reminder is sent, it is left out of the open alerts and of the environment's warning count, so the card goes back to green when nothing else is wrong. It is still updated (last seen, checks), and the **Dismissed** filter shows it with who dismissed it and when.
- **When the problem clears:** it is resolved as usual. The history keeps who dismissed it.
- **If it turns critical:** it opens again, and the critical alert is sent as usual. Critical alerts cannot be dismissed: use a known issue or **Turn alerts off** for those.
- **Open again** puts a dismissed warning back among the open alerts (no message is sent again).
- Dismissed warnings are kept over a restart of the service. Each dismissal is written to Events.

### Hiding an item of What needs attention

Each item under **What needs attention** in an environment's details has a **Hide** link (it shows when the mouse is on the item; always on touch screens). Choose **1 day**, **3 days**, **7 days** or **Never**, for **This environment** or **All environments**:

- **For everyone or only for me:** an administrator hides an item for everyone looking at the dashboard (or, choosing **Only for me**, for themselves); a viewer hides it for themselves only.
- **Back early if it gets worse:** a hidden item shows again before its date when its level goes up (a note becomes a warning, a warning serious), or when its figure at least doubles (5 stale connections become 20, say).
- **Hidden (n):** a fold at the bottom lists the hidden items of the environment, until when, for which environments, who hid them (or "only for you"), and whether one came back because it got worse. **Show again** brings one back (administrators for items hidden for everyone; anyone for their own).
- An item is told by its wording, figures left out, so "6 connections ... idle" and "8 connections ... idle" are the same item, and items about different data sources or tables are not.
- Hiding changes only this list: alerts, emails, the status of the cards and the AI summary stay as they are. Hidden items are kept over a restart, dropped when their date passes, and each hide and show is written to **Events**.

### Enterprise LLM

`obs.ai.llm.provider=openai-compatible` with `endpoint`, `api-key`, optional `proxy`, `headers.<name>`, `timeout`, `reasoning-effort` and `allow-log-text=false` to keep log text out of prompts. **Configuration → AI → Test connection** checks the connection; an error answer says what it means (key refused, model not found, quota reached) with the provider's own message.

### Setting up AI summaries

**Configuration → AI** works in four steps:

1. **Quick setup:** pick Google Gemini or Groq (free tiers), OpenRouter (free and paid models), Anthropic, OpenAI, Ollama (on your own server), or a company gateway. The provider and endpoint are filled in, with a link to get a key.
2. **API key:** paste it. It is saved encrypted, like the other passwords.
3. **Load models:** the service asks the provider which models it offers right now, so the list is always current: no model name is built in. Only models that write text and read at least 8 000 tokens are listed: speech, image, embedding and moderation models, and models the provider has switched off, are left out. The three that fit summaries best (light and fast, reading 32 000 tokens or more, not a preview) are marked **Recommended** and come first; the others follow newest first. **Free** marks a model with no price, a free tier, or your own server. **Free only** and a search box narrow the list; when no model is chosen yet, the first recommended one is picked.
4. **Test connection** uses the settings as typed, before they are saved; **Save** is offered once a test worked (changing the provider, model, endpoint, key or an advanced setting asks for a new test).

**Set up step by step** opens the same steps as a wizard: provider, key and model (the list above), test, then **Save**, offered once the test worked. Proxy, timeout, reasoning effort, Azure api-version and gateway headers are under **Advanced**. At the top, a status line says whether AI summaries are on, the provider and model, the last answer, the share of today's token budget used, and the last error. Azure OpenAI does not list its deployments: type the deployment name.

**Backup model** (`obs.ai.backup.*`, the same settings as `obs.ai.llm.*`): asked when the main model fails (rate limit, quota, overloaded, unreachable), for example a free cloud model first and Ollama behind it. Add it with **Add a backup model** (the same wizard, tested before it is saved). The summary says which model answered, and the status line shows the backup and whether the last answer came from it. Its proxy is the main model's unless it has its own. When both fail, the built-in summary is shown with both errors.

| Quick setup | Provider and endpoint | Key |
|---|---|---|
| Google Gemini (free tier) | `openai-compatible`, `https://generativelanguage.googleapis.com/v1beta/openai`, reasoning effort `low` | [Google AI Studio](https://aistudio.google.com/apikey) |
| Groq (free tier) | `openai-compatible`, `https://api.groq.com/openai/v1` | [GroqCloud console](https://console.groq.com/keys) |
| OpenRouter (free and paid models; **Free only** ticked) | `openai-compatible`, `https://openrouter.ai/api/v1` | [OpenRouter](https://openrouter.ai/settings/keys) |
| Anthropic | `anthropic` | [Anthropic Console](https://console.anthropic.com/settings/keys) |
| OpenAI | `openai` | [OpenAI platform](https://platform.openai.com/api-keys) |
| Ollama (on your own server) | `ollama`, `http://<server>:11434` (`ollama pull llama3.1`, then Load models) | none |

- **Privacy:** free cloud tiers may use what is sent to improve their models. Quick setup turns **Allow log and alert text to be sent** off for them; only alert titles, statuses and figures go out. Ollama keeps everything on your network.
- **Limits:** free tiers allow a few requests a minute and a day. When one is reached, or the service is busy, the summary falls back to the built-in text with a note saying why (for example *HTTP 503: the service is overloaded*), and **Test connection** says the same.
- **Model names change:** if a model is refused or retired, click **Load models** again and pick a current one.
- **Reasoning effort** (`obs.ai.llm.reasoning-effort`: `none`, `minimal`, `low`, `medium`, `high`): thinking models such as Gemini can otherwise spend all of `obs.ai.llm.max-tokens` (600) thinking and answer nothing. Leave it empty for models without thinking.

## Build

You need Java 17 or later (21 recommended) and Maven 3.9 or later. The code is compiled for Java 17, so the jar runs on 17, 21 and later; CI builds and tests it on both 17 and 21.

```
mvn package
```

This produces `target/ebx-data-observability.jar` and runs the unit tests.

### Releasing

When the release is merged to main and its build has passed, run `scripts\release.cmd` (Windows) or `scripts/release.sh` (Linux, macOS). It releases main as it is on GitHub, not the branch checked out:

- the version is `<version>` of `pom.xml` on main (not a `-SNAPSHOT`), the tag `v<version>`, and its notes the `## <version>` section of [docs/release-notes.md](docs/release-notes.md);
- it stops, changing nothing, when the tag already exists, the notes are missing, the local main has commits not pushed, or the last build of main failed;
- after you confirm, it tags main, pushes the tag and, with the GitHub CLI (`gh`) signed in, creates the release on the [releases page](https://github.com/on-ebx/ebx-data-observability/releases) with those notes and the release zip built from the tag. Without `gh` it prints the address to create the release by hand.

`--yes` skips the question; `--no-github` only tags and pushes.

## Tests

`mvn clean install` runs the tests in two phases:

| Phase | Tests | What they cover |
|---|---|---|
| `test` (surefire, `*Test`) | `ConfigBindTest`, `ConfigValidatorTest`, `PropertiesFileEditorTest`, `IgnoreRuleServiceTest`, `AlertEngineTest`, `EbxJsonTest`, `LogTailerTest`, `AppServerTest`, `StartupStatusTest`, `RedactionTest`, `NotificationFormatTest`, `DiskProbeTest`, `DeepDatabaseProbeTest` | Properties binding (Lite and `obs.full.*`), configuration warnings, file editing that keeps comments, known-issue rules, the alert life cycle and the JVM / Tomcat / database alerts, EBX response parsing, EBX / Tomcat / JBoss / Liberty / access log parsing, recognizing each application server and reading its JMX figures, the STARTING status of an EBX that is starting, AI redaction, the disk checks (space, read time, write test that never writes in EBX folders), the read-only database space statements |
| `integration-test` + `verify` (failsafe, `*IT`) | `CollectorIT`, `JmxIT`, `ApplicationIT` | Full collection cycles against a fake EBX: Lite checks, Tomcat and JBoss logs and HTTP 5xx; deeper database checks and archive on H2, failover. Also remote JMX against a test JMX port, and the whole service on a random port (roles, report API, edition switch, known-issue API, saved views and the series of several environments, Prometheus, MCP) |

The harness lives in `src/test/java/com/on/ebx/observability/harness`:

- `FakeEbx` is a small HTTP server that answers the EBX REST calls, with routes the tests can change.
- `TestEnv` writes a temporary properties file and builds the services without Spring.

The tests never touch a real EBX, database or your own `ebx-data-observability.properties`. A coverage report is written to `target/site/jacoco/index.html`. To skip the integration tests, use `-DskipITs`; to skip all tests, use `-DskipTests`.

**On GitHub:** `.github/workflows/build.yml` runs `mvn -B verify` (unit and integration tests, enforcer rules) on Java 17 and on Java 21, and the page-module check (`tools/js-check`), on every pull request and on `main`, and keeps the release zip as a build artifact. Dependabot (`.github/dependabot.yml`) opens weekly pull requests for newer Maven libraries and GitHub Actions; H2 stays at the version of the EBX 6.3 server.

Tests in the normal build check behaviour only, never speed, so a busy or slow machine cannot fail it. Speed budgets are tagged `@Tag("performance")` (for example `ObsStorePerformanceIT`) and run only on request:

```
mvn verify -Pperformance
mvn verify -Pperformance -Dobs.perf.rowsPerSecond=5000   (a lower budget for a slow machine)
```

`LogTailPerformanceIT` (the last 1000 lines of a 20 MB log, `-Dobs.perf.tailMillis`) runs with them.

**Load test of a running service** (`tools/perf`, Node 18 or later, no libraries): `fake-ebx.js` plays several busy EBX environments whose logs keep growing and writes their `obs.instances` lines; `perf.js` then has virtual people follow the screens (Overview, charts, Alerts, Events, Configuration, Control with its logs on) and reports, per endpoint, the median, 95th and 99th percentile and the slowest call. Only GET calls; never point it at a production service. See [tools/perf/README.md](tools/perf/README.md).

```
node tools/perf/fake-ebx.js --envs 10 --dir ./perf-env
node tools/perf/perf.js --url http://127.0.0.1:48090/ebx-observability --user operator --password '...' --users 20 --seconds 60 --budget-p95 300
```

**Security checks of a running service** (`tools/pentest/pentest.mjs`, Node 18 or later, no libraries): signs in as an admin and a viewer and checks what must be refused: calls without sign-in, admin calls as a viewer, addresses in what viewers read, requests from other sites, sign-out by GET, security headers, error texts, paths outside the service, `TRACE`, large bodies, open redirects and password guessing with a changing `X-Forwarded-For`. `--destructive` also checks that a deleted user loses their session and that the setup cannot be reopened (it deletes every environment). Exit code 1 when a check fails. Only on a test service: the password-guessing check blocks the address for 15 minutes, so run it last.

```
node tools/pentest/pentest.mjs --url http://127.0.0.1:48090/ebx-observability --admin 'admin:...' --viewer 'viewer:...' [--destructive]
```

Rule for new tests: do not assert on elapsed time in a `*Test` or `*IT`; put timing checks in a test tagged `performance`, or compare against something measured on the same machine.

## Configure

All settings are in `ebx-data-observability.properties`, in the folder you start from. To use another file, set `OBS_CONFIG=/path/to/file`. The file is split into 16 numbered sections, each explained in place; commented `#obs....` lines are examples you switch on by removing the `#`. The Configuration screen edits the same file and keeps your comments (a setting switched on from a screen replaces its commented example). Warnings about the configuration appear on every screen.

Every Configuration tab but **Environments**, **Data health** and **Properties file** opens in **Standard**, its essentials; **Advanced** shows everything, as numbered sections that open one at a time with a one-line summary. On **Alerts and Notifications** and **Monitoring** the choice is a setting (`obs.notify.mode`, `obs.thresholds.mode`); on the other tabs it only changes what is shown, and the **Advanced** choice counts the settings there that differ from their defaults.

**Configuration → Properties file** shows the whole file as text, colour-coded as you type: setting names, values (numbers and durations, true or false, addresses, `ENC(...)` and `env:` / `file:` / `vault:` references each in their own colour), comments, section titles, `(restart)`, and commented examples in grey. After **Validate and save**, the lines of the settings that got a warning or an error are marked in amber or red. The colouring is done in the browser on the text box itself (no library), so typing, copy and paste and undo work as in any text box.

### Passwords: always encrypted

Every password in the settings file is stored encrypted, as `ENC(v1:...)`, or is a reference to where it is kept. There is no plain text mode: a password typed on a screen or in the guided setup is encrypted before it is saved, and one written by hand in plain text (`obs.instances[0].password=s3cret`) is not used until it is encrypted, which the service does at its next start or when settings are saved from the screens. `obs.secrets.mode` of an older settings file is no longer used (the configuration check says so).

A password may also be a reference: `env:NAME` (environment variable), `file:/path` (first line of a file, which may itself hold an `ENC(...)` value) or `vault:secret/path#field` (HashiCorp Vault KV v2, using `VAULT_ADDR` and `VAULT_TOKEN`). For the most sensitive passwords in production, a reference to a secret store is better still.

`ENC(...)` values use AES-256-GCM with a key derived (PBKDF2-HMAC-SHA256, random salt per value) from the **master key**. The master key is never in the properties file: `obs.secrets.master-key` points at it (`env:...`, `file:/path` or `vault:...`). When it is not set, the service uses the environment variable `OBS_MASTER_KEY` if it is set, otherwise the key file `obs.home/secrets/master.key`.

What happens at start, with nothing to do:

1. With no key yet, the service creates `obs.home/secrets/master.key` (readable only by the service account) and writes `obs.secrets.master-key=file:...` in the settings file.
2. Every plain password in the settings file is encrypted, and the log says how many. A file written by hand with plain passwords is therefore protected at the next start; the Configuration screens and the guided setup save passwords encrypted at once.
3. The service never makes a new key when the file already holds `ENC(...)` values without their key, or when the key named in `obs.secrets.master-key` is missing: it reports the problem on every screen instead, so no password is lost.

To use your own key instead of the automatic file: Configuration → Passwords → **Create a master key file**, `scripts\encrypt.cmd genkey C:/secure/master.key`, or set `OBS_MASTER_KEY` to the output of `scripts\encrypt.cmd genkey`, before the first start.

To encrypt one value by hand: Configuration → Passwords → **Encrypt one password**, or `scripts\encrypt.cmd` (asks for the password without showing it) and paste the `ENC(...)` text. `scripts\encrypt.cmd verify "ENC(...)"` checks a value against this machine's key.

**Fixing a password that cannot be used:** Configuration → Passwords lists every password in the configuration with whether it can be used on this server. When it cannot, the list says why, for example "the environment variable OBS_LLM_API_KEY is not set for the service", "the file ... does not exist", or "encrypted with another master key". **Fix** (or **Change** on any row) opens an editor in the row:

- **Type the password:** it is stored as `ENC(...)`.
- **Enter a reference instead:** `env:`, `file:` or `vault:`. It is kept as written, and the list shows at once whether it can be used.
- **Remove:** takes the setting out of the file, for a feature you do not use. The admin password can only be changed, not removed.

The change applies at once, without a restart.

Back up the master key: without it, `ENC(...)` values cannot be read. Key files made by the service or `encrypt genkey` are readable only by the account that creates them (`rw-------` on Linux and macOS, an owner-only access list on Windows) from the moment they exist; on Linux and macOS the settings file is written `rw-------` too. Moving the configuration to another server means moving the key too (the Passwords screen shows a short fingerprint to compare).

The minimum to set before the first start (Windows example):

```
set OBS_ADMIN_PASSWORD=choose-one
set EBX_DEV_OBS_PASSWORD=password-of-obs-reader
set OBS_MCP_TOKEN_CLAUDE=at-least-32-random-characters
```

The EBX user is used only by the data health checks of **EBX Data Observability** (`full`): **EBX Observability** (`lite`) makes no call that needs a login, and the user can be left empty. For `full`, create a user in EBX such as `obs-reader` with **read-only** access to the dataspaces you check. The user needs no write rights and no admin role. If EBX refuses it, one "refused the monitoring user" alert is raised for the environment (not one per table).

| Check | EBX permission |
|---|---|
| EBX up / down (health check) | None; no login is used |
| Key tables | Read access to each dataspace and dataset in `obs.checks` |

1. Create the user in Administration → Users.
2. Give it a role such as `Observability reader`.
3. Give that role read-only access on the monitored dataspaces.
4. Set the password environment variable named in `obs.instances[n].password`.

HTTP 401 answers in the server's access log mean EBX does not recognise the user or the password. If no admin password is set, the service writes a one-time password to `obs.home/secrets/initial-admin-password.txt`, readable only by the account that runs it (never to the log), and deletes that file once an admin password is set.

The connection is read-only and runs only `SELECT 1`. When `ebx.properties` has no `ebx.persistence.url`, the module reads the `jdbc/EBX_REPOSITORY` datasource from Tomcat's `context.xml` or `server.xml` (including a `ResourceLink` to a global resource and `${...}` from `catalina.properties`); the wizard's **Find EBX on this machine** fills the JDBC URL and user from it, and takes the password too, without showing it (see below). If it cannot be read, the wizard marks the JDBC fields to fill in.

**SQL Server with Windows sign-in (`integratedSecurity=true`).** The JDBC URL of the repository may use Windows sign-in instead of a user and password. The SQL Server driver of this service then needs Microsoft's native library `mssql-jdbc_auth-<driver version>.x64.dll` (from Microsoft's JDBC driver download, `auth\x64` folder; the version must match the `mssql-jdbc` jar in `BOOT-INF/lib` of `ebx-data-observability.jar`). It cannot be loaded from inside the jar: put it in a folder without spaces and add `-Djava.library.path=<that folder>` to `java-options=` in `launch/start-options.properties` (and to the Java options of the Windows service), or copy it into the `bin` folder of the Java that runs the service. It then signs in as the Windows account that runs this service, which needs a login with read access to the EBX database. Otherwise give a SQL Server user and password in the wizard's JDBC fields.

**A password found on this machine is never shown.** The service keeps the database password it read from the server's settings and sends the browser only a reference to it (`found:` and 32 hexadecimal digits). The **Database password** box stays empty with *found on this machine, hidden* and has no show button. **Test** and **Save** turn the reference back into the password on the service, and the save writes it encrypted like any typed password. The reference works only in the session that asked for it, for 10 minutes, and is dropped after the save, when the wizard is closed, at sign-out or when the session ends; it is never written to disk. Typing a password replaces the found one, and what you type can be shown with the eye button. Only administrators (or the first-run setup on this machine) may look for EBX, and the audit trail records that the saved password came from the server's settings, never its value.

**Accepted database addresses.** Only `jdbc:postgresql:`, `jdbc:oracle:`, `jdbc:sqlserver:` and `jdbc:h2:`, without the parameters that load a class, run a script or write a file while connecting (H2 `INIT=`, PostgreSQL `socketFactory`, `sslfactory`, `loggerFile`, SQL Server `trustManagerClass` and the like). This holds wherever the address comes from: the settings, `ebx.properties` or the server's datasource. A refused address shows as an error on the environment and in Configuration, and no connection is made. In the same way, `jmx.client-jar` loads only the JBoss EAP / WildFly client (`jboss-client.jar` or `wildfly-client-all*.jar`).

Database monitoring is on by default. To keep the module away from an environment's repository database, set `obs.instances[n].database.enabled=false`, or untick **Monitor the repository database** in the wizard. The ping and the heartbeat alerts then stop for that environment; everything else keeps working.

### EBX versions: 5.9, 5.10 and 6.x

The service works with EBX 6.x and with EBX 5.9 (checked against 5.9.27) and 5.10. It finds out which on the first check and adapts:

| What | EBX 6.x | EBX 5.9 and 5.10 |
|---|---|---|
| Is EBX up | `rest/health/v1/check` (no login) | no health service: `/ebx/?repositoryInformationRequest=state` (no login), `O` = up |
| Data health (business tables, Full) | `<table>:count`, sort on `ebx-metadata/system/update_time` | not supported: these versions lack the REST services it needs (`:count`, sorting on the update time, listing dataspaces and datasets). The dashboard and the Data health picker say so, and no table is asked |
| Failover to a hot standby | activation key and repository state | the same requests |

Logs, JMX, the repository database and the access log are read the same way. EBX 5 log lines carry a build number instead of the version, so the EBX version may show as unknown. Flight recordings need Java 11 or later on the EBX server (or Java 8 update 262 or later); thread dumps, class histograms and garbage collection work on Java 8 too.

### Application servers: Tomcat, JBoss EAP, Liberty

EBX runs on Tomcat 10.1, JBoss EAP 8 or WebSphere Liberty 23 and later (see "Supported environments" in the ON EBX documentation). The service works with all three; WildFly and Open Liberty, their open-source versions, work the same way.

`obs.instances[n].server.type` says which one runs the environment: `tomcat`, `jboss` or `liberty`. Leave it out (or `auto`, the default) and the service finds out from JMX, else from the files in the log folder. Screens, alerts and advice then use the server's name (Tomcat, JBoss or Liberty).

Set `obs.instances[n].server.log-dir` to the server's log folder. The service reads its errors (with their stack traces) and its access log, for requests per minute and the share of HTTP 5xx answers:

| Server | Log folder | Errors from | Access log |
|---|---|---|---|
| Tomcat | `logs` under `catalina.base` | `catalina` and `localhost` logs (SEVERE, WARNING) | `localhost_access_log.*.txt` |
| JBoss EAP / WildFly | `standalone/log` | `server.log` (WARN, ERROR, FATAL) | `access_log.log`, once an access log is turned on: `/subsystem=undertow/server=default-server/host=default-host/setting=access-log:add` |
| Liberty | `servers/<name>/logs` | `messages.log` (W, E, F; plain or JSON format) | `http_access.log`, once `accessLogging` is set on the `httpEndpoint` |

In events and known-issue rules these sources are named `tomcat:catalina.log`, `jboss:server.log`, `liberty:messages.log` and so on, without the date, so a rule keeps working after the log rolls over. JBoss and Liberty rename a log when they roll it over; the renamed copy is not read again. Set `server.access-log=false` to skip the access log. When Tomcat runs inside Eclipse, `catalina` output goes to the Eclipse console; only the access log is in the folder.

### JVM memory and threads (JMX)

JMX gives:

- heap in use;
- old generation after the last GC (the honest memory-pressure signal);
- GC time;
- threads, deadlocks and stuck threads (below);
- CPU and uptime, so restarts are detected and a starting EBX is told apart from a down one (below);
- the processor of EBX's machine and its speed (below);
- the server's request threads: Tomcat's connector thread pool, JBoss's XNIO worker (`task-max-threads`), Liberty's Default Executor (Liberty has no fixed maximum, so only the busy count is shown).

In the Full edition JMX also gives each server's requests per connector and active web sessions. The database connection pools are read in both editions (see [Database connections, per data source](#database-connections-per-data-source)). On JBoss this needs `statistics-enabled=true` on the `undertow` subsystem and on the datasource; on Liberty the `monitor-1.0` feature. JBoss's listener counters leave out requests upgraded to HTTP/2; the access log counts every request.

There are two ways to connect, as in VisualVM:

- **This machine (local attach).** Use `jmx.enabled=true` and `jmx.local=true`. No port is needed. The service must run on the same machine as the application server, under the same OS user and primary group as the application server (or as root), since Java lets only those read a process. On a JDK it uses the JDK's Attach API; on a JRE it falls back to Byte Buddy Agent (free, Apache 2.0, through JNA), so a JDK is not required. The log says which one is used at the first local lookup (`Local Java process discovery: ...`).
  - `jmx.local-match` chooses the process. It takes a project root or other folder (for example `C:/on/ebx/FT`), a process id, or text in the process name. Folders are compared, ignoring case and slash direction, with the process's working folder and with `ebx.home`, `ebx.properties` and the server's folder (`catalina.base`, `jboss.server.base.dir`, Liberty's server folder; relative values are resolved against the working folder).
  - `jmx.local-http-port` (for example `8080`, or an HTTPS port such as `8443`) also requires the process's server to listen on that port, which tells two local servers apart.
  - With `jmx.host` and `jmx.port` set as well, that JMX port is tried first and local attach is the fallback.
  - When `jmx.local-match` is blank, the service uses the first Java process with an `ebx.home` or `ebx.properties` system property, or with an `ebx*` application in its server's `webapps` (Tomcat), `deployments` (JBoss) or `apps` / `dropins` (Liberty) folder, or a Tomcat context file `conf/Catalina/<host>/ebx*.xml` (EBX deployed from a folder outside `webapps`). Tomcat started from Eclipse may not have one; use `jmx.local-match=Bootstrap` or the `catalina.base` folder instead.
  - On Linux the Java processes are found both in `/tmp/hsperfdata_<user>` and in the process table, so an EBX whose service has a private `/tmp` (systemd `PrivateTmp=yes`, as some Tomcat packages set), runs with `-XX:-UsePerfData`, or runs through `jsvc` is found too, and reached through `/proc/<pid>/root/tmp`, by the JDK and by the Byte Buddy fallback alike. A folder given through a link (`/opt/ebx` pointing to `/apps/ebx-6.2`) matches the folder the process shows. When no process matches, the message names the Java processes that could not be read and why, and on Linux what `/proc` shows of each: another OS user, the same user with another primary group, or `-XX:+DisableAttachMechanism`.
  - JMX to a Java process of this machine (local attach, or a JMX port on this machine) goes through 127.0.0.1, even when the process names the machine's network address (for example 192.168.1.5). Firewalls and endpoint security products on company laptops often refuse a connection to that address (`Permission denied: connect`). An agent listening on that one address only is still reached there.
  - Reasons a local EBX is still not reached: another OS user or primary group than the application server (the systemd unit in `service/` runs as `ebxobs`: change `User=` / `Group=` to the account EBX runs as, or use a JMX port); EBX started with `-XX:+DisableAttachMechanism`; its attach file in `/tmp` removed by a clean-up of `/tmp` (restart EBX, or use a JMX port); EBX in a container; on a JRE, a `/tmp` mounted `noexec`, where JNA cannot load its library (start the service with `-Djna.tmpdir=<a folder that allows running programs>`, or run it with a JDK).
  - **Configuration → Add environment → Find local JVMs** lists the candidates, with the server type, folder and HTTP and HTTPS ports; **Use** also fills in the server type and log folder.
  - Liberty with the `localConnector-1.0` feature writes its JMX address to `logs/state/com.ibm.ws.jmx.local.address`. Put the Liberty server folder in `jmx.local-match` (or set `server.log-dir`) and the service reads that file. This also works when Liberty runs on IBM Semeru (OpenJ9), which a HotSpot Java cannot attach to.
- **Remote JMX port.** Use `jmx.enabled=true` with `jmx.host` and `jmx.port`, or with a full `jmx.url`. Add `jmx.user` and `jmx.password` when the port requires a login. A JMX user with `readonly` access is enough for the figures; deadlocks and stuck threads then show **not checked**, since the JVM answers those questions only to a user with `readwrite` access (they only read the threads).

**An EBX that is starting.** After a restart, Tomcat (or JBoss, Liberty) runs for a few minutes before EBX answers. When EBX does not answer (or answers 404 or 503) and JMX shows that its JVM started less than `obs.thresholds.startup-grace` ago (default `10m`, also in **Configuration → Monitoring → Time allowed to start**), the environment shows **STARTING** in blue instead of a critical alert:

- no "EBX is down" alert and no email; an alert opened before the restart stays open until EBX answers, so nobody gets "resolved" too early;
- automatic failover does not act on a starting EBX;
- while it starts, the server already accepts connections but EBX answers only once deployed, so the health request gives up after 3 s instead of the environment's `timeout`: the card keeps refreshing at the usual pace, and the wait is not reported as a slow check;
- the **EBX environments up** tile says "1 starting", and the status chart has a **Starting** slice;
- when EBX answers, an event says how long it took ("EBX FT is up, 3 min 12 s after its JVM started");
- if EBX still does not answer after the grace time, the usual critical alert is raised, saying "EBX did not finish starting"; look at kernel.log for the first ERROR.

Another critical problem (the repository database not answering, for example) still shows as **CRITICAL** while EBX starts. Without JMX the service cannot see the JVM, so an EBX that does not answer is reported as down. `0` turns this off.

### Processor and its speed

The **Platform** panel shows the processor of EBX's machine (**Processor**, as the machine names it, for example `Intel Xeon Gold 6338 CPU @ 2.00GHz`) and, when the machine says it, **Processor speed**: the most the processors may run at, their speed **now** when it is lower, and **held at** when a limit keeps them well below it. They come from Java's own diagnostic command `VM.info` (Java 9 and later), sent over the JMX connection like a thread dump: it only reads, once when EBX starts and then once an hour. Only the processor lines are kept from its answer; the rest (JVM options, environment) is never stored, logged or shown.

| Machine | What is shown |
|---|---|
| Windows | The name, the maximum speed, the speed now, and the limit set by the power plan or by heat |
| Linux | The name (with its speed when the name has one, as Intel's do) and a limit set in the BIOS |
| macOS | The model only |
| Java 8, or `VM.info` refused | Nothing: the lines are left out |

In a virtual machine the name is the host's processor. A speed that drops while EBX is quiet is normal power saving and is not reported. Only a limit under 90 % of the top speed gives an item in **What needs attention**, a tip and never an alert: on Windows, set the power plan to **High performance** (or the maximum processor state to 100 %) and check the cooling; on Linux, check the BIOS power profile.

### Stuck threads, deadlocks and the memory forecast

These reuse the JMX connection above: once a minute the threads of EBX are read (their state, and the frames of request and EBX threads only), with no change to EBX. They are built to raise no false alarm: **only two things alert**, a deadlock and a stuck request. Everything else is shown for information.

- **Stuck requests (alerted on).** A request thread (served by Tomcat, JBoss or Liberty: its frames show the servlet container) that waits for the repository **Database** (a query, or a connection from its pool), a **Lock** (and the thread holding it is named) or an **Outside call** for longer than `obs.thresholds.stuck-thread-after` (default `5m`, also in **Configuration → Monitoring → Stuck thread after**). The wait must be on the same frames at two looks in a row, never a moment caught once. On Tomcat the time and the address come from the request itself (the query string is never read). A warning, critical when 10 are stuck or half the server's request threads.
- **Long requests (information).** Requests busy that long on other work: computing, waiting for another thread, or **sending** a large answer to a slow browser. And work expected to be long, marked **Expected**: the EBX add-ons (`com.orchestranetworks.addon.*`: Match and Merge, data exchange, data quality...; the add-on is named, for example `ebx-addon-mame`) and any code listed in `obs.thresholds.expected-long-work`.
- **Long EBX tasks (information).** EBX's own threads (`ebx-*`) working on one task that long, using at least a tenth of a processor (an import, a validation). The watchdogs, license checks, repository heartbeat and supervisors that sleep between rounds are left out.
- **Blocked threads and the busiest lock (information).** The threads waiting to enter code another thread holds; the lock most of them wait for, and its holder, are named only when the same lock and holder are there two looks in a row.
- **Deadlocks not checked.** A JMX user with `readonly` access cannot ask the JVM for deadlocks: **Deadlocked threads** then shows **not checked**, with an info advice on how to give it `readwrite` access, instead of a reassuring 0.
- **Out-of-memory forecast (information, never an alert).** With G1 the old generation's "after GC" figure climbs for hours on a quiet EBX and drops when it is cleaned, so the forecast only looks at what is left after each clean-up, over the last 6 hours. When those low points keep rising (from 50 % up, at least 0.5 % an hour and 3 points over 3 clean-ups or more), the **Memory** panel says how fast and when memory would be full. Nothing is said in the first hour after EBX starts, while caches fill.

| Setting | Meaning |
|---|---|
| `obs.thresholds.stuck-thread-after` | A request waiting this long for the database, a lock or an outside call is stuck (5m; 1 min at least) |
| `obs.thresholds.expected-long-work` | Code expected to keep a request busy for long, never counted as stuck: package or class prefixes, comma-separated. The EBX add-ons are always expected |

### Database connections, per data source

Once a minute, in both editions, the **Database connections** panel shows each data source EBX uses, by name: the repository first, as EBX reaches it, then every other connection pool of the application server (for example `jdbc/STAGING`).

- **What the pool says** (over JMX): connections in use, idle in the pool and the maximum, and how the pool is set (whether it tests its connections, how long a request waits when it is full, whether it closes idle connections). Tomcat (DBCP or the Tomcat JDBC pool) and JBoss give all of it; Liberty only the counts. Reading never starts a pool: a Tomcat JDBC pool's counters come from its own `tomcat.jdbc` MBean, which exists only once the pool runs, so an unused data source stays unused. The pools are read within 5 s, apart from the check; pools that do not answer in time (one busy opening connections, say) are left alone for 15 minutes and the panel says so.
- **What the database says** of the data source's user, in its own session list (`pg_stat_activity`, `v$session`, `sys.dm_exec_sessions`, H2's `INFORMATION_SCHEMA.SESSIONS`): **Active** (running a statement), **Idle**, **Stale** (idle for longer than `obs.thresholds.stale-connection-after`, default `30m`) and **Idle in transaction** (a transaction left open, which holds locks), with the oldest of each, the machine of the oldest open transaction, sessions per machine when several EBX share the database, and the whole database against its limit. This service's own sessions are left out (it names them `EBX Observability`), and statement text is never read. The repository is read with the address and user EBX uses; another data source when Tomcat's `context.xml`, the context file of EBX or `server.xml` gives its address and user. Two data sources with the same database and user are counted once.
- **Daily peaks** of the connections in use over the last 7 days, and the minutes a pool was full in the last 24 hours.
- **Threads waiting for a connection** (from the look at the threads).

Only one thing here alerts: a connection **idle in a transaction** for longer than `obs.thresholds.idle-in-transaction-after` (default `10m`, also in **Configuration → Monitoring → Idle transaction after**), a warning per data source. The rest are suggestions in **What needs attention**:

- EBX connects from `ebx.properties` (`ebx.persistence.url`): define the data source `jdbc/EBX_REPOSITORY` with a pool in the application server instead;
- an H2 repository on an environment not marked `dev`: H2 is meant for development and evaluation, so move to PostgreSQL, Oracle or SQL Server behind a pool (a warning on `prod`, a note elsewhere; nothing on `dev`, where H2 without a pool is fine and no pool is suggested);
- a pool too large (its peak in at least 3 days is a quarter of its maximum or less) or too small (full for 3 minutes or more in a day, or threads waiting);
- stale connections the pool could close; a pool that does not test its connections, or lets requests wait without limit;
- the database close to its connection limit; more sessions of a data source's user than its pool allows (another program or EBX with the same user);
- a user that cannot see the other sessions (PostgreSQL `pg_read_all_stats`, Oracle `SELECT_CATALOG_ROLE`, SQL Server `VIEW SERVER STATE`): the panel then says so instead of showing 0.

| Setting | Meaning |
|---|---|
| `obs.thresholds.idle-in-transaction-after` | A connection idle in an open transaction this long raises a warning (10m) |
| `obs.thresholds.stale-connection-after` | A connection unused this long is stale (30m) |

**JBoss EAP / WildFly remotely.** JBoss serves JMX on its management port, with its own protocol. Set `jmx.url=service:jmx:remote+http://ebx-prod-01:9990`, `jmx.client-jar` to the server's `bin/client/jboss-client.jar` (copied to this machine), and a management user (created with `add-user`) in `jmx.user` / `jmx.password`. The usual JMX port options do not work on JBoss without extra logging-manager settings, so use this or local attach.

**Liberty remotely.** Add `-Dcom.sun.management.jmxremote.port=9010` and the other options below to the server's `jvm.options` (one option per line), then use `jmx.host` / `jmx.port`.

To open a JMX port on Tomcat, add the options below to `bin/setenv.bat`, or `setenv.sh` on Linux. Use SSL and a password file in production.

```
set CATALINA_OPTS=%CATALINA_OPTS% -Dcom.sun.management.jmxremote.port=9010 -Dcom.sun.management.jmxremote.rmi.port=9010 ^
 -Dcom.sun.management.jmxremote.authenticate=true -Dcom.sun.management.jmxremote.ssl=false ^
 -Dcom.sun.management.jmxremote.password.file=%CATALINA_BASE%\conf\jmxremote.password ^
 -Dcom.sun.management.jmxremote.access.file=%CATALINA_BASE%\conf\jmxremote.access -Djava.rmi.server.hostname=ebx-prod-01
```

### Database monitoring can be turned off

Database monitoring is on by default. To keep the module away from the repository database of one environment, use either:

- `obs.instances[n].database.enabled=false`;
- or untick **Monitor the repository database** in the wizard.

This stops the database ping and the heartbeat alerts for that environment. In Full it also stops the deeper database checks, and that environment's standby can then only be activated by hand (automatic failover needs the database).

### Disks of EBX: repository and log folders

Every `obs.thresholds.disk-interval` (default 1 min), each environment's EBX repository folder and EBX log folder are checked:

- **Space:** used percent and free space of the disk holding the folder, and how fast it fills: a straight line through the last hour of figures, shown after 30 minutes, with when the disk would be full at that pace (a disk whose free space grows says *not filling*).
- **Disk test (on by default):** in a `disk-test` folder the service makes inside each of the two folders, a 64 KB file is written and forced to the disk (**write time**: what EBX does when it writes its indexes), read back straight from the disk, past the system's file cache where the system allows it (**read time**), and deleted. Each disk is so timed on its own, to 0.01 ms. Nothing else in EBX's folders is written; the `disk-test` folder holds no file between checks. The service's account needs write access to both folders; when the folder cannot be made, the panel says so and the read time is that of the folder's newest file instead.
- With `obs.instances[n].storage.write-test=false` (or **Test the disks of the repository and log folders** unticked in the environment), there are no `disk-test` folders and nothing is written.

| Key | Meaning |
|---|---|
| `obs.instances[n].storage.repository-dir` | The EBX repository folder (`ebx.repository.directory`, where EBX 6 keeps its indexes). Empty: read from `ebx.properties` (`${ebx.home}` and relative paths are resolved) |
| `obs.instances[n].storage.write-test` | `true` (default): the disk test runs in a `disk-test` folder inside each folder. `false`: no disk test |
| `obs.thresholds.disk-warning-percent` / `disk-critical-percent` | Used space that raises a warning (85) or a critical alert (95) |
| `obs.thresholds.disk-read-slow` / `disk-write-slow` | A read slower than 2ms or a write slower than 10ms counts as slow; 3 slow checks in a row raise a warning. Also in **Configuration → Monitoring** |
| `obs.thresholds.disk-interval` | How often the disks are checked (1m) |

Alerts: `disk-full:<kind>`, `disk-slow:<kind>` and `disk-unreadable:<kind>` (`kind` is `repository` or `logs`); the advice says what to do. Each check has a 10 s limit: a folder that does not answer (a network share that is gone) is not asked again until it answers, so the other checks are never held up.

The figures are what this service sees. When it runs on another machine and the folders are network shares, they measure the share and the network, not the EBX server's own disk: run the service on the EBX server for the server's figures. The folders are shown to administrators only; the screens of viewers show the figures without paths.

### License and start-up time of EBX

When this service reads the EBX log folder (`obs.instances[n].logs=shared-folder`), it also reads `kernel.log` and its dated older copies (also `.gz`) for two things EBX writes there:

- **License:** the line EBX writes when it starts, for example `EBX(R) license [Trial - Evaluation only (expires in 16 days)]`. The card shows the days left and the end date; the bar at the top of the environment's details shows them large, in a green, orange or red circle; the days are counted from the day of that line, against today's date at every check. An **evaluation or trial** license (its text says Trial or Evaluation) raises a warning 15 days before its end and a critical alert 7 days before; any other (**enterprise**) license, 180 days (about 6 months) and 60 days (about 2 months) before. Each environment can have its own limits (**Configuration → Environments**, **EBX license**). An expired license or a missing license key is always critical.
- **Start-up time:** from the start of the EBX JVM (`VM start time` in the EBX configuration block, or EBX's own start line when it is missing) to `EBX(R) started and initialized.`, when EBX has finished starting. Times read as people say them (45 s, 1 min 50 s, 1 h 5 min). The **Platform** panel shows the last start-up (with how long ago it was) and the average of the last 10; while EBX is starting, the card says how long it usually takes.

`kernel.log` is read from where the last check stopped, in pieces of 1 MB; each older copy is read once, and the folder is listed for new ones every 10 minutes, or right away when `kernel.log` rotates. Nothing is written in the log folder.

| Key | Meaning |
|---|---|
| `obs.thresholds.mode` | `standard`: the limits of **Configuration → Monitoring** at their recommended defaults (written values kept, unused); `advanced`: as written; not set: as written |
| `obs.thresholds.license-warning-days` / `license-critical-days` | Days left on an enterprise license that raise a warning (180) or a critical alert (60). Also in **Configuration → Monitoring** |
| `obs.thresholds.license-trial-warning-days` / `license-trial-critical-days` | The same for an evaluation or trial license (15 and 7) |
| `obs.instances[n].license.warning-days`, `.critical-days`, `.trial-warning-days`, `.trial-critical-days` | This environment's own limits; empty = the ones above. Also in the environment wizard, **EBX license** |

Alert: `ebx-license`; the advice says what to do. With no log folder, or no license line in the logs yet, nothing is shown.

### Database space (Full)

In Full, every `obs.full.database.reclaim-interval` (1h) the service estimates how much space the EBX tables could give back, from read-only statistics. It never cleans anything: it says which tables to look at and what to run.

| Database | Read from | Estimate |
|---|---|---|
| PostgreSQL | `pg_stat_user_tables`, `pg_total_relation_size` | Dead rows of each table, their share of its size; last (auto)vacuum |
| SQL Server, Azure SQL | `sys.allocation_units`, `sys.database_files` | Pages reserved but unused per table, plus free space in the data files |
| Oracle | `user_tables`, `user_segments` | Segment size minus rows × average row length (from the last statistics); last analysed |
| H2 | - | Not available |

Only tables starting with the EBX table prefix are listed (the 10 with the most to give back, 1 MB or more). The **Database space** frame shows the total, the tables and the usual action: `VACUUM (ANALYZE)` for PostgreSQL (only `VACUUM FULL` gives space back to the disk, and it locks the table), an index rebuild for SQL Server, `ALTER TABLE ... SHRINK SPACE` for Oracle. Plan them with your DBA. Above `obs.full.database.reclaim-note-mb` (1024) an advice note is added. The gauge `ebx_obs_db_reclaimable_mb` has the total.

### Failover to a hot standby EBX

**Configuration → Failover.** The rules for automatic failover: failed checks in a row (5), cooldown (30m), and how long to wait for the take-over (5m). Below, one collapsible section per environment (with **Expand all** / **Collapse all**), each with its own standby settings, optional:

| Setting | Meaning |
|---|---|
| `obs.instances[n].standby.mode` | `activate` for remote activation; `none` (default) for no standby |
| `obs.instances[n].standby.url` | Address of the standby EBX, which already runs with `ebx.repository.ownership.mode=failoverstandby`. A full activation URL can be pasted: only the address is kept |
| `obs.instances[n].standby.activation-key` | `ebx.repository.ownership.activationkey` of the main EBX: letters and digits, more than 8. Stored like a password (`ENC(...)`, `env:`, `file:` or `vault:`), never logged or shown |
| `obs.instances[n].standby.trigger` | **Failover**: `manual` (default), the standby is activated only with **Activate now**; `automatic`, see below |
| `obs.instances[n].standby.tls-certificate` | Only for an `https://` standby whose certificate Java does not trust: its SHA-256 fingerprint (that exact certificate is accepted), or `any` (no certificate check for this standby). Set from **Test** with **Trust this certificate** or **Accept any certificate** |
| `obs.instances[n].database.table-prefix` | Table prefix of the EBX repository when the database is given by URL (default `EBX_`; read from `ebx.properties` when that is set) |

**Standby on HTTPS.** When **Test** fails with `PKIX path building failed`, the certificate the standby shows is listed with two choices. **Trust this certificate** (recommended) keeps its fingerprint: only that certificate is accepted, for this standby only. **Accept any certificate** lets the failover go ahead without checking it. That is less safe, because the activation key is sent to whoever answers at that address, so it is always shown: a warning in the banner, a "Certificate not checked" note under **Test**, and a line in the activation event and message. **Check the certificate again** goes back to Java's checks. The setting is kept when the standby's address changes path only; another host or port starts over.

The standby's state is read with EBX's repository status request, `GET <url>/ebx/?repositoryInformationRequest=state`: `S` = started in standby mode and waiting (ready to be activated), `O` = owns the repository (up), `N` = another EBX still holds the repository, `D` = stopped. `=heart_beat_count` gives its heartbeats, and `=info` its own registration details: they are shown by **Test** and added to the failover alerts and events as they are (EBX may change their format, so they are never interpreted).

**Automatic** failover starts only when all of these hold:

- the main EBX fails the set number of checks in a row;
- its repository database answers (so it must be monitored);
- no live EBX holds the repository. The service reads EBX's own ownership table, `<prefix>RRO`, with the monitoring database account. It looks for the row in state `O` (holding the repository) and follows its `heart_beat_count`, which a running EBX raises every heartbeat. The repository counts as free when nobody holds it, or when the holder's count has not moved for 15 seconds (or 3 heartbeat intervals, if longer). A main EBX that still holds it with a moving heartbeat is running, only unreachable from here (a network problem), and is not failed over.

Each environment's section shows where it stands, for example "automatic, not acting: host-a still holds the repository and its heartbeat is live". **Test** also shows who holds the repository.

When automatic failover starts, or an administrator clicks **Activate now**:

1. Its standby is sent `GET <url>/ebx/?activationKeyFromStandbyMode=<key>`. EBX makes the hand-over safe: the activated standby asks the main EBX (if it still runs) to shut down cleanly, and only then uses the repository.
2. The service reads the standby's state until it is `O`, then checks that its EBX health check answers.
3. The platform admins of that environment (its critical alert recipients) get **"Failover done: the standby of … is up"**. If the standby does not take over within the wait time, they get why instead.

The service never starts or stops anything. Every step is also an event.

In each section: **Test** (reads the standby state and checks the key, changes nothing), **Activate now** for a manual failover (asks first), and the same requests as curl commands to copy:

```
curl -sS "http://ebx-standby:8080/ebx/?repositoryInformationRequest=state"
curl -sS "http://ebx-standby:8080/ebx/?repositoryInformationRequest=info"
curl -sS "http://ebx-standby:8080/ebx/?activationKeyFromStandbyMode=$EBX_ACTIVATION_KEY"
```

### Disaster-recovery (DR) environments

To watch the standby EBX itself, add it as its own environment with the type `dr` (`obs.instances[n].environment=dr`, or **Type** `dr` in the wizard). Each check first asks it for its repository state (`/ebx/?repositoryInformationRequest=state`, no login, EBX 5 and 6):

- `S` (waiting in failover standby mode, its normal state): the EBX row shows **STANDBY** with "DR, ready to take over", and the environment stays **OK**. No alert is raised. It is neither counted as up nor as not answering: the **EBX environments up** tile says "1 DR on standby". Its health and data services are not called, since a standby serves nothing. Database, logs and JMX are watched as usual. The Prometheus gauge `ebx_obs_standby` is 1 (and `ebx_obs_up` 0).
- `O` (it took over): it is checked like any other environment.
- `N`, `D`, or no answer: down, with a critical alert, as for any environment.

Only the type `dr` (or `disaster-recovery`) is treated this way: any other environment found in standby mode (`S`) is down, because it does not serve.

### Adding environments

Add an environment by adding one `obs.instances[n]` block, or use **Configuration → Add environment**. The wizard has 3 steps: Connect, Test, Done. On **Connect**, the only required part, **Environment** (name and EBX URL, marked with a star), is open; each optional section (Sign-in, shown only for EBX health and business data; EBX files; Repository database; Application server; Memory, GC and threads; EBX license) is folded to one line that says what is set in it, with a mark: a green tick when it is set, an amber warning when something is still to fill (a password, a database address, a field Find marked **to fill**), a grey dot when it is not used. A section opens with a click, or by itself where **Find EBX on this machine** filled something in or something is still to fill. With **This machine** for memory, a JMX port is an extra behind **Also a JMX port**. **Save** is offered only once the test of what you entered has finished (whatever it found: an EBX that is down at that moment can still be saved); **Test again**, or trusting a certificate, runs it again and Save waits for it.

Each environment has a **name** (`label`) and an **id**:

- The name is what the dashboard and alerts show. Any text works, spaces and dots included: `Production EU 6.3`.
- The id is the internal key for history, alerts and addresses. On screen it is made from the name (`production-eu-6-3`, with `-2` added if taken) and never changes, so renaming an environment keeps its history. In the file, keep `id` as it is and change `label`.

In **EBX files**, **EBX repository folder** (empty: read from `ebx.properties`) and **Test the disks of the repository and log folders** (ticked by default) set the disks that are checked; see [Disks of EBX](#disks-of-ebx-repository-and-log-folders).

**Find EBX on this machine** shows each EBX with its address. When its server listens on both HTTP and HTTPS, the card has an **Address** choice (HTTP first); the JMX port is filled in from the address picked, and follows the EBX address when you change its port later.

**EBX on HTTPS with a certificate Java does not trust.** A self-signed certificate, or one signed by a company CA missing from Java's trust store, fails with `PKIX path building failed`. The Test step then shows the certificate (issued to, issued by, valid until, SHA-256 fingerprint) and **Trust this certificate**. It is kept per environment as its fingerprint:

```properties
obs.instances[0].base-url=https://ebx-prod-01:8443
obs.instances[0].tls-certificate=E1:4A:1F:...:5A
```

Only that exact certificate is accepted for that environment, and only while it is valid; the host name is not compared with it, as the certificate itself was approved. Everything else still goes through Java's own checks. When EBX gets a new certificate, trust it again (or **Stop trusting it**). For many servers signed by one company CA, add the CA to the trust store of the Java that runs the service instead (`keytool -importcert -cacerts -file company-ca.crt`).

### Business-critical data: choosing and tuning tables

**Configuration → Data health** has two sections that open one at a time, like Alerts and Notifications. **Choose data from EBX** (administrators): browse an environment's dataspaces, datasets and tables, tick tables from several dataspaces, set the first limits, and **Add selected data**. **Watched data and limits**: a card per table with its environments and limits (no change for longer than, change against the 24-hour average, minimum and maximum records); open a card to change them in a small dialog, **Save**, or **Remove** the table. Each section shows a one-line summary when closed.

### Signing in and out

People sign in on the service's own sign-in page, with a named user or the built-in **admin** account (or, when it is on, single sign-on, below). Every sign-in, sign-out, refused password, expired session and blocked address is kept in the audit trail (see [Users, roles and permissions](#users-roles-and-permissions)). The sign-in lasts as a session of 8 hours (`server.servlet.session.timeout`), kept in a cookie only.

- **The sign-in page** has the look of the ON EBX sign-in page (the Bitter and Work Sans fonts, shipped with the service under the SIL Open Font License, in `static/fonts`) and a language choice at the top right (English, Français, Español), remembered in the browser for the dashboard too.
- **Sign out**: the sign-out icon at the top right, next to the user name, ends the session and shows *You are signed out*. Sign-out is a `POST /logout` from this page; a link or a request from another site does not sign anyone out. Opening the dashboard again asks to sign in. With single sign-on, set `obs.security.sso.logout-url` to also end the company sign-in (below).
- **Wrong passwords** count towards the sign-in limit of the address they come from, as for scripts.
- **Scripts and tools** (`curl`, Prometheus, monitoring tools) calling `/api/...` or `/actuator/...` keep signing in with HTTP basic, or the metrics token. A refused call gets `401` with `WWW-Authenticate: Basic`, and no session is made for it.
- **Signed in through the browser's own password box** (before this version, or by opening an API address in the browser): there is no **Sign out**, because the browser sends that password again with every request until it is closed. Close the browser to sign out.
- **A password the browser still remembers** for an account that no longer works (after a reset or a new settings file) does not bring the browser's password box back: it is not checked on the pages and files that need no sign-in, on the setup page's own calls while the setup is needed, or once someone is signed in on the sign-in page. Elsewhere it leads to the sign-in page.
- **Show or hide a password:** the eye at the right end of every password box shows what was typed, and hides it again. Tab goes from one box to the next; the eye and the **?** help buttons are used with the mouse.

### Users, roles and permissions

Three roles. A person has exactly the roles given and may do everything each of them allows (the union): an administrator who is also an operator changes settings and runs the control plane; an operator who is not a viewer only gets the operator's permissions. Every role may view by default.

| Role | May |
|---|---|
| **Administrator** | Change the configuration, the users and their permissions. At least one administrator always remains: the built-in `admin` account cannot be removed, and nobody can take the role away from themselves, switch off or delete their own user. |
| **Operator** | Run the [control plane](#control-plane-operators): start, stop or restart EBX and run CI/CD pipelines. Administrators are not operators unless given both roles, so changing settings and running production stay separate duties. |
| **Viewer** | Look at the dashboard, alerts, events and the settings (without addresses, accounts or secrets). |

- **The built-in admin account** (`obs.security.admin.*`): always on, the way in when everything else fails. It is the only built-in account: viewers and operators are named users with that role. `obs.security.viewer.*` and `obs.security.operator.*` of an older settings file are no longer used, and the configuration check warns while a password is still set there.
- **One screen, two sections, one save** (**Configuration → Users and permissions**): the bar at the top switches between **Users** and **Permissions** and holds **Undo** and **Save changes** for both. Each user's roles (icon toggles), on/off switch, full name and email, and the permission cells change with one click each and are saved together; what differs from the saved value is outlined in amber, the bar counts the changes, a dot marks the section that has some, and **Undo** puts them all back. Everything is checked before anything is saved: when one change is refused, none is saved. Leaving the page with changes not saved asks first.
- **Users section:** counts per role (**Users**, **Administrators**, **Operators**, **Viewers**, **Switched off**; a click shows only those), a search on the user name, full name and email, and a table with a column per detail: the user (full name, user name and email under it, **You**, **New password** while the owner must still choose one), one column per role (**Administrator**, **Operator**, **Viewer**: the header names it, each role keeps its icon and colour everywhere; a coloured icon means the user has it, a click on the faint one gives it), **Last sign-in** (hover for the exact time; kept in `obs.home/data/sign-ins.json`, written at most every five minutes per account so a script calling with a password costs nothing), the on/off switch and the actions: **Edit details** (pencil: full name and email, both optional), **What this user may do** (shield: each screen area at the most of the user's roles, with the changes not saved yet), **New password** (key) and **Delete** (bin, after asking). **Add a user** opens a dialog: user name, full name and email (optional), roles, first password. A user with a full name sees it at the top right instead of the user name; hovering it shows the user name and roles.
- **Export and import:** **Export** downloads the named users as a CSV file (`user,full name,email,roles,on`; roles such as `admin+operator`, on as `yes` or `no`; never a password; a value a spreadsheet would run as a formula gets a `'` in front). **Import** takes such a file (or pasted lines; `,` or `;` between cells) in two steps: **Simulate** lists each line with what would happen (**Add**, **Change** with the value before and after, **Unchanged**, **Skipped** for the built-in admin account, **Error** with the reason) and changes nothing; **Import** is on only after a simulation without errors and applies it all in one write. Users not in the file are kept as they are; a missing column leaves that detail unchanged, an empty cell clears a full name or email. New users get the first password given with the import and choose their own at the first sign-in. At most 1000 users per file. Save or undo the changes of users on the screen first. Your own administrator role and on/off switch are greyed out, with the reason as a tool tip. The built-in admin account follows, with its last sign-in.
- **Permissions section:** the rows come in three groups, **Screens**, **Configuration** (folded to one line that counts the panes at each level per role; a click opens it) and **Features**. **Back to defaults** shows the default of every cell as changes to save, like any other change, so **Undo** still puts the current ones back.
- **Named users:** one per colleague, so the audit trail says who did what. Kept in `obs.home/secrets/users.json`, readable by the service account only, with bcrypt password hashes (never the password). A password chosen by an administrator may be simple and must be changed at the first sign-in, to one that follows the password rules: until then only the password dialog works. People change their own password with the key next to their name at the top right. While they type, each rule of the dialog (length, a letter, a digit, a special character, without the user name, different from the current one, typed the same twice) shows a green tick when met and a red mark when not, the new password box turns red or green, and **Change** stays off until every rule is met.
- **Password rules** (`obs.security.password-policy`, **Configuration → Passwords**): **Lite** (`lite`, the default: any password), **Secure** (`secure`: at least 12 characters with letters, digits and a special character, without the user name) or **Single sign-on** (`sso`: named users sign in with their company account only; the built-in admin account keeps its password as the way in). The rules apply to the passwords people choose from then on: changing them never makes anyone change the password they have, the built-in admin account included. A password an administrator sets for a named user (a new user, a reset, an import) may be simple: its owner chooses their own at the first sign-in, and the API answers `403` (`passwordChange`) until then. The built-in admin account's new password is written to the settings, encrypted.
- **Permissions** (same screen): for each role and each part of the screens (the tabs and each Configuration pane), **Read-write**, **Read-only** or **Hidden**. The server applies them to every call, not only the screen: a hidden area answers `403` to every call, a read-only one to every change. Limits keep the roles meaningful: viewers and operators are at most read-only; Passwords, Server and storage, Sign-in, Properties file, Control plane and Diagnostics stay hidden for them; **Users and permissions** stays read-write for administrators; **Control** is for operators only. Only what differs from the defaults is written (`obs.security.permissions.<role>.<area>=rw|ro|hidden`); **Back to defaults** removes it all.
- **EBX logs and Download logs** (same table): the **EBX logs** of the **Control** tab are read-only for administrators and operators and hidden for viewers by default; any role may be given read-only or hidden. **Download logs** says who may download log files (the zips of the Control tab and of Diagnostics, and this service's own logs in the status bar): **Allowed** for administrators only by default, allowed or not for each role (`obs.security.permissions.<role>.log-download=rw|hidden`). Log files can hold names, addresses and data, so give it with care. The server refuses a download to a role without it (403).
- **Single sign-on** maps login ids and groups to each role: `admin-users`, `operator-users`, `viewer-users` and the same `-groups` (below).
- **Audit trail**: sign-ins, sign-outs, refused passwords, expired sessions, blocked addresses, every change and download, users, roles and permissions changed, and every control-plane run are kept in **Events** (source `audit`) and written to `obs.home/logs/obs-audit-<date>.log`, one JSON object per line (`time`, `level`, `message`), a new file each day, kept `obs.logging.keep-days` (14 days by default). Ready for a security monitoring tool (SIEM). Never a password, a token or a request body.

### Faster forms

- **Suggestions:** an empty text box shows an example value in grey; **Tab** takes it and goes on to the next box, the right arrow takes it and stays. Instructions such as *paste the token* are never taken.
- **Changed fields:** on Configuration and in its dialogs, a field whose value differs from what was saved is outlined in amber until it is saved.
- **Configuration tabs on one line:** on narrower screens only the open tab shows its name; the others show their icon (the name shows on hover), and the row scrolls sideways when needed.

### Single sign-on: OIDC and SAML 2.0

By default people sign in with the built-in accounts and named users. With single sign-on they use their company account instead: Microsoft Entra ID, Okta, Ping (PingOne, PingFederate), AWS (Cognito, IAM Identity Center), ADFS, Keycloak, Google or any other OIDC or SAML 2.0 identity provider. One provider is used at a time. **Only login IDs mapped to the admin, operator or viewer role get in.** The built-in accounts can stay as a direct way in.

Set it up in **Configuration → Sign-in**, one step at a time. Nothing changes for anyone until the last step.

1. **Choose** OpenID Connect or SAML 2.0.
2. **Register the service:** the tab shows what to register at your identity provider, built from the address you opened the page with.
   - **OIDC:** a web application (authorization code flow, with a client secret) and its redirect URI, `<address>/login/oauth2/code/sso`.
   - **SAML:** the entity ID and reply URL `<address>/login/saml2/sso/sso`, or simply this service's metadata at `<address>/saml2/service-provider-metadata/sso`.
3. **Enter what the identity provider gives back:**
   - **OIDC:** the issuer URL, the client ID and the secret. The secret is stored like any password. Issuer URLs:

     | Provider | Issuer URL |
     |---|---|
     | Microsoft Entra ID | `https://login.microsoftonline.com/<tenant id>/v2.0` |
     | Okta | `https://<org>.okta.com/oauth2/default` (custom authorization server) or `https://<org>.okta.com` |
     | PingOne | `https://auth.pingone.<region>/<environment id>/as` |
     | PingFederate | `https://<host>:9031` |
     | AWS Cognito | `https://cognito-idp.<region>.amazonaws.com/<user pool id>` |
     | Keycloak | `https://<host>/realms/<realm>` |

     The login ID is the `username-claim` (`preferred_username` by default). When the provider does not send it (AWS Cognito, some Ping setups), the first of `email`, `upn`, `cognito:username` and `sub` is used. Groups are read from `groups`, `roles`, `memberOf` or `cognito:groups`; Okta and Ping send groups only once a `groups` claim is added to the ID token.
   - **SAML:** the metadata URL or file: the federation metadata URL of Entra ID or ADFS, the metadata URL of an Okta or Ping SAML application, or the metadata file downloaded from AWS IAM Identity Center. The login ID is the NameID; the e-mail address is the simplest choice.
4. **Check settings** (optional, before saving). This server reads the identity provider with the values as typed; nobody signs in.
   - **OIDC:** the discovery document; the issuer, which must match exactly; whether a groups claim is offered; and whether the client ID and secret are accepted.
   - **SAML:** the metadata; the sign-on addresses; the signing certificates and when they expire; whether signed requests are required; and HTTPS.
5. **Map login IDs to roles:** administrator and viewer login IDs (user names or e-mails, comma separated, ignoring case; `*` as a viewer means everyone). Administrator and viewer groups are an optional extra. Anyone else is told they are not authorized and that their login ID must be mapped to the admin or viewer role. A change of these lists applies at the next single sign-on sign-in; switching single sign-on off ends the single sign-on sessions at once.
6. **Save, then restart** (`scripts\restart.cmd`). Identity provider settings are loaded at start; the tab says when a restart is needed.
7. **Test sign-in:** your identity provider opens in a new window; sign in with the account to try. You stay signed in as yourself in the dashboard. The tab shows the login ID, e-mail and groups that came back, the role they get or why they are refused, and everything the identity provider sent.
8. **Switch single sign-on on.** This is possible only after a test sign-in went through with the settings loaded now. It applies at once. Saving changed identity-provider settings switches it off again until they are tested.
9. **Switch off** applies at once too: people sign in with the built-in accounts again. An administrator signed in with single sign-on first uses **Test built-in sign-in**: the user name and password of the admin account or of a named administrator, checked without signing in (a wrong password counts like one on the sign-in page). **Switch off** is refused until such a test worked in the last 30 minutes, so someone can still get in. An administrator signed in with a built-in account does not need it.

**Direct sign-in with the built-in accounts** while single sign-on is on (`obs.security.sso.direct-access`):

| Value | Meaning |
|---|---|
| `any` (default) | Allowed. The sign-in page offers both "Sign in with your company account" and the user and password of a built-in account. Scripts, Prometheus and `curl` keep using HTTP basic |
| `local` | From this machine only: a way in when the identity provider is down, not open to the network |
| `off` | Single sign-on only. Allowed only when the tested login ID is an administrator, so someone can still change settings |

**The built-in accounts on or off with one line:** `obs.security.built-in.enabled=false` in the properties file turns off the admin account and the named users: single sign-on only, the same as `direct-access=off`, whatever `direct-access` says. Set it back to `true` to allow them again. It applies without a restart, at the next check (`obs.interval`: the file is read again when it changes), and open sessions of built-in accounts end at their next request. Map a login ID or group to the admin role first: the configuration check says so with an error otherwise.

While single sign-on is off, the built-in accounts always work, so nobody is locked out; the configuration check warns when `obs.security.built-in.enabled=false` has no effect for that reason.

| Setting | Default | Meaning |
|---|---|---|
| `obs.security.sso.type` | `none` | `none`, `oidc` or `saml2`: the identity provider loaded at start |
| `obs.security.sso.enabled` | `false` | Single sign-on in use. Set with **Switch on** after a test sign-in; the Configuration screens refuse to set it otherwise |
| `obs.security.sso.admin-users` / `viewer-users` | | Login IDs mapped to each role (comma separated; `*` = every viewer) |
| `obs.security.sso.admin-groups` / `viewer-groups` | | Optional: groups mapped to each role |
| `obs.security.sso.groups-attribute` | groups, roles, memberOf, cognito:groups, Entra ID and ADFS group and role claims | Claims or attributes holding the groups |
| `obs.security.built-in.enabled` | `true` | The admin account and named users on or off (`false` = single sign-on only). Applies while single sign-on is on. Set in the properties file only |
| `obs.security.sso.direct-access` | `any` | Direct sign-in with the built-in accounts: `any`, `local` or `off` |
| `obs.security.sso.label` | | Text of the single sign-on button |
| `obs.security.sso.logout-url` | | The identity provider's sign-out address. After **Sign out**, people who signed in with single sign-on go there, so their company sign-in ends too (built-in accounts still see the signed-out page). `{return}` = this service's signed-out page, `{id_token}` = the OIDC ID token, both URL-encoded. Examples: Entra ID `https://login.microsoftonline.com/<tenant id>/oauth2/v2.0/logout?post_logout_redirect_uri={return}`; Okta `https://<org>.okta.com/oauth2/v1/logout?id_token_hint={id_token}&post_logout_redirect_uri={return}`; Keycloak `https://<host>/realms/<realm>/protocol/openid-connect/logout?id_token_hint={id_token}&post_logout_redirect_uri={return}`. Register the signed-out page (`<address>/signed-out`) as an allowed sign-out return address at the identity provider. Must be `https://` (`http://` only on localhost). Set in **Configuration → Sign-in** |
| `obs.security.sso.oidc.issuer-uri` / `client-id` / `client-secret` | | The OIDC registration |
| `obs.security.sso.oidc.scopes` | `openid,profile,email` | Scopes asked for |
| `obs.security.sso.oidc.username-claim` | `preferred_username` | Claim used as the login ID; when it is not sent, the first of `email`, `upn`, `cognito:username`, `sub` |
| `obs.security.sso.saml2.idp-metadata-uri` | | The identity provider's metadata (URL or file) |
| `obs.security.sso.saml2.entity-id` | `<address>/saml2/service-provider-metadata/sso` | This service's entity ID |
| `obs.security.sso.saml2.signing-key-file` / `signing-certificate-file` | | PEM files, when the identity provider wants signed requests |

Good to know:

- **Who is signed in:** the user name and role show at the top right, with **Sign out**. Each sign-in, refusal, test, and switch on or off is recorded in **Events**.
- **Expired sessions:** when a session ends, the page signs in again by itself.
- **The identity provider must be reachable at start**, once its settings are saved: its OIDC discovery document or SAML metadata is read then. Use **Check settings** first.
- **SAML needs HTTPS:** the identity provider posts its answer back, so the session cookie is `SameSite=None; Secure`. Turn on HTTPS in **Server and storage**, or put the service behind an HTTPS proxy; plain HTTP works only on `localhost`. OIDC works over HTTP too.
- **Behind a proxy:** list the proxy's IP address in `obs.server.trusted-proxies` (and restart): the addresses sent to the identity provider then follow its `X-Forwarded-*` headers. Those headers are never taken from anyone else.
- **Building without SAML:** the SAML library (OpenSAML) comes from the Shibboleth Maven repository. If your network cannot reach it, build with `mvn clean install -DskipSaml`. OIDC and everything else still work.

### About this service: version, installation and settings file

Administrators open Configuration → **Server and storage** for **About this service**: the version, edition and how long the service has run; where it is installed (the folder of its jar); the settings file it reads (with **Edit**, which opens Properties file); the data and log folder; the working folder when it differs; Java and the operating system; the account and process it runs as, and its ports. Each path has a copy button, and long paths are shortened in the middle (the full path on hover). **Copy support details** copies all of it as plain text for a support request: no passwords and no addresses of the EBX servers. `GET /api/v1/about` gives viewers the version only; the folders and the machine are for administrators.

### Web server: ports and HTTPS

Section 2 of the properties file, or Configuration → **Server and storage**. Ports are read at start (`scripts\restart.cmd`).

| Setting | Default | Meaning |
|---|---|---|
| `obs.server.port` | `48090` | HTTP port of the dashboard (`port=` in `start-options.properties`, or `--port` at start, wins over it) |
| `obs.server.address` | all | Address to listen on; `127.0.0.1` = this machine only |
| `obs.server.context-path` | `/ebx-observability` | Path of the dashboard on its port; `/` = the root of the port (see below) |
| `obs.server.trusted-proxies` | | IP addresses of the reverse proxies in front of the service (comma separated). Only from these are `X-Forwarded-For`, `-Proto`, `-Host` and `-Port` used: the client address (password throttle) and the public address (sign-in). Without it, a request relayed by a proxy is never taken as coming from this machine |
| `obs.server.https.enabled` | `false` | Adds HTTPS |
| `obs.server.https.port` | `8443` | HTTPS port |
| `obs.server.https.key-store` | | Certificate file: PKCS12 (`.p12`, `.pfx`) or JKS |
| `obs.server.https.key-store-password` | | `ENC(...)` or a reference (typed in plain text, it is encrypted at the next start) |
| `obs.server.https.key-store-type` | `PKCS12` | `PKCS12` or `JKS` |
| `obs.server.https.key-alias` | | Only when the key store holds several certificates |
| `obs.server.https.redirect-http` | `false` | Sends `http://` visitors to `https://` |
| `obs.server.http.enabled` | `true` | `false` = HTTPS only |

A test certificate: `keytool -genkeypair -alias obs -keyalg RSA -keysize 2048 -validity 825 -storetype PKCS12 -dname "CN=localhost" -keystore C:/on/ebx/observability/secrets/obs-https.p12`. If the key store cannot be opened, the service still starts: HTTPS stays off, the dashboard stays on HTTP, and the screen shows why.

**Path of the dashboard (`obs.server.context-path`).** The dashboard is at `http://<host>:48090/ebx-observability/`, next to EBX's own paths (`/ebx`, `/ebx-ui`) behind a reverse proxy or on a shared host; the first-run setup at `http://<host>:48090/ebx-observability/setup`. Everything is under that path: the pages, the API (`/ebx-observability/api/v1/...`), health (`/ebx-observability/actuator/health`), Prometheus (`/ebx-observability/actuator/prometheus`) and MCP (`/ebx-observability/mcp`). At the root of the port, `/` and `/setup` send you on to the path (old bookmarks keep working); nothing else answers there. Change the path with `obs.server.context-path` (or **Path of the dashboard** in Configuration → **Server and storage**), then restart; `/` (or an empty value) puts the dashboard back at the root of its port. The start, stop, status and restart scripts read it from the settings file, so they check health and open the browser on the right address. When you change it, also:

- **Single sign-on:** register the new sign-in and sign-out addresses at the identity provider. Configuration → **Sign-in** shows them with the path.
- **Links in alert messages:** use the same path in `obs.server.public-url` (`https://observability.company.com/ebx-observability`).
- **Prometheus, MCP clients, load balancer health checks:** use the same path in their addresses.

Letters, digits, `-`, `_`, `.`, `~` and `/` are accepted (no part may start with a dot); a trailing `/` is ignored. A path that is not valid is reported on the Configuration screen and the dashboard then stays at the root of its port.

### Showing the dashboard inside EBX (iframe)

By default no other site may show the dashboard in a frame (`X-Frame-Options: SAMEORIGIN`, CSP `frame-ancestors 'self'`). To show it in EBX (a perspective item or a UI service with an `<iframe>`), list the EBX address in Configuration → **Server and storage** → *Show the dashboard inside EBX*, or in the properties file:

| Setting | Default | Meaning |
|---|---|---|
| `obs.security.embed.allowed-sites` | | Sites allowed to frame the dashboard, comma separated: `https://ebx.mycompany.com:8443`, `https://*.mycompany.com`. Applies at once. Entries that are not a site are left out, with a warning |
| `obs.security.embed.cross-site` | `false` | `true` when EBX is on another domain (not just another port or sub-domain): the sign-in cookie becomes `SameSite=None; Secure`, so the dashboard needs HTTPS. Applies at start |

Frame addresses:

| Address | Shows |
|---|---|
| `/?embed=1` | The screens without the top bar |
| `/?embed=1&tabs=0#alerts` | One view only: `overview`, `alerts`, `events`, `known` or `config` |
| `/?embed=1&env=<id>` | The overview with one environment open |

Signing in inside the frame: the built-in accounts work in the frame. With single sign-on, identity providers refuse to show their page in a frame, so the frame shows the sign-in page, whose single sign-on button opens a new window; after signing in there, **Reload** comes back to the framed address. Keeping EBX and the dashboard on the same domain is the simplest: some browsers (Safari, Firefox strict mode) do not send cookies to a frame from another domain at all.

### Where the data is kept, and cleaning up

Everything the service writes is under one folder, `obs.home` (here `C:/on/ebx/observability`):

```
C:/on/ebx/observability/
  data/observability.duckdb        monitoring history (DuckDB), plus observability.duckdb.wal
  data/sign-ins.json               last sign-in of each account (Configuration → Users and permissions)
  logs/ebx-data-observability.log  service log (older days: *.log.gz), console.log, failover-*.log
  secrets/                         master key file, HTTPS certificate, one-time admin password (until one is set)
  ebx-data-observability.pid       process id while the service runs
```

Settings are not there: they stay in `ebx-data-observability.properties`. Older releases kept the database directly in `obs.home`; it is moved into `data/` on the first start.

Clean-up happens on its own: history older than `obs.store.retention` (30 days) and log files older than `obs.logging.keep-days` (14 days, at most `obs.logging.max-total-size`, 1 GB) are deleted. To clean up by hand:

- while the service runs: Configuration → **Server and storage** → **Delete old log files** or **Clear history** (open alerts, settings and known issues are kept);
- with the service stopped: `scripts\cleanup.cmd logs`, `scripts\cleanup.cmd history` or `scripts\cleanup.cmd all`. Deleting the whole `obs.home` folder also works and resets everything except the settings (keep `secrets/` if passwords are encrypted with a key file there).

### Service log

One file, `logs/ebx-data-observability.log`, started again at 100 MB (`obs.logging.max-file-size`); older files are kept as `.log.gz` per the clean-up rules above. How much it holds is `obs.logging.level`, also on Configuration → **Server and storage** → **Service log**, applied at once:

| Level | Written |
|---|---|
| `off` (default) | Errors only |
| `info` | Start-up (version, edition, ports, settings file, data folder, environments), every alert message sent (opened, escalated, still open, resolved) with its reason and where it went, alerts switched off or on, warning digests, shut-down (how long it ran, why it stopped); warnings |
| `debug` | Also one line per check of each environment (overall status, EBX, database, JVM, time taken), and each email or webhook delivered |

Spring and the libraries write warnings and errors only. Every line about an environment carries `[env=<id> "<name>"]`, so one environment is found with `findstr "env=ft" ebx-data-observability.log` (Windows) or `grep 'env=ft'` (Linux, macOS), or by its name:

```
INFO  ... Lifecycle           : STARTED EBX Observability 1.2.0 (Lite edition) on http port 48090 | settings ... | 2 environment(s): ft, dev1 | Java 21, PID 7212
INFO  ... NotificationService : ALERT CRITICAL [env=ft "Sales EU"] ebx-down: EBX Sales EU is down | why: Connection refused (http://localhost:8080) | email to platform-admin@company.com, webhook
INFO  ... AlertingController  : ALERTS OFF [env=dev1] Alerts of dev1 switched off by admin for 4 h: planned upgrade.
DEBUG ... CollectorService    : CHECK [env=ft "Sales EU"] overall=CRITICAL ebx=UNREACHABLE 2 ms (Connection refused) database=OFF jvm=OFF | took 3 ms
INFO  ... Lifecycle           : STOPPING after 3 h 12 min: stop requested with the stop script (ebx-data-observability.stop)
```

To read the history with other tools, stop the service and open `data/observability.duckdb` with the DuckDB command line, version 2.0 or later (tables `samples`, `samples_1m`, `events`, `alerts`); older DuckDB versions cannot read the file.

## Running under load

The defaults suit dozens of environments checked every 5 s with many people watching the dashboard:

- **Checks**: `obs.workers` threads (default 8) check environments in parallel; an environment never gets a second check while one is running, and every call has a time limit, so a slow EBX never piles up work.
- **Store**: samples and events are buffered and written in batched transactions every `obs.store.flush-interval` (1 s). If the disk cannot keep up, the oldest buffered rows are dropped beyond `obs.store.max-buffered` (200,000) instead of using more memory; `ebx_obs_self_store_dropped_rows` reports it. After `obs.store.raw-retention` (48 h) points become one-minute averages, so 7-day and 1-month charts stay fast. DuckDB memory is capped at `obs.store.memory-limit` (512MB).
- **Dashboard**: chart data and configuration warnings are cached for a few seconds, so 50 open browsers cost about as much as one. **Check now** runs one forced cycle at a time.
- **Web server**: up to 200 request threads, gzip, graceful stop (20 s), sessions so the password is checked once per login. After 10 wrong passwords an address is blocked for 15 minutes.
- **Browser security**: every page and answer carries a content security policy (scripts only from this service, no plug-ins, framing only by this site or `obs.security.embed.allowed-sites`), `X-Content-Type-Options: nosniff`, `Referrer-Policy: same-origin` and a `Permissions-Policy` that switches off camera, microphone, location, payment and USB. API answers are never stored by the browser (`no-store`). The sign-in cookie is `HttpOnly`, `SameSite=Strict`, kept only in the cookie (never in an address), and `Secure` over HTTPS, also behind a proxy listed in `obs.server.trusted-proxies`. Changing calls from another site's page are refused (Sec-Fetch-Site, Origin, and the Referer of browsers that send no Origin). Names and messages from EBX, logs and settings are shown as text, never as page code. Error answers give no stack traces.
- **Safety limits**: EBX answers above 8 MB are not read; log reading is capped at 4 MB per file per cycle; notification queue 2,000 messages; secret files above 64 KB are refused.
- **Browser**: every page asset and answer is compressed (scripts, styles, translations, JSON). A dashboard open in a hidden browser tab stops refreshing and catches up the moment it is shown again, so many open tabs cost nothing. In English the page is not re-scanned for translation on each refresh. Each refresh updates the page frame by frame (cards, tiles, sections): a frame whose figures did not change is not touched, a changed one gets only its changed text updated in place, and a frame you are working in (a date being picked in **Log files**, a list open, a value being typed, text selected) is left alone until you leave it. Charts are redrawn together in one pass, and only the charts on screen ask for new points; the others load when scrolled into view.
- **Light on EBX**: what is read from EBX's JVM over JMX stays small. Deadlocks and threads are looked at once a minute, in three short calls: the states of all threads without frames, a few top frames of the request and EBX threads, and the deep frames and processor times of the busy ones only (idle pool threads, most of them, are never read twice); Tomcat's running requests are read only when a request thread is busy, one call per request processor. Connection pools are read once a minute, one call per pool, within 5 s and apart from the check, and a pool is never started by being read. Each database is asked once a minute for its session list over one short connection. An environment removed from the settings has its JMX connection closed and everything kept for it dropped.
- **Nothing waits for ever on a lost server**: every HTTP call (EBX, the AI provider, webhooks, Vault, the SSO checks) gets its whole answer, body included, within its timeout, then is cancelled (Java's own request timeout stops at the headers). Database connections get a read timeout (three times the environment's timeout, at least a minute: `socketTimeout` on PostgreSQL and SQL Server, `oracle.jdbc.ReadTimeout` on Oracle; one written in the JDBC address wins), so a query on a connection dropped without a reset ends. JMX calls end after 120 s (`sun.rmi.transport.tcp.responseTimeout`; connection pools after 5 s), mail after 10 s. The EBX and application-server log folders and kernel.log (often network shares) are read within 30 s, and the disk test has its own limit: a share that stops answering leaves the check going on without it, said once in **Events**; no second read of that folder starts while the first waits, and when it ends its lines are used at the next check, so none are lost. A check that still does not end is cut off by the watchdog (its JMX connection closed at 120 s, the check abandoned at 180 s).
- **Out of memory**: the JVM is always started with `-XX:+ExitOnOutOfMemoryError`, so instead of running on half-broken it exits and the service manager (WinSW, systemd, launchd) restarts it.
- **Memory**: the service starts with `-Xmx1g` (`java-options=` in `start-options.properties`). Raise it for many environments or a long history, and keep it above `obs.store.memory-limit`.

## First start: guided setup

No settings file and no data folder yet? Double-click **Start EBX Observability.cmd** in the `launch` folder: it creates `observability-data` and the browser opens a three-step setup at `http://localhost:48090/ebx-observability/setup` instead of the dashboard. It looks like the wizards of Configuration (a step bar, sections in boxes, the same test lines), and each **Next** says what comes next:


At that first start the service also looks once for an EBX running on this machine under its own OS user, the way the setup does. The start window shows the result under the setup address (the start script waits up to 15 seconds for it, after opening the browser; with `--logs` it is in the live log). When there is none it is a warning that names the OS user the service runs as, the accounts that run other Java processes, and what to do; it is also in `console.log`, and in the service log when that keeps warnings. The setup can only find an EBX that runs under the same OS user (and group on Linux): start EBX first, run EBX Observability under the account that runs EBX, or add the environment by hand (its address, and JMX through a port).

1. **Welcome**: choose the admin password and what to watch: EBX health, or EBX health and business data.
2. **Your EBX**: the search for EBX on this machine starts as soon as the setup opens, so its result is ready here. Each EBX found comes with its address, log folders, ebx.properties, memory monitoring and whether the database can be checked. When exactly one EBX is found it is added and tested at once; with several, click **Watch this** on each one to watch, and it is tested too. An EBX once added is shown only as its box, not listed twice. Add a server by hand with only its address: it is tested as soon as you stop typing. Tests run on their own after every change to the address, user, password, folders or memory settings (**Test again** repeats one). The EBX user and password are asked only for **EBX health and business data**, the only choice that signs in to EBX. A failed line says in plain words what it means and what to do (nothing answers at the address, a certificate not trusted, a user or password refused, a database that uses Windows sign-in, EBX's Java process not found under this account, a folder this account cannot read...), with the technical error next to it; the environment wizard of Configuration does the same. **Next: alerts** opens once every server has been tested; each server's box says **Not tested**, **Testing...**, **Works** or **Did not answer**. A server that did not answer can still be kept: it shows as down until it answers.
3. **Alerts and start**: who gets email (optional); the mail server is asked only once an address is typed, so without email this page is short. **Ready to start** sums up what is saved; passwords are stored encrypted, with a key file created for you. Then **Save and start monitoring** and **Start Observing**.

Screens: [welcome](docs/setup-wizard/setup-1-welcome.jpg) · [EBX found](docs/setup-wizard/setup-2-found.jpg) · [tested](docs/setup-wizard/setup-2-tested.jpg) · [alerts](docs/setup-wizard/setup-3-alerts.jpg) · [finish](docs/setup-wizard/setup-4-finish.jpg).

It writes a complete `ebx-data-observability.properties`, with every section explained, and the dashboard starts at once; sign in as `admin`. For safety the setup only opens from a browser on the same machine while nothing is configured. Later, admins can run it again from Configuration → Environments → **Guided setup** to add servers.

To start over on a machine, stop the service and rename or delete `ebx-data-observability.properties`.

### Themes: System, Light and Dark

Each person chooses the look of the dashboard with the three buttons in the top bar: **System** (the default: follows the computer's light or dark setting, and changes with it), **Light** (the EBX look) or **Dark**. The choice is kept per person on the server, so it follows them to any browser, and copied in the browser so the page opens in it at once, without a flash of the other theme. It works in Chrome, Edge and Safari. The sign-in page and the guided setup keep the light EBX look. On a phone the buttons are hidden and System applies, unless a choice was saved from another screen.

### Languages and field help

The whole interface (dashboard, Configuration screens and guided setup) can be shown in **English** (the default), **Français** or **Español**: pick the language in the top-right corner of the dashboard or the setup. The choice is remembered in the browser; `?lang=fr` or `?lang=es` in the address also works. Every setting has a **?** button that explains what to enter, and fields with usual values are dropdowns. Alert titles, advice and validation messages written by the server stay in English.

The texts are in message files under `src/main/resources/static/i18n/`:

| File | Language |
|---|---|
| `messages.properties` | English (default, and the fallback for any missing text) |
| `messages_fr.properties` | French |
| `messages_es.properties` | Spanish |

`help.*` keys are the field help, `ui.*` keys the screen texts (matched against the English shown on screen; `{0}` stands for a value such as a number or a name). To add a language, copy `messages.properties` to `messages_<code>.properties`, translate the values (UTF-8) and add the code to `LANGUAGES` in `static/fields.js`.

## Standalone package (another Windows, macOS or Linux machine)

`mvn clean package` writes one application jar (`target/ebx-data-observability.jar`) and the release zip `target/ebx-data-observability-<version>.zip` (the contents of `src/main/dist/` plus that jar). `mvn clean verify -Prelease` (what `scripts/release.*` runs) leaves only the zip in `target/` after the tests; without `-Prelease`, `target/` keeps the jar the developer scripts run, the classes and the test and coverage reports. Unzip it on any machine with Java 17 or later, 21 recommended (or copy a Java runtime into its `jre/` folder) and run `scripts\start.bat` or `scripts/start.sh`; every script (`start`, `stop`, `restart`, `status`, `encrypt`, the macOS double-click files) is in `scripts/`, the top of the folder keeps the jar, the settings, the README and the user guide, and `service/` holds Windows (WinSW), Linux (systemd) and macOS (launchd) service files. On a server without a browser, the first start prints a one-time setup address to open from another machine. See `src/main/dist/README.md`, the read-me of the package.

## Start, stop, restart

Double-click in the `launch` folder of the project:

| File | What it does |
|---|---|
| **Start EBX Observability.cmd** | Builds the application if it was never built, starts it in the background, waits until the dashboard answers and opens it in the browser. If it already runs, it just opens the dashboard. |
| **Start EBX Observability.command** (macOS) | The same from Finder: double-click it (the first time, right-click → **Open**). **Stop** and **Restart** have their own `.command` files; on Linux, use `scripts/start.sh`, `stop.sh`, `restart.sh` and `status.sh`. |
| **Stop EBX Observability.cmd** | Asks the service to stop: it saves what it still holds and exits (forced after 30 s if needed). |
| **Restart EBX Observability.cmd** | Stop, then start and open the dashboard. Use it after changing ports or other settings marked (restart). From the project folder it also rebuilds first when the sources changed since the last build (see below). |

The windows close by themselves after a few seconds; when something goes wrong they stay open with the reason. The same from a command prompt: `scripts\start.cmd` (add `--no-browser` to skip the browser, `--logs` to show the log live), `scripts\stop.cmd`, `scripts\restart.cmd`, `scripts\status.cmd`; on Linux and macOS `scripts/start.sh` (also `--logs`), `stop.sh`, `restart.sh`, `status.sh`. They build the jar when it is missing, then run the scripts of the release package (`src/main/dist/`) on the project folder, so both behave the same. With `--logs` the log is shown from its first line while the service starts, then followed live; Ctrl+C stops showing it and the service keeps running. If the service stops while starting, the start script says so at once and shows the last log lines.

What the start scripts check, so a start never fails silently:

- **It is this service that answers.** The dashboard counts as started only while the started process still runs, so another program answering on the port is not taken for it. A pid file left by a crash that names a pid since given to another program is ignored (start does not say "already running", stop does not stop that program).
- **The health check never goes through a proxy** (`HTTP_PROXY` / `http_proxy`). Without `curl` or `wget` (Linux) the "STARTED" line of the console log tells; without `curl` (older Windows) PowerShell asks.
- **A data folder it cannot write to,** Java that cannot be started (PowerShell blocked by a policy on Windows, say) and a service that stops while starting or does not answer within 2 minutes are each said on the terminal, with the last log lines.
- **The browser:** macOS opens it; on Windows' Linux (WSL) the Windows browser opens (`wslview`, else `cmd.exe /c start`); on a Linux desktop `xdg-open`, then `gio`, `sensible-browser`, `x-www-browser`. Where none can open it (over SSH, a server without a desktop session, none of those programs installed) the script prints the address to open instead.
- `restart.sh` runs `stop.sh` and `start.sh` through `sh`, so it works even where the scripts lost their execute permission.
- **Restart rebuilds when the sources changed.** From the project folder, `scripts\restart.cmd` (and **Restart EBX Observability.cmd**, `scripts/restart.sh`, the macOS `.command`) stops the service, then, when a file under `src/` or `pom.xml` is newer than `target/ebx-data-observability.jar` (a `git pull`, another branch, an edit), runs `mvn clean install` before starting again, tests included (a few minutes), so the restart runs the new code. Set `OBS_SKIP_TESTS=1` to skip the tests. Nothing changed: it starts the same jar at once. If Maven is missing or the build or a test fails, the service stays stopped and the window says what to run. The release package's own restart scripts do not build.

**Port, data folder and memory: `launch/start-options.properties`.** A small file next to the double-click files, read by every start, stop, status and restart script:

```
port=48090
home=observability-data
java-options=-Xms256m -Xmx1g
```

It holds the defaults; change a value and restart. Its values win over `obs.server.port` and `obs.home` of `ebx-data-observability.properties`; empty a value (`port=`) to use the settings file instead. A relative `home` is inside the project folder: `home=observability-data` is the `observability-data` folder at the project root, the same folder as before the double-click files moved to `launch`. `java-options` are the Java options of the service: `-Xmx` is the most memory it may use (1 GB by default; keep it above `obs.store.memory-limit`). Stop and status find the service in the folder the file names.

For a single run, `--port` / `--home` win over the file, e.g. `scripts\start.cmd --port 9090 --home D:\obs-data`, `"launch\Start EBX Observability.cmd" --port 9090` or `scripts/start.sh --port 9090` (or the environment variables `OBS_PORT` / `OBS_HOME`; `OBS_JAVA_OPTS` for the Java options). The start script notes them in `ebx-data-observability.run.cmd` (`.run` on Linux and macOS), so stop and status find that run and a plain restart keeps them; a plain start goes back to `start-options.properties`. Configuration → **Server and storage** names the file and shows when the running port or folder came from it. Started directly with Java, the file is not read: use `java -Dobs.server.port=9090 -Dobs.home=D:/obs-data -jar target/ebx-data-observability.jar`.

Other settings file: `set OBS_CONFIG=C:\path\my.properties` before starting. To run it as a Windows service or a systemd unit, see the `service` folder.

## Endpoints

| Path | Who | Purpose |
|---|---|---|
| `/` | viewer | Live dashboard, alerts, events, known issues, configuration. Every path in this table is under `/ebx-observability` (`obs.server.context-path`) |
| `/setup` | open (this machine or the setup token) until an administrator exists; then a signed-in admin | First-run setup (`setup.html`); `/startup` and `setup.html` send you on to it. Once an admin password or a named administrator exists, the setup never sets or replaces the admin password |
| `/signin`, `/signed-out` | open | The sign-in page, and the page shown after **Sign out**. No page address has `.html`: `signin.html`, `signed-out.html`, `sso-test-done.html` and `index.html` send you on to `/signin`, `/signed-out`, `/sso-test-done` and `/` |
| `/api/v1/...` | viewer (GET) / admin (changes), within the permissions of each screen area | Same data as JSON. Viewers get `/api/v1/config`, `/api/v1/fleet` and `/api/v1/instances/{id}` without addresses, accounts, folders, secret references or recipients. Changes to a user (deleted, switched off, new password, roles) apply to their open session at the next request |
| `POST /api/v1/ai/summary?instance=`, `POST /api/v1/ai/explain/{alertId}` | viewer | AI summary of the fleet or one environment, and explanation of an alert (POST: they spend the daily token budget) |
| `POST /api/v1/ai/explain/tip/{tip}?instance=` | viewer | A tip of an environment's details explained by the AI (`db-space`); its figures are read on the server, the built-in tip comes back when the AI is off, out of budget or fails |
| `GET /api/v1/series?metric=&instances=&minutes=` | viewer | One measure for up to 20 environments in one request (My views) |
| `GET /api/v1/about` | viewer (version) / admin (also folders, settings file, Java, OS, ports) | About this service |
| `GET /api/v1/ai/status` | viewer | AI summaries on or off, provider and model, tokens used today against the budget, last answer and last error (no address or key) |
| `POST /api/v1/admin/ai/models`, `POST /api/v1/admin/ai/test` | admin | The chat models of the provider as typed, newest first; a test of the settings as typed (or of the saved ones without a body) |
| `GET /api/v1/instances/{id}/data-series?minutes=` | viewer | The record count of every checked table of one environment over time, in one request and one history query (Business data health) |
| `GET /api/v1/instances/{id}/charts?metrics=&minutes=` | viewer | Up to 40 measures of one environment in one request and one history query (the charts of its details) |
| `PUT /api/v1/me/theme` | viewer (their own) | The signed-in person's theme: `{"theme": "system"}`, `"light"` or `"dark"`; `GET /api/v1/me` returns it |
| `/api/v1/me/layout`, `/api/v1/me/views` | viewer (their own) | The signed-in user's Overview layout and views: `GET`, `PUT` (a JSON object under 64 KB), `DELETE` |
| `/actuator/prometheus` | metrics token or viewer (`obs.metrics.prometheus.public=true` opens it) | Prometheus scrape; metrics start with `ebx_obs_` |
| `/actuator/health` | open | Liveness of the module itself |
| `/api/v1/admin/diagnostics/{id}/jobs` | admin | Background diagnostics (what the screen uses): `POST ?kind=thread-analysis\|thread-dumps\|class-histogram\|gc\|support-bundle` starts one and answers at once (409 while another runs), `GET` lists the results of the last hour (with the step reached, and the histogram's top classes and growth), `GET /{job}/download` downloads the thread dumps, class histogram or support bundle, `DELETE /{job}` cancels a running one |
| `/api/v1/admin/diagnostics/{id}/...` | admin | Thread dump, class histogram and garbage collection answered when done (for scripts), and the flight recording of an environment's EBX JVM |
| `GET /api/v1/notify` | viewer (destinations and routes, without addresses) / admin (also addresses, webhook kinds and the mail server) | Alerts and Notifications |
| `PUT /api/v1/admin/notify`, `POST /api/v1/admin/notify/test` | admin | Saves destinations, routes, delivery, people, rotas, maintenance windows and the mail server at once; sends a test message to one destination, saved or not |
| `GET /api/v1/admin/notify/who`, `/preview`, `/log`, `/noise`; `POST /sample`, `/fix` | admin | Who would get an alert (`?environment=&rule=&severity=`), its message (`&kind=&language=&type=`), the delivery log (`?hours=`), the noise report (`?days=`); a sample sent for real; the one-click fix of the noise report |
| `/api/v1/me/notifications`, `/api/v1/me/mutes` | viewer (their own) | My notifications: `GET`, `PUT` (language, quiet hours, weekly summary); mutes: `POST` (`what` env, rule or alert, `hours`), `DELETE ?what=&value=` |
| `GET /api/v1/me/alerts/{id}`, `POST /api/v1/me/alerts/{id}/ack` | viewer | One alert (for the page a message's link opens); acknowledge it: no more repeats or escalation, and the people who got it are told (409 when it is no longer open) |
| `/api/v1/admin/alerts/{id}/dismiss`, `/reopen` | admin | `POST`: dismisses an open warning (409 for a critical alert or one no longer open), or opens it again |
| `/api/v1/service/status` | admin, operator | The status bar: memory of this service (Java heap, history database, other Java memory), disk of its data folder (free, total, history file), threads, uptime, version and PID; no folder |
| `/api/v1/service/logs?days=1` | admin, operator, with Download logs | The service's own log files as a zip (`days` 1, 7, 30, or 0 for all); `/logs/info?days=` gives their count and size |
| `/api/v1/control/logs/{environment}/archive` | Download logs (admin by default) | Log zips from the Control tab, as Diagnostics: `POST ?from=&to=&logs=critical\|full` starts one, `GET /{job}` follows it, `GET /{job}/download` downloads; the answers name no folder |
| `/api/v1/admin/diagnostics/{id}/logs` | admin | Log zips: `POST ?from=&to=&logs=critical\|full` starts one, `GET` lists them, `GET /{job}/download` downloads, `DELETE /{job}` cancels or deletes |
| `/api/v1/jmx/local` | admin | Java processes on this machine (EBX ones flagged), for local JMX |
| `GET /api/v1/me` | everyone signed in | Who is signed in: user name, full name (`fullName`, null when not set), roles, the permission of each screen area (`areas`), whether the control plane is theirs, whether their password must be changed |
| `POST /api/v1/me/password` | named user or the built-in admin | Changes their own password (`current`, `password`), following the password rules |
| `/api/v1/admin/users[/{name}]` | admin | Named users and the built-in admin account: `GET` (with `fullName`, `email` and `lastSignIn`; never a password); `POST` adds (`name`, `roles`, `password`, optional `fullName` and `email`); `PUT` changes `roles` or `enabled`; `DELETE`; `POST /{name}/password` chooses a new one, to change at the next sign-in |
| `GET /api/v1/admin/users/export` | admin | The named users as a CSV file (`user,full name,email,roles,on`); never a password |
| `POST /api/v1/admin/sso/test-direct` | admin | Tests a built-in sign-in (`user`, `password`) without signing in: it must work and be an administrator. Needed before an administrator signed in with single sign-on switches it off. A wrong password counts like one on the sign-in page |
| `POST /api/v1/admin/users/import` | admin | Imports users from CSV text: `{"csv": "...", "password": "first password of new users", "apply": false}` answers line by line what would happen (`ADD`, `CHANGE` with `was`, `SAME`, `SKIP`, `ERROR` with `message`), `notInFile`, `problem` and `canApply`, changing nothing; `"apply": true` applies it in one write, refused (400) when a line has an error or nothing changes |
| `PUT /api/v1/admin/access` | admin | Saves the screen's changes at once: `users` (`name` with `roles`, `enabled`, `fullName` and/or `email`; a blank `fullName` or `email` removes it), `permissions` (`{"viewer":{"events":"hidden"}}`). All are checked first; one refused change saves none. The audit trail says which details changed, not the name or address |
| `/api/v1/admin/permissions` | admin | `GET` every screen area with each role's permission, default and limits; `PUT {"roles":{"viewer":{"events":"hidden"}}}`; `POST /reset` back to the defaults |
| `GET /api/v1/control`, `/actions`, `/runs[/{id}]` | operator | Control plane: the actions and the last runs (one request), a run's state, output and link |
| `GET /api/v1/control/runs/{id}/output?since=`, `GET /api/v1/control/logs/{environment}?lines=100&knownServer=&knownKernel=&only=server\|kernel`, `/stream` (server-sent events, same answer), `/search?which=&q=&max=200` | operator (runs); EBX logs area (admin, operator) for the logs | A run's terminal lines after `since`; the last lines of the environment's application-server console log (`server`) and `kernel.log` (`kernel`) in one answer. With the `known` of the last answer, each is `unchanged`, `append` (only the new lines; `continues` when the first ends the last line shown) or a whole new tail |
| `POST /api/v1/control/actions/{id}/run` | operator | Runs an action: `reason` (required), `confirm` (the environment's name when asked). 409 while another run on the same environment is not over |
| `/api/v1/admin/control` | admin | Control plane settings: `GET`; `PUT` `enabled`, `timeout`, `healthWait`; `PUT /actions/{id}` adds or replaces an action (an empty `token` keeps the saved one); `DELETE /actions/{id}` |
| `PUT /api/v1/config/edition` | admin | Switch between `lite` and `full` |
| `/mcp` | MCP client token | MCP server (Streamable HTTP, JSON responses) |

### Grafana / Prometheus

```yaml
scrape_configs:
  - job_name: ebx-observability
    metrics_path: /ebx-observability/actuator/prometheus
    authorization:
      credentials_file: /etc/prometheus/ebx-obs.token   # the value of obs.metrics.prometheus.token
    static_configs:
      - targets: ['obs-host:48090']
```

The metrics are not open by default. Set `obs.metrics.prometheus.token` (at least 32 random characters, for example `openssl rand -base64 32`, kept as `env:OBS_PROMETHEUS_TOKEN`) and give the same value to the scraper; the token opens the metrics and nothing else. A scraper can also sign in as a viewer with HTTP basic. `obs.metrics.prometheus.public=true` (restart) opens them to anyone who can reach the port. Ten wrong tokens from one address make it wait 15 minutes.

Useful series include:

- `ebx_obs_up`;
- `ebx_obs_starting` (1 while EBX starts, see above);
- `ebx_obs_health_latency_ms`;
- `ebx_obs_db_latency_ms`;
- `ebx_obs_db_heartbeat_ms`;
- `ebx_obs_table_rows`;
- `ebx_obs_table_age_seconds`;
- `ebx_obs_log_errors`;
- `ebx_obs_alerts_open`;
- `ebx_obs_jvm_heap_percent`;
- `ebx_obs_jvm_oldgen_after_gc_percent`;
- `ebx_obs_jvm_gc_time_percent`;
- `ebx_obs_jvm_threads`;
- `ebx_obs_db_connections_active`, `_idle`, `_stale` and `_idle_in_transaction` (what the database says), `ebx_obs_db_pool_active` and `ebx_obs_db_pool_max` (what the pool says), all labelled `datasource`, and `ebx_obs_db_connections_waiting` (threads waiting for a connection);
- `ebx_obs_threads_stuck` (the stuck requests above) and `ebx_obs_threads_blocked` (when the threads can be looked at), `ebx_obs_heap_full_hours` (the forecast time to a full memory, when it rises);
- `ebx_obs_tomcat_busy_threads` (the server's busy request threads, whichever server it is: the name stays for existing dashboards);
- `ebx_obs_tomcat_http_5xx` (the same for HTTP 5xx answers);
- `ebx_obs_disk_used_percent`, `ebx_obs_disk_free_mb`, `ebx_obs_disk_read_ms` and `ebx_obs_disk_write_ms` (also labelled `kind`: `repository` or `logs`);
- `ebx_obs_license_days_left`, `ebx_obs_startup_seconds` (the last EBX start-up) and `ebx_obs_startup_average_seconds` (the last 10), when the EBX log folder is read;
- in Full, `ebx_obs_db_connections`, `ebx_obs_db_long_queries`, `ebx_obs_db_blocked_sessions` and `ebx_obs_db_reclaimable_mb`.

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

The MCP server is on by default (`obs.ai.mcp.enabled=true`; `false` turns it off). Administrators can also switch it off and on in **Configuration → AI** (**MCP server on**, then **Save**); it takes effect at once, without a restart. It answers only assistants with a token: each client has its own (`obs.ai.mcp.tokens[n]`), so nothing connects until one is added. A token needs at least 32 random characters (for example `openssl rand -base64 32`); a shorter one is refused and shown as an error in Configuration. Ten wrong tokens from one address make it wait 15 minutes. Claude Desktop example, using the `mcp-remote` bridge:

```json
{
  "mcpServers": {
    "ebx-observability": {
      "command": "npx",
      "args": ["-y", "mcp-remote", "http://localhost:48090/ebx-observability/mcp", "--header", "Authorization: Bearer ${OBS_MCP_TOKEN_CLAUDE}"],
      "env": { "OBS_MCP_TOKEN_CLAUDE": "same-token-as-the-service" }
    }
  }
}
```

AI summaries (`obs.ai.llm.provider=anthropic|openai|azure-openai|openai-compatible|ollama`; see [Setting up AI summaries](#setting-up-ai-summaries)) send only alert and event text, with emails and secrets masked. They are limited by `obs.ai.summary.daily-token-budget`. With `none`, a built-in summary is used. An answer from the AI provider ends with a reminder that it comes from an external AI service and can contain mistakes.

## Overview layout

Arrange the **Overview** your way; it is saved for your sign-in (so it follows you to any browser) and kept in the browser too.

- **Move**: drag the ⠿ handle of a tile, chart or environment card.
- **Resize**: drag a card's bottom-right corner. Width snaps to 1, 2 or 3 columns, height in 20 px steps; double-click the corner for the default size. A wide environment card shows its lines in two columns.
- **Live trends** of an environment: each chart can be moved by its handle and resized by its corner the same way (a taller chart draws its line taller). The order and sizes are saved and apply to every environment.
- **Layout**: *Standard*, *Compact* (more, smaller cards), *Environments first*, *Charts first*, or *Wall screen* (big text, full width). Tick **Tiles**, **Charts** and **Environments** to show or hide each section. To keep the first screen simple, a new user (or **Reset**) sees the environments only: **Tiles** and **Charts** start unticked, and picking *Charts first* ticks **Charts**. A layout already saved is kept.
- **Compact details**: an environment's **Disks** tile shows one card per folder (the EBX repository and log folders may be on different file systems): a small 3D pie of the share used, in a colour that changes with it (green up to 60 %, through amber at 85 % to red at 100 %; a few SVG shapes, no image), the use and free space, then filling, read and write times. The **Memory** tile shows the heap, the memory still in use after garbage collection and the machine RAM with the same pies and colours. Each card also shows the **Folder size**: all the files of the folder itself (`ebxRepository`, `ebxLog`), apart from the use of its disk, which other files share, and its share of the disk. With EBX 6, the repository card also shows **Indexes**: the total size of the `indexes*` folders of the repository folder, where EBX keeps its search indexes, and their share of the disk. Each folder is walked once in the background every 30 minutes for both (at most 1,000,000 files, then shown as "at least"), never during a check. When writes in the repository folder are slow (the disk test over `obs.thresholds.disk-write-slow` 3 checks in a row, as for the warning), the card shows **Slow, N checks in a row** and adds a **Tip**: an antivirus scanning `ebxRepository` in real time is a common cause; have the folder and its `indexes` folders excluded from real-time scanning. In the Full edition, **JVM details** holds what only matters when tuning Java: one line of figures (heap, non-heap, time spent collecting, classes, threads, sessions) with **Memory pools and garbage collectors** folded under it (the three code caches as one). The real memory pressure stays in the **Memory** tile.
- **Hide**: the eye button next to the handle of a tile, an Overview chart, a frame of an environment's detail (Disks, JVM details, the application server's requests and pools, How long each check took...) or a live trend chart takes it off the screen. A **Hidden:** line takes its place, naming what is hidden: click a name to show it again, or **Show all**. A hidden chart is not drawn and asks the server for nothing; its data is still collected and its alerts still raised. **What needs attention** cannot be hidden. What is hidden in an environment's detail is hidden for every environment.
- **No empty space**: the frames of an environment's detail are placed in their order where the columns they need are free highest up. A frame beside a taller one is stretched down to the next frame, and a few columns no other frame could use are given to the frame beside them, so no empty band is left between frames at any width.
- **Reset layout** goes back to the standard layout: order, sizes and sections, and shows everything hidden.

The layout belongs to the account: when several people share one sign-in (a wall screen, a shared viewer), a change by one of them shows for all of them.

## My views

**My views** puts charts from several EBX environments on one screen, for example the heap of every production server, or the response time of the test and production EBX side by side.

- **New view**, then give it a name. Each user has their own views (viewers too), saved to their account like the layout.
- **Add a chart**: choose a **measure** (EBX response, database response, heap used, GC time, JVM CPU, busy request threads, requests and HTTP 5xx per minute, repository heartbeat, free machine RAM), the **environments** (up to 20), and how to show them: **one chart, a line per environment** (with a legend and the latest value of each), or **one chart per environment, side by side**.
- Each chart can be moved earlier or later, made wider (full width) or narrower, and removed. The time range (5 min to 1 month) applies to the whole view. Hover a chart to read every environment's value at that time.
- **Full screen** shows the view alone, for a wall screen; the charts refresh with every check.
- A chart of a removed environment says so instead of breaking. A view holds up to 24 charts.

The charts read `GET /api/v1/series?metric=&instances=a,b&minutes=`: one request per chart for all its environments, answered from the same short cache as the Overview charts.

Icons are coloured by what they stand for, the same on every screen: memory blue, CPU orange, database and data teal, application server indigo, network and response sky blue, time cyan, AI magenta, charts violet, logs and files grey. Red, amber and green are kept for status (chips, tiles, banners).

The page is light on the browser: while it waits it only animates the Live dot, drawn without repainting the page, and `/app.js` is made smaller (comments and indentation removed) and compressed once at start, so it is about 70 KB and costs the server no work per request; it is asked again only when it changed (`ETag`). A chart enlarged in its window stops refreshing while the tab is hidden. The charts of an environment's details come in one request (one query of the history database, about 0.1 to 0.2 s for 15 charts over a month, instead of 15 requests waiting for each other), and the browser keeps their points until a new one is due: about 300 points per range, so 1 day is asked again every 4.8 minutes and 1 month every 2.4 hours, not at every refresh. Fonts and images are kept by the browser for a week.

The Overview uses wide screens (up to 2200 px; Compact 2560 px; Wall screen the full width) and adds columns as the window grows, up to a limit per layout so cards never become tiny; on a phone everything stacks in one column.

## Events: pages and clean-up

The **Events** tab shows 10, 50 or 100 events per page (remembered in the browser), with the total and first/previous/next/last page buttons. Administrators can delete events to keep the store small:

- **Delete selected**: the ticked rows (the header box ticks the whole page).
- **Delete selected and similar**: also every other event, of any age, from the same environment, source, category and level whose message is the same apart from its numbers (times, ids, counts and durations change from one occurrence to the next).
- **Delete all matching**: every event that matches the current search and filters.

Each asks first and says how many events it will delete. The space is given back to the store file at once. To stop a recurring line instead of deleting it again and again, make it a **Known issue**.

## Control plane (operators)

Operators start, stop or restart EBX and run CI/CD pipelines from the **Control** tab, with the actions an administrator defined in **Configuration → Control plane** (`obs.control.actions[n].*`). It is on by default; `obs.control.enabled=false` hides the tab and refuses every control call (`404`).

| `type` | How it runs | `kind` |
|---|---|---|
| `command` | A program on this machine with its arguments (`command`, quotes keep spaces), without a shell: the Tomcat scripts, `systemctl`, `docker`, a company script. Exit code 0 is success | any |
| `ssh` | `command` on `host` through the system's `ssh` client: key sign-in only (`key-file`), the host's key must be known (`known-hosts-file`) | any |
| `windows-service` | `sc.exe` on this machine or `host`: a restart stops the service, waits until it is stopped, then starts it | start, stop, restart |
| `kubernetes` | The Kubernetes API (`url`, `namespace`, `deployment`, a service account `token`): restart is a rolling restart, stop scales to 0 pods, start to `replicas` | start, stop, restart |
| `azure-devops` (default CI/CD) | Runs pipeline `pipeline` of `project` at `url` (`https://dev.azure.com/<organization>`) on branch `ref`, with a personal access token (Build: Read & execute) | pipeline |
| `jenkins` | Builds job `pipeline` (`folder/job`) with `user` and its API token | pipeline |
| `gitlab` | Creates a pipeline of `project` on `ref` | pipeline |
| `github` | Dispatches workflow `pipeline` (`deploy.yml`) of `project` (`owner/name`) on `ref` | pipeline |

`parameters.<name>` are sent as template parameters (Azure DevOps), job parameters (Jenkins), variables (GitLab) or inputs (GitHub). Tokens are stored encrypted like every password, never shown or logged; CI/CD and Kubernetes addresses must be `https://` (`http://` only on this machine).

- **Running one:** **Run** asks why (kept in the audit trail) and, for production (or `confirm=type-name`), the environment's name. One run at a time per environment; each has a time limit (`obs.control.timeout`, 10 minutes by default, or the action's own `timeout`): a program past it is stopped.
- **No false alarms:** a start, stop or restart pauses the alerts of its environment. After a start or restart, the run waits for a check that sees EBX up (`obs.control.health-wait`, 10 minutes) and says "EBX of prod answers again after 94 s", or that it did not come back, and alerts apply again. After a stop, alerts stay paused until a check sees EBX stopped and then answering again (started by the control plane or by other means), at most 24 hours. **Turn alerts on** (or off) on the environment ends a pause at once. Pauses are kept in memory: restarting EBX Observability ends them.
- **Following it:** each run has its **Terminal output** shown by default: what the action prints (the last 200 lines), received line by line every second while it runs (only the new lines: `GET /api/v1/control/runs/{id}/output?since=`), with **Copy**; then a link to the pipeline run and the result. Every run goes to **Events** (source `control`) and the audit trail.
- **Finding lines in the EBX logs:** **Level** keeps all lines, warnings and errors, or errors only, together with the quick search; the arrows (or Enter and Shift+Enter in the search box) go from one match to the next in both panes; **Search the whole file** asks the service for the older lines of the current files (their last 32 MB, the newest 200 matches, at most two searches at a time); **Go to** scrolls to the first line at or after a time; **Local time** shows the times that say their zone (ISO with `Z` or an offset, EBX's `EST`, `CET`...) in this browser's time zone, the original in the tool tip.
- **Pushed as written:** new lines come by server-sent events (`/stream`): the browser asks nothing while nothing is written, and the service looks at each followed file once a second (a file-status look; the new bytes only when it grew), with a heartbeat every 25 s. At most 64 streams at once and 30 minutes each (then the page opens a new one, so permissions are checked again); when a stream cannot be opened (an old proxy, too many people), the page asks every 3 s as before. Measured: 50 pages following busy logs cost about 4% of one core.
- **Side by side:** **Side by side with...** shows the same log (kernel.log or the application server's) of two environments, for example production and DR during a failover.
- **A run and its logs:** a run started from the Control tab pins the logs to its environment (**Following the run**); when the run is over (EBX answers again, or it failed), following pauses so its lines stay in view. **Follow its EBX logs** on a run does the same afterwards.
- **EBX logs:** for administrators and operators (the **EBX logs** permission), also when the control plane is off; the actions and runs above them stay the operators'. Off by default, so nothing is read from the log folders until someone needs it. **Lines** chooses how many lines each pane shows and follows: 100 (the default, light for the browser and the service), 250, 500 or 1000, remembered in the browser. The expand button of a pane shows that log over the whole screen with the tools above it (search, Pause, Lines); the button again or Esc closes it. **Download** shows only to the roles allowed to download logs. When on: **quick search** keeps only the lines of both panes that contain what you type (new lines too) and marks it, with the count per pane, and **Copy** copies those lines; **Pause** stops the requests and keeps what is shown (**Resume** asks for what was written meanwhile); **Wrap** breaks long lines or keeps them on one line (remembered); **Download** zips the logs of a period, **Critical** or **Full**, as Diagnostics does for administrators, and starts the download when the zip is ready (kept 24 hours; requests and downloads in **Events**). The state shows **Following** or **Paused** and the time of the last new line. **Show logs** turns them on; turning it off hides them, stops the requests and lets the lines go (the choice is not kept: the next visit starts with them off). When on, under the actions, two panes side by side show the last 1000 lines of the chosen environment's application-server console log (Tomcat `catalina.out` or the newest `catalina.*.log` / `*-stdout*.log`, JBoss `server.log`, Liberty `console.log` or `messages.log`, from its application-server log folder) and of EBX's `kernel.log` (its EBX log folder), followed every 3 seconds while the tab is open and they are on. Drag the bar between the panes to share the width, the edge below them to set the height (or use the arrow keys on them; double-click the bar to share equally); the sizes are remembered in the browser. On a narrow screen the panes stack. Errors show in red, warnings in amber. Light on EBX and the browser: one request brings both logs, and only what changed: nothing when a file is the same (one file-status look, no read), only the bytes written since the last look when it grew (appended to the pane), the whole tail only after a rotation, read backwards from the end of the file so only those 1000 lines are read; each pane keeps 1000 lines.
- **The action form** (add, edit, duplicate) fits one screen without scrolling: name, environment and id on one line (the id follows the name until typed), **What it does** and **How it runs** as icon tiles (only the ways that fit are offered; a pipeline starts with Azure DevOps), a one-line explanation of the chosen way, its fields in three columns with examples (Tab takes one), and **More options** (confirmation, time limit, pipeline parameters) folded.
- **Duplicate:** **Configuration → Control plane** copies an action with every setting, the token included (copied on the server, never sent to the browser); change what differs, such as the environment, and save.
- **Never through MCP:** AI assistants cannot run actions.

## Diagnostics (administrators)

Open an environment on the **Overview**: administrators see two tabs above its panels, **Overview** and **Diagnostics** (with the number of stuck threads when there are some). The Diagnostics tab has three full-width tiles, each as tall as its content: **Threads**, **Tools** and **Log files**. As on the Overview, each tile can be hidden (the crossed-eye button; **Hidden: ... · Show all** above the tiles brings it back) and dragged to another place, and the choice is kept per person. Apart from **Log files** (below), it works through the environment's JMX connection, so JMX must be on (local attach or a remote port; a remote JMX user needs `readwrite` access, `readonly` is not enough to run these).

Everything that can take more than a moment runs **in the background** on the service: the page gets an answer at once, and the tool's card shows a spinner, the step reached (dump 2 of 3) and the time taken. While one action runs, the other buttons are greyed out and say why. A file asked for on the page is downloaded as soon as it is ready; each result of the last hour (file or figures) stays under **Recent results** for every administrator. Files are written under `obs.home/tmp/diagnostics`, never kept in memory, and deleted after an hour or at the next start.

In the **Overview** tab, a count of **Stuck threads**, **Blocked threads** or **Deadlocked threads** above 0 is a link: it opens the Diagnostics tab on its **Threads** tile.

- **Support bundle**: typically what support asks for, in one zip, in about a minute: three thread dumps 20 seconds apart, the last thread analysis of the hour, the figures of the last check (`environment.json`, as the dashboard shows them: no password or secret) and the critical logs of yesterday and today, with a `README.txt` listing them. The support bundle and the thread dumps can be cancelled while they run (nothing is kept), and need no watching: leave the page and come back, the download waits under **Recent results**, and a message says when it is ready.

### Threads: stuck-thread analysis

The **Threads** tile shows the figures of the last check (threads, stuck, blocked, deadlocked, busy server threads) and what that check found. **Analyse stuck threads** looks at every thread three times, five seconds apart (about ten seconds, in the background), and shows:

- **Thread states**: how many threads run, are blocked, wait or wait with a time limit.
- **Did not move**: the threads on exactly the same code in all three looks, requests first, with what they wait for (**Database**, **Lock** and the thread holding it, **Outside call**, **Sending to the browser**) or **Running** when they use more than half a processor on the same code. Idle pool threads, threads resting between rounds and this service's own JMX connection are left out, as for the alerts.
- **Crowded locks**: a lock two or more threads wait for, held by the same thread in the first and the last look.
- **Busiest threads**: the share of one processor each thread used between the first and the last look (from 5 %).

The analysis only reads the threads: nothing changes in EBX. It does not stop or interrupt threads: Java offers no safe way to stop a thread from outside (it can leave EBX's locks and transactions half done), and remote JMX has no such operation. To free a stuck request, look at what it waits for (often a long query or a lock held by another request), or restart EBX from the **Control** tab as a last resort, with a thread dump taken first.

- **Thread dumps**: three dumps 20 seconds apart in one zip (`thread-dump-1.txt` to `-3.txt`): every thread, its stack and the locks it holds or waits for, like `jstack -l`. A thread on the same lines in all three is stuck. Safe at any time.
- **Flight recording (JFR)**: records what EBX spends its time and memory on, for 1, 2, 5 or 10 minutes, with low overhead (the JDK's `default` settings). The page shows its progress and says when it is ready, even from another tab; then **Download recording** gives the `.jfr` file, to open in JDK Mission Control. One recording at a time per environment; a finished one is kept on the EBX machine for an hour, then discarded. **Discard** stops and deletes it.
- **Class histogram**: which classes fill the heap, like `jcmd GC.class_histogram`. The result has its own **Class histogram** tile (hidden or moved like the others): the 10 largest classes by simple name (the full name in the tool tip) and, from the second histogram of an environment on, the 10 that grew most since the previous one, by 1 MB or more (smaller changes are noise; the quickest sign of a leak); the full list is downloaded as a `.txt`. Java runs a full garbage collection first, so EBX pauses briefly.
- **Garbage collection**: asks Java to free unused memory now and shows the heap before and after. EBX pauses while it runs (longer on a large heap). It rarely helps: Java collects by itself, and memory that stays high after a collection is in use. Use it to confirm a leak (old generation still high afterwards), not as a fix.

Each action asks first where it pauses EBX, runs one at a time per environment (a second one is refused until the first is done), and is recorded in **Events** with who ran it. The files can hold class names, thread names and SQL text from EBX: share them as you would a log.

### Log files (zip)

**Log files** on the same tab zips an environment's logs for a period, so you can send them to support in one file. It reads the log folders set for the environment (the EBX log folder and the application-server log folder), so it works without JMX too.

- **From / to**: the first and last day, today by default. At most 31 days in one zip (`obs.diagnostics.log-archive-max-days`).
- **Critical**: the EBX `kernel` and `persistence` logs, and the application-server logs (Tomcat, JBoss or Liberty).
- **Full**: every EBX log, and the application-server logs.

A file is taken when it holds lines of the period: a date in its name (`kernel.log.2026-11-11`, `catalina.2026-11-12.log`, `access_log.2026-11-11.log`) must be in the period; a file without a date (`kernel.log`, `server.log`, `catalina.out`) must have been written during it. In the zip, EBX logs are under `ebx/` and the server's under `tomcat/`, `jboss/` or `liberty/`, with a `README.txt` listing every file, its size, and any file that could not be read.

**Create zip** lists the files first and refuses at once when there are none, when the period is wrong, or when the disk lacks room. The zip is then made in the background: the page shows the progress, and you can leave it or cancel. When it is ready a **Download** link appears for every administrator; it keeps working after a restart. Each zip is deleted 24 hours after it is ready (`obs.diagnostics.log-archive-keep`), downloaded or not, and the bin button deletes it sooner.

It is built to stay light on any log size:

- each file is streamed through one 64 KB buffer straight into the zip on disk (ZIP64 past 4 GB), so memory does not grow with the logs: 1.2 GB of logs zipped in under 3 s with a 48 MB heap in testing;
- a log EBX is still writing is read up to the size it had when the copy started, so the copy always ends;
- already compressed files (`.gz`, `.zip`) are stored as they are;
- the zip is written as a `.part` file and renamed when complete, so a link never points to half a file; leftovers from a stop are deleted at start;
- at most two zips are made at once (one per environment), on low-priority threads, so the checks are not slowed;
- the download is served from the file, can be resumed (HTTP range requests), and is not cut by the 10-minute request timeout.

Zips are written under `<obs.home>/tmp/log-archives`. Requests, downloads and deletions are recorded in **Events**.

### This service: the status bar

Administrators and operators see a small bar at the bottom right of every screen about the monitoring service itself, not EBX (viewers do not, and the server refuses them). Each figure has an icon and a short value; hover or focus it for the exact numbers:

- **Java heap** against its maximum (`-Xmx`, `java-options=` in `start-options.properties`); **history database** (DuckDB, kept outside the Java heap) against `obs.store.memory-limit`, with the size of its file; **disk** of the data folder (used share, free and total); **other Java memory**; **threads**; **running time**; **version and PID**. A share turns amber at 85% and red at 95%.
- **Service logs** (the box icon): the files of `obs.home/logs` changed in the last 24 hours, 7 days, 30 days or all of them, as one zip streamed to the browser (nothing is copied on the server). Each download is recorded in **Events**.
- The first button folds the bar to one icon (remembered in the browser); folded, the icon turns amber or red when a figure needs a look. On a phone, only the shares show.

The bar is read every 15 seconds while the page is shown, and not at all while it is hidden; the server keeps the figures 5 seconds, whatever the number of open pages.

### What each figure means

Hover (or tap) a label in the environment details, the environment cards or the check timings to see what it means, in English, French or Spanish. A dotted underline shows which labels have an explanation. The details panels are packed without empty bands; drag a panel's handle to reorder them.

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

You can add, search, test and remove rules on the **Known issues** screen. **Test** works before a rule is added: paste a log line in **Try it on a message**, and it says whether the rule you are writing matches it (or why a regular expression is invalid), and lists the saved rules that already match the same line, highlighted in the table, so a duplicate is seen before it is added. Without a scope or source in the form, saved rules are compared on their text only. You can also add a rule from any event with the **Known issue** button. To match an alert rather than a log line, set the rule's source to `alert:<rule>`, for example `alert:table-stale`.

## SOC 2

SOC 2 is a report on an organisation's controls, issued by an auditor; a tool cannot be "SOC 2 certified" on its own. What EBX Observability gives the controls of a SOC 2 audit (Trust Services Criteria), and what stays with the team that runs it:

| Criteria | What the service does | What the team running it does |
|---|---|---|
| **CC6.1 Logical access** | Every screen and call needs a sign-in, except the health check and the sign-in page. Three roles: viewer (read), operator (control plane) and admin (changes), with named users and per-screen permissions (read-write, read-only, hidden); roles and permissions are checked on the server for every call. Single sign-on (OIDC or SAML 2.0) with roles from the identity provider's groups; built-in accounts can be limited to this machine or turned off (`obs.security.sso.direct-access`). | Use single sign-on, with multi-factor authentication at the identity provider, for people; keep the built-in admin for emergencies (`direct-access=local`). Review who is in the admin group. |
| **CC6.1 Credentials** | Passwords and keys in the settings are encrypted (`ENC(...)`) or referenced (`env:`, `file:`, `vault:`); the key file, and the settings file once the service has saved it, are readable by the service account only. Viewers never see secrets, addresses or accounts. After 10 wrong passwords an address is blocked for 15 minutes. | Choose long passwords for the built-in accounts (the screens warn about simple ones). Keep the master key out of backups that leave the machine. |
| **CC6.6 / CC6.7 Protection in transit and from other sites** | HTTPS with your certificate, HTTP sent to HTTPS, HSTS; behind a proxy, `obs.server.trusted-proxies` keeps cookies `Secure`. Session cookie `HttpOnly`, `SameSite=Strict`, never in an address; changing calls from other sites refused; content security policy, frame protection, `nosniff`, `Permissions-Policy`. | Turn HTTPS on (Configuration → Server and storage) or put the service behind an HTTPS proxy, for every access from another machine. |
| **CC6.1 Sessions** | Sessions end at sign-out (and at the identity provider with `obs.security.sso.logout-url`) and after 8 hours without a request. | For a shorter idle time, add `-Dserver.servlet.session.timeout=30m` to `java-options=`. An open dashboard refreshes every few seconds, which counts as activity: lock unattended screens. |
| **CC7.2 / CC7.3 Monitoring and the audit trail** | The audit trail in **Events** (source `audit`) and in daily JSON files (`logs/obs-audit-<date>.log`): sign-ins, sign-outs, refused passwords, expired sessions and blocked addresses, users, roles and permissions changed, every control-plane run with its reason, and every change (POST, PUT, DELETE of the API) and download, with the account, the call, its result (refused calls too) and the client address. Never the content of a change, which may hold secrets. Kept for `obs.store.audit-retention` (365 days by default, never shorter than the history); audit entries cannot be deleted from the Events tab nor by **Clear history**. The service log records start, stop and errors. | Review the audit trail (Events, search `audit`, or the API `GET /api/v1/events?q=`); copy it to your log platform if it must be kept outside the machine. |
| **CC7.1 / CC8.1 Vulnerabilities and changes** | Every change goes through a pull request built and tested on Java 17 and 21 (unit, integration and page checks). Dependabot checks the libraries and the build actions every week and opens pull requests for updates. Releases are tagged by the maintainers from the tested main branch (`scripts/release.sh`). | Protect the main branch (required review and passing build) in the repository settings. Update to new releases; run a penetration test as your policy requires. |
| **A1 Availability** | `/actuator/health` for your monitoring, Prometheus and OTLP metrics, alerts by email and on-call tools, a standby with failover for EBX itself; the service restarts itself under its service manager and never waits for ever on a lost server. | Run it as a service (files in `service/`), monitor its health address, and back up `obs.home` (history, audit trail) and the settings file. |
| **C1 Confidentiality** | Data stays on the machine. It goes out only where configured: alert email, on-call tools, and the AI provider when AI is on (`allow-log-text=false` keeps log text out of prompts). History and audit trail are deleted after their retention. | Choose which AI provider, if any, may receive data. Encrypt the disk that holds `obs.home`. |

## Release notes

What changed in each version: [docs/release-notes.md](docs/release-notes.md). The version is the one in `pom.xml`, the
name of the release zip (`ebx-data-observability-<version>.zip`) and the release tag (`v<version>`).

## Notes on EBX REST details

- **Table freshness** first asks EBX to sort on the technical update time. If this EBX version refuses that sort, the service reads the latest `update_time` from a sample of records instead and marks the age as *estimated*. In that case a stale table raises a warning, not a critical alert. You can set `obs.checks[n].date-field` to use a business date field.

## Project layout

```
src/main/java/com/on/ebx/observability
  config/   properties model, loader/writer, secret references, validation
  ebx/      EBX REST client and response readers
  collect/  probes (health, database, tables), JMX (remote and local attach),
            EBX and application-server log follower (Tomcat, JBoss, Liberty), collection loop
  diag/     admin diagnostics: background jobs (thread analysis, thread dump, class histogram, GC), flight recording (JFR), log zips
  alert/    alert engine and known-issue rules
  notify/   email and webhook
  metrics/  Micrometer metrics (Prometheus / OTLP)
  store/    DuckDB store (samples, events, alerts, proposals)
  ai/       AI summaries
  mcp/      MCP server
  api/      REST API for the screens: one controller per screen area (Configuration, Environments,
            Data health, Failover, Known issues, Server and storage, Passwords, Alerting), typed
            views (ConfigView) and forms, and one error answer for all (ApiErrors: {"error": ...})
  access/   roles (admin, operator, viewer), named users, screen areas and their permissions
  control/  control plane: actions, runners (command, ssh, Windows service, Kubernetes, Azure DevOps,
            Jenkins, GitLab, GitHub), runs, alert pause and health wait
  security/ sign-in: the built-in admin account, single sign-on (OIDC, SAML 2.0), audit trail and its files
  full/     Full edition: deeper database checks, archive, on-call, failover, companion tools
src/main/resources/static   live dashboard and configuration screens
  js/       the page script: one ES module per screen area (see js/README.md);
            joined into one /app.js at start (web/AppScript.java), or loaded
            one by one with obs.ui.modules=true while developing
src/main/dist               the release package: scripts/ (start / stop / restart / status / encrypt,
                            .bat and .sh, macOS .command; shared code in scripts/lib/), start-options.properties,
                            service files (Windows WinSW, Linux systemd, macOS launchd) and its README
src/assembly                how the release zip is put together
src/test                    tests
launch                      double-click files (Start, Stop, Restart: .cmd for Windows, .command for
                            macOS) and start-options.properties (port, data folder, Java options)
scripts                     developer scripts: build.* builds the jar (when missing, or when the
                            sources changed on restart), then src/main/dist/scripts runs on the project
                            folder; cleanup.* empties the logs or the history; release.* tags a release
tools/js-check              optional Node check of the page modules (missing imports, name clashes)
tools/perf                  optional Node load test of a running service, with a fake EBX (tools/perf/README.md)
tools/pentest               optional Node security checks of a running test service (pentest.mjs)
docs                        user guide (Word and PDF), release notes, design notes
.github                     build workflow (GitHub Actions), Dependabot, instructions for Copilot
AGENTS.md, CLAUDE.md        how to change this code base (rules for people and AI coding assistants)
.claude/skills              rules and recipes for AI coding assistants (ebx-observability-dev, with references/)
```

Created when you build or run, not in Git: `target/`, `observability-data/` (history and logs), `ebx-data-observability.properties` (your settings) and `ebx-data-observability.run*`.

The project root holds only README.md, AGENTS.md, CLAUDE.md, pom.xml and these folders: `ProjectLayoutTest` fails when another file is added there. Put it in the folder it belongs to (see "Where things go" in AGENTS.md).
