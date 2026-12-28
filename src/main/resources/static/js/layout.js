/* Overview layout (preset, sections, order, card sizes, drag and resize) and the frame refresh (patch, swap, morph). */
import { $, api, esc, ic, state, store, toast } from './core.js';
import { zoom } from './shell.js';
import { renderKpis } from './fleet.js';
import { renderEnvs, renderGlance } from './glance.js';
import { renderDetail } from './detail.js';
import { redrawCharts } from './charts.js';

// ------------------------------------------------------------------ Overview layout: preset, sections, order and card sizes
// Saved for the signed-in user on the server (follows them to any browser), with a copy in this browser.
var LAYOUTS = {
  standard: 'Standard',
  compact: 'Compact',
  environments: 'Environments first',
  charts: 'Charts first',
  wall: 'Wall screen'
};
var SECTIONS = [['kpis', 'Tiles'], ['glance', 'Charts'], ['envs', 'Environments']];
// containers whose items can be resized (corner handle); charts: the live trend charts of an environment's detail
var RESIZABLE = { kpis: 1, glance: 1, envs: 1, charts: 1 };
// off: tiles, charts and frames the user took off the screen, by container (its data-sort): { glance: ['g-memory'] };
// offTitle: their names for the "Hidden" line, so it can name what is not drawn
// a first visit (or Reset) starts simple: the environments only; Tiles and Charts are ticked in Layout when wanted
function defaultLayout() { return { v: 1, preset: 'standard', hide: { kpis: true, glance: true }, order: {}, size: {}, off: {}, offTitle: {} }; }
var L = defaultLayout();
var layoutSaveTimer = null, layoutFromServer = false;
function saveLayout() {
  store('obs.layout', JSON.stringify(L));
  clearTimeout(layoutSaveTimer);
  layoutSaveTimer = setTimeout(function () {
    api('PUT', 'api/v1/me/layout', L).then(function () { $('layoutSaved').textContent = 'Saved to your account'; })
      .catch(function () { $('layoutSaved').textContent = 'Saved in this browser'; });
  }, 600);
}
export function loadLayoutFromServer() {
  return api('GET', 'api/v1/me/layout').then(function (saved) {
    if (saved && saved.v === 1) { L = Object.assign(defaultLayout(), saved); store('obs.layout', JSON.stringify(L)); layoutFromServer = true; }
    $('layoutSaved').textContent = layoutFromServer ? 'Saved to your account' : '';
  }).catch(function () { });
}
export function applyPreset() {
  var v = $('view-overview');
  v.dataset.layout = LAYOUTS[L.preset] ? L.preset : 'standard';
  SECTIONS.forEach(function (sec) { $(sec[0]).classList.toggle('sec-hidden', !!L.hide[sec[0]]); });
  $('layoutSel').value = v.dataset.layout;
  document.querySelectorAll('#layoutShow input').forEach(function (c) { c.checked = !L.hide[c.value]; });
}
function orderKey(c) { return c.dataset.sort; }
function keyed(c) { return Array.prototype.filter.call(c.children, function (el) { return el.dataset && el.dataset.key; }); }
/**
 * Puts the items of a container in the user's saved order. defaults: the keys in their default order (as drawn); an
 * item missing from the saved order (new, or shown again after being hidden) goes back after its default neighbour,
 * and with no saved order the default order is used, so a restored item is never left at the end.
 */
