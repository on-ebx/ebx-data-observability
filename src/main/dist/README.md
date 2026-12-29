# EBX Data Observability: standalone package

An ON EBX accelerator that runs on its own machine (Windows, macOS or Linux), next to EBX or on a separate
monitoring server. Nothing is installed inside EBX.

## What is in this folder

| File | Purpose |
|---|---|
| `ebx-data-observability.jar` | The application. It is in the release zip; in the project, `scripts/` runs these scripts with `target/ebx-data-observability.jar` and the project folder (`OBS_BASE`), so the jar is never stored twice |
| `scripts/` | Every script you run: `start`, `stop`, `restart`, `status`, `encrypt` (`.bat` for Windows, `.sh` for macOS and Linux) and the macOS double-click files **Start**, **Stop** and **Restart EBX Observability.command**; shared code in `scripts/lib/` (not run directly) |
| `scripts/start.bat` / `scripts/start.sh` | Start in the background, wait until the dashboard answers, open the browser |
| `scripts/stop.bat` / `scripts/stop.sh` | Stop politely (it saves what it holds), force after 30 seconds |
| `scripts/restart.bat` / `scripts/restart.sh` | Stop, then start |
| `scripts/status.bat` / `scripts/status.sh` | Running or not, and whether the dashboard answers (exit code 0 when healthy) |
| `scripts/encrypt.bat` / `scripts/encrypt.sh` | Password tools: `encrypt`, `genkey <file>`, `verify` |
| `start-options.properties` | Port, data folder and Java options used by the scripts (`port=`, `home=`, `java-options=`), over the settings file |
| `service/` | Run as a service: Windows (WinSW), Linux (systemd), macOS (launchd) |
| `ebx-data-observability.properties.example` | In the release zip: every setting, documented, for servers set up by editing a file |
| `EBX Observability - User Guide.pdf` | In the release zip: the user guide (reading the dashboard, configuration, common situations) |

Created at the first start, in this folder: `ebx-data-observability.properties` (your settings) and
`observability-data/` (history, logs, secrets). To move or back up an installation, copy the whole folder.

## Requirements

- **Java 17 or later** (Java 21 recommended). A JRE is enough. To read memory from an EBX on the same machine without a JMX port,
  the service uses the JDK's Attach API when it runs on a JDK, and a built-in backup (Byte Buddy) on a JRE.
  Run it as the same OS user and primary group as EBX (or as root); on Linux with a JRE and a `/tmp` mounted `noexec`,
  add `-Djna.tmpdir=<a folder that allows running programs>` to `java-options=` of `start-options.properties`.
  The scripts look for Java in this order:
  1. a runtime copied into `jre/` in this folder (makes the package fully self-contained),
  2. `JAVA_HOME`,
  3. `java` on the `PATH`.
- Network access from this machine to each EBX (its HTTP or HTTPS port) and, optionally, to its repository
  database and JMX port.
- One free port for the dashboard: 48090 by default (`obs.server.port`).

## Install and first start

**Windows**

1. Unzip `ebx-data-observability-<version>.zip`, for example to `C:\ebx-data-observability`.
2. Open the `scripts` folder and double-click `start.bat` (or run `scripts\start.bat` from a command prompt).
3. The browser opens the guided setup: admin user, your EBX servers, alert emails. Save, then sign in.

**macOS / Linux**

```sh
unzip ebx-data-observability-<version>.zip -d /opt
cd /opt/ebx-data-observability
scripts/start.sh
```

On macOS you can also double-click **Start EBX Observability.command** (and **Stop**, **Restart**) in the `scripts` folder in Finder. The first
time, macOS may refuse a file downloaded from the internet: right-click it, then **Open**, once. If the system blocks
the scripts: `xattr -dr com.apple.quarantine /opt/ebx-data-observability`.

