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
console.log(problems ? problems + ' problem(s)' : files.length + ' modules: every name declared, imported or a browser global; imports exported; no imported name assigned; top-level names unique');
process.exit(problems ? 1 : 0);
