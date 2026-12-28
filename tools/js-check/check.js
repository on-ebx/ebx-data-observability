/*
 * Optional check of the page modules (src/main/resources/static/js), see js/README.md:
 *  - every name a module uses is declared in it, imported, or a browser global (a missing import);
 *  - every imported name is exported by that module;
 *  - no module assigns an imported name;
 *  - top-level names are unique across all modules (they are joined into one scope for the browser);
 *  - the texts people see in the modules listed in TRANSLATED have a translation key (messages.properties);
 *  - the translation of whole screens (fields.js) keeps sentences whole.
 * Run: npm install && node check.js        Exit code 1 when something is wrong. Needs Node 20.19 or later (22 recommended).
 */
// eslint-scope 9 may be an ES module only: Node 20.19+ / 22.12+ load it with require; its functions are on the module
// itself or on its default export
const fs = require('fs'), path = require('path'), acorn = require('acorn'), escopeModule = require('eslint-scope');
const escope = escopeModule.analyze ? escopeModule : escopeModule.default;
const dir = path.join(__dirname, '../../src/main/resources/static/js');
const BROWSER = new Set(('window document location navigator localStorage sessionStorage console fetch URL URLSearchParams Promise JSON Math Date Number String Boolean Array Object '
  + 'Error TypeError RegExp Map Set WeakMap Symbol Intl Event CustomEvent Node NodeFilter Element HTMLElement getComputedStyle requestAnimationFrame cancelAnimationFrame '
  + 'setTimeout clearTimeout setInterval clearInterval queueMicrotask performance confirm alert prompt encodeURIComponent decodeURIComponent parseFloat parseInt isNaN '
  + 'isFinite undefined NaN Infinity Blob FormData AbortController IntersectionObserver ResizeObserver MutationObserver structuredClone btoa atob OBSF').split(/\s+/));