**Java:** 17 or later (21 recommended). The scripts look in `jre/` of this folder, `JAVA_HOME`, the `PATH`, then the usual places: on
macOS the Java of `/usr/libexec/java_home` and `/Library/Java/JavaVirtualMachines`, Homebrew's `openjdk`; on Linux
`/usr/lib/jvm`, `/usr/java`, `/opt/java` and SDKMAN. An older Java on the `PATH` (or macOS's `/usr/bin/java` without a
Java installed) does not stop the search; when none fits, the script says what it found and what to install.

**A server without a browser (Linux VM, cloud server)**

The first start prints two addresses:

```
First start: open the guided setup
  on this machine:      http://localhost:48090/ebx-observability/setup
  from another machine: http://monitor-01:48090/ebx-observability/setup?token=3f9c...e1
```

No desktop in the terminal (SSH, a server): the script prints the address to open instead of opening a browser.
Open the second one from your own computer. The token works only until the setup is saved; after that,
only a signed-in admin can change settings. You can also skip the setup: copy
`ebx-data-observability.properties.example` to `ebx-data-observability.properties`, edit it, then start.

## Everyday use

| Task | Windows | macOS / Linux |
|---|---|---|
| Start | `scripts\start.bat` | `scripts/start.sh` |
| Start without opening a browser | `scripts\start.bat --no-browser` | `scripts/start.sh --no-browser` |
| Start and show the log live (Ctrl+C stops showing it; the service keeps running) | `scripts\start.bat --logs` | `scripts/start.sh --logs` |
| Start on another port, data and logs in another folder, for one run (over `start-options.properties`) | `scripts\start.bat --port 9090 --home D:\obs-data` | `scripts/start.sh --port 9090 --home /data/obs` |
| Run in the foreground (services, containers) | `scripts\start.bat --foreground` | `scripts/start.sh --foreground` |
| Stop | `scripts\stop.bat` | `scripts/stop.sh` |
| Restart (after changing ports or log settings) | `scripts\restart.bat` | `scripts/restart.sh` |
| Check | `scripts\status.bat` | `scripts/status.sh` |
| Encrypt a password | `scripts\encrypt.bat encrypt` | `scripts/encrypt.sh encrypt` |

Optional environment variables, read by every script:

| Variable | Default | Purpose |
|---|---|---|
| `OBS_CONFIG` | `./ebx-data-observability.properties` | Use a settings file elsewhere |
| `OBS_JAVA_OPTS` | `java-options=` of `start-options.properties` (`-Xms256m -Xmx1g`) | Java options, for one run or a service |
| `OBS_MASTER_KEY` | | Master key for `ENC(...)` passwords; when not set, the service uses the key file `secrets/master.key` in its home folder (created at the first start) |
| `OBS_PORT` | `port=` of `start-options.properties` | Same as `--port` |
| `OBS_HOME` | `home=` of `start-options.properties` | Same as `--home`: the folder for data and logs |
| `OBS_SETUP_TOKEN` | made at first start | Fix the remote setup token yourself (16 characters or more) |

Logs: `observability-data/logs/` (`ebx-data-observability.log`, and `console.log` for start-up messages), or `logs` in the folder given with `--home`.

**Disks of EBX:** the EBX repository and log folders are checked every minute: space, how fast they fill, and a disk test in a `disk-test` folder the service makes inside each (a small file written and forced to the disk, read back and deleted). The service's account needs write access to them; untick **Test the disks of the repository and log folders** in the environment (**Configuration → Edit**) to turn the test off. Read and write limits (2 ms, 10 ms by default) are in **Configuration → Monitoring**. Run this service on the EBX server to measure its own disks rather than a network share.

**Port, data folder and memory:** `start-options.properties` in this folder holds them (`port=48090`, `home=observability-data`, `java-options=-Xms256m -Xmx1g`) and every script reads it; its values win over `obs.server.port` and `obs.home` of the settings file. Change a value and restart; empty a value (`port=`) to use the settings file instead. A relative `home` is inside this folder.

