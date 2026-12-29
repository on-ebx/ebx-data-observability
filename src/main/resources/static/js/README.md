# Page script: one module per screen area

The dashboard and configuration screens are written as native ES modules, one file per area. There is no build step and no npm. Two or more developers can each work in their own file.

| File | Area |
|---|---|
| `main.js` | Starts the page: calls each area's `init()`, then loads the user, layout and fleet |
| `themepick.js` | The System / Light / Dark buttons of the top bar; the choice is saved per person (`PUT /api/v1/me/theme`). The theme itself is set by `/theme.js` (a plain script in `<head>`, before the page is drawn) and its colours are in `/themes.css` |
| `core.js` | Shared `state`, `$`, `api()`, `appBase()`, `toast()`, escaping, chips and icons, durations and sizes, the EBX license and start-up texts |
| `layout.js` | Overview layout: presets, sections, order, card sizes, drag and resize, hiding and showing tiles, charts and frames; frame refresh (`patch`, `swap`, `morph`) |
| `shell.js` | Zoom, theme, navigation between views (`show`) |
| `fleet.js` | Fleet polling, advice, warnings, KPI tiles |
| `glance.js` | Overview "at a glance" charts and environment cards |
| `minicharts.js` | Small inline SVG charts (donut, bars, legend) |
| `about.js` | The version in the top bar, and About this service (Configuration → Server and storage): installation folder, settings file, folders, Copy support details |
| `tips.js` | What each figure means: the hover, focus and tap explanations (`data-tip`), translated when shown |
| `charts.js` | History charts: lazy loading, one request for the charts that need points (`/api/v1/instances/{id}/charts`), points kept until a new one is due (`freshFor`), time axis, batched painting, chart modal |
| `detail.js` | Drill-down for one environment (memory pools, application server, stuck threads and long tasks, the memory forecast, database connections per data source) |
| `detaildisks.js` | The Disks tile of the Overview: one compact line per disk, folders on the same disk together |
| `detailjvm.js` | The JVM details tile (Full edition): a row of figures; memory pools and garbage collectors folded, side by side |
| `detailpeaks.js` | In the Database connections tile: the daily peak of 7 days as a column chart, and the sessions per machine folded |
| `diagnostics.js` | The Diagnostics tab of an environment (administrators): its tiles, the Tools tile (thread dump, flight recording, class histogram, GC) and their recent results; starts and polls the background actions |
| `diagthreads.js` | The Threads tile of the Diagnostics tab: figures of the last check, the stuck-thread analysis (what did not move, crowded locks, busiest threads) |
| `diaglogs.js` | The Log files tile of the Diagnostics tab: zips of the EBX and application-server logs made in the background |
| `alerts.js` · `events.js` · `known.js` | The Alerts (with Acknowledge), Events and Known issues views |
| `mynotify.js` | My notifications (the bell in the top bar), and the page the links of alert messages open (`?alert=&action=ack\|mute`, `?env=`, `?action=mine`) |
| `views.js` | My views: the user's own screens of charts comparing several environments |
| `config.js` | Configuration panes, `saveValues`, `loadConfig` |
| `uikit.js` | Building blocks of the sober screens (Data health, Alerts and Notifications, the Diagnostics tab): icon badges, drill-down tiles (`nTile`), avatars, the form dialog, toggle chips, sections that open one at a time; styles in `uikit.css` |
| `datahealth.js` (Data health: choose data from EBX, watched tables as cards) · `settings.js` (Monitoring: Standard or Advanced, its sections and Save) · `notify.js` (Alerts and Notifications: load, save, destinations, section summaries) with `notifyroutes.js` (who gets what), `notifywizard.js` (the add-destination wizard), `notifyflow.js` (names and looks of kinds and destinations, its sections), `notifyplus.js` (people and on-call rotas), `notifytimes.js` (maintenance windows, delivery options) and `notifytools.js` (who would get this, preview, sample, delivery log, noise report) · `aisetup.js` (AI form) with `aipresets.js` (providers), `aimodels.js` (model picker), `aistatus.js` (status and budget) and `aiwizard.js` (step-by-step set-up) · `failover.js` · `sso.js` · `server.js` · `secrets.js` · `rawfile.js` · `tipbulb.js` (a tip behind a bulb, with Explain with AI; used by `detail.js`) · `cfgviews.js` (Standard or Advanced, section summaries and the Advanced count of Failover, AI, Server and storage, Passwords and Sign-in; the shared `viewPane` is in `uikit.js`, also used by `users.js` and `controlsetup.js`) | One Configuration tab each |
| `wizard.js` | Environment wizard, including finding EBX on this machine |
| `access.js` | What this person may see and change: the permission of each screen area (`/api/v1/me` `areas`) applied to the tabs, the Configuration panes and anything with `data-area`; read-only areas get a note and no change buttons (`area-ro`) |
| `users.js` · `userdlg.js` · `permissions.js` | Configuration → Users and permissions, two sections under one bar that switches between them and saves everything at once with **Save changes** (`PUT /api/v1/admin/access`). `users.js`: the bar, the Users section (counts per role that filter, search, users with role toggles, last sign-in, on/off, details) and the built-in accounts. `userdlg.js`: its dialogs (add a user, edit details, what a user may do, new password, delete). `userio.js`: Import (a CSV file, Simulate then Import). `permissions.js`: the Permissions table (screens, the foldable Configuration group, features), the defaults and the access a set of roles adds up to |
| `pwdrules.js` | Configuration → Passwords, first panel: the password rules (lite, secure, single sign-on) |
| `fieldhints.js` | Every text box: Tab or the right arrow takes the grey suggestion; on Configuration and in dialogs, a field changed from its saved value is outlined until saved (`obs:saved`, sent by `core.js` after a save) |
| `mypassword.js` | A named user's own password: the key in the top bar, and the dialog that opens by itself when an administrator chose the password |
| `control.js` · `controlsetup.js` | The Control tab (operators: actions; runs with their terminal output shown and followed line by line); Configuration → Control plane (administrators: on or off, time limits, actions, Duplicate) |
| `actionform.js` | Configuration → Control plane, the action form: icon tiles for what it does and how it runs, the chosen way's fields in three columns, More options folded; one screen, no scrolling |
| `ctllogs.js` | The Control tab's EBX logs, off until **Show logs** is turned on (off again: hidden, no requests, lines let go): application-server console and `kernel.log` side by side, resizable (bar between them, edge below, remembered); one request every 3 s for both, only the new lines appended, 1000 lines kept per pane; quick search (matching lines only, marked), Pause, Wrap |
| `ctllogfeed.js` | How the EBX logs' new lines come: pushed by the service (server-sent events), or asked for every 3 s when a push cannot be opened; one stream per environment |
| `ctllogfind.js` | How a log line looks and how to find lines: level, quick search with marks, next and previous match, search of the whole file, go to a time, local time |
| `ctllogzip.js` | The Control tab's Download: a zip of an environment's logs for a period, critical or full (as Diagnostics), made on the service and downloaded when ready |

