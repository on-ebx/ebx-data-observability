/* Configuration > Data health, in two sections like Alerts and Notifications: choose tables from EBX (the
 * dataspace / dataset / table picker), then the watched tables as cards whose environments and limits are edited in a
 * small dialog. */
import { $, api, envOpt, esc, ic, state, toast } from './core.js';
import { envOptions, loadConfig, val } from './config.js';
import { accDone, accInit, accOpen, accRefresh, accSummary, formDialog, nBadge } from './uikit.js';

// ------------------------------------------------------------------ watched data: a card per table, edited in a dialog
function tableName(k) { return k.label || (k.table || '').replace(/^.*\//, ''); }

function envNames(c, list) {
  if (!list || list.trim() === '*') return '<span class="ntag">' + ic('globe', 'sm') + '<span>All environments</span></span>';
  return list.split(',').map(function (id) {
    var i = (c.instances || []).filter(function (x) { return x.id === id.trim(); })[0];
    return '<span class="ntag" translate="no">' + ic('server', 'sm') + esc(i ? i.label || i.id : id.trim()) + '</span>';
  }).join('');
}

/** The limits of a check as small tags; each says what it is in its tooltip. */
function limitTags(k) {
  var t = [];
  if (k.freshness) t.push('<span class="ntag" title="No change for longer than">' + ic('clock', 'sm') + '<span translate="no">' + esc(k.freshness) + '</span></span>');
  if (k.volumeDeviation !== null && k.volumeDeviation !== undefined) {
    t.push('<span class="ntag" title="Change vs 24 h average">' + ic('chart', 'sm') + '<span translate="no">± ' + Math.round(Number(k.volumeDeviation) * 100) + ' %</span></span>');
  }
  if (k.minRows !== null && k.minRows !== undefined) t.push('<span class="ntag" title="Min records">' + ic('chevd', 'sm') + '<span translate="no">≥ ' + esc(k.minRows) + '</span></span>');
  if (k.maxRows !== null && k.maxRows !== undefined) t.push('<span class="ntag" title="Max records">' + ic('chev', 'sm') + '<span translate="no">≤ ' + esc(k.maxRows) + '</span></span>');
  return t.length ? t.join('') : '<span class="muted">No limit yet: open it to set one.</span>';
}

export function renderChecks(c) {
  var admin = !!state.me.admin, checks = c.checks || [];
  $('cfgChecks').innerHTML = checks.map(function (k) {
    return '<div class="ncard' + (admin ? ' click' : '') + '"' + (admin ? ' role="button" tabindex="0" data-check="' + k.index + '"' : '') + '>' +
      '<div class="nhead">' + nBadge('table', 'teal') + '<div class="nwho"><b translate="no">' + esc(tableName(k)) + '</b>' +
      '<span class="muted" translate="no">' + esc(k.dataspace + ' / ' + k.dataset) + '</span></div></div>' +
      '<div class="ntags">' + envNames(c, k.instances) + '</div><div class="ntags">' + limitTags(k) + '</div></div>';
  }).join('') + (admin ? '<button type="button" class="naddtile" id="dhAdd">' + ic('plus') + '<span>Choose data from EBX</span></button>'
    : checks.length ? '' : '<p class="muted">No data chosen yet.</p>');
  summarizeData(c);
}

/** The summaries of the two sections, and which one opens first (choose data when nothing is watched yet). */
function summarizeData(c) {
  var n = (c.checks || []).length, picked = Object.keys((state.pick && state.pick.chosen) || {}).length;
  accSummary('dhSum-watch', n ? '<span>' + (n === 1 ? '1 table watched' : n + ' tables watched') + '</span>' : '<span>Nothing watched yet</span>');
  accSummary('dhSum-choose', picked ? '<span>' + picked + ' table(s) selected</span>' : '<span>Pick tables from a dataspace</span>');
  accDone($('dhAcc'), 'watch', n > 0);
  accDone($('dhAcc'), 'choose', n > 0);
  accRefresh(dataSections());
  var open = $('dhAcc').querySelector('.nacc[open]');
  if (!open) accOpenQuiet(n || !state.me.admin ? 'watch' : 'choose');
}

function accOpenQuiet(key) {
  var d = $('dhAcc').querySelector('.nacc[data-sec="' + key + '"]');
  if (d) d.open = true;
}

/** The sections this person sees: choosing data is for administrators. */
function dataSections() {
  var admin = !!state.me.admin;
  return Array.prototype.filter.call(document.querySelectorAll('#dhAcc > .nacc'), function (d) { return admin || !d.classList.contains('admin-only'); });
}

function checkDialog(k) {
  var c = state.cfg;
  var dlg = formDialog({
    title: tableName(k), icon: 'table', color: 'teal', ok: 'Save',
    body: '<p class="hint" translate="no">' + esc(k.dataspace + ' / ' + k.dataset + ' · ' + k.table) + '</p>' +
      '<div class="field"><label>Check it on</label><select data-f="instances">' + envOptions(c.instances, k.instances || '*') + '</select></div>' +
      '<div class="row"><div class="field"><label>No change for longer than</label><input data-f="freshness" value="' + esc(k.freshness || '') + '"></div>' +
      '<div class="field"><label>Change vs 24 h average</label><input data-f="volumeDeviation" value="' + esc(k.volumeDeviation === null || k.volumeDeviation === undefined ? '' : k.volumeDeviation) + '"></div></div>' +
      '<div class="row"><div class="field"><label>Min records</label><input type="number" min="0" data-f="minRows" value="' + esc(k.minRows === null || k.minRows === undefined ? '' : k.minRows) + '"></div>' +
      '<div class="field"><label>Max records</label><input type="number" min="0" data-f="maxRows" value="' + esc(k.maxRows === null || k.maxRows === undefined ? '' : k.maxRows) + '"></div></div>',
    onOk: function () { saveCheck(k, dlg); return false; },
    onRemove: function () {
      api('DELETE', 'api/v1/config/checks/' + k.index).then(function () { toast('Removed'); loadConfig(); }).catch(function (e) { toast(e.message, true); });
    }
  });
}

/** Saves one check from its dialog; the dialog closes when the server took it, and says what to fix when not. */
function saveCheck(k, dlg) {
  var g = function (f) { var el = dlg.querySelector('[data-f="' + f + '"]'); return el ? String(el.value).trim() : ''; };
  var body = { dataspace: k.dataspace, dataset: k.dataset, table: k.table, instances: g('instances') || '*', freshness: g('freshness') || null,
    volumeDeviation: g('volumeDeviation') !== '' ? Number(g('volumeDeviation')) : null, minRows: g('minRows') !== '' ? Number(g('minRows')) : null,
    maxRows: g('maxRows') !== '' ? Number(g('maxRows')) : null, dateField: k.dateField, label: k.label || null };
  api('POST', 'api/v1/config/checks?index=' + k.index, body).then(function () { toast('Saved'); dlg.close(); loadConfig(); })
    .catch(function (e) { toast(e.message, true); });
}

function openedCheck(e) {
  if (e.type === 'keydown' && e.key !== 'Enter' && e.key !== ' ') return;
  var t = e.target.closest('[data-check], #dhAdd');
  if (!t || !state.me.admin) return;
  if (e.type === 'keydown') e.preventDefault();
  if (t.id === 'dhAdd') { accOpen($('dhAcc'), $('dhAcc').querySelector('.nacc[data-sec="choose"]')); return; }
  var k = (state.cfg.checks || []).filter(function (x) { return String(x.index) === t.dataset.check; })[0];
  if (k) checkDialog(k);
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
  $('pkBasket').innerHTML = ks.map(function (k) {
    var p = k.split('|'), name = typeof state.pick.chosen[k] === 'string' ? state.pick.chosen[k] : p[2].replace(/^.*\//, '');
    return '<span class="ntag">' + ic('table', 'sm') + '<span translate="no">' + esc(name) + '</span><button type="button" class="link" data-unpick="' + esc(k) + '" title="Remove" aria-label="Remove">×</button></span>';
  }).join('');
  if (state.cfg) summarizeData(state.cfg);
  $('pkMsg').textContent = ks.length ? ks.length + ' table(s) selected' : 'Select tables on the right; you can pick from several dataspaces before saving.';
  document.querySelectorAll('[data-unpick]').forEach(function (b) { b.onclick = function () { delete state.pick.chosen[b.dataset.unpick]; renderBasket(); var cb = document.querySelector('#pkTables input[data-k="' + b.dataset.unpick.replace(/"/g, '\\"') + '"]'); if (cb) cb.checked = false; }; });
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('cfgChecks').addEventListener('click', openedCheck);
  $('cfgChecks').addEventListener('keydown', openedCheck);
  accInit($('dhAcc'), $('dhExpand'), dataSections);
  $('pkEnv').onchange = function () { state.pick = { env: $('pkEnv').value, space: null, set: null, chosen: state.pick.chosen }; $('pkSets').innerHTML = '<div class="empty">Pick a dataspace</div>'; $('pkTables').innerHTML = '<div class="empty">Pick a dataset</div>'; loadSpaces(null, $('pkSpaces'), 0); };
  $('pkAll').onclick = function () { document.querySelectorAll('#pkTables input[data-k]:not(:disabled)').forEach(function (cb) { cb.checked = true; state.pick.chosen[cb.dataset.k] = cb.dataset.label || true; }); renderBasket(); };
  $('pkClear').onclick = function () { state.pick.chosen = {}; renderBasket(); document.querySelectorAll('#pkTables input[data-k]:not(:disabled)').forEach(function (cb) { cb.checked = false; }); };
  $('pkSave').onclick = function () {
    var ks = Object.keys(state.pick.chosen);
    if (!ks.length) { toast('Select at least one table', true); return; }
    var scope = $('pkScope').value === 'this' ? state.pick.env : '*';
    var items = ks.map(function (k) { var p = k.split('|'); return { dataspace: p[0], dataset: p[1], table: p[2], instances: scope, freshness: val('pkFresh') || null, volumeDeviation: val('pkDev') ? Number(val('pkDev')) : null,
      label: typeof state.pick.chosen[k] === 'string' ? state.pick.chosen[k] : null }; });
    api('POST', 'api/v1/config/checks/bulk', { items: items, mode: 'append' }).then(function (r) {
      toast(r.added + ' data set(s) added; checked from the next data cycle');
      state.pick.chosen = {}; renderBasket(); loadConfig();
      accOpen($('dhAcc'), $('dhAcc').querySelector('.nacc[data-sec="watch"]'));
    })
      .catch(function (e) { toast(e.message, true); });
  };
}