For one run, `start` notes a `--port` / `--home` it was given in `ebx-data-observability.run.cmd` (`.run` on macOS and Linux) in this folder: `stop`, `status` and a plain `restart` then find the service by themselves, and `restart` starts it again with the same port and folder. `restart --port …` or `--home …` changes them; a plain `start` uses the settings file again.

## Run as a service

- **Windows:** `service\ebx-data-observability.xml` (WinSW). Put `WinSW-x64.exe` in `service\`, rename it
  `ebx-data-observability.exe`, then run `ebx-data-observability.exe install` and `start` as administrator.
- **Linux:** `service/ebx-data-observability.service` (systemd); the install steps are at the top of the file.
- **macOS:** `service/com.onebx.ebx-data-observability.plist` (launchd); the install steps are at the top of the file.

All three run the start script with `--foreground`, so the same Java search and settings apply.

## Upgrade

Stop it, replace `ebx-data-observability.jar`, `scripts/` and `service/` with the new ones, start it again. Settings and
history stay: they are in `ebx-data-observability.properties` and `observability-data/`.

**From 1.x to 2.0.0:** the scripts moved into `scripts/`. Stop the service with the old scripts first, then delete the old
`start`, `stop`, `restart`, `status` and `encrypt` files, the three `.command` files and `bin/` at the top of the folder.
A service set up from `service/` runs `scripts/start` from now on: copy the new service file again (systemd, launchd),
or replace the WinSW XML.

## Release notes

### 2.0.0

- **Improved:** Control tab logs, also for administrators: quick search, Pause, Wrap, full screen, 100 to 1000 lines, and
  Download (a zip of a period); who may download logs is a permission (administrators only by default). Level filter,
  next match, search of the whole file, go to a time, local time, two environments side by side, lines pushed as
  written, and the logs follow a run of the control plane.
- **New:** a status bar of this service (memory, disk, threads, running time, version, service logs) at the bottom right,
  for administrators and operators; it replaces the "this service" pane of Diagnostics.
- **Changed:** every script is in `scripts/` (start, stop, restart, status, encrypt and the macOS double-click files);
  the top of the folder keeps the jar, the settings, this README and the user guide. See Upgrade.
- **New:** three roles (administrator, operator, viewer), named users with hashed passwords, and per-screen permissions
  (read-write, read-only, hidden) enforced by the server: **Configuration → Users and permissions**. The only built-in
  account is `admin`; viewers and operators are named users.
- **New:** password rules (Configuration → Passwords): lite (default), secure or single sign-on only; a password an
  administrator sets for a named user may be simple and is replaced at its owner's first sign-in. A change of the
  rules never makes anyone change the password they have. Passwords in the settings are always encrypted. All changes of the Users and permissions
  screen are saved at once, with changed values outlined. A person with several roles may do what each allows.
- **Improved:** suggestions in text boxes are taken with Tab or the right arrow; changed fields are outlined until saved;
  the Configuration tabs stay on one line.
- **New:** the control plane: operators start, stop or restart EBX and run CI/CD pipelines (Azure DevOps, Jenkins,
  GitLab, GitHub) from the **Control** tab, with a reason; alerts are paused and EBX's return is followed. On by default;
  `obs.control.enabled=false` turns it off. Each run shows its terminal output live; the Control tab also tails the
  application server's console log and kernel.log side by side, in resizable panes (last 1000 lines), shown with Show logs
  (off by default: nothing is read until then); actions can be duplicated.
- **New:** sign-ins, sign-outs, expired sessions and every change also go to daily `logs/obs-audit-<date>.log` files.
- **New:** themes per person (System, Light, Dark) from the top bar.
- **Fixed:** changes to a user apply to their open session at once; the setup stays closed once an administrator exists;
  viewers see no EBX addresses or folders; sign-out only with POST; with a mail user, STARTTLS is required; a removed
  environment is forgotten everywhere, and JMX connections are always closed.
- **New:** an environment's **Diagnostics** tab: stuck-thread analysis, a support bundle, three thread dumps in one zip
  and the class histogram in the page; the tools run in the background.
- **Improved:** Users and permissions in two sections, with full names and emails, search, last sign-in, what each user
  may do, and export and import of users (CSV, with a simulation first).
- **Improved:** Standard and Advanced on every Configuration tab, in numbered sections that open one at a time.
- **Improved:** Disks show folder sizes and Indexes, with a tip about antivirus scanning; Database space advice behind a
  Tip, with Explain with AI; 3D pies for memory and disks, one JVM details tile, slimmer main tabs.
- **Upgrading:** the `viewer` and `operator` built-in accounts are gone: add a named user with that role for each person
  or script that used them, then remove `obs.security.viewer.*` and `obs.security.operator.*`. Remove
  `obs.secrets.mode` too: passwords are always encrypted. The `admin` account keeps working.

### 1.3.0

- **Improved:** the guided setup's address is `/ebx-observability/setup`; `/startup` and `setup.html` send you on to it.
- **Improved:** the environment form shows the required part first; optional sections fold to one line each.
- **Improved:** no page address has `.html`: sign-in is `/signin`, after sign-out `/signed-out`.
- **Improved:** a failed Test line says in plain words what it means and what to do.
- **Improved:** guided setup: a single EBX found is added and tested at once, tests run on their own, and the EBX user
  and password are asked only for business data.
- **Improved:** at the first start, the start window says whether an EBX runs on this machine under the service's OS
  user (the guided setup would find none otherwise), with what to do.
- **Improved:** the guided setup looks like the wizards of Configuration and takes three steps; the mail server is
  asked only when an email address is typed.
- **Fixed:** after an upgrade, the browser could keep showing the screens of the older version; the new ones now show at once.

### 1.2.0

- **Improved:** a database password found by **Use this EBX** is never sent to the browser nor shown; a typed one can be.
- **New:** the dashboard is at `http://<host>:48090/ebx-observability/` and the first-run setup at
  `/ebx-observability/startup`; the old addresses at the root send you on. `obs.server.context-path` changes the path
  (`/` = the root of the port, as before); the scripts follow it.