export function applyOrder(c, defaults) {
  if (!c || !c.dataset.sort) return;
  var items = {};
  keyed(c).forEach(function (el) { items[el.dataset.key] = el; });
  var ordered = orderedKeys(c.dataset.sort, defaults || keyed(c).map(function (el) { return el.dataset.key; }));
  ordered.forEach(function (k, i) {
    var at = keyed(c)[i];
    if (at !== items[k]) c.insertBefore(items[k], at || null);
  });
  if (RESIZABLE[c.dataset.sort]) decorate(c);
}
/** keys (in their default order) put in the user's saved order for the container sort; a key not in the saved order goes after its default neighbour. */
export function orderedKeys(sort, keys) {
  var saved = L.order[sort] || [];
  var rank = {}, present = {};
  keys.forEach(function (k) { present[k] = true; });
  saved.forEach(function (k, i) { rank[k] = i; });
  var ordered = saved.filter(function (k) { return present[k]; });
  keys.forEach(function (k, i) {
    if (k in rank) return;
    var prev = i > 0 ? ordered.indexOf(keys[i - 1]) : -1;
    ordered.splice(prev + 1, 0, k);
  });
  return ordered;
}
/** Resize handles and saved sizes on the items of a container drawn again (an environment's live trend charts). */
export function fitItems(c) { if (c && c.dataset && RESIZABLE[c.dataset.sort]) decorate(c); }
function saveOrder(c) { L.order[orderKey(c)] = keyed(c).map(function (el) { return el.dataset.key; }); saveLayout(); }
// ---- frame refresh: the periodic refresh replaces only the frames (cards, tiles, sections) whose content changed,
// and never one the user is working in, so a date picker, an open list or a half-typed value is not reset.
// Unchanged frames are not touched at all: no DOM work, no layout, charts and scroll positions stay as they are.
var pressed = false;
function busy(el) {
  var a = document.activeElement;
  if (a && el.contains(a) && (/^(INPUT|SELECT|TEXTAREA)$/.test(a.tagName) || a.isContentEditable)) return true;
  var sel = window.getSelection && window.getSelection();
  if (sel && !sel.isCollapsed && sel.anchorNode && el.contains(sel.anchorNode)) return true;
  return pressed && el.matches(':hover');
}
function scrolls(el) {
  return Array.prototype.map.call(el.querySelectorAll('.scrollx, .scroll'), function (x) { return [x.scrollLeft, x.scrollTop]; });
}
function restoreScrolls(el, pos) {
  Array.prototype.forEach.call(el.querySelectorAll('.scrollx, .scroll'), function (x, i) { if (pos[i]) { x.scrollLeft = pos[i][0]; x.scrollTop = pos[i][1]; } });
}
function morph(a, b) {
  if (a.nodeType === 3 || a.nodeType === 8) { if (a.data !== b.data) a.data = b.data; return; }
  var i, n;
  for (i = a.attributes.length - 1; i >= 0; i--) { n = a.attributes[i].name; if (!b.hasAttribute(n)) a.removeAttribute(n); }
  for (i = 0; i < b.attributes.length; i++) { n = b.attributes[i]; if (a.getAttribute(n.name) !== n.value) a.setAttribute(n.name, n.value); }
  morphChildren(a, b);
}
function same(x, y) {
  return x.nodeType === y.nodeType && (x.nodeType !== 1 || (x.nodeName === y.nodeName && (x.id || '') === (y.id || '') &&
    ((x.dataset && x.dataset.key) || '') === ((y.dataset && y.dataset.key) || '')));
}
function morphChildren(a, b) {
  var live = Array.prototype.filter.call(a.childNodes, function (x) { return !(x.classList && x.classList.contains('rsz')); });
  var want = Array.prototype.slice.call(b.childNodes);
  var keep = a.querySelector(':scope > .rsz');
  want.forEach(function (w, i) {
    var l = live[i];
    if (l && same(l, w)) morph(l, w);
    else if (l) a.replaceChild(w, l);
    else a.insertBefore(w, keep);
  });
  for (var i = want.length; i < live.length; i++) live[i].remove();
}
function parse(html) { var t = document.createElement('template'); t.innerHTML = html; return t.content; }
export function swap(el, html) {
  if (!el || el._src === html || busy(el)) return false;
  if (el._src === undefined) el.innerHTML = html; else morphChildren(el, parse(html));
  el._src = html;
  return true;
}
/** Is this tile, chart or frame hidden by the user? sort: its container's data-sort; key: its data-key. */
export function isOff(sort, key) { return !!(L.off && L.off[sort] && L.off[sort].indexOf(key) >= 0); }
/** The "Hidden: ... · Show all" line of a container, or '' when nothing in it is hidden. */
export function offBarHtml(sort) {
  var list = (L.off && L.off[sort]) || [];
  if (!list.length) return '';
  return ic('eyeoff', 'sm') + '<span>Hidden:</span> ' + list.map(function (k) {
    return '<button type="button" class="link small" data-show="' + esc(sort + '|' + k) + '" title="Show it again">' + esc((L.offTitle && L.offTitle[sort + ':' + k]) || k) + '</button>';
  }).join('') + '<span class="muted">·</span><button type="button" class="link small" data-showall="' + esc(sort) + '">' + ic('eye', 'sm') + 'Show all</button>';
}
// the line sits just before the container (outside it, so the refresh of the container leaves it alone)
function offBar(c) {
  if (!c || !c.dataset || !c.dataset.sort || !c.parentNode) return;
  var bar = c.previousElementSibling, html = offBarHtml(c.dataset.sort);
  if (bar && !bar.classList.contains('offbar')) bar = null;
  if (!html) { if (bar) bar.remove(); return; }
  if (!bar) { bar = document.createElement('div'); bar.className = 'offbar'; c.parentNode.insertBefore(bar, c); }
  if (bar._src !== html) { bar.innerHTML = html; bar._src = html; }
}
function setOff(sort, key, title, off) {
  L.off = L.off || {}; L.offTitle = L.offTitle || {};
  var list = L.off[sort] || [];
  if (off) { if (list.indexOf(key) < 0) list.push(key); L.offTitle[sort + ':' + key] = title || key; }
  else { list = list.filter(function (k) { return k !== key; }); delete L.offTitle[sort + ':' + key]; }
  if (list.length) L.off[sort] = list; else delete L.off[sort];
  saveLayout();
  redrawAll();
}
function showAll(sort) {
  (L.off[sort] || []).forEach(function (k) { delete L.offTitle[sort + ':' + k]; });
  delete L.off[sort];
  saveLayout();
  redrawAll();
}
// everything drawn from the layout, again
function redrawAll() {
  if (!state.fleet) return;
  renderKpis(state.fleet); renderGlance(state.fleet); renderEnvs(state.fleet.instances || []);
  if (state.selected) renderDetail(state.selected, false);
  setTimeout(function () { refitSizes(); redrawCharts(); }, 0);
}
export function patch(c, html, wire) {
  if (!c) return false;
  var content = parse(html);
  // what the user hid is not drawn at all (a hidden chart asks the server for nothing)
  var hidden = 0;
  if (c.dataset && c.dataset.sort && L.off && L.off[c.dataset.sort]) {
    Array.prototype.slice.call(content.children).forEach(function (n) {
      if (n.dataset && n.dataset.key && isOff(c.dataset.sort, n.dataset.key)) { n.remove(); hidden++; }
    });
  }
  offBar(c);
  if (hidden && !content.children.length) {
    keyed(c).forEach(function (el) { el.remove(); });
    c._src = undefined;
    return true;
  }
  var fresh = Array.prototype.filter.call(content.children, function (n) { return n.dataset && n.dataset.key; });
  if (!fresh.length || fresh.length !== content.children.length) {
    // not keyed (an empty-state message): one frame
    if (c._src === html || busy(c)) return false;
    c.innerHTML = html; c._src = html;
    return true;
  }
  if (c._src !== undefined) { c.innerHTML = ''; c._src = undefined; }   // was a message
  var old = {}, seen = {}, changed = false;
  keyed(c).forEach(function (el) { old[el.dataset.key] = el; });
  Array.prototype.forEach.call(c.children, function (el) { if (!(el.dataset && el.dataset.key) && !el.classList.contains('dragph')) { el.remove(); } });
  fresh.forEach(function (n) {
    var k = n.dataset.key, o = old[k], src = n.outerHTML;
    seen[k] = true;
    if (o && (o._src === src || busy(o))) return;
    if (o && o.nodeName === n.nodeName) {
      // the same frame with new figures: updated in place (its handlers, focus and scroll stay)
      var size = o.style.cssText, sized = o.classList.contains('sized');
      morph(o, n);
      o.style.cssText = size;
      o.classList.toggle('sized', sized);
      o._src = src;
      changed = true;
      return;
    }
    n._src = src;
    if (o) {
      var pos = scrolls(o);
      c.replaceChild(n, o);
      if (pos.length) restoreScrolls(n, pos);
    } else {
      c.appendChild(n);
    }
    if (wire) wire(n);
    changed = true;
  });
  keyed(c).forEach(function (el) { if (!seen[el.dataset.key]) { el.remove(); changed = true; } });
  if (changed) applyOrder(c, fresh.map(function (n) { return n.dataset.key; }));
  return changed;
}
export function moving() { return !!drag || !!rsz; }

