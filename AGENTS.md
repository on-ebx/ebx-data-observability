# Working on EBX Observability (for AI coding assistants and people)

This file is the contract for changing this code base. Claude Code reads it through `CLAUDE.md`; GitHub Copilot, Codex,
Cursor and other assistants read `AGENTS.md` directly. Step-by-step recipes for common changes are in
`.claude/skills/ebx-observability-dev/SKILL.md`, with references for design, screens, documentation and pitfalls in
`.claude/skills/ebx-observability-dev/references/`; `.github/copilot-instructions.md` points GitHub Copilot to them.
Keep them all up to date when a convention changes.

## Principles (every change keeps them)

- **No false alarms:** warn or alert only for something a person should act on; expected work is shown as expected.
- **No load on EBX:** watch from the outside with cheap, bounded, batched checks; the EBX account stays read-only.
- **Nothing waits for ever:** every outside call has a time limit; one slow environment never blocks the others.
- **Nothing fails silently:** every error, check and script says what happened and what to do.
- **Small modules:** a new area is a new small module; no file over 800 lines, no method over 80.
- **Works the same on Windows, Linux and macOS**, and builds without warnings in Maven and Eclipse.
- **Act only when asked (2.0.0 and later):** watching never changes EBX. The control plane is the one place that
  acts (start, stop, restart, CI/CD pipelines): only actions an administrator defined, run by an Operator who asked,
  one at a time per environment, with a time limit, recorded in the audit trail. `obs.control.enabled=false` hides
  and refuses it entirely.
- **Least privilege:** every screen area and endpoint has a permission (read-write, read-only or hidden) checked by
  the server; the screen only follows it. At least one administrator always remains.
  
## What this is

An ON EBX accelerator: a standalone Spring Boot service that watches one or many EBX environments from the outside
(REST, log folders, JMX, a read-only database ping) and shows a live dashboard, alerts, diagnostics and AI summaries.
Nothing is installed inside EBX, and the EBX account it uses is read-only.

- Java 17 or later (compiled for 17, built and tested on 17 and 21: use no API newer than Java 17), Spring Boot 4.2 (Spring Framework 7, Spring Security 7, Tomcat 11), Maven, DuckDB for the history.
- Jackson 3: `tools.jackson.databind.*` (the annotations stay `com.fasterxml.jackson.annotation.*`).
- Screens: plain ES modules in `src/main/resources/static/js`, no npm and no build step; joined into `/app.js` at
  start by `web/AppScript.java`. Rules in `src/main/resources/static/js/README.md`.
- One settings file, `ebx-data-observability.properties`, bound to `config/ObsConfig` by `config/ConfigService`.

## Layout (`src/main/java/com/on/ebx/observability`)

| Package | Holds |
|---|---|
| `config` | The settings model (`ObsConfig`), loading and writing the file, `ConfigValidator` (the amber banner), secrets (`SecretResolver`, `SecretCipher`, `SecretKeys`), `ConnectionRules`, `SecureFiles` |
| `ebx` | EBX REST client, TLS with approved certificates (`EbxTls`), response readers |
| `collect` | Probes, JMX, log tailing, the collection loop, `EnvironmentCheck` (the Test button) |
| `alert` · `notify` · `metrics` · `store` | Alert engine and known-issue rules; email and webhooks; Prometheus/OTLP; DuckDB store |
| `diag` | Diagnostics on an EBX JVM and on this service |
| `ai` · `mcp` | AI summaries (`LlmClient`, `SummaryService`); the MCP server for AI assistants |
| `api` | REST API: one thin controller per screen area, typed views (`ConfigView`), forms, `ApiErrors` |
| `security` | Roles, built-in accounts, single sign-on, filters (cross-site, throttle, direct access, metrics token) |
| `setup` · `web` · `full` · `failover` | First-run setup; web server, `AppScript`; Full edition; standby activation |

Dependencies point one way: `api`/`setup`/`mcp` → services → `config`. A controller never calls another controller:
shared logic goes in a service (example: `api/EnvironmentForms` and `collect/EnvironmentCheck`, used by both the
environment wizard and the first-run setup).

## Where things go

The project root stays small: README.md, AGENTS.md, CLAUDE.md, pom.xml, the Git files and these folders. A new file
goes in the folder it belongs to; `ProjectLayoutTest` fails when one is added at the root.

| Folder | What goes there |
|---|---|
| `launch/` | The double-click files (Start, Stop, Restart; `.cmd` and `.command`) and `start-options.properties` |
| `scripts/` | Developer and maintainer scripts, in `.cmd` / `.sh` pairs |
| `src/` | Code, screens, tests, the release package (`src/main/dist`) and its assembly |
| `docs/` | User guide (Word and its PDF), release notes, design notes; videos and large images stay out of Git |
| `tools/` | Optional helper tools, each self-contained; their results go to an ignored `out/` folder |
| `.github/`, `.claude/` | Build workflow and Dependabot; skills for AI assistants |

Local files, never in Git: `target/`, `observability-data/` (history and logs, used by the launch files and scripts
through `home=observability-data`), `ebx-data-observability.properties` and `ebx-data-observability.run*`.

## Rules for Java

- Small pieces: no source file over 800 lines and no method or function over 80 lines. `CodeSizeTest` (Java) and
  `tools/js-check` (screens) fail on a new one; the ones already larger are listed there: split them when you change them.
- Constructor injection only. No static mutable state (state lives in beans, e.g. `security/SsoState`).
- Imports, never fully qualified names in code. No `System.out` (the `SecretsCli` command line excepted).
- Javadoc on every type and every non-obvious method, in plain English, saying what it is for and why.
- Catch what you can handle. Loop guards catch `Exception | LinkageError`, never `Throwable`.
- Every call to something outside (HTTP, JDBC, JMX, files on shares) has a timeout. Thread pools and queues are bounded.
- Records for request forms and responses. Prefer a typed record over `Map<String, Object>` for anything the screens
  read in more than one place.