- **Improved:** starts on Windows, Linux and macOS alike: a Java 17 or later is found in the usual install folders when
  the one on the PATH is older; Finder double-click files on macOS; every build starts, checks and stops the package on
  all three.
- **Improved:** AI setup: Load models reads the current models from the provider (Recommended and Free marked, Free
  only); a step-by-step wizard; quick setups for OpenRouter, Anthropic and OpenAI; Save waits for a test; a backup
  model when the main one fails; a status line with today's token budget.
- **Improved:** Configuration > Monitoring in Standard (edition and frequency, recommended limits) or Advanced (every
  limit), as sections that open one at a time.
- **New:** EBX license limits by kind of license: evaluation or trial warns 15 days before its end and turns critical
  7 days before, enterprise 180 and 60 days before; each environment can have its own.
- **New:** the EBX license of each environment (days left, end date, warning and critical alerts) and the EBX
  start-up time (last, and average of the last 10), read from `kernel.log`; the MCP server switched on or off from
  Configuration → AI, without a restart.
- **New:** stuck requests (waiting for the database, a lock or an outside call for 5 minutes) raise an alert, with what
  each waits on; long work (add-ons such as Match and Merge, EBX tasks) is shown for information only; a memory forecast
  from what is left after each clean-up, for information.
- **New:** the database connections per data source (both editions): pool use and settings, and active, idle, stale and
  idle-in-transaction sessions in the database, with suggestions; a warning for a transaction left open for 10 minutes.
- **New:** hide an item of What needs attention for 1, 3 or 7 days or for good, for everyone (administrators) or only for
  oneself; it comes back early if it gets worse.
