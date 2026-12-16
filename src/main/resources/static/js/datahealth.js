/* Configuration > Data health: business-critical data checks and the dataspace/dataset/table picker. */
import { $, api, envOpt, esc, ic, state, toast } from './core.js';
import { envOptions, loadConfig, val } from './config.js';

// data-health checks: inline edit
// ---- business-critical data: edits are kept per row until saved, so nothing typed is lost when the list refreshes
var CHECK_FIELDS = ['instances', 'freshness', 'volumeDeviation', 'minRows', 'maxRows'];
var drafts = {}; // check key -> { field: typed value }
function checkKey(k) { return [k.dataspace, k.dataset, k.table].join('|'); }
function checkValue(k, f) {
  var v = f === 'instances' ? (k.instances || '*') : k[f];
  return v === null || v === undefined ? '' : String(v).trim();
}
function shown(k, f) { var d = drafts[checkKey(k)]; return d && d[f] !== undefined ? d[f] : checkValue(k, f); }
function dirtyChecks() {
  var c = state.cfg || { checks: [] };
  return (c.checks || []).filter(function (k) { return drafts[checkKey(k)]; });
}
function checkBody(k) {
  var g = function (f) { return shown(k, f); };
  return { dataspace: k.dataspace, dataset: k.dataset, table: k.table, instances: g('instances') || '*', freshness: g('freshness') || null,
    volumeDeviation: g('volumeDeviation') !== '' ? Number(g('volumeDeviation')) : null, minRows: g('minRows') !== '' ? Number(g('minRows')) : null,
    maxRows: g('maxRows') !== '' ? Number(g('maxRows')) : null, dateField: k.dateField, label: k.label || null };
}
function checkBar() {
  var n = dirtyChecks().length;
  $('chkBar').classList.toggle('hidden', !n);
  $('chkBarText').textContent = n === 1 ? '1 row has unsaved changes' : n + ' rows have unsaved changes';
  document.querySelectorAll('#cfgChecks tr[data-key]').forEach(function (tr) { tr.classList.toggle('dirty', !!drafts[tr.dataset.key]); });
}
function noteCheckEdit(ev) {
  var el = ev.target, tr = el.closest && el.closest('tr[data-key]');
  if (!tr || !el.dataset || CHECK_FIELDS.indexOf(el.dataset.f) < 0) return;
  var k = (state.cfg.checks || []).filter(function (x) { return checkKey(x) === tr.dataset.key; })[0];
  if (!k) return;
  var d = drafts[tr.dataset.key] || {};
  d[el.dataset.f] = el.value.trim();
  CHECK_FIELDS.forEach(function (f) { if (d[f] !== undefined && d[f] === checkValue(k, f)) delete d[f]; });
  if (Object.keys(d).length) drafts[tr.dataset.key] = d; else delete drafts[tr.dataset.key];
  checkBar();
}
function saveChecks(list) {
  // one after the other: each save rewrites the settings file
  var done = 0, failed = null;
  return list.reduce(function (p, k) {
    return p.then(function () {
      if (failed) return;
      return api('POST', 'api/v1/config/checks?index=' + k.index, checkBody(k))
        .then(function () { delete drafts[checkKey(k)]; done++; })
        .catch(function (e) { failed = (k.table || '').replace('/root/', '') + ': ' + e.message; });
    });
  }, Promise.resolve()).then(function () {
    if (failed) toast((done ? done + ' saved. ' : '') + failed + ' (your other changes are kept)', true);
    else toast(done === 1 ? 'Saved' : done + ' rows saved');
    loadConfig();
  });
}
export function renderChecks(c) {
  // forget drafts of rows that are gone (removed here or in the settings file)
  var keys = {}; (c.checks || []).forEach(function (k) { keys[checkKey(k)] = 1; });
  Object.keys(drafts).forEach(function (key) { if (!keys[key]) delete drafts[key]; });
  $('cfgChecks').innerHTML = c.checks.length ? c.checks.map(function (k) {
    var ro = !state.me.admin ? ' disabled' : '';
    var v = function (f) { return esc(shown(k, f)); };
    return '<tr data-idx="' + k.index + '" data-key="' + esc(checkKey(k)) + '"><td><b>' + esc(k.label || (k.table || '').replace(/^.*\//, '')) + '</b><div class="hint">' + esc(k.dataspace) + ' / ' + esc(k.dataset) + ' · ' + esc(k.table) + '</div></td>' +
      '<td><select data-f="instances"' + ro + '>' + envOptions(c.instances, shown(k, 'instances')) + '</select></td><td><input data-f="freshness" value="' + v('freshness') + '" placeholder="off"' + ro + '></td>' +
      '<td><input data-f="volumeDeviation" value="' + v('volumeDeviation') + '" placeholder="off"' + ro + '></td>' +
      '<td><input data-f="minRows" value="' + v('minRows') + '"' + ro + '></td><td><input data-f="maxRows" value="' + v('maxRows') + '"' + ro + '></td>' +
      '<td style="white-space:nowrap">' + (state.me.admin ? '<button class="small" data-savecheck="' + k.index + '" title="Save this row">' + ic('check', 'sm') + '</button> <button class="danger small" data-delcheck="' + k.index + '" title="Remove">' + ic('trash', 'sm') + '</button>' : '') + '</td></tr>';
  }).join('') : '<tr><td colspan="7" class="empty">No data chosen yet. Use "Choose data from EBX" below.</td></tr>';
  if (window.OBSF) OBSF.enhance($('cfgChecks'));
  checkBar();
  document.querySelectorAll('[data-savecheck]').forEach(function (b) {
    b.onclick = function () {
      var k = c.checks.filter(function (x) { return String(x.index) === b.dataset.savecheck; })[0];
      saveChecks([k]);   // the other rows keep what was typed in them
    };
  });
  document.querySelectorAll('[data-delcheck]').forEach(function (b) {
    b.onclick = function () {
      var k = c.checks.filter(function (x) { return String(x.index) === b.dataset.delcheck; })[0];
      api('DELETE', 'api/v1/config/checks/' + b.dataset.delcheck).then(function () { if (k) delete drafts[checkKey(k)]; toast('Removed'); loadConfig(); }).catch(function (e) { toast(e.message, true); });
    };
  });
}
// data-health picker: dataspace tree -> datasets -> tables (multi-select)
export function pickerInit() {
  var envs = state.cfg.instances.filter(function (i) { return i.enabled; });
  var sel = $('pkEnv'), cur = sel.value;
  sel.innerHTML = envs.map(envOpt).join('');
  if (cur) sel.value = cur;
  if (state.pick.env !== sel.value) { state.pick.env = sel.value; loadSpaces(null, $('pkSpaces'), 0); }
  renderBasket();
}
function catalog(path) { return api('GET', 'api/v1/admin/catalog/' + encodeURIComponent(state.pick.env) + '/' + path); }
function loadSpaces(parent, container, depth) {
  container.innerHTML = '<div class="empty">Loading...</div>';
  catalog('dataspaces' + (parent ? '?parent=' + encodeURIComponent(parent) : '')).then(function (list) {
    container.innerHTML = list.length ? '' : '<div class="empty">No dataspace</div>';
    list.forEach(function (n) {
      var row = document.createElement('div');
      row.className = 'node';
      row.style.paddingLeft = (10 + depth * 16) + 'px';
      row.innerHTML = '<span class="tw">' + (n.hasChildren ? ic('chev', 'sm') : '') + '</span>' + ic('db', 'sm') + '<span>' + esc(n.label) + '</span><small>' + esc(n.name) + '</small>';
      var kids = document.createElement('div');
      row.onclick = function (e) {
        document.querySelectorAll('#pkSpaces .node').forEach(function (x) { x.classList.remove('on'); });
        row.classList.add('on');
        state.pick.space = n.name;
        loadSets(n.name);
        if (n.hasChildren) {
          if (kids.childNodes.length) { kids.innerHTML = ''; row.querySelector('.tw').innerHTML = ic('chev', 'sm'); }
          else { row.querySelector('.tw').innerHTML = ic('chevd', 'sm'); loadSpaces(n.name, kids, depth + 1); }
        }
        e.stopPropagation();
      };
      container.appendChild(row);
      container.appendChild(kids);
    });
  }).catch(function (e) { container.innerHTML = '<div class="empty">' + esc(e.message) + '</div>'; });
}
function loadSets(space) {
  $('pkSets').innerHTML = '<div class="empty">Loading...</div>';
  $('pkTables').innerHTML = '<div class="empty">Pick a dataset</div>';
  catalog('datasets?dataspace=' + encodeURIComponent(space)).then(function (list) {
    $('pkSets').innerHTML = list.length ? list.map(function (n) { return '<div class="node" data-set="' + esc(n.name) + '">' + ic('layers', 'sm') + '<span>' + esc(n.label) + '</span><small>' + esc(n.name) + '</small></div>'; }).join('') : '<div class="empty">No dataset in this dataspace</div>';
    document.querySelectorAll('#pkSets [data-set]').forEach(function (el) {
      el.onclick = function () { document.querySelectorAll('#pkSets .node').forEach(function (x) { x.classList.remove('on'); }); el.classList.add('on'); state.pick.set = el.dataset.set; loadTables(space, el.dataset.set); };
    });
  }).catch(function (e) { $('pkSets').innerHTML = '<div class="empty">' + esc(e.message) + '</div>'; });
}
function key(space, set, table) { return space + '|' + set + '|' + table; }
function loadTables(space, set) {
  $('pkTables').innerHTML = '<div class="empty">Loading...</div>';
  catalog('tables?dataspace=' + encodeURIComponent(space) + '&dataset=' + encodeURIComponent(set)).then(function (list) {
    var existing = {};
    (state.cfg.checks || []).forEach(function (c) { existing[key(c.dataspace, c.dataset, c.table)] = true; });
    $('pkTables').innerHTML = list.length ? list.map(function (t) {
      var k = key(space, set, t.path), on = !!state.pick.chosen[k], already = existing[k];
      return '<label class="node" style="cursor:pointer"><input type="checkbox" data-k="' + esc(k) + '" data-label="' + esc(t.label || '') + '"' + (on || already ? ' checked' : '') + (already ? ' disabled' : '') + '>' + ic('table', 'sm') + '<span>' + esc(t.label) + (already ? ' <span class="chip OK">watched</span>' : '') + '</span><small>' + esc(t.path) + '</small></label>';
    }).join('') : '<div class="empty">No table found</div>';
    document.querySelectorAll('#pkTables input[data-k]').forEach(function (cb) {
      // the table's EBX label is kept with the check, so the screens and alerts show its name
      cb.onchange = function () { if (cb.checked) state.pick.chosen[cb.dataset.k] = cb.dataset.label || true; else delete state.pick.chosen[cb.dataset.k]; renderBasket(); };
    });
  }).catch(function (e) { $('pkTables').innerHTML = '<div class="empty">' + esc(e.message) + '</div>'; });
}
function renderBasket() {
  var ks = Object.keys(state.pick.chosen);
  $('pkBasket').innerHTML = ks.map(function (k) { var p = k.split('|'); return '<span class="chip">' + ic('table', 'sm') + esc(p[0] + ' / ' + p[2]) + '<button data-unpick="' + esc(k) + '" title="Remove">×</button></span>'; }).join('');
  $('pkMsg').textContent = ks.length ? ks.length + ' table(s) selected' : 'Select tables on the right; you can pick from several dataspaces before saving.';
  document.querySelectorAll('[data-unpick]').forEach(function (b) { b.onclick = function () { delete state.pick.chosen[b.dataset.unpick]; renderBasket(); var cb = document.querySelector('#pkTables input[data-k="' + b.dataset.unpick.replace(/"/g, '\\"') + '"]'); if (cb) cb.checked = false; }; });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('cfgChecks').addEventListener('input', noteCheckEdit);
  $('cfgChecks').addEventListener('change', noteCheckEdit);
  $('chkSaveAll').onclick = function () { var l = dirtyChecks(); if (l.length) saveChecks(l); };
  $('chkUndo').onclick = function () { drafts = {}; renderChecks(state.cfg); };
  window.addEventListener('beforeunload', function (e) { if (dirtyChecks().length) { e.preventDefault(); e.returnValue = ''; } });
  $('pkEnv').onchange = function () { state.pick = { env: $('pkEnv').value, space: null, set: null, chosen: state.pick.chosen }; $('pkSets').innerHTML = '<div class="empty">Pick a dataspace</div>'; $('pkTables').innerHTML = '<div class="empty">Pick a dataset</div>'; loadSpaces(null, $('pkSpaces'), 0); };
  $('pkAll').onclick = function () { document.querySelectorAll('#pkTables input[data-k]:not(:disabled)').forEach(function (cb) { cb.checked = true; state.pick.chosen[cb.dataset.k] = cb.dataset.label || true; }); renderBasket(); };
  $('pkClear').onclick = function () { state.pick.chosen = {}; renderBasket(); document.querySelectorAll('#pkTables input[data-k]:not(:disabled)').forEach(function (cb) { cb.checked = false; }); };
  $('pkSave').onclick = function () {
    var ks = Object.keys(state.pick.chosen);
    if (!ks.length) { toast('Select at least one table', true); return; }
    var scope = $('pkScope').value === 'this' ? state.pick.env : '*';
    var items = ks.map(function (k) { var p = k.split('|'); return { dataspace: p[0], dataset: p[1], table: p[2], instances: scope, freshness: val('pkFresh') || null, volumeDeviation: val('pkDev') ? Number(val('pkDev')) : null,
      label: typeof state.pick.chosen[k] === 'string' ? state.pick.chosen[k] : null }; });
    api('POST', 'api/v1/config/checks/bulk', { items: items, mode: 'append' }).then(function (r) { toast(r.added + ' data set(s) added; checked from the next data cycle'); state.pick.chosen = {}; renderBasket(); loadConfig(); })
      .catch(function (e) { toast(e.message, true); });
  };
}