- Errors: throw `IllegalArgumentException` (the request must change: 400), `IllegalStateException` (not possible now:
  409), `SecurityException` (403). `api/ApiErrors` turns them into `{"error": "what to do"}`; the screens show that text
  as it is, so write it for the person reading it. A controller keeps its own handler only for a deliberate exception
  (EBX not answering the data-health picker: 502).
- New libraries only with a clear reason; the release must stay one jar plus scripts.

## Rules for security (do not weaken)

- `/api/v1/**`: GET for viewers, changes for admins, `/api/v1/admin/**` admin only (`security/SecurityConfig`).
  Anything with a side effect (sends data out, spends a budget, writes) is POST, PUT or DELETE, never GET.
- Changing requests from another site are refused (`SameOriginFilter`); keep CSRF that way, do not add exceptions.
- What viewers see leaves out addresses, accounts, folders, secret references, sign-in settings and recipients
  (`ConfigView.Overview.forViewer()`).
- Secrets: never logged, never returned (`SecretResolver.describe`), stored as `ENC(...)` (the default
  `obs.secrets.mode=encrypted`; `SecretsGuard` encrypts plain values at start), plain only when the mode is `plain`, or as `env:` / `file:` / `vault:` references. A new secret setting ends in one of the
  `SecretKeys` suffixes so it is encrypted and listed on the Passwords screen.
- Database addresses and JMX client jars go through `ConnectionRules` (no parameters that run code while connecting).
- Files holding secrets are created with `SecureFiles` (owner-only from the start).
- Bearer tokens are at least `ObsConfig.MIN_TOKEN_LENGTH` characters, compared with `MessageDigest.isEqual`, and wrong
  ones count in `LoginThrottle`.
- "From this machine" is `ClientAddress.fromThisMachine` (never trusts a proxy's headers unless listed in
  `obs.server.trusted-proxies`).
- Pages: no inline scripts or `on…=` attributes (the content security policy forbids them); build HTML with `esc()`
  around every value; text sent to an AI provider goes through `SummaryService.redact` and respects `allow-log-text`.

## Rules for the screens

- Follow `src/main/resources/static/js/README.md` (unique top-level names across modules, `export` on declarations,
  one import statement per module, wiring in `init()`).
- Every text a person sees is translated: a `ui.*` key with the exact English text in
  `src/main/resources/static/i18n/messages.properties`, and the same key in `messages_fr.properties` and
  `messages_es.properties`. Text is matched whole, so put each sentence in its own text node; values (names, numbers,
  messages from elsewhere) go in their own element with `translate="no"`. Help bubbles: `help.<fieldId>`. Tooltips:
  `tips.js` (`tipAttr`). Do not reuse an English text that already has a key with a different meaning. Sentences the
  server writes for the screens (`collect/Advisor`) are translated the same way: whole sentences with `{0}` for values
  (`AdvisorTextsTest` checks them).
- Check changes with `obs.ui.modules=true` too, and run `tools/js-check`.

## Writing (code comments, screens, docs)

- Say **ON EBX**, never "TIBCO". No customer or company names. No timelines or plans with dates.
- Plain, short sentences; say what something does for the person. Same words in the screens, README and guides.

## Settings

A new setting `obs.x.y` needs: a field with getter and setter in `ObsConfig` (with a Javadoc), a check in
`ConfigValidator` if it can be wrong, a commented line in
`src/main/resources/setup/ebx-data-observability.template.properties`, a README entry, and, if the screens change it,
its prefix in `ConfigController.EDITABLE`. Say "(restart)" where it is read only at start.

## Tests

- `*Test` (surefire, fast, no Spring): use `harness/TestEnv` (temporary settings file, real services) and
  `harness/FakeEbx` (fake EBX REST server). Never touch a real EBX, database or the developer's own settings file.
- `*IT` (failsafe): `ApplicationIT` starts the whole service on a random port (roles, API, MCP, metrics).
- Every fix and feature comes with a test that fails without it. `mvn -B verify` must pass; so must
  `cd tools/js-check && npm install && node check.js`. GitHub Actions (`.github/workflows/build.yml`) runs both.

## Documentation to keep consistent

README.md · `src/main/dist/README.md` (release package) · `static/js/README.md` · the settings template ·
`docs/EBX Observability - User Guide.docx` (edit it in its own template; check the table of contents page numbers) and
`docs/EBX Observability - User Guide.pdf`, made from it (LibreOffice:
`soffice --headless --convert-to pdf`) · the online user guide kept by the project owner.

Release notes: every change adds a line to `docs/release-notes.md`, under the next version (New, Improved,
Fixed, and Upgrading when something behaves differently for an administrator), and the short list in
`src/main/dist/README.md`. The user guide and the online guide have a Release notes chapter for what people see on the
screens. The version is the one in `pom.xml`; the release tag is `v<version>`, made by the maintainer with
`scripts/release.sh` (or `scripts\release.cmd`), never by an assistant.

## Way of working

- One branch per change from `main` (`feature/…`, `fix/…`, `refactor/…`), a pull request, the CI build green.
- AI assistants prepare and stage changes; the developer reviews, commits and pushes.
- Commit messages: a one-line summary, then bullets grouped by area, then `Tests:` and `Docs:` lines.
- Definition of done: code and tests pass, all three languages, docs updated, no secret or customer name added, the
  change checked in the screens it touches (desktop and phone width).
