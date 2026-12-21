---
name: ebx-observability-dev
description: Design, coding, screen and documentation rules for changing EBX Observability (ebx-data-observability). Use for any code, screen, setting, alert, security, script or documentation change in this repository, by any AI agent or person.
---

# Changing EBX Observability

`AGENTS.md` holds the rules. This skill is how to apply them, step by step, so that every change looks as if one
person made it. Read the reference that matches the change before writing code:

| Reference | Read it for |
|---|---|
| `references/design.md` | Product principles (no false alarms, no load on EBX), architecture, alerts and notifications, performance, security |
| `references/screens.md` | Page modules, the UI kit, translations (en, fr, es), layout patterns, admin-only parts |
| `references/docs.md` | Every document to update, the release notes, the user guide (Word, PDF, online), writing style |
| `references/pitfalls.md` | Mistakes already made once (Windows, Eclipse, firewalls, keys, paths): avoid them |

## 0. Before starting

1. Work on a branch from `main` (`feature/…`, `fix/…`, `refactor/…`, `docs/…`); never on `main`. One topic per branch.
2. The developer's working copy is the master: read the files from it before changing them; if a file changed since
   you last read it (an Eclipse "Organize imports", a hand edit), merge into the current version, never overwrite it.
3. Read the files you will change and their tests. Find every place that shows or documents the thing you change:
   `grep -rn "<setting, text or endpoint>" src README.md docs src/main/dist/README.md src/main/resources/setup`.
4. For a change across several areas, write the plan first (files, tests, docs) and confirm it with the developer.
   When the request is a question ("suggest", "is it possible", "why"), answer and propose; change code only when asked.
5. Never commit, push, tag or merge unless the developer asks: stage the files (`git add`) and give the commit message.
   The release tag is made by the maintainer with `scripts/release.sh`.
6. Keep the project root small: a new file goes in its folder (`launch/`, `scripts/`, `src/`, `docs/`, `tools/`, see
   "Where things go" in `AGENTS.md`); `ProjectLayoutTest` fails otherwise. Keep files under 800 lines and methods under
   80 (`CodeSizeTest`, `tools/js-check`): split a big one when you change it.

## 1. A new or changed setting

1. `config/ObsConfig`: field, getter, setter, Javadoc (what it does, default, "(restart)" if read only at start).
2. `config/ConfigValidator`: a `Warning` (ERROR / WARNING / INFO) only when the value is really wrong, with the fix in
   the text. No warning for a normal, working setup (see "no false alarms"). Add a case to `ConfigValidatorTest`.
3. Template `src/main/resources/setup/ebx-data-observability.template.properties`: commented line in its numbered
   section, saying what it does and its default.
4. Screens change it? Its prefix in `api/ConfigController.EDITABLE`; the field in the screen (`index.html` and the
   module), help text `help.<fieldId>` and the dropdown values in `fields.js`. A secret? Its name ends with a
   `config/SecretKeys` suffix.
5. README: the settings table of its section; a line in `docs/release-notes.md`.
6. A screen with many settings offers **Standard** (the few that matter, good defaults) and **Advanced** (everything),
   as Monitoring and Alerts and Notifications do; a new setting goes in Advanced unless most people need it.

## 2. A new REST endpoint

1. In the controller of its screen area (`api`, `diag`, `security`, `setup`), or a new small controller for a new area
   (`api/AboutController`). Thin: parse, call a service, return a record or a small map.
2. Path and role: GET under `/api/v1/` is for viewers; a change, anything that sends data out or spends a budget is
   POST/PUT/DELETE (admins). Admin-only reading goes under `/api/v1/admin/`, or one GET that leaves fields out for
   viewers (`ConfigController.isAdmin`, as `/api/v1/about` does).
3. Errors: `IllegalArgumentException` (400), `IllegalStateException` (409), `SecurityException` (403) with a sentence
   the person can act on; `api/ApiErrors` answers `{"error": ...}`. No stack traces, no exception class names.
