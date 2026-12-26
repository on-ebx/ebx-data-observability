# EBX Observability - release notes

The version is the one in `pom.xml`, the name of the release zip (`ebx-data-observability-<version>.zip`) and the release tag (`v<version>`). Every change adds its line here, under the next version, in the same words as the screens.

## 2.0.0

**New**

- **Three roles and named users:** **Administrator** (settings, users, permissions), **Operator** (the control plane) and **Viewer** (looks); a person may hold several, and every role may view. Add a user per colleague in **Configuration → Users and permissions**, so the audit trail says who did what. Passwords are kept as bcrypt hashes in `obs.home/secrets/users.json`; one chosen by an administrator is changed at the first sign-in. At least one administrator always remains: the built-in `admin` account stays, and nobody can take the role away from themselves. The built-in `operator` account is on once `obs.security.operator.password` is set; single sign-on maps operators with `operator-users` and `operator-groups`. See [Users, roles and permissions](../README.md#users-roles-and-permissions).
- **Permissions per screen:** for each role and each tab or Configuration pane, **Read-write**, **Read-only** or **Hidden**, checked by the server on every call (403), not only hidden on the screen. Viewers and operators stay at most read-only; secrets, server and sign-in panes stay administrator-only. See [Users, roles and permissions](../README.md#users-roles-and-permissions).
- **Control plane:** operators start, stop or restart EBX (a command, SSH, a Windows service or a Kubernetes deployment) and run CI/CD pipelines (Azure DevOps by default, Jenkins, GitLab, GitHub Actions) from the new **Control** tab, with the actions an administrator defined in **Configuration → Control plane**. Every run asks why, runs one at a time per environment within a time limit, pauses the alerts of the environment and then waits for EBX to answer again ("EBX of prod answers again after 94 s"). Each run shows its terminal output, live, line by line; two resizable panes side by side under the actions follow the last 1000 lines of the environment's application-server console log (Tomcat, JBoss, Liberty) and of `kernel.log`, sending only the new lines; an action is duplicated, token included, with **Duplicate**; the action form fits one screen, with icon tiles for what it does and how it runs. On by default; `obs.control.enabled=false` hides and refuses it. See [Control plane](../README.md#control-plane-operators).
- **Password rules:** administrators choose them in **Configuration → Passwords**: **Lite** (the default: any password), **Secure** (at least 12 characters with letters, digits and a special character, without the user name) or **Single sign-on** (named users sign in with their company account only; the built-in accounts keep their passwords). A password an administrator sets (a new user, a reset, a built-in account) may be simple: its owner replaces it at the next sign-in with one that follows the rules; the dialog ticks each rule green as it is met, marks the others red, and enables **Change** only when all are met. `obs.security.password-policy`. See [Users, roles and permissions](../README.md#users-roles-and-permissions).
- **Roles add up:** a person has exactly the roles given and may do everything each allows; an operator is not also a viewer, so hiding an area from operators hides it from them.
- **One save for users and permissions:** roles are icon toggles, users have an on/off switch, each permission is one click on an icon (read-write, read-only, hidden); every change waits in a bar that counts them, outlined in amber, and **Save changes** saves them all at once (none when one is refused); **Undo** puts them back. Adding a user is one row. See [Users, roles and permissions](../README.md#users-roles-and-permissions).
- **Audit files:** besides **Events**, the audit trail is written to `logs/obs-audit-<date>.log`, one JSON object per line, for a security monitoring tool. It now also records expired sessions, addresses blocked after wrong passwords, changes of users, roles and permissions, and every control-plane run. See [Users, roles and permissions](../README.md#users-roles-and-permissions).

**Improved**

- **Faster forms:** the grey suggestion of an empty text box is taken with **Tab** (then on to the next box) or the right arrow; on Configuration, a field changed from its saved value is outlined in amber until it is saved; the Configuration tabs stay on one line, with only the open one named on narrower screens. See [Faster forms](../README.md#faster-forms).

**Fixed**

- **Alerts after a planned stop:** **Turn alerts on** did not end the pause of a control-plane stop, so the environment kept showing *Alerts off* for up to 24 hours. It now ends it at once; the pause also ends by itself as soon as EBX, seen stopped, answers again. See [Control plane](../README.md#control-plane-operators).

**Upgrading**

- Nothing to do: the `admin` and `viewer` accounts and their permissions stay as they were. The control plane is on but has no actions until an administrator adds them; to keep it off, set `obs.control.enabled=false`.

## 1.3.0

**Improved**

- **Setup address:** the guided setup is at `http://<host>:48090/ebx-observability/setup`, without `.html`; the start scripts print it. The older addresses (`/startup`, `setup.html`, also at the root of the port) send you on to it, with the setup token.
- **Environment form, cleaner:** **Add environment** and **Edit** open with the one required section, **Environment**
  (name and EBX URL, starred); the optional sections fold to one line each that says what is set in them, with a mark
  (set, still to fill, or not used), and open with a
  click or where **Find EBX on this machine** filled something in. One column, shorter texts, the id under the name,
  **Sign-in** only for EBX health and business data, and the JMX port behind **Also a JMX port** with **This machine**. While the form is empty,
  **Find EBX on this machine** stands out, to show where to start.
- **Page addresses without .html:** the sign-in page is `/signin`, the page after **Sign out** `/signed-out` (register
  `<address>/signed-out` as the sign-out return address with single sign-on) and the single sign-on test `/sso-test-done`;
  `signin.html`, `signed-out.html`, `sso-test-done.html` and `index.html` send you on to them.
- **Test results in plain words:** a failed line of the Test button (first-run setup and environment wizard) now says what it means and what to do: nothing answers at the address, a certificate not trusted, a user or password refused, a SQL Server database that uses Windows sign-in, EBX's Java process not found under this account, a folder this account cannot read, and more. The technical error is still shown next to it. In English, French and Spanish.
- **Guided setup, Your EBX:** the search for EBX starts when the setup opens; a single EBX found is added and tested at once, and every EBX is tested on its own after a change (no Test button to remember; **Test again** repeats it). The EBX user and password are asked only for EBX health and business data. When nothing is found, the setup says an EBX under another account is not found here. See [First start: guided setup](../README.md#first-start-guided-setup).
- **First start:** the service looks once for an EBX running on this machine under its own OS user, as the guided setup does, and the start window shows the result under the setup address; when there is none it warns, naming the OS user, the accounts that run other Java processes, and what to do (start EBX first, run the service under EBX's account, or add the environment by hand). See [First start: guided setup](../README.md#first-start-guided-setup).
- **Guided setup, in the look of Configuration:** the setup has the step bar, boxed sections and test lines of the
  wizards of Configuration, and each **Next** says what comes next. Three steps instead of four: alerts and the save are
  on one page, with a short summary of what is saved above **Save and start monitoring**. The mail server is asked only
  once an email address is typed, and an EBX once added is shown only as its box, not listed twice.

**Fixed**

- **New version in the browser:** after an upgrade, a browser that had opened the dashboard or the setup before could keep
  showing the screens of the older version until its cache was cleared (every file of every build has the same date, which
  the service compared). Files are now compared by their content, so the new screens show at once.
- **Guided setup, Your EBX:** the test lines of an EBX no longer disappear when another EBX is added or removed.
- **Package dates:** the files of the jar and the zip carry the time of the build (in UTC), not 1 Feb 1980, so an
  installed copy shows when it was built.

## 1.2.0

**New**

- **EBX license:** the days left and the end date of each environment's EBX license, on its card and, large in a green, orange or red circle, in the bar at the top of its details, read from `kernel.log`. An evaluation or trial license warns 15 days before its end and turns critical 7 days before; an enterprise license, 180 and 60 days before (an expired or missing license is critical); limits in **Configuration → Monitoring**, and per environment in its wizard. See [License and start-up time of EBX](../README.md#license-and-start-up-time-of-ebx).
- **EBX start-up time:** the last start-up and the average of the last 10, in the **Platform** panel; while EBX starts, the card says how long it usually takes. New metrics `ebx_obs_license_days_left`, `ebx_obs_startup_seconds` and `ebx_obs_startup_average_seconds`.
- **MCP server on or off** from **Configuration → AI** (administrators), at once, without a restart.
- **Stuck requests:** a request waiting for the repository database, a lock or an outside call for more than 5 minutes raises a warning (critical when many), and the new **Stuck threads and long tasks** panel says what each waits on, where, and its stack. Long work is shown there for information, never alerted on: add-on work such as Match and Merge (marked **Expected**), other long requests, and EBX tasks at work; EBX's background threads resting between rounds are left out. Limit in **Configuration → Monitoring**; more expected code in `obs.thresholds.expected-long-work`. See [Stuck threads, deadlocks and the memory forecast](../README.md#stuck-threads-deadlocks-and-the-memory-forecast).
- **Database connections, per data source** (both editions): what each pool of the application server says (in use, idle, maximum, how it is set) and what the database says of its user (active, idle, stale, idle in a transaction), with daily peaks over 7 days. A connection idle in a transaction for more than 10 minutes raises a warning; suggestions for pool sizing, stale connections, pool settings, the database's limit, and a pool instead of `ebx.persistence.url` in `ebx.properties`. See [Database connections, per data source](../README.md#passwords-encrypted-by-default).
- **Memory forecast:** when what is left after each clean-up of the old generation keeps rising, the **Memory** panel says how fast and when memory would be full (information only). New metrics `ebx_obs_threads_stuck`, `ebx_obs_threads_blocked` and `ebx_obs_heap_full_hours`.

- **Hide an item of What needs attention** for 1, 3 or 7 days or for good, in this environment or all: for everyone (administrators) or only for oneself. It comes back early if it gets worse; hidden items are listed with **Show again**. See [Hiding an item of What needs attention](../README.md#hiding-an-item-of-what-needs-attention).
- **Start scripts never fail silently:** another program answering on the port, a stale pid file, a proxy in the way, no `curl`, a data folder that cannot be written and Java that cannot start are each said on the terminal, with the last log lines; on Linux the browser opens through `xdg-open`, `gio`, WSL's Windows browser and others, or the address to open is printed (over SSH, a server without desktop).
- **Local attach on Linux:** EBX found also through a Tomcat context file, through links, under `jsvc` and with a private `/tmp` (also on a JRE); a process that cannot be read says why (another user or group, attach turned off).

**Improved**

- **Found passwords stay hidden:** in the environment wizard, **Use this EBX** no longer sends the database password it found in the server's settings to the browser. The box shows *found on this machine, hidden*, with no show button; Test and Save use it on the service. A password you type can still be shown. The audit trail records where the saved password came from, never its value. See [Database connections](../README.md#passwords-encrypted-by-default).
- **Path of the dashboard:** the dashboard is at `http://<host>:48090/ebx-observability/`, next to EBX's own paths behind a reverse proxy or on a shared host, and the first-run setup at `/ebx-observability/startup`. Pages, API, health, Prometheus, MCP and sign-in are all under the path, and the start, stop and status scripts follow it. `obs.server.context-path` (or **Path of the dashboard** in Configuration → **Server and storage**, restart) changes it. See [Web server: ports and HTTPS](../README.md#web-server-ports-and-https).
- **Tidier project folder:** the double-click files (Start, Stop, Restart) and `start-options.properties` are in the `launch` folder; the user guide PDF and these release notes are in `docs`; one build script (`scripts/build`) replaces two. The history and logs stay in `observability-data` at the project root.
- **First-run setup, Alerts step:** warnings go to the same address as serious problems with one tick; the mail server is always shown, with ready settings for Microsoft 365, Google Workspace or a company relay, the sender and user filled in from the address, and **Send a test email** that says what to fix; addresses are checked as they are typed. The boxes of every setup step line up, whatever the length of their labels or the browser.

- **Configuration → Monitoring:** the limits in three groups (EBX and database, memory and requests, disks), each chosen from a list; **Time allowed to start** can be set to **Off**.
- **Faster page load:** `/app.js` is made smaller and compressed once at start (about 70 KB sent instead of 86 KB, no compression work per request); an enlarged chart stops refreshing while the tab is hidden.
- **Faster charts:** the charts of an environment's details come in one request and one history query (15 charts over a month in about 0.1 to 0.2 s instead of 0.7 s), and are asked again only when a new point is due (1 day every 4.8 minutes, 1 month every 2.4 hours) instead of at every refresh. Fonts and images are kept by the browser for a week.
- **Audit trail (SOC 2):** sign-ins, sign-outs, refused passwords and every change and download, with the account, the call, its result and the client address, in Events under the source `audit`; kept for `obs.store.audit-retention` (365 days) and never deleted from the screens. A new **SOC 2** section says what the service covers and what stays with the team running it. Dependabot checks the libraries every week.
- **Restart rebuilds when the sources changed:** from the project folder, the restart scripts run `mvn clean install` between stopping and starting when `src/` or `pom.xml` changed since the last build (tests included; `OBS_SKIP_TESTS=1` skips them).
- **Monitoring in Standard or Advanced:** Standard is the edition and how often to check, with the recommended limits; Advanced shows every limit (EBX and database, memory and requests, disks, EBX license), the metrics for other tools and the edition's features, as sections that open one at a time with a summary line (`obs.thresholds.mode`). Limits written before keep working: the tab opens in Advanced when a limit differs from its default.
- **Data health in the same layout:** **Choose data from EBX** and **Watched data and limits** as sections that open one at a time; each watched table is a card edited in a small dialog instead of a row of text boxes. See [Business-critical data](../README.md#business-critical-data-choosing-and-tuning-tables).
- **Alerts and Notifications in Standard or Advanced:** Standard keeps the screen to where alerts go, who gets what and how often, with defaults for the rest; Advanced adds sections for people, on-call, maintenance and checks. Each section opens one at a time with a summary line when closed and **Continue** to the next; colourful cards, chips and dialogs replace rows of text boxes. See [Standard and Advanced](../README.md#standard-and-advanced).
- **Notifications that tell what to do, without the noise:** one message per problem (EBX down carries its database, memory, logs and data alerts; the same problem in several environments is one message), a wait before sending per kind of alert, repeats spaced out, and one email per address. Messages say what to do and why it matters, in English, French or Spanish, with links to open, acknowledge or mute the alert (`obs.server.public-url`), as HTML emails threaded per alert with `X-EBX-*` headers. Per kind of alert and environment type: at once, in the digest or dashboard only; ready-made setups, copy a row, mail server presets; **Who would get this?**, preview, a sample sent for real, the delivery log, a warning for a destination that keeps failing, and a noise report with a fix in one click. **Acknowledge**, flapping alerts told once, an hourly limit per recipient, maintenance windows. People and **on-call rotas** with escalation to the next person and the manager; **My notifications** for each person's language, quiet hours, mutes and the weekly health summary; an optional AI summary in critical messages. See [Fewer, better messages](../README.md#fewer-better-messages).
- **Alerts and Notifications** (was Alerts and email): destinations you add with a short wizard (**Email**, **Microsoft Teams** through Workflows, **Slack**, or any JSON webhook), each tested before it is saved, and a table of who gets what per environment type. Email and webhooks are both optional. Teams gets an Adaptive Card and Slack a coloured message; a webhook that asks to wait or fails on its side is tried once more. See [Alerts and Notifications](../README.md#alerts-and-notifications-email-teams-slack-and-webhooks).
- **Code size:** no source file over 800 lines and no method over 80 lines; `CodeSizeTest` and `tools/js-check` check it, with the few larger ones listed to be split later. The Alerts and Notifications save and its wizard are split into small methods.
- **Library and build updates:** JaCoCo 0.8.16; the GitHub Actions of the build on their current versions (checkout 7, setup-java 6, setup-node 7, upload-artifact 7); `tools/js-check` on acorn 8.19.2 and eslint-scope 9.1.2, run with Node 22 (Node 20.19 or later needed).
- **Starts on Windows, Linux and macOS:** the scripts find a Java 17 or later in the usual install folders when the one on the `PATH` is older (or is macOS's `/usr/bin/java` without a Java installed), and say what they found when none fits; Finder double-click files on macOS; the build now starts, checks and stops the release package on Linux, Windows and macOS (GitHub Actions).
- **AI setup:** **Load models** reads the current models from the provider (newest first, **Recommended** and **Free** marked, **Free only** and search; kept 10 minutes); **Set up step by step** (provider, key and model, test, then save); quick setups for OpenRouter, Anthropic and OpenAI; **Test connection** tests the settings as typed and **Save** waits for a test that worked; a **backup model** (`obs.ai.backup.*`) answers when the main one fails; a status line with both models, the last answer and a meter of today's token budget. No model name is built in any more.
- **How long each check took:** a check under 1 ms shows its time with two decimals (0.42 ms) instead of 0 ms; the snapshot also carries `timingsMicros`.
- **Table names:** Business data health, its charts, What needs attention and the alerts name each table by its EBX label (kept when the table is picked, `obs.checks[n].label`), else by the last part of its path; the dataspace, dataset and path are shown to administrators only. Tables picked before keep the last part of their path until picked again.
- **Business data health:** a live trend of the record count of each checked table, under its table, with the same ranges as the live trends (5 minutes to 1 month); the axis follows the counts, so a table of 120 000 records that grows by 40 shows its growth. Click a chart to enlarge it. One request and one history query for every table of the environment (`GET /api/v1/instances/{id}/data-series?minutes=`).
- **What needs attention:** *Requests wait without limit when jdbc/EBX_REPOSITORY is full* is no longer shown below production when H2 is involved: EBX on H2 straight from `ebx.properties` (as Fast Track), or a pool in front of H2 (an H2 set-up is for development); other databases, and production, still get it. The database is now told apart from `ebx.properties` (its address, else `ebx.persistence.factory`) even when the database check of the environment is off, so *EBX connects to its repository from ebx.properties…* is not suggested for H2 either.
- **Simpler first screen:** in the Standard layout, **Tiles** and **Charts** start unticked for a new user (and after **Reset**); a layout already saved is kept.
- **About this service:** on Configuration → Server and storage, the version, the installation folder, the settings file, the data folder, Java, the system and the ports, each with a copy button, plus **Copy support details**.
- **JMX on company laptops:** memory and threads of an EBX on the same machine are read through 127.0.0.1, so a firewall that refuses the machine's own network address (`Permission denied: connect` to 192.168.x.x) no longer stops them.
- **Setup:** when an admin password is already set, the first step says the setup keeps it (and the user name) instead of hiding the admin fields.
- **Setup, Your EBX step:** **Test** is the main button of each server and glows until it is used; each server says **Not tested**, **Works** or **Did not answer**, and **Next** waits until every server has been tested since its connection settings last changed. The **Log folders** line of the test now has a tick when the folders are found and a warning, with the folder looked for, when one is not (it looked like a line that opens, but never did).
- **Passwords:** every password box has an eye at its right end to show what was typed and hide it again (on the sign-in page, the setup and the configuration screens). The eye and the **?** help buttons are left out of the Tab order, so Tab goes from one box to the next. A password shown is hidden again before the sign-in form is sent.
- **Security headers:** a `Permissions-Policy` switches off browser features the pages never use; a changing call from an old browser that sends no Origin is checked against its Referer.
- **AI summary** and **Explain**: an answer from the AI provider ends with a reminder that it comes from an external AI service and can contain mistakes.
- The top of an environment's details: its name large, next to a tile in the colour of its state, and the license as a coloured circle with the days left, when it ends and its kind.

**Fixed**

- **"It runs the older code" after every build:** the start scripts said the jar was built on 1980-01-31, before the latest changes, even right after a build, and a restart would have rebuilt every time. Spring Boot dates the jar file 1980-02-01 (its fixed date for repeatable builds); the build now gives the jar file the build time, which the scripts compare with the sources. Rebuild once to clear the note.
- **Turn alerts off** and **Turn alerts on**, their dialog, messages and the *Alerts off* notes on cards were in English only; they are now in French and Spanish too. `tools/js-check` now checks that the texts of those screens have a translation.
- **EBX 5:** its version was not shown (EBX 5 writes a build number such as `1103:0032` in its log lines); it is now read from the configuration block of `kernel.log` (`EBX(TM) product version`), and its start-up times are measured too.
- **Deadlocked threads** showed 0 when the JMX user could only read, although the JVM had not been asked; it now shows **not checked**, with advice on giving the user `readwrite` access.
- **Mail server on port 465:** it now uses SSL from the start, as such servers expect (before, only STARTTLS was tried).
- **The browser's password box came back** on the setup or the sign-in page after a reset or a new settings file, when the browser still remembered an account that no longer works. A remembered password is now not checked on the pages and files that need no sign-in, on the setup page's own calls while the setup is needed, or when someone is already signed in; elsewhere a wrong one leads to the sign-in page instead of the password box. Scripts using HTTP basic on the API still get 401, and wrong passwords still count towards the 15-minute block.
- **What needs attention** and the status tool tips (the advice and its suggested fix) were in English only, and in French a sentence could come out half translated ("The disk sur the EBX log folder..."); they are now in French and Spanish, and sentences are translated whole. `AdvisorTextsTest` and `tools/js-check` check both.

**Upgrading**

- Address of the dashboard: it moves to `http://<host>:48090/ebx-observability/`. Opening the old address (`/`) sends you on, but the API, health, Prometheus and MCP answer only under the new path: update scrape jobs, load balancer health checks, MCP clients, the path in `obs.server.public-url` and, with single sign-on, the sign-in and sign-out addresses at the identity provider. To keep everything at the root of the port as before, add `obs.server.context-path=/` to the settings file.
- Project folder: double-click the files in the `launch` folder from now on. They use the same `observability-data` folder and settings file at the project root as before, so the history and settings stay. Shortcuts to the old double-click files must point to `launch`. A `start-options.properties` you keep at the project root still wins over `launch/start-options.properties`.
- Alert settings: an existing setup keeps sending exactly as before. The first **Save** on **Configuration → Alerts and Notifications** writes the destinations and routes as `obs.notify.*` and removes `obs.environments.<type>.alerts.*`, `obs.alerts.critical.email`, `obs.alerts.warning.email` and `obs.alerts.webhook.*`. Scripts that write those older lines keep working while no `obs.notify` destination is set.
- EBX license alerts: an enterprise (non-trial) license now warns 180 days before its end and turns critical 60 days before (was 30 and 7); an evaluation or trial license keeps 15 and 7 days. A settings file that sets `obs.thresholds.license-warning-days` or `license-critical-days` keeps its values, now for enterprise licenses only.
- Notifications: new alerts wait up to 30 seconds before they are sent, so several can become one message (`obs.notify.group-window=0` sends at once). Repeats of an open critical alert are spaced out, then daily (`obs.notify.repeat-backoff=false` keeps one fixed repeat time). Email subjects now read `[CRITICAL] PROD Sales: …` instead of `[CRITICAL] [PROD] …`, and emails are HTML with a plain-text part: check mail rules that match the old subject, or use the new `X-EBX-*` headers. Messages have no links until `obs.server.public-url` is set.

## 1.1.0

**New**

- **Disks of EBX:** the EBX repository folder and the EBX log folder are checked every minute: space used, how fast they fill, and a disk test (a small file written and forced to the disk, read back and deleted, in a `disk-test` folder inside each). Alerts for a disk almost full, slow or unreadable; limits in **Configuration → Monitoring**. See [Disks of EBX](../README.md#disks-of-ebx-repository-and-log-folders).
- **Database space (Full):** how much space the EBX tables could give back, the tables with the most, and what to run (for example `VACUUM (ANALYZE)`), from the database's own statistics. Read-only: it never cleans the database.
- **Dismiss a warning** from the **Alerts** tab (administrators): quiet until its problem clears, open again if it turns critical.
- **Sign-in page** in the ON EBX style, with a language choice. **Sign out** (the icon at the top right) for everyone; with single sign-on it can also end the company sign-in (`obs.security.sso.logout-url`).
- **Configuration → Properties file** colour-coded as you type; the lines of settings with a warning or an error are marked after **Validate and save**.
- **Java 17** support (Java 21 recommended); CI builds and tests on both.
- **Free AI quick setup** (Gemini, Groq, Ollama) and clearer AI errors.
- **Your layout:** hide frames and charts and show them again in one click, reorder and resize live charts, **My views** with charts from several environments, and detail frames that leave no empty space.
- **Known issues:** try a rule on a message before adding it, and see which saved rules already match. The environment wizard offers **Save** once its test has finished.
- **Diagnostics:** the memory and the log files of this service; a tool tip on every figure.

**Improved**

- Passwords are stored encrypted by default (`obs.secrets.mode=encrypted`).
- Security hardening, library upgrades, faster screens and colour icons.
- The session is kept in its cookie only, never in an address.

**Fixed**

- The size of the history database read 0 on Windows with Java 17.
- A refused API call was sent on to the sign-in page (with single sign-on, to the identity provider) instead of getting `401`.
- The fill rate of a disk could show a wild figure (for example "-1164 GB a day") right after a file was deleted.

**Upgrading from 1.0.0**

- **Sign-in:** people now get the sign-in page instead of the browser's password box. Scripts and tools calling `/api/...` or `/actuator/...` keep using HTTP basic sign-in or the metrics token.
- **Disk test:** it writes a small file in a `disk-test` folder inside the EBX repository and log folders, so this service's account needs write access there. Turn it off per environment with `obs.instances[n].storage.write-test=false`.
- **Passwords:** plain passwords in the settings file are encrypted at the first start (`obs.secrets.mode=encrypted`); set `obs.secrets.mode=plain` to keep them as they are.
- **Single sign-on:** to end the company sign-in on **Sign out**, set `obs.security.sso.logout-url` and register `<address>/signed-out.html` as a sign-out return address at the identity provider.
- **Eclipse:** after pulling, run **Maven → Update Project** so the project compiles for Java 17, then `mvn clean verify`.

## 1.0.0

First release, in two editions (Lite and Full, one switch): health of EBX, its repository database, its logs and its application server (Tomcat, JBoss EAP, Liberty), JVM memory and threads over JMX; business-critical data checks (Full); alerts by email, Teams, Slack and webhooks, with known-issue rules and alerts turned off per environment; failover to a hot standby EBX and DR environments; single sign-on (OIDC and SAML 2.0); HTTPS; encrypted passwords; diagnostics (thread dumps, flight recordings, log files); Prometheus and OTLP metrics; an MCP server for AI assistants and optional AI summaries; a guided first-run setup; English, French and Spanish.