- **Improved:** the top of an environment's details (name, state colour, license circle); AI answers end with a
  reminder that they can contain mistakes; the limits in Configuration → Monitoring in three groups.
- **Improved:** the first-run setup's Alerts step (same address for warnings, mail server presets and a test email).
- **Improved:** an eye in every password box shows or hides what was typed; Tab goes from one box to the next.
- **Improved:** the first-run setup asks for a **Test** of each EBX before **Next**.
- **New:** Configuration → Alerts and Notifications: email, Microsoft Teams (Workflows), Slack or any JSON webhook,
  each added with a short wizard and tested before it is saved, and who gets what per environment type; all optional.
- **Improved:** Data health as two sections (choose data from EBX, watched data and limits), each table a card edited
  in a small dialog.
- **New:** Alerts and Notifications in Standard (where, who, how often; defaults for the rest) or Advanced (people, on-call,
  maintenance and checks, `obs.notify.mode=advanced`), as sections that open one at a time.
- **New:** notifications without the noise: one message per problem and per recipient, what to do and why it matters
  in English, French or Spanish, links to acknowledge or mute (`obs.server.public-url`), threaded HTML emails; per kind
  of alert at once, in the digest or dashboard only; who would get this, preview, sample, delivery log and noise
  report; acknowledge, flapping, hourly limit, maintenance windows; people, on-call rotas with escalation, My
  notifications (quiet hours, mutes, language) and a weekly health summary.
- **Upgrading:** existing alert settings keep working; the first save of that screen writes them as `obs.notify.*`.
- **Upgrading:** new alerts wait up to 30 seconds before being sent, to group them (`obs.notify.group-window=0` sends at
  once); repeats are spaced out (`obs.notify.repeat-backoff=false` keeps the fixed repeat); email subjects read
  `[CRITICAL] PROD Sales: ...` instead of `[CRITICAL] [PROD] ...`: check mail rules that match the old form.
- **Fixed:** Deadlocked threads showed 0 when the JMX user could only read; it now shows "not checked".
- **Fixed:** the browser's password box came back on the setup or sign-in page when the browser remembered an old
  account (after a reset or a new settings file).
- **Fixed:** port 465 mail servers (SSL); the version of an EBX 5 environment was not shown; Turn alerts off / on, its dialog and the Alerts off notes, and the advice in What needs attention, were
  in English only (in French a sentence could come out half translated); now also in French and Spanish.

### 1.1.0

- **New:** checks of the disks of EBX (space, fill rate, read and write times); database space that could be given
  back (Full); dismiss a warning from the Alerts tab; a sign-in page with a language choice and Sign out for
  everyone (also of single sign-on, with `obs.security.sso.logout-url`); the properties file colour-coded; Java 17
  support (21 recommended); free AI quick setup; hide frames and charts, My views; this service's memory and logs in
  Diagnostics.
- **Improved:** passwords encrypted by default, security hardening, faster screens.
- **Fixed:** the history database size read 0 on Windows with Java 17; refused API calls went to the sign-in page
  instead of getting 401.
- **Before upgrading from 1.0.0:** people now sign in on the sign-in page (scripts keep HTTP basic); the disk test
  writes a small file in a `disk-test` folder inside the EBX repository and log folders, so this service's account
  needs write access there (`obs.instances[n].storage.write-test=false` turns it off); plain passwords in the
  settings file are encrypted at the first start.

### 1.0.0

First release: EBX, database, logs, application server and JVM health; business data checks (Full); alerts and
known issues; failover; single sign-on; HTTPS; diagnostics; Prometheus and OTLP metrics; MCP server and AI
summaries; guided setup; English, French and Spanish.

## Building this package

From the project folder: `mvn clean package` (add `-DskipTests` to skip the tests). It writes one application jar,
`target/ebx-data-observability.jar`, and the release zip `target/ebx-data-observability-<version>.zip` (this folder plus
that jar). Run the scripts here directly to try the build without unzipping.