// ------------------------------------------------------------------ masonry: tiles of a grid packed without gaps
// The tiles are placed by this code, in their order, each where the columns it needs are free highest up (a skyline).
// No empty space is left between them: a tile is widened over the few columns beside it that no other tile could use,
// and a tile with free space under it (a taller neighbour) is stretched down to the next tile. Heights are followed
// with observers, and a pass writes styles only when a place changes, so refreshes cost next to nothing.
var MASONRY_ROW = 4;
var masonryGrids = [];
/** The tile's width in columns at this screen width (the span-N class, following the stylesheet's breakpoints). */
function baseSpan(el, cols) {
  var m = /\bspan-(\d+)\b/.exec(el.className), n = m ? Number(m[1]) : cols;
  if (window.matchMedia('(max-width: 760px)').matches) n = cols;
  else if ((n === 4 || n === 8) && window.matchMedia('(max-width: 1150px)').matches) n = n === 4 ? 6 : 12;
  return Math.min(n, cols);
}
/** The height the tile's content needs (not the stretched height). */
function naturalHeight(el) {
  if (el.classList.contains('dragph')) return el.offsetHeight;
  var r = el.getBoundingClientRect(), scale = el.offsetHeight ? r.height / el.offsetHeight : 1, last = el.lastElementChild;
  while (last && /absolute|fixed/.test(getComputedStyle(last).position)) last = last.previousElementSibling;
  if (!last || !scale) return el.offsetHeight;
  var cs = getComputedStyle(el);
  return (last.getBoundingClientRect().bottom - r.top) / scale + (parseFloat(getComputedStyle(last).marginBottom) || 0) +
    (parseFloat(cs.paddingBottom) || 0) + (parseFloat(cs.borderBottomWidth) || 0);
}
/** Where each tile goes: [column, span, row, rows] per tile, in grid units. Exported for the tests of the layout. */
export function packTiles(tiles, cols) {
  var top = [], owner = [], out = [], i, c;
  for (c = 0; c < cols; c++) { top.push(0); owner.push(null); }
  tiles.forEach(function (t, n) {
    var s = Math.min(t.span, cols), best = 0, y = Infinity;
    for (c = 0; c + s <= cols; c++) {
      var h = Math.max.apply(null, top.slice(c, c + s));
      if (h < y) { y = h; best = c; }
    }
    // the smallest tile still to come: columns beside this one fewer than that would stay empty, so this one takes them
    var rest = tiles.slice(n + 1).map(function (x) { return Math.min(x.span, cols); });
    var smallest = rest.length ? Math.min.apply(null, rest) : Infinity;
    var left = 0, right = 0;
    for (c = best - 1; c >= 0 && top[c] <= y; c--) left++;
    for (c = best + s; c < cols && top[c] <= y; c++) right++;
    if (left > 0 && left < smallest) { best -= left; s += left; }
    if (right > 0 && right < smallest) s += right;
    // a tile above with free space down to this one is stretched to meet it
    for (c = best; c < best + s; c++) {
      var o = owner[c];
      if (o && top[c] < y) {
        var free = true;
        for (i = o.c; i < o.c + o.s; i++) if (owner[i] !== o) free = false;
        if (free) { o.rows = y - o.y; for (i = o.c; i < o.c + o.s; i++) top[i] = y; }
      }
    }
    var rec = { c: best, s: s, y: y, rows: t.rows };
    for (c = best; c < best + s; c++) { top[c] = y + t.rows; owner[c] = rec; }
    out.push(rec);
  });
  // the last tiles of each column end level with the lowest one
  var bottom = Math.max.apply(null, top);
  owner.forEach(function (o) {
    if (!o) return;
    for (i = o.c; i < o.c + o.s; i++) if (owner[i] !== o) return;
    o.rows = bottom - o.y;
  });
  return out.map(function (o) { return [o.c, o.s, o.y, o.rows]; });
}
function pack(grid) {
  grid._masonry.queued = false;
  // a hidden grid (the other tab of an environment) keeps the places it had: packed again when shown
  if (!grid.isConnected || !grid.offsetWidth) return;
  var gap = grid._masonry.gap, cols = columns(grid);
  var tiles = Array.prototype.filter.call(grid.children, function (el) {
    return el.nodeType === 1 && !el.classList.contains('dragging') && getComputedStyle(el).display !== 'none';
  });
  var spec = tiles.map(function (el) {
    return { span: baseSpan(el, cols), rows: Math.max(1, Math.ceil((naturalHeight(el) + gap) / MASONRY_ROW)) };
  });
  packTiles(spec, cols).forEach(function (p, i) {
    var el = tiles[i], col = (p[0] + 1) + ' / span ' + p[1], row = (p[2] + 1) + ' / span ' + p[3];
    var min = el.classList.contains('dragph') ? '' : (p[3] * MASONRY_ROW - gap) + 'px';
    if (el.style.gridColumn !== col) el.style.gridColumn = col;
    if (el.style.gridRow !== row) el.style.gridRow = row;
    if (el.style.minHeight !== min) el.style.minHeight = min;
  });
}
function schedulePack(grid) {
  if (!grid._masonry || grid._masonry.queued) return;
  grid._masonry.queued = true;
  requestAnimationFrame(function () { if (grid._masonry) pack(grid); });
}
/** Packs the tiles of a grid (the environment details); safe to call again on the same grid. */
export function masonry(grid) {
  if (!grid || grid._masonry || !window.ResizeObserver || !window.MutationObserver) return;
  // grids that left the page (another environment opened): stop following their tiles
  masonryGrids = masonryGrids.filter(function (g) {
    if (g.isConnected) return true;
    g._masonry.ro.disconnect(); g._masonry.mo.disconnect(); window.removeEventListener('resize', g._masonry.onResize); g._masonry = null;
    return false;
  });
  var gap = parseFloat(getComputedStyle(grid).columnGap) || 14;
  var ro = new ResizeObserver(function () { schedulePack(grid); });
  var watch = function (el) { if (el.nodeType === 1) { ro.observe(el); Array.prototype.forEach.call(el.children, function (x) { ro.observe(x); }); } };
  var mo = new MutationObserver(function (list) {
    list.forEach(function (m) {
      if (m.target === grid) {
        m.addedNodes.forEach(watch);
        m.removedNodes.forEach(function (el) { if (el.nodeType === 1) ro.unobserve(el); });
      } else if (m.target.parentElement === grid) {
        m.addedNodes.forEach(function (el) { if (el.nodeType === 1) ro.observe(el); });
      }
    });
    schedulePack(grid);
  });
  Array.prototype.forEach.call(grid.children, watch);
  mo.observe(grid, { childList: true, subtree: true });
  var onResize = function () { schedulePack(grid); };
  window.addEventListener('resize', onResize);
  grid._masonry = { ro: ro, mo: mo, gap: gap, onResize: onResize, queued: false };
  grid.classList.add('masonry');
  masonryGrids.push(grid);
  schedulePack(grid);
}
/** Places set again (after a drag, whose end clears a tile's inline style). */
function masonryRefit(grid) {
  if (grid && grid._masonry) schedulePack(grid);
}
// card sizes: width in grid columns (1-3, never more than the row has), height in px (empty = natural)
function sizeKey(c, el) { return c.dataset.sort + ':' + el.dataset.key; }
function columns(c) {
  var t = getComputedStyle(c).gridTemplateColumns || '';
  return Math.max(1, t.split(' ').filter(function (x) { return x && parseFloat(x) > 0; }).length);
}
function applySizes(c) {
  var cols = columns(c);
  keyed(c).forEach(function (el) {
    var sz = L.size[sizeKey(c, el)] || {};
    var w = Math.min(sz.w || 1, cols);
    el.style.gridColumn = w > 1 ? 'span ' + w : '';
    el.style.minHeight = sz.h && cols > 1 ? sz.h + 'px' : '';   // one column (phone): natural height
    el.classList.toggle('sized', !!(sz.w > 1 || sz.h));
  });
}
function decorate(c) {
  keyed(c).forEach(function (el) {
    if (!el.querySelector(':scope > .rsz')) {
      var h = document.createElement('span');
      h.className = 'rsz';
      h.title = 'Drag to resize · double-click for the default size';
      h.setAttribute('aria-hidden', 'true');
      el.appendChild(h);
    }
  });
  applySizes(c);
}
var rsz = null;
var justResized = false;
function endResize() {
  if (!rsz) return;
  var d = rsz; rsz = null;
  justResized = true;
  setTimeout(function () { justResized = false; }, 0);
  d.el.classList.remove('resizing');
  document.body.classList.remove('is-resizing');
  var k = sizeKey(d.c, d.el), sz = L.size[k];
  if (sz && sz.w <= 1 && !sz.h) delete L.size[k];
  saveLayout();
  redrawCharts();
}
function refitSizes() {
  ['kpis', 'glance', 'envs'].forEach(function (id) { if ($(id)) applySizes($(id)); });
  document.querySelectorAll('[data-sort="charts"]').forEach(function (c) { applySizes(c); });
}
export var drag = null;
function endDrag(cancel) {
  if (!drag) return;
  var d = drag;
  drag = null;
  if (!cancel) d.c.insertBefore(d.el, d.ph);
  d.ph.remove();
  d.el.classList.remove('dragging');
  d.el.removeAttribute('style');
  document.body.classList.remove('is-dragging');
  if (!cancel) { saveOrder(d.c); d.el.classList.add('dropped'); setTimeout(function () { d.el.classList.remove('dropped'); }, 400); }
  masonryRefit(d.c);
  if (d.c.dataset.sort === 'charts' || d.c.dataset.sort.indexOf('detail') === 0) redrawCharts();
}
/** Wiring of the Hide buttons and of the "Hidden" lines (one handler for the whole page). */
function wireHiding() {
  function hide(el) {
    var item = el.closest('[data-key]'), c = item && item.parentElement;
    if (!c || !c.dataset.sort) return;
    setOff(c.dataset.sort, item.dataset.key, el.dataset.hideTitle, true);
    toast('Hidden. Show all brings it back.');
  }
  document.addEventListener('click', function (e) {
    var h = e.target.closest('[data-hide]');
    if (h) { e.preventDefault(); e.stopPropagation(); hide(h); return; }
    var s = e.target.closest('[data-show]');
    if (s) { var p = s.dataset.show.split('|'); setOff(p[0], p.slice(1).join('|'), null, false); return; }
    var a = e.target.closest('[data-showall]');
    if (a) showAll(a.dataset.showall);
  }, true);
  document.addEventListener('keydown', function (e) {
    var h = e.target.closest && e.target.closest('[data-hide]');
    if (h && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); hide(h); }
  });
}
export function resetLayout() {
  L = defaultLayout();
  try { localStorage.removeItem('obs.layout'); } catch (e) { }
  api('DELETE', 'api/v1/me/layout').catch(function () { });
  $('layoutSaved').textContent = '';
  applyPreset();
  toast('Back to the standard layout');
  if (state.fleet) { renderKpis(state.fleet); renderGlance(state.fleet); renderEnvs(state.fleet.instances || []); if (state.selected) renderDetail(state.selected, false); }
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  wireHiding();
  (function fromBrowser() {
    try {
      var saved = JSON.parse(store('obs.layout') || 'null');
      if (saved && saved.v === 1) { L = Object.assign(defaultLayout(), saved); }
    } catch (e) { }
  })();
  document.addEventListener('pointerdown', function () { pressed = true; }, true);
  document.addEventListener('pointerup', function () { pressed = false; }, true);
  document.addEventListener('pointercancel', function () { pressed = false; }, true);
  document.addEventListener('pointerdown', function (e) {
    var h = e.target.closest && e.target.closest('.rsz');
    if (!h || e.button > 0) return;
    var el = h.parentElement, c = el.parentElement;
    if (!c || !RESIZABLE[c.dataset.sort]) return;
    e.preventDefault(); e.stopPropagation();
    var r = el.getBoundingClientRect(), z = zoom || 1;
    var cols = columns(c), gap = parseFloat(getComputedStyle(c).columnGap) || 12;
    var colW = (c.getBoundingClientRect().width / z - gap * (cols - 1)) / cols;
    el.style.minHeight = '';
    var natural = el.getBoundingClientRect().height / z;
    rsz = { el: el, c: c, x: e.clientX, y: e.clientY, w0: r.width / z, h0: r.height / z, natural: natural, colW: colW, gap: gap, cols: cols, z: z };
    el.classList.add('resizing');
    document.body.classList.add('is-resizing');
  }, true);
  document.addEventListener('pointermove', function (e) {
    if (!rsz) return;
    var d = rsz, k = sizeKey(d.c, d.el);
    var w = Math.max(1, Math.min(Math.min(3, d.cols), Math.round((d.w0 + (e.clientX - d.x) / d.z + d.gap) / (d.colW + d.gap))));
    var h = Math.round((d.h0 + (e.clientY - d.y) / d.z) / 20) * 20;
    var sz = { w: w, h: h > d.natural + 10 ? h : 0 };
    L.size[k] = sz;
    applySizes(d.c);
  });
  // the click that ends a resize must not also open the card or tile
  document.addEventListener('click', function (e) { if (justResized) { e.preventDefault(); e.stopPropagation(); justResized = false; } }, true);
  document.addEventListener('pointerup', endResize);
  document.addEventListener('pointercancel', endResize);
  document.addEventListener('dblclick', function (e) {
    var h = e.target.closest && e.target.closest('.rsz');
    if (!h) return;
    var el = h.parentElement, c = el.parentElement;
    delete L.size[sizeKey(c, el)];
    applySizes(c); saveLayout(); redrawCharts();
  });
  document.addEventListener('pointerdown', function (e) {
    var g = e.target.closest('.grip');
    if (!g || e.button > 0) return;
    var el = g.closest('[data-key]'), c = el && el.parentElement;
    if (!c || !c.dataset.sort) return;
    e.preventDefault();
    var r = el.getBoundingClientRect(), z = zoom || 1;
    var ph = document.createElement('div');
    ph.className = 'dragph ' + el.className.replace(/\b(selected|dragging)\b/g, '');
    ph.style.height = (r.height / z) + 'px';
    c.insertBefore(ph, el);
    el.classList.add('dragging');
    el.style.width = (r.width / z) + 'px';
    el.style.height = (r.height / z) + 'px';
    el.style.left = (r.left / z) + 'px';
    el.style.top = (r.top / z) + 'px';
    document.body.classList.add('is-dragging');
    drag = { el: el, c: c, ph: ph, dx: e.clientX - r.left, dy: e.clientY - r.top, z: z };
  });
  document.addEventListener('pointermove', function (e) {
    if (!drag) return;
    var d = drag;
    d.el.style.left = ((e.clientX - d.dx) / d.z) + 'px';
    d.el.style.top = ((e.clientY - d.dy) / d.z) + 'px';
    if (e.clientY < 70) window.scrollBy(0, -14);
    else if (e.clientY > window.innerHeight - 70) window.scrollBy(0, 14);
    var over = document.elementFromPoint(e.clientX, e.clientY);
    var t = over && over.closest('[data-key]');
    while (t && t.parentElement !== d.c) t = t.parentElement && t.parentElement.closest('[data-key]');
    if (!t || t === d.el) return;
    var after = d.ph.compareDocumentPosition(t) & Node.DOCUMENT_POSITION_FOLLOWING;
    d.c.insertBefore(d.ph, after ? t.nextSibling : t);
  });
  document.addEventListener('pointerup', function () { endDrag(false); });
  document.addEventListener('pointercancel', function () { endDrag(true); });
  document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape' && drag) { endDrag(true); return; }
    var g = e.target.closest && e.target.closest('.grip');
    if (!g) return;
    var el = g.closest('[data-key]'), c = el && el.parentElement;
    if (!c || !c.dataset.sort) return;
    var back = e.key === 'ArrowLeft' || e.key === 'ArrowUp', fwd = e.key === 'ArrowRight' || e.key === 'ArrowDown';
    if (!back && !fwd) return;
    e.preventDefault();
    var sib = back ? el.previousElementSibling : el.nextElementSibling;
    while (sib && !sib.dataset.key) sib = back ? sib.previousElementSibling : sib.nextElementSibling;
    if (!sib) return;
    c.insertBefore(el, back ? sib : sib.nextSibling);
    saveOrder(c);
    el.querySelector('.grip').focus();
  });
  window.addEventListener('resize', function () { clearTimeout(redrawCharts.h); redrawCharts.h = setTimeout(function () { refitSizes(); redrawCharts(); }, 150); });
  $('layoutSel').innerHTML = Object.keys(LAYOUTS).map(function (k) { return '<option value="' + k + '">' + LAYOUTS[k] + '</option>'; }).join('');
  $('layoutShow').innerHTML = SECTIONS.map(function (sec) { return '<label class="plain"><input type="checkbox" value="' + sec[0] + '" checked> ' + sec[1] + '</label>'; }).join('');
  $('layoutSel').onchange = function () {
    L.preset = $('layoutSel').value;
    // Charts first with the charts off would look empty: picking it shows them
    if (L.preset === 'charts') delete L.hide.glance;
    applyPreset(); saveLayout(); setTimeout(function () { refitSizes(); redrawCharts(); }, 0); };
  document.querySelectorAll('#layoutShow input').forEach(function (c) {
    c.onchange = function () { if (c.checked) delete L.hide[c.value]; else L.hide[c.value] = true; applyPreset(); saveLayout(); setTimeout(redrawCharts, 0); };
  });
  applyPreset();
}