const files = fs.readdirSync(dir).filter(f => f.endsWith('.js'));
const parsed = {}, exportsOf = {}, owner = {};
let problems = 0; const bad = m => { problems++; console.log('  ' + m); };
for (const f of files) {
  const ast = acorn.parse(fs.readFileSync(path.join(dir, f), 'utf8'), { ecmaVersion: 2022, sourceType: 'module', ranges: true, locations: true });
  parsed[f] = ast; exportsOf[f] = new Set();
  for (const n of ast.body) {
    const d = n.type === 'ExportNamedDeclaration' ? n.declaration : n;
    if (n.type === 'ExportNamedDeclaration' && !n.declaration) bad(f + ': use export in front of a declaration, not export { }');
    if (n.type === 'ExportDefaultDeclaration' || n.type === 'ExportAllDeclaration') bad(f + ': no export default / export *');
    const names = !d ? [] : d.type === 'FunctionDeclaration' || d.type === 'ClassDeclaration' ? [d.id.name] : d.type === 'VariableDeclaration' ? d.declarations.map(x => x.id.name) : [];
    for (const nm of names) {
      if (n.type === 'ExportNamedDeclaration') exportsOf[f].add(nm);
      if (nm === 'init') continue;   // each module's init is renamed init_<module> when joined
      if (owner[nm] && owner[nm] !== f) bad('top-level name ' + nm + ' is declared in both ' + owner[nm] + ' and ' + f);
      owner[nm] = f;
    }
  }
}
for (const f of files) {
  const ast = parsed[f]; const sm = escope.analyze(ast, { ecmaVersion: 2022, sourceType: 'module' });
  for (const r of sm.globalScope.through) if (!BROWSER.has(r.identifier.name)) bad(f + ':' + r.identifier.loc.start.line + ': ' + r.identifier.name + ' is not declared or imported'
    + (owner[r.identifier.name] ? ' (it is in ' + owner[r.identifier.name] + ')' : ''));
  for (const n of ast.body) if (n.type === 'ImportDeclaration') {
    const t = n.source.value.replace('./', '');
    if (!exportsOf[t]) { bad(f + ': imports ' + t + ', which does not exist'); continue; }
    for (const s of n.specifiers) if (s.type === 'ImportSpecifier' && !exportsOf[t].has(s.imported.name)) bad(f + ': ' + s.imported.name + ' is not exported by ' + t);
  }
  const mod = sm.scopes.find(s => s.type === 'module');
  for (const v of mod.variables) if (v.defs[0] && v.defs[0].type === 'ImportBinding' && v.references.some(r => r.isWrite())) bad(f + ': assigns the imported ' + v.name);
}
// the tile placement of layout.js (pure arithmetic, so it runs here): tiles never overlap and leave no empty cell
const lay = parsed['layout.js'] && parsed['layout.js'].body.find(n => n.type === 'ExportNamedDeclaration' && n.declaration && n.declaration.id && n.declaration.id.name === 'packTiles');
if (!lay) bad('layout.js: packTiles not found');
else {
  const src = fs.readFileSync(path.join(dir, 'layout.js'), 'utf8').slice(lay.declaration.range[0], lay.declaration.range[1]);
  const packTiles = new Function(src + '; return packTiles;')();
  const cases = [
    [[6, 30], [6, 14], [4, 24], [12, 10]],          // a tall frame beside a short one, then a narrower one
    [[6, 10], [6, 10], [12, 5]],
    [[4, 10], [4, 20], [4, 5], [6, 7], [6, 9]],
    [[12, 8], [4, 12], [8, 3], [6, 6], [6, 20], [4, 4]],
    [[6, 5]]
  ];
  for (const k of cases) for (const cols of [12, 6]) {
    const placed = packTiles(k.map(x => ({ span: x[0], rows: x[1] })), cols);
    const height = Math.max(...placed.map(p => p[2] + p[3]));
    const grid = Array.from({ length: height }, () => Array(cols).fill(-1));
    placed.forEach((p, i) => {
      if (p[3] < k[i][1]) bad('packTiles: tile ' + i + ' of ' + JSON.stringify(k) + ' is shorter than its content');
      for (let y = p[2]; y < p[2] + p[3]; y++) for (let c = p[0]; c < p[0] + p[1]; c++) {
        if (c >= cols || grid[y][c] !== -1) bad('packTiles: tiles overlap in ' + JSON.stringify(k) + ' at ' + cols + ' columns');
        else grid[y][c] = i;
      }
    });
    if (grid.some(r => r.includes(-1))) bad('packTiles: empty space left in ' + JSON.stringify(k) + ' at ' + cols + ' columns');
  }
}
// the colours of the properties file (rawfile.js): the coloured copy must be exactly the typed text, or it would not
// line up under the text box; and each kind of line gets its colour
const rf = parsed['rawfile.js'];
const rfNames = ['rawEsc', 'rawSpan', 'rawComment', 'rawValueClass', 'rawPair', 'highlightProperties'];
const rfDecls = rf ? rf.body.map(n => n.type === 'ExportNamedDeclaration' ? n.declaration : n)
  .filter(d => d && d.type === 'FunctionDeclaration' && rfNames.includes(d.id.name)) : [];
