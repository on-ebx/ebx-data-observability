/*
 * Optional check of the page modules (src/main/resources/static/js), see js/README.md:
 *  - every name a module uses is declared in it, imported, or a browser global (a missing import);
 *  - every imported name is exported by that module;
 *  - no module assigns an imported name;
 *  - top-level names are unique across all modules (they are joined into one scope for the browser).
 * Run: npm install && node check.js        Exit code 1 when something is wrong.
 */
const fs = require('fs'), path = require('path'), acorn = require('acorn'), escope = require('eslint-scope');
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
console.log(problems ? problems + ' problem(s)' : files.length + ' modules: every name declared, imported or a browser global; imports exported; no imported name assigned; top-level names unique; tiles packed without overlap or empty space');
process.exit(problems ? 1 : 0);
