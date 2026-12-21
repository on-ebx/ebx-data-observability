# Screens

## Modules

- Plain ES modules in `src/main/resources/static/js`, one area each (see the table in `static/js/README.md`). No npm,
  no build step, no libraries.
- Joined into one `/app.js` at start, so: every top-level name is unique across all modules; `export` sits on the
  declaration (no `export default`, `export { }`, `export *`); one `import { a, b } from './x.js';` per module; top level
  holds declarations only; wiring (handlers, timers, first loads) goes in `export function init()`, called from
  `main.js` as `init_<module>()`. Only the module that declares a variable assigns it; shared state goes in
  `state` (`core.js`).
- A new area: a new module (for example `about.js`), its `init()` in `main.js`, a row in `static/js/README.md`. Other
  modules call it through one exported function (`server.js` calls `loadAbout()`), not by reaching into its DOM.
- No module over 800 lines and no function over 80 (`tools/js-check`): split by area, as `notify.js` is split into
  `notifyroutes.js`, `notifywizard.js`, `notifyflow.js`, `notifyplus.js`, `notifytimes.js` and `notifytools.js`.
- Sober screens (Data health, Alerts and Notifications) are built from `uikit.js` and `uikit.css`: coloured icon
  badges, avatars, the form dialog (`formDialog`), toggle chips, and sections that open one at a time with a summary
  line when closed and **Continue** to the next. A card edited in a small dialog replaces rows of text boxes.
- Screens with many settings open in **Standard** (what most people need) with **Advanced** for the rest.
- Relative addresses only (`api/v1/...`, `app.css`, `./`): the dashboard runs under `obs.server.context-path`
  (`/ebx-observability` by default); an address starting with `/` would skip it (`StaticPathsTest`). Full addresses
  shown to people (MCP, Prometheus, sign-in) come from `appBase()`.
- Reuse `core.js`: `$`, `api` (sends `X-Requested-With`, so a lost session answers 401, never the browser's password
  box), `esc`, `ic`, `toast`, `dur`, `ago`, `time`, `gb`, `num`, `pct`, `chip`, `appBase`.
- `fields.js` stays a classic script (labels, help, dropdowns, translation); modules use it through `window.OBSF`.

## Building HTML

- Every value goes through `esc()`. No inline `on…=` attributes or `<script>` (the CSP refuses them): wire handlers
  in code, or use one delegated listener on the container (`data-copy`, `data-goto`).
- Links to another Configuration pane: `<a href="#config" data-goto="<pane>">` (handled in `config.js`).
- Admin-only parts: class `admin-only` (hidden for viewers by `main.js`) and the server refuses or leaves the data out.
  Never rely on hiding alone.
- Layout pieces that already exist: `.panel` with an `<h2>` and an icon (`<svg class="i"><use href="#i-…"/></svg>`),
  `.hint` under titles and fields, `.row` with `.auto` for a right-aligned button, `.grid3` for forms, `.facts` for
  label/value lists (`.ic`, `.k`, `.v`), `.chip` with a status class, buttons `secondary small`, and the `uikit`
  pieces above. Icons are symbols at the end of `index.html` (`i-<name>`); add a symbol there when a new one is needed.
- Long paths: shorten in the middle and put the full text in `title`; give a copy button. Copy uses the clipboard API on
  HTTPS or this machine, with a hidden-textarea fallback elsewhere (see `about.js`).

## Translations (English, French, Spanish)

- Every text a person sees has a `ui.<key>=<exact English text>` line in `i18n/messages.properties` and the same key in
  `messages_fr.properties` and `messages_es.properties`. The three files keep the same key set (count them).
- Texts are matched whole, per text node: one sentence per text node; values (names, numbers, paths, messages from
  EBX) in their own element, `translate="no"` where needed. A sentence with a value in the middle is split into the
  words before and after (`For colleagues who only look: user` + `<b>viewer</b>` + `.`), or uses a line break between
  two sentences, never one string with the value glued in.
- Help bubbles: `help.<fieldId>` (or `help.f.<field>` in the setup). Tooltips on figures: `tips.js`.
- Do not reuse an English text that already has a key with a different meaning; check with grep before adding.
- Server-written sentences for the screens (advice, notification messages) follow the same rule with `{0}` values
  (`AdvisorTextsTest`).
- Word choices: "dashboard" (never "report"), "EBX Observability" in messages about the service, "ON EBX" for the
  product family.

## Checking

- `cd tools/js-check && npm install && node check.js` (names, imports, sizes, packing of tiles, translations, and the
  smaller `/app.js` after `mvn verify`).
- Run the service and open the screen: English and French, desktop and phone width (no sideways scroll), as admin and as
  viewer, with `obs.ui.modules=true` and without. No errors in the browser console.