if (rfDecls.length !== rfNames.length) bad('rawfile.js: the highlighter functions were not all found');
else {
  const src = fs.readFileSync(path.join(dir, 'rawfile.js'), 'utf8');
  const highlight = new Function(rfDecls.map(d => src.slice(d.range[0], d.range[1])).join('\n') + '; return highlightProperties;')();
  const plain = h => h.replace(/<[^>]+>/g, '').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');
  const template = fs.readFileSync(path.join(__dirname, '../../src/main/resources/setup/ebx-data-observability.template.properties'), 'utf8');
  const samples = [template, template.replace(/\n/g, '\r\n'), '', 'a', 'key=a<b>&c', 'k = v \\\n  more \\\n  end\nx=1', '#obs.a=1\n! bang\n  obs.b : 2',
    'obs.mail.password=ENC(abc==)\nobs.ai.llm.api-key=env:KEY\nobs.interval=5s\nobs.x=true\nobs.u=https://h/p?a=1&b=2'];
  for (const s of samples) {
    const h = highlight(s, { 'obs.interval': 'WARNING' });
    if (plain(h) !== s + '\n') bad('rawfile.js: the coloured copy changes the text of ' + JSON.stringify(s.slice(0, 40)));
    if ((h.match(/<span/g) || []).length !== (h.match(/<\/span>/g) || []).length) bad('rawfile.js: unbalanced spans');
  }
  const kinds = highlight('# 2. WEB SERVER: PORTS AND HTTPS   (restart)\n#=====================\n# plain comment about obs.interval\n#obs.a.b=1\n'
    + 'obs.mail.password=ENC(abc==)\nobs.ai.llm.api-key=vault:k\nobs.interval=5s\nobs.x=true\nobs.u=https://h\nobs.n=EBX', { 'obs.interval': 'ERROR' }).split('\n');
  const expect = [[0, 'pr-section'], [0, 'pr-restart'], [1, 'pr-rule'], [2, 'pr-comment'], [2, 'pr-ref-key'], [3, 'pr-off'], [4, 'pr-secret'], [5, 'pr-secret'],
    [6, 'pr-num'], [6, 'pr-error'], [7, 'pr-bool'], [8, 'pr-url'], [9, 'pr-val'], [9, 'pr-key']];
  for (const [line, cls] of expect) if (!kinds[line].includes('"' + cls) && !kinds[line].includes(' ' + cls + '"')) bad('rawfile.js: line ' + line + ' has no ' + cls + ': ' + kinds[line]);
}
// every text a person sees in these modules has a translation key: its words are an English text in messages.properties,
// whole or as the fixed part of a text with {0} (the screens translate text nodes, titles and placeholders by these)
const TRANSLATED = ['access.js', 'users.js', 'userdlg.js', 'userio.js', 'permissions.js', 'mypassword.js', 'fieldhints.js', 'pwdrules.js', 'ctllogs.js', 'ctllogzip.js', 'ctllogfind.js', 'ctllogfeed.js', 'svcbar.js', 'actionform.js', 'control.js', 'controlsetup.js', 'alerting.js', 'uikit.js', 'datahealth.js', 'settings.js', 'notifyflow.js', 'notifyroutes.js', 'notifywizard.js', 'notifyplus.js', 'notifytimes.js', 'notifytools.js', 'mynotify.js', 'diagnostics.js', 'diagthreads.js', 'diaglogs.js', 'diaghist.js', 'detaildisks.js', 'detailjvm.js', 'cfgviews.js', 'tipbulb.js', 'themepick.js'];
const NOT_TEXT = new Set(['Enter', 'Escape', 'Tab', 'ArrowRight', 'ArrowLeft', 'ArrowUp', 'ArrowDown']);
const en = fs.readFileSync(path.join(__dirname, '../../src/main/resources/static/i18n/messages.properties'), 'utf8')
  .split(/\r?\n/).filter(l => l.startsWith('ui.') && l.includes('=')).map(l => l.slice(l.indexOf('=') + 1).trim());
const known = new Set(en);
for (const v of en) if (/\{\d\}/.test(v)) for (const part of v.split(/\{\d\}/)) if (part.trim()) known.add(part.trim());
const literals = node => { const out = []; (function walk(n) { if (!n || typeof n.type !== 'string') return;
  if (n.type === 'Literal' && typeof n.value === 'string') out.push(n);
  for (const k of Object.keys(n)) { const c = n[k]; if (Array.isArray(c)) c.forEach(walk); else if (c && typeof c === 'object' && k !== 'loc') walk(c); } })(node); return out; };
