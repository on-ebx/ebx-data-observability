---
name: ebx-observability-dev
description: Recipes and checklist for changing the EBX Observability service (Spring Boot, ES-module screens, three languages, docs). Use for any code, screen, setting, security or documentation change in this repository.
---

# Changing EBX Observability

Read `AGENTS.md` first: it holds the rules. This skill is the way to apply them, step by step.

## 0. Before starting

1. Work on a branch from `main` (`feature/…`, `fix/…`, `refactor/…`); never on `main`.
2. Read the files you will change, and their tests. Find every place that shows or documents the thing you change:
   `grep -rn "<setting or text>" src README.md src/main/dist/README.md src/main/resources/setup`.
3. For a change across several areas, write the plan first (which files, which tests, which docs) and confirm it.
4. Do not commit or push unless asked: stage the files (`git add`) and give the commit message.

## 1. A new or changed setting

1. `config/ObsConfig`: field, getter, setter, Javadoc (what it does, default, "read at start" if so).
2. `config/ConfigValidator`: a `Warning` (ERROR / WARNING / INFO) when the value can be wrong, with a fix in the text.
   Add a case to `ConfigValidatorTest`.
3. Template `src/main/resources/setup/ebx-data-observability.template.properties`: commented line in the right
   numbered section.
4. Screens change it? Add its prefix to `api/ConfigController.EDITABLE`; a secret? its name ends with a
   `config/SecretKeys` suffix.
5. README: the settings table of its section.

## 2. A new REST endpoint

1. Put it in the controller of its screen area in `api` (or `diag`, `security`, `setup`); keep it thin: parse,
   call a service, return a record.
2. Path and role: GET under `/api/v1/` is open to viewers; anything that writes, sends data out or spends a budget is
   POST/PUT/DELETE (admins, or an explicit `requestMatchers` rule in `security/SecurityConfig` placed before the
   general ones). Admin-only reading goes under `/api/v1/admin/`.
3. Errors: throw `IllegalArgumentException` / `IllegalStateException` / `SecurityException` with a sentence the person
   can act on; `api/ApiErrors` answers `{"error": ...}`.
4. Viewer-visible answers carry no addresses, accounts, folders, secret references or recipients.
5. Test: a unit test of the service; an `ApplicationIT` case for roles and status codes.
6. README "Endpoints" table.

## 3. A screen change

1. Find the module in `static/js/README.md`; follow its rules (unique top-level names, `export` on the declaration,
   one import line per module, wiring in `init()`); a new module is added to `main.js` as `init_<module>()`.
2. HTML strings: every value through `esc()`; no inline `on…=` handlers or `<script>`.
3. Text: each sentence in its own text node; dynamic parts in `<span translate="no">`. Add `ui.<key>=English` to
   `i18n/messages.properties` and the same key translated in `messages_fr.properties` and `messages_es.properties`
   (append at the end; check that the English text is not already a key with another meaning). Help: `help.<fieldId>`.
   Texts the server writes for the screens (the advice of `collect/Advisor`) follow the same rule: whole sentences,
   each with its key, values as `{0}`; `AdvisorTextsTest` fails when one is missing.
4. Check: `cd tools/js-check && npm install && node check.js`; run the service, open the screen in English, French
   and Spanish, at desktop and phone width (no sideways scroll), with `obs.ui.modules=true` and without.

## 4. Anything touching security

Re-read "Rules for security" in `AGENTS.md`. Reuse the existing pieces instead of new ones: `ConnectionRules`,
`SecureFiles`, `ClientAddress`, `LoginThrottle`, `MetricsTokenFilter`, `SameOriginFilter`, `SecretResolver.describe`,
`SummaryService.redact`. Add a test that proves the protection (the refused case, not only the allowed one).

## 5. Tests and checks

- `mvn -B verify` (unit `*Test` + integration `*IT`); `-DskipITs` only while iterating.
- New behaviour: a test that fails without the change. Use `harness/TestEnv` and `harness/FakeEbx`; never a real EBX,
  database, network service or the developer's own settings file.
- A UI change also gets a look in the running service (see 3.4).

## 6. Documentation

Update every place that describes the change, in the same words:

- `README.md` (feature section, settings table, endpoints, tests, layout)
- **Release notes** in `docs/release-notes.md`: a line under the next version (New, Improved, Fixed; Upgrading when an
  administrator must do or know something); the short list in `src/main/dist/README.md`; and, for what people see on
  the screens, the Release notes chapter of the user guide and of the online guide
- `src/main/dist/README.md` when the release package or its scripts change
- `static/js/README.md` when a module is added or its purpose changes
- the settings template
- the user guide `docs/EBX Observability - User Guide.docx`: edit it in its own Word template (same styles, tables
  and captions); then regenerate `docs/EBX Observability - User Guide.pdf`
  (`soffice --headless --convert-to pdf`), and check that the table of contents page numbers still match the PDF
- the online user guide (ask the project owner, who keeps its link)

Writing: "ON EBX" (never "TIBCO"), no customer names, no timelines, short plain sentences.

## 7. Finish

1. Checklist: tests green; js-check green; three languages; docs and release notes; no secret, password or customer name in code, tests,
   logs or docs; screens checked.
2. Stage the files and give the commit message:

   ```
   <one-line summary>

   - <area>: <what changed and why>
   - ...
   - Tests: <new or changed tests>
   - Docs: <files updated>
   ```

3. Tell the developer anything they must do on deployment (a setting to add, a restart, a client to update).