## How the browser gets them

- **Normally:** `/app.js` serves all modules joined into one file. They're joined once, when the service starts (`web/AppScript.java`), in the order a browser would run them. That's one request, so the page loads as fast as with one hand-written file. The joined script is then made smaller (`web/ScriptMinifier.java`: comments, indentation and line breaks that end nothing are removed; strings, templates and regular expressions are left as they are) and compressed once with gzip, so each browser gets the same bytes and the server does not compress it again for every request: about 230 KB, 70 KB sent, instead of 300 KB and 86 KB. With `obs.ui.modules=true` nothing is made smaller.
- **While developing:** set `obs.ui.modules=true`, either in the properties file or as `-Dobs.ui.modules=true`, and restart. `/app.js` then loads `js/main.js` and the browser fetches each module itself. The debugger shows the real files, and a missing `import` fails at once with a `ReferenceError`. Always check a change in this mode as well.

## Rules (the joining relies on them; `AppScript` checks the first two at start)

1. **Every top-level name is unique across all modules,** including names that aren't exported. All modules end up in one scope. Two modules each declaring `function key()` would clash: the service logs it and falls back to loading the modules one by one.
2. **Put `export` in front of the declaration** (`export function x`, `export var y`). Don't use `export default`, `export { }` or `export *`.
3. **Import with one statement per module**, of the form `import { a, b } from './other.js';`. Renaming with `as` works.
4. **Top level holds declarations only.** Anything that runs at start (event handlers, timers, first loads) goes in the module's `export function init()`, and `main.js` calls it. Initialisers of top-level `var`s must not read another module's variables (calling functions is fine), because modules are evaluated before any `init()` runs.
5. **Only the module that declares a variable may assign it.** Other modules read it, or change its properties: `state.selected = …` is fine anywhere. An imported binding can't be assigned.
6. **Use the shared `state` object (core.js) for anything several areas need.**
7. **Use relative addresses only** (`api/v1/...`, `app.css`, `./`), and `appBase()` (core.js) for a full address shown to people (MCP, Prometheus, single sign-on). The dashboard may run under a path of its port (`obs.server.context-path`); an address starting with `/` would skip it. `StaticPathsTest` checks this.
8. **Keep `fields.js` (labels, help, translations, `OBSF`) a classic script.** It loads first; modules use it through `window.OBSF`.

## Adding an area

1. Create `js/myarea.js` with a one-line comment at the top saying what it covers.
2. Import what it uses from `core.js` and the other areas, and export what others need.
3. Put its wiring in `export function init() { … }`.
4. In `main.js`, add `import { init as init_myarea } from './myarea.js';` and call `init_myarea();`.

## Optional checks

`tools/js-check` uses Node with `acorn` and `eslint-scope`. It verifies that every name used in a module is declared there, imported, or a browser global, and that no imported name is assigned. It also runs `packTiles` (the placement of frames in `layout.js`) on sample frames and checks that they never overlap and leave no empty space. And it runs `highlightProperties` (the colours of Configuration → Properties file, in `rawfile.js`) on the settings template and edge cases, and checks that the coloured copy keeps the text exactly, so it lines up under the text box. After `mvn verify` it also checks that the smaller `/app.js` (written to `target/js-check` by `AppScriptTest`) is the same program as the joined modules, node for node. Run it with `cd tools/js-check && npm install && node check.js`. The service itself doesn't need it.