for (const f of TRANSLATED) for (const lit of literals(parsed[f])) {
  for (const piece of lit.value.replace(/<[^>]*>/g, '\n').replace(/\b(title|placeholder|aria-label)="([^"]*)"/g, '\n$2\n').split('\n')) {
    const t = piece.trim();
    if (!/^[A-Z][a-z]/.test(t) || NOT_TEXT.has(t) || /[\/_#=]/.test(t)) continue;
    if (!known.has(t)) bad(f + ':' + lit.loc.start.line + ': "' + t + '" has no translation key in messages.properties');
  }
}
// an answer from the AI provider ends with the reminder that it can contain mistakes (in every language)
const AI_NOTE = 'The answer comes from an external AI service and can contain mistakes. Check important details before acting on them.';
if (!/function showAiAnswer[\s\S]*aidisclaimer[\s\S]*?\n}/.test(fs.readFileSync(path.join(dir, 'detail.js'), 'utf8'))
    || !fs.readFileSync(path.join(dir, 'detail.js'), 'utf8').includes(AI_NOTE)) bad('detail.js: showAiAnswer no longer adds the reminder under an AI answer');
if (!known.has(AI_NOTE)) bad('messages.properties: the reminder under an AI answer has no translation key');

// themes (themes.css): a page background or a dark text written as a fixed colour would stay light or dark in the other
// theme; such colours go in a variable of themes.css with their dark twin
for (const css of ['app.css', 'uikit.css']) {
  const lines = fs.readFileSync(path.join(__dirname, '../../src/main/resources/static', css), 'utf8').split(/\r?\n/);
  const lum = h => { h = h.length === 4 ? h.slice(1).split('').map(c => c + c).join('') : h.slice(1);
    const [r, g, b] = [0, 2, 4].map(i => parseInt(h.substr(i, 2), 16) / 255); return 0.2126 * r + 0.7152 * g + 0.0722 * b; };
  lines.forEach((l, i) => {
    for (const m of l.matchAll(/(?<![\w-])(background(?:-color)?|color)\s*:\s*(#[0-9A-Fa-f]{6}|#[0-9A-Fa-f]{3})\s*[;}!]/g)) {
      const light = lum(m[2]) >= 0.72, dark = lum(m[2]) < 0.42;
      if ((m[1] !== 'color' && light) || (m[1] === 'color' && dark)) bad(css + ':' + (i + 1) + ': ' + m[0].trim() + ' does not follow the theme: use a variable of themes.css');
    }
  });
}

// the translation of whole screens (fields.js), run here with a stand-in for the browser: a sentence is translated as a
// whole, and a short text with values on both sides ("{0} of {1}", for "13 MB of 1.5 GB") never cuts up a sentence
function checkTranslation() {
  const vm = require('vm'), statics = path.join(__dirname, '../../src/main/resources/static');
  const el = () => ({ appendChild() {}, setAttribute() {}, addEventListener() {}, style: {}, querySelectorAll() { return []; }, querySelector() { return null; },
    classList: { add() {}, remove() {}, toggle() {}, contains() { return false; } } });
  const box = { confirm() { return true; }, alert() {}, HTMLSelectElement: function () {}, HTMLInputElement: function () {}, console, setTimeout, clearTimeout, Promise,
    document: Object.assign(el(), { documentElement: el(), body: el(), getElementById() { return null; }, createElement: el, createTextNode: el,
      createTreeWalker() { return { nextNode() { return null; } }; }, title: '' }),
    localStorage: { getItem() { return 'fr'; }, setItem() {} }, navigator: { language: 'fr' }, location: { search: '' },
    MutationObserver: function () { this.observe = function () {}; }, NodeFilter: { SHOW_TEXT: 4, SHOW_ELEMENT: 1 }, Node: { TEXT_NODE: 3, ELEMENT_NODE: 1 },
    fetch: u => Promise.resolve({ ok: true, text: () => Promise.resolve(fs.readFileSync(path.join(statics, u.replace(/\?.*$/, '')), 'utf8')) }) };
  box.window = box;
  vm.createContext(box);
  vm.runInContext(fs.readFileSync(path.join(statics, 'fields.js'), 'utf8'), box);
  return box.OBSF.ready().then(() => {
    const expect = [['Heap 13 MB of 1.5 GB', 'Tas 13 MB sur 1.5 GB'], ['13 MB of 1.5 GB', '13 MB sur 1.5 GB'],
      ['The disk of the EBX log folder is 90 % full.', 'Le disque du dossier des journaux EBX est plein à 90 %.'],
      ['A sentence of many words that has no translation', 'A sentence of many words that has no translation']];
    for (const [en, fr] of expect) { const got = box.OBSF.tr(en); if (got !== fr) bad('fields.js: "' + en + '" became "' + got + '", expected "' + fr + '"'); }
  });
}
// the smaller /app.js (web/ScriptMinifier.java), written by AppScriptTest when the Maven tests ran: the same program
// as the joined modules, node for node (only comments, indentation and line breaks that end nothing are gone)
let smallChecked = false;
(function checkSmallScript() {
  const out = path.join(__dirname, '../../target/js-check'), joined = path.join(out, 'app.joined.js'), small = path.join(out, 'app.small.js');
  if (!fs.existsSync(joined) || !fs.existsSync(small)) return;
  const tree = f => JSON.stringify(acorn.parse(fs.readFileSync(f, 'utf8'), { ecmaVersion: 'latest' }),
    (k, v) => (k === 'start' || k === 'end' || k === 'raw') ? undefined : v);
  try {
    if (tree(joined) !== tree(small)) bad('app.js: the smaller script is not the same program as the joined modules (web/ScriptMinifier.java)');
    smallChecked = true;
  } catch (e) { bad('app.js: the smaller script does not parse: ' + e.message); }
})();

// size: no screen file over 800 lines and no named function over 80 lines (the Java side: CodeSizeTest); the ones
// already larger are listed, to be split when next changed
const MAX_FILE_LINES = 800, MAX_FUNCTION_LINES = 80;
const LARGE_FILES = new Set(['app.css']);
const LONG_FUNCTIONS = new Set(['detail.js#renderDetail', 'layout.js#init', 'wizard.js#line']);
(function checkSizes() {
  const top = path.join(dir, '..');
  for (const f of fs.readdirSync(top).filter(x => /\.(js|css|html)$/.test(x)).map(x => path.join(top, x))
    .concat(files.map(x => path.join(dir, x)))) {
    const n = fs.readFileSync(f, 'utf8').split('\n').length, name = path.basename(f);
    if (n > MAX_FILE_LINES && !LARGE_FILES.has(name)) bad(name + ': ' + n + ' lines, over ' + MAX_FILE_LINES + ': split it by topic');
  }
  const walk = (node, f) => {
    if (!node || typeof node.type !== 'string') return;
    if (node.type === 'FunctionDeclaration' && node.id) {
      const n = node.loc.end.line - node.loc.start.line + 1, key = f + '#' + node.id.name;
      if (n > MAX_FUNCTION_LINES && !LONG_FUNCTIONS.has(key)) bad(key + ': ' + n + ' lines, over ' + MAX_FUNCTION_LINES + ': split it into smaller functions');
    }
    for (const k of Object.keys(node)) {
      const v = node[k];
      if (Array.isArray(v)) v.forEach(x => walk(x, f)); else if (v && typeof v.type === 'string' && k !== 'loc') walk(v, f);
    }
  };
  for (const f of files) walk(parsed[f], f);
})();

checkTranslation().catch(e => bad('fields.js: ' + e.message)).then(() => {
  console.log(problems ? problems + ' problem(s)' : files.length + ' modules: every name declared, imported or a browser global; imports exported; no imported name assigned; top-level names unique; tiles packed without overlap or empty space; the properties file coloured without changing its text; the texts of ' + TRANSLATED.join(', ') + ' translated; whole sentences translated whole; no file over ' + MAX_FILE_LINES + ' lines and no function over ' + MAX_FUNCTION_LINES + ' (listed ones aside)' + (smallChecked ? '; the smaller /app.js the same program as the joined modules' : ''));
  process.exit(problems ? 1 : 0);
});