4. What viewers get carries no addresses, accounts, folders, secret references or recipients.
5. Changing calls are recorded by the audit trail automatically (`security/AuditTrail`); never log request bodies.
6. Several things the screen needs at once? One request for all of them (`/instances/{id}/charts`), not one per item.
7. Tests: a unit test of the service; an `ApplicationIT` case for roles (viewer, admin, not signed in) and status codes.
8. README "Endpoints" table.

## 3. A screen change

Follow `references/screens.md`. In short:

1. Find the module in `static/js/README.md`; a new area gets its own module with `init()`, started from `main.js`.
   Build sober screens from `uikit.js` (badges, cards, form dialog, toggle chips, sections that open one at a time).
2. Values through `esc()`; no inline handlers or scripts; relative addresses only; admin-only parts hidden for viewers
   and refused by the server.
3. Every text translated: `ui.*` keys in `messages.properties`, `messages_fr.properties`, `messages_es.properties`
   (same key set in all three), one sentence per text node, values in their own element.
4. `node tools/js-check/check.js`; look at the screen in the running service in English and French, desktop and phone
   width, with and without `obs.ui.modules=true`.

## 4. Collection, alerts and advice

Follow `references/design.md` ("Alerts and notifications" and "Load on EBX"). In short: one alert per problem and
rule key, never one per log line; a warning only for something a person should act on; every outside call has a
timeout and runs off the request thread; nothing heavy per check; messages say what to do and why it matters; advice
sentences in `collect/Advisor` with `ui.adv_*` keys and `{0}` values (`AdvisorTextsTest`).

## 5. Anything touching security

Re-read "Rules for security" in `AGENTS.md` and "Security" in `references/design.md`. Reuse the existing pieces:
`ConnectionRules`, `SecureFiles`, `ClientAddress`, `LoginThrottle`, `MetricsTokenFilter`, `SameOriginFilter`,
`AuditTrail`, `SecretResolver` (`describe`, `protect`, `protectForCheck`), `SummaryService.redact`, `HttpCalls`.
Add a test that proves the protection (the refused case, not only the allowed one).

## 6. Scripts and packaging

Scripts come in pairs (`.cmd`/`.bat` with CRLF, `.sh` with LF, see `.gitattributes`; Finder `.command` files in
`launch/`) and must behave the same on Windows, Linux and macOS. A script never fails silently: it says what happened
and what to do, and shows the last log lines on a failed start. Check `.sh` files with `sh -n`. Update
`src/main/dist/README.md` and the README section.

## 7. Tests and checks

- `mvn -B verify` (unit `*Test` + integration `*IT`) and `node tools/js-check/check.js` must pass.
- New behaviour gets a test that fails without the change. Use `harness/TestEnv` and `harness/FakeEbx`; never a real
  EBX, database, network service or the developer's own settings file.
- Tests run on Windows too: no symbolic links without a skip (`Assumptions.abort`), no `/proc` or `/tmp` assumptions,
  no machine network address (bind and connect to `127.0.0.1`). See `references/pitfalls.md`.
- No compiler or Eclipse warnings: no unused imports, fields or methods; `serialVersionUID` on serializable classes; no
  needless `@SuppressWarnings`.
- A screen change also gets a look in the running service.

## 8. Documentation

Follow `references/docs.md`: README (section, settings, endpoints, layout), `docs/release-notes.md`,
`src/main/dist/README.md`, `static/js/README.md`, the settings template, the user guide
(`docs/EBX Observability - User Guide.docx`, then its PDF next to it, table of contents checked) and the online guide.
Writing: "ON EBX" (never "TIBCO"), no customer names, no timelines, short plain sentences.

## 9. Finish

1. Checklist: tests and js-check green; three languages with equal keys; docs and release notes; no secret, password or
   customer name in code, tests, logs or docs; no new warnings; screens checked; scripts checked with `sh -n`.
2. Stage the files and give the commit message:

   ```
   <one-line summary>

   <Area>
   - <what changed and why, in the reader's words>
   - ...

   Tests and docs
   - Tests: <new or changed tests>
   - Docs: <files updated>
   ```

3. Tell the developer what they must do: restart (the restart scripts rebuild when `src/` or `pom.xml` changed), a
   setting to add, a client to update, a branch to merge.
