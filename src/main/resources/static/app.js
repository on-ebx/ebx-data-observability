/* EBX Observability / EBX Data Observability - live report and configuration (no build step, no external libraries) */
(function () {
  'use strict';

  var state = { cache: {}, fleet: null, me: { admin: false }, selected: null, tab: 'overview', range: 5, cfg: null, editingId: null, timer: null,
    pick: { env: null, space: null, set: null, chosen: {} } };
  var $ = function (id) { return document.getElementById(id); };
  var RANGES = [[5, '5 min'], [60, '1 h'], [120, '2 h'], [300, '5 h'], [720, '12 h'], [1440, '1 day'], [10080, '7 days'], [43200, '1 month']];

  // ------------------------------------------------------------------ helpers
  function esc(v) {
    if (v === null || v === undefined) return '';
    return String(v).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; });
  }
  // environment names: the label people chose (spaces and dots allowed); the id stays the internal key
  var NAMES = {};
  function learnNames(list) { (list || []).forEach(function (x) { if (x && x.id) NAMES[x.id] = x.label || x.id; }); }
  function nm(id) { return NAMES[id] || id; }
  function envOpt(i) { return '<option value="' + esc(i.id) + '" translate="no">' + esc(i.label || i.id) + '</option>'; }
  function ic(name, cls) { return '<svg class="i ' + (cls || '') + '"><use href="#i-' + name + '"/></svg>'; }
  function grip() { return '<span class="grip" role="button" tabindex="0" title="Drag to move (or focus and use the arrow keys)" aria-label="Move">' + ic('grip', 'sm') + '</span>'; }
  function chip(v, cls) { return '<span class="chip ' + esc(cls || v) + '">' + esc(v) + '</span>'; }
  function ago(ts) {
    if (!ts) return '-';
    var s = Math.round((Date.now() - new Date(ts).getTime()) / 1000);
    if (s < 60) return Math.max(s, 0) + ' s ago';
    if (s < 3600) return Math.round(s / 60) + ' min ago';
    if (s < 172800) return Math.round(s / 3600) + ' h ago';
    return Math.round(s / 86400) + ' days ago';
  }
  /** "300s", "5m", "6h", "1d" (as the settings file has it) -> seconds; null when unreadable */
  function durSeconds(t) {
    var m = String(t || '').trim().match(/^(\d+)\s*(ms|s|m|h|d)?$/i);
    if (!m) return null;
    var n = Number(m[1]), u = (m[2] || 's').toLowerCase();
    return u === 'ms' ? n / 1000 : u === 's' ? n : u === 'm' ? n * 60 : u === 'h' ? n * 3600 : n * 86400;
  }
  // data health runs every 1 min, 5 min, 30 min, 1 hr, 6 hr or 24 hr; a value set otherwise in the file is shown as it is,
  // marked, so saving the other settings does not change it
  var DATA_CHOICES = { 60: '1m', 300: '5m', 1800: '30m', 3600: '1h', 21600: '6h', 86400: '24h' };
  function setDataInterval(t) {
    var sel = $('iData'), sec = durSeconds(t) || 300;
    Array.prototype.slice.call(sel.querySelectorAll('option[data-other]')).forEach(function (o) { o.remove(); });
    if (DATA_CHOICES[sec]) { sel.value = DATA_CHOICES[sec]; return; }
    var o = document.createElement('option');
    o.value = t; o.dataset.other = '1'; o.textContent = dur(sec) + ' (set in the file; choose one of the others)';
    sel.appendChild(o); sel.value = t;
  }
  function dur(sec) {
    if (sec === null || sec === undefined) return '-';
    if (sec < 120) return sec + ' s';
    if (sec < 7200) return Math.round(sec / 60) + ' min';
    if (sec < 172800) return Math.round(sec / 3600) + ' h';
    return Math.round(sec / 86400) + ' d';
  }
  function time(ts) { return ts ? new Date(ts).toLocaleString() : '-'; }
  function pct(v) { return v === null || v === undefined ? '-' : Math.round(v) + ' %'; }
  function gb(mb) { return mb === null || mb === undefined ? '-' : (mb >= 1024 ? (mb / 1024).toFixed(1) + ' GB' : Math.round(mb) + ' MB'); }
  function num(v) { return v === null || v === undefined ? '-' : Number(v).toLocaleString(); }
  function level(p, w, c) { return p === null || p === undefined ? '' : p >= (c || 95) ? 'crit' : p >= (w || 85) ? 'warn' : ''; }
  function meter(p, w, c) { return '<span class="meter ' + level(p, w, c) + '"><i style="width:' + Math.min(100, Math.max(0, p || 0)) + '%"></i></span>'; }
  function toast(msg, err) {
    var t = $('toast');
    t.textContent = msg;
    t.className = 'toast' + (err ? ' err' : '');
    clearTimeout(toast.h);
    toast.h = setTimeout(function () { t.className = 'toast hidden'; }, err ? 7000 : 3500);
  }
  function api(method, url, body) {
    var opts = { method: method, headers: { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest' }, credentials: 'same-origin' };
    if (body !== undefined) { opts.headers['Content-Type'] = 'application/json'; opts.body = JSON.stringify(body); }
    return fetch(url, opts).then(function (r) {
      return r.text().then(function (t) {
        var data = null;
        try { data = t ? JSON.parse(t) : null; } catch (e) { data = { error: t }; }
        // single sign-on session ended: reload, which signs in again through the identity provider
        if (r.status === 401 && state.me && state.me.sso) { location.reload(); }
        if (!r.ok) throw new Error((data && data.error) || ('HTTP ' + r.status));
        return data;
      });
    });
  }
  function store(k, v) { try { if (v === undefined) return localStorage.getItem(k); localStorage.setItem(k, v); } catch (e) { return null; } return null; }
  var isFull = function () { return state.fleet && state.fleet.edition === 'full'; };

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
  var RESIZABLE = { kpis: 1, glance: 1, envs: 1 };
  function defaultLayout() { return { v: 1, preset: 'standard', hide: {}, order: {}, size: {} }; }
  var L = defaultLayout();
  (function fromBrowser() {
    try {
      var saved = JSON.parse(store('obs.layout') || 'null');
      if (saved && saved.v === 1) { L = Object.assign(defaultLayout(), saved); return; }
      // older releases kept only the order, one key per container
      Object.keys(localStorage).forEach(function (k) { if (k.indexOf('obs.order.') === 0) L.order[k.substring(10)] = JSON.parse(localStorage.getItem(k)); });
    } catch (e) { }
  })();
  var layoutSaveTimer = null, layoutFromServer = false;
  function saveLayout() {
    store('obs.layout', JSON.stringify(L));
    clearTimeout(layoutSaveTimer);
    layoutSaveTimer = setTimeout(function () {
      api('PUT', 'api/v1/me/layout', L).then(function () { $('layoutSaved').textContent = 'Saved to your account'; })
        .catch(function () { $('layoutSaved').textContent = 'Saved in this browser'; });
    }, 600);
  }
  function loadLayoutFromServer() {
    return api('GET', 'api/v1/me/layout').then(function (saved) {
      if (saved && saved.v === 1) { L = Object.assign(defaultLayout(), saved); store('obs.layout', JSON.stringify(L)); layoutFromServer = true; }
      $('layoutSaved').textContent = layoutFromServer ? 'Saved to your account' : '';
    }).catch(function () { });
  }
  function applyPreset() {
    var v = $('view-overview');
    v.dataset.layout = LAYOUTS[L.preset] ? L.preset : 'standard';
    SECTIONS.forEach(function (sec) { $(sec[0]).classList.toggle('sec-hidden', !!L.hide[sec[0]]); });
    $('layoutSel').value = v.dataset.layout;
    document.querySelectorAll('#layoutShow input').forEach(function (c) { c.checked = !L.hide[c.value]; });
  }
  function orderKey(c) { return c.dataset.sort; }
  function keyed(c) { return Array.prototype.filter.call(c.children, function (el) { return el.dataset && el.dataset.key; }); }
  function applyOrder(c) {
    if (!c || !c.dataset.sort) return;
    var saved = L.order[orderKey(c)];
    if (saved && saved.length) {
      var items = {};
      keyed(c).forEach(function (el) { items[el.dataset.key] = el; });
      var rank = {};
      saved.forEach(function (k, i) { rank[k] = i; });
      // unknown (new) items keep their default neighbours: place them after the item that precedes them by default
      var defaults = keyed(c).map(function (el) { return el.dataset.key; });
      var ordered = saved.filter(function (k) { return items[k]; });
      defaults.forEach(function (k, i) {
        if (k in rank) return;
        var prev = i > 0 ? ordered.indexOf(defaults[i - 1]) : -1;
        ordered.splice(prev + 1, 0, k);
      });
      ordered.forEach(function (k, i) {
        var at = keyed(c)[i];
        if (at !== items[k]) c.insertBefore(items[k], at || null);
      });
    }
    if (RESIZABLE[c.dataset.sort]) decorate(c);
  }
  function saveOrder(c) { L.order[orderKey(c)] = keyed(c).map(function (el) { return el.dataset.key; }); saveLayout(); }

  // ---- frame refresh: the periodic refresh replaces only the frames (cards, tiles, sections) whose content changed,
  // and never one the user is working in, so a date picker, an open list or a half-typed value is not reset.
  // Unchanged frames are not touched at all: no DOM work, no layout, charts and scroll positions stay as they are.
  var pressed = false;
  document.addEventListener('pointerdown', function () { pressed = true; }, true);
  document.addEventListener('pointerup', function () { pressed = false; }, true);
  document.addEventListener('pointercancel', function () { pressed = false; }, true);
  /** true while the user works in this frame: a field or list has the focus, text is selected in it, or the mouse is pressed on it */
  function busy(el) {
    var a = document.activeElement;
    if (a && el.contains(a) && (/^(INPUT|SELECT|TEXTAREA)$/.test(a.tagName) || a.isContentEditable)) return true;
    var sel = window.getSelection && window.getSelection();
    if (sel && !sel.isCollapsed && sel.anchorNode && el.contains(sel.anchorNode)) return true;
    return pressed && el.matches(':hover');
  }
  /** keeps the scroll position of the scrolling parts of a frame (a wide table) across a replacement */
  function scrolls(el) {
    return Array.prototype.map.call(el.querySelectorAll('.scrollx, .scroll'), function (x) { return [x.scrollLeft, x.scrollTop]; });
  }
  function restoreScrolls(el, pos) {
    Array.prototype.forEach.call(el.querySelectorAll('.scrollx, .scroll'), function (x, i) { if (pos[i]) { x.scrollLeft = pos[i][0]; x.scrollTop = pos[i][1]; } });
  }
  /**
   * Updates a live frame to match a freshly built one, touching only what differs: a changed figure becomes one text
   * update, the elements around it (and their handlers, hover state, scroll position) stay. Parts that do not match
   * (another tag, another id) are replaced. The resize handle added to frames is kept.
   */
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
  /** one frame: updated only when it changed and the user is not working in it */
  function swap(el, html) {
    if (!el || el._src === html || busy(el)) return false;
    if (el._src === undefined) el.innerHTML = html; else morphChildren(el, parse(html));
    el._src = html;
    return true;
  }
  /**
   * A container of keyed frames (data-key): adds the new ones, removes the gone ones, replaces the changed ones that
   * are not busy, and leaves the others alone. wire(el) is called for each frame put in. Returns true when anything moved.
   */
  function patch(c, html, wire) {
    if (!c) return false;
    var content = parse(html);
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
    if (changed) applyOrder(c);
    return changed;
  }
  /** no frame refresh while a card is dragged or resized */
  function moving() { return !!drag || !!rsz; }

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
  var justResized = false;
  // the click that ends a resize must not also open the card or tile
  document.addEventListener('click', function (e) { if (justResized) { e.preventDefault(); e.stopPropagation(); justResized = false; } }, true);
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
  document.addEventListener('pointerup', endResize);
  document.addEventListener('pointercancel', endResize);
  document.addEventListener('dblclick', function (e) {
    var h = e.target.closest && e.target.closest('.rsz');
    if (!h) return;
    var el = h.parentElement, c = el.parentElement;
    delete L.size[sizeKey(c, el)];
    applySizes(c); saveLayout(); redrawCharts();
  });
  function refitSizes() { ['kpis', 'glance', 'envs'].forEach(function (id) { if ($(id)) applySizes($(id)); }); }

  var drag = null;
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
    if (d.c.dataset.sort === 'charts' || d.c.dataset.sort.indexOf('detail') === 0) redrawCharts();
  }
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
  function resetLayout() {
    L = defaultLayout();
    try { Object.keys(localStorage).forEach(function (k) { if (k.indexOf('obs.order.') === 0 || k === 'obs.layout') localStorage.removeItem(k); }); } catch (e) { }
    api('DELETE', 'api/v1/me/layout').catch(function () { });
    $('layoutSaved').textContent = '';
    applyPreset();
    toast('Back to the standard layout');
    if (state.fleet) { renderKpis(state.fleet); renderGlance(state.fleet); renderEnvs(state.fleet.instances || []); if (state.selected) renderDetail(state.selected, false); }
  }
  $('layoutSel').innerHTML = Object.keys(LAYOUTS).map(function (k) { return '<option value="' + k + '">' + LAYOUTS[k] + '</option>'; }).join('');
  $('layoutShow').innerHTML = SECTIONS.map(function (sec) { return '<label class="plain"><input type="checkbox" value="' + sec[0] + '" checked> ' + sec[1] + '</label>'; }).join('');
  $('layoutSel').onchange = function () { L.preset = $('layoutSel').value; applyPreset(); saveLayout(); setTimeout(function () { refitSizes(); redrawCharts(); }, 0); };
  document.querySelectorAll('#layoutShow input').forEach(function (c) {
    c.onchange = function () { if (c.checked) delete L.hide[c.value]; else L.hide[c.value] = true; applyPreset(); saveLayout(); setTimeout(redrawCharts, 0); };
  });
  applyPreset();

  // ------------------------------------------------------------------ zoom
  var zoom = Number(store('obs.zoom')) || 1;
  function applyZoom() { document.documentElement.style.setProperty('--zoom', zoom); store('obs.zoom', String(zoom)); }
  $('resetLayout').onclick = function () { resetLayout(); };
  $('zoomIn').onclick = function () { zoom = Math.min(1.6, +(zoom + 0.1).toFixed(2)); applyZoom(); };
  $('zoomOut').onclick = function () { zoom = Math.max(0.7, +(zoom - 0.1).toFixed(2)); applyZoom(); };
  applyZoom();

  // ------------------------------------------------------------------ theme
  api('GET', 'api/v1/theme').then(function (t) {
    var root = document.documentElement.style;
    // only colours the server actually sends; a missing one keeps the default from app.css
    [['--main', t.main], ['--sub', t.subHeader], ['--btn', t.button], ['--btn-border', t.buttonBorder]].forEach(function (c) {
      if (c[1] && /^#[0-9a-fA-F]{3,8}$|^rgb/.test(String(c[1]).trim())) root.setProperty(c[0], String(c[1]).trim());
    });
  }).catch(function () { });

  // ------------------------------------------------------------------ navigation
  function show(tab) {
    state.tab = tab;
    document.body.dataset.tab = tab;
    document.querySelectorAll('.sub a.tab').forEach(function (a) { a.classList.toggle('active', a.dataset.tab === tab); });
    ['overview', 'alerts', 'events', 'known', 'config'].forEach(function (v) { $('view-' + v).classList.toggle('hidden', v !== tab); });
    if (tab === 'alerts') loadAlerts();
    if (tab === 'events') loadEvents();
    if (tab === 'known') loadKnown();
    if (tab === 'config') loadConfig();
  }
  window.addEventListener('hashchange', function () { show(location.hash.replace('#', '') || 'overview'); });

  // ------------------------------------------------------------------ advice: why is it not OK, and what to do
  function adviceFor(s, comp) {
    return (s.advice || []).filter(function (a) { return a.component === comp || (comp === 'data' && a.component.indexOf('data:') === 0); });
  }
  function why(s, comp) {
    var list = adviceFor(s, comp);
    if (!list.length) return '';
    var lvl = list.some(function (a) { return a.level === 'ERROR'; }) ? 'crit' : list.some(function (a) { return a.level === 'WARNING'; }) ? '' : 'info';
    return ' <span class="why ' + lvl + '" data-why="' + esc(s.id) + '|' + esc(comp) + '" title="' + esc(list[0].reason) + '">' + ic(lvl === 'info' ? 'info' : 'alert', 'sm') + '</span>';
  }
  function statusChip(status, s, comp) {
    var list = adviceFor(s, comp);
    return '<span class="chip ' + esc(status) + '"' + (list.length ? ' title="' + esc(list[0].reason + (list[0].fix ? '\nFix: ' + list[0].fix : '')) + '"' : '') + '>' + esc(status) + '</span>' + why(s, comp);
  }
  document.addEventListener('click', function (e) {
    var el = e.target.closest('[data-why]');
    var pop = $('pop');
    if (!el) { if (!e.target.closest('#pop')) pop.classList.add('hidden'); return; }
    e.stopPropagation();
    var parts = el.dataset.why.split('|');
    var s = (state.fleet.instances || []).filter(function (x) { return x.id === parts[0]; })[0];
    if (!s) return;
    var list = adviceFor(s, parts[1]);
    pop.innerHTML = list.map(function (a) {
      return '<div class="t">' + ic(a.level === 'INFO' ? 'info' : 'alert', 'sm') + esc(a.level === 'ERROR' ? 'Problem' : a.level === 'WARNING' ? 'Needs attention' : 'For information') + '</div><div>' + esc(a.reason) + '</div>' +
        (a.fix ? '<div class="fix"><b>Suggested fix</b>' + esc(a.fix) + '</div>' : '');
    }).join('<hr style="border:none;border-top:1px solid #eee;margin:10px 0">');
    var r = el.getBoundingClientRect();
    pop.classList.remove('hidden');
    pop.style.left = Math.min(window.innerWidth - 440, r.left) + 'px';
    pop.style.top = (r.bottom + 6) + 'px';
  }, true);

  // ------------------------------------------------------------------ fleet
  // The product name follows the edition: EBX Observability (lite) or EBX Data Observability (full). The last one
  // seen is remembered, so the header is right from the first paint instead of after the first refresh.
  function brand(edition) {
    var full = edition === 'full', name = full ? 'EBX Data Observability' : 'EBX Observability';
    if (document.title !== name) document.title = name;
    if ($('appName').textContent !== name) $('appName').textContent = name;
    $('edition').textContent = full ? 'Data' : 'Platform';
    store('obs.edition', full ? 'full' : 'lite');
  }
  if (store('obs.edition')) brand(store('obs.edition'));
  else { $('appName').textContent = ''; $('edition').textContent = ''; }   // first visit: no name until the edition is known
  function loadFleet() {
    return api('GET', 'api/v1/fleet').then(function (f) {
      state.fleet = f;
      brand(f.edition);
      document.querySelectorAll('.full-only').forEach(function (el) { el.classList.toggle('hidden', f.edition !== 'full'); });
      document.querySelectorAll('.lite-only').forEach(function (el) { el.classList.toggle('hidden', f.edition === 'full'); });
      var stale = !f.lastCycle || (Date.now() - new Date(f.lastCycle).getTime()) > Math.max(30000, (f.interval || 5) * 3000);
      $('live').classList.toggle('stale', stale);
      $('liveText').textContent = stale ? 'Waiting for checks' : 'Live · every ' + f.interval + ' s' + (f.edition === 'full' ? ' · data every ' + dur(f.dataInterval) : '');
      $('cycle').textContent = f.lastCycle ? 'Checked ' + ago(f.lastCycle) : '';
      renderWarnings(f.warnings || []);
      if (state.tab === 'overview' && !moving()) {
        learnNames(f.instances);
        renderKpis(f);
        renderGlance(f);
        renderEnvs(f.instances || []);
        if (state.selected) renderDetail(state.selected, false);
      }
      learnNames(f.instances);
      fillInstanceSelects(f.instances || []);
      schedule((f.interval || 5) * 1000);
    }).catch(function (e) { $('liveText').textContent = 'Report unavailable: ' + e.message; $('live').classList.add('stale'); schedule(10000); });
  }
  // a hidden browser tab does not poll: nobody looks at it, and many open tabs would load the server for nothing.
  // It refreshes at once when it is shown again.
  function schedule(ms) {
    clearTimeout(state.timer);
    state.timer = setTimeout(function () { if (document.hidden) { state.paused = true; return; } loadFleet(); }, Math.max(3000, ms));
  }
  document.addEventListener('visibilitychange', function () {
    if (!document.hidden && state.paused) { state.paused = false; loadFleet(); }
  });

  function renderWarnings(ws) {
    var important = ws.filter(function (w) { return w.level !== 'INFO'; });
    if (!important.length) { $('warnings').innerHTML = ''; return; }
    var lvl = important.some(function (w) { return w.level === 'ERROR'; }) ? 'ERROR' : 'WARNING';
    $('warnings').innerHTML = '<details class="banner ' + lvl + '"' + (lvl === 'ERROR' ? ' open' : '') + '><summary>' + ic('warn', 'sm') + ' Configuration needs attention (' + important.length + ')</summary><ul>' +
      important.map(function (w) { return '<li><code>' + esc(w.key) + '</code> ' + esc(w.message) + '</li>'; }).join('') + '</ul></details>';
  }

  function renderKpis(f) {
    var inst = (f.instances || []).filter(function (s) { return s.overall !== 'DISABLED'; });
    var up = inst.filter(function (s) { return s.health && s.health.status === 'UP'; }).length;
    // a DR environment waiting in standby is expected: neither up nor down, so it is left out of the count
    var sb = inst.filter(function (s) { return s.health && s.health.status === 'STANDBY'; }).length, act = inst.length - sb;
    var crit = 0, warn = 0;
    (f.openAlerts || []).forEach(function (a) { if (a.severity === 'CRITICAL') crit++; else warn++; });
    var tiles = [
      { icon: 'server', tone: up === act && inst.length ? 'ok' : (up === 0 ? 'crit' : 'warn'), v: up + ' / ' + act, l: 'EBX environments up',
        s: (act - up ? (act - up) + ' not answering' : 'all answering') + (sb ? ' · ' + sb + ' DR on standby' : ''), go: '#overview' },
      { icon: 'siren', tone: crit ? 'crit' : 'ok', v: crit, l: 'Critical alerts', s: crit ? 'action needed now' : 'none open', go: '#alerts' },
      { icon: 'warn', tone: warn ? 'warn' : 'ok', v: warn, l: 'Warnings', s: warn ? 'worth a look' : 'none open', go: '#alerts' }
    ];
    if (f.edition === 'full') {
      var t = 0, ok = 0;
      inst.forEach(function (s) { (s.checks || []).forEach(function (c) { t++; if (c.status === 'OK') ok++; }); });
      tiles.push({ icon: 'shield', tone: !t ? 'off' : ok === t ? 'ok' : 'warn', v: t ? ok + ' / ' + t : '-', l: 'Business data health', s: t ? (t - ok ? (t - ok) + ' data sets need attention' : 'all as expected') : 'no data chosen yet', go: '#config' });
    } else {
      var jmx = inst.filter(function (s) { return s.jvm && s.jvm.status === 'OK'; }).length;
      tiles.push({ icon: 'cpu', tone: jmx === inst.length && inst.length ? 'main' : 'off', v: jmx + ' / ' + inst.length, l: 'JVMs monitored', s: 'heap, GC, threads over JMX', go: '#overview' });
    }
    patch($('kpis'), tiles.map(function (k) {
      return '<div class="kpi tone-' + k.tone + '" data-key="' + k.icon + '" data-go="' + k.go + '">' + grip() + '<div class="badge">' + ic(k.icon, 'lg') + '</div><div><div class="v">' + esc(k.v) + '</div><div class="l">' + esc(k.l) + '</div><div class="s">' + esc(k.s) + '</div></div></div>';
    }).join(''), function (el) { el.onclick = function (e) { if (!e.target.closest('.grip') && !e.target.closest('.rsz')) location.hash = el.dataset.go; }; });
  }

  // ------------------------------------------------------------------ small charts (inline SVG, no library)
  var COL = { OK: 'var(--ok)', WARNING: '#E3A008', CRITICAL: 'var(--crit)', UNKNOWN: 'var(--off)', DOWN: 'var(--crit)' };
  /** donut: segs = [[label, value, color]]; center = big text, sub = small text under it */
  function donut(segs, center, sub, size) {
    size = size || 116;
    var total = segs.reduce(function (t, x) { return t + (x[1] || 0); }, 0);
    var r = 42, c = 2 * Math.PI * r, off = 0;
    var arcs = total ? segs.filter(function (x) { return x[1] > 0; }).map(function (x) {
      var len = c * x[1] / total, gap = segs.filter(function (y) { return y[1] > 0; }).length > 1 ? 2 : 0;
      var a = '<circle cx="60" cy="60" r="' + r + '" fill="none" stroke="' + x[2] + '" stroke-width="14" stroke-dasharray="' + Math.max(0, len - gap).toFixed(2) + ' ' + (c - Math.max(0, len - gap)).toFixed(2) + '" stroke-dashoffset="' + (-off).toFixed(2) + '" transform="rotate(-90 60 60)"><title>' + esc(x[0]) + ': ' + x[1] + '</title></circle>';
      off += len;
      return a;
    }).join('') : '';
    return '<svg class="donut" viewBox="0 0 120 120" width="' + size + '" height="' + size + '" role="img" aria-label="' + esc(center + ' ' + sub) + '">' +
      '<circle cx="60" cy="60" r="' + r + '" fill="none" stroke="var(--off-bg)" stroke-width="14"/>' + arcs +
      '<text x="60" y="58" text-anchor="middle" class="dc">' + esc(center) + '</text><text x="60" y="76" text-anchor="middle" class="ds">' + esc(sub) + '</text></svg>';
  }
  function legend(segs) {
    return '<div class="legend">' + segs.map(function (x) {
      return '<span class="li' + (x[1] ? '' : ' zero') + '"><i style="background:' + x[2] + '"></i><span>' + esc(x[0]) + '</span><b>' + num(x[1]) + '</b></span>';
    }).join('') + '</div>';
  }
  /** horizontal bars: rows = [{label, value, text, color, sub}], max = scale, marks = [[value, label]] */
  function hbars(rows, max, marks) {
    max = max || Math.max.apply(null, rows.map(function (r) { return r.value || 0; }).concat([1]));
    return '<div class="hbars">' + rows.map(function (r) {
      var w = r.value === null || r.value === undefined ? 0 : Math.min(100, 100 * r.value / max);
      return '<div class="hb"><span class="hl" title="' + esc(r.label) + '">' + esc(r.label) + '</span><span class="ht">' +
        '<i style="width:' + (r.value ? Math.max(1.5, w) : 0) + '%;background:' + (r.color || 'var(--main)') + '"></i>' +
        (r.sub !== undefined && r.sub !== null ? '<em style="width:' + Math.min(100, Math.max(r.sub ? 1.5 : 0, 100 * r.sub / max)) + '%"></em>' : '') +
        (marks || []).map(function (m) { return '<u style="left:' + Math.min(100, 100 * m[0] / max) + '%" title="' + esc(m[1]) + '"></u>'; }).join('') +
        '</span><span class="hv">' + r.text + '</span></div>';
    }).join('') + '</div>';
  }
  /** one stacked bar: segs = [[label, value, color]] */
  function stackbar(segs, unit) {
    var total = segs.reduce(function (t, x) { return t + (x[1] || 0); }, 0) || 1;
    return '<div class="stack">' + segs.filter(function (x) { return x[1] > 0; }).map(function (x) {
      return '<i style="width:' + (100 * x[1] / total).toFixed(2) + '%;background:' + x[2] + '" title="' + esc(x[0]) + ': ' + (unit ? unit(x[1]) : num(x[1])) + '"></i>';
    }).join('') + '</div>';
  }

  /** change of a record count against its 24 h average: a bar left (down) or right (up) of the middle */
  function changeBar(rows, base) {
    if (rows === null || rows === undefined || !base) return '<span class="muted">-</span>';
    var ch = 100 * (rows - base) / base, w = Math.min(50, Math.abs(ch) / 2);
    var col = Math.abs(ch) >= 20 ? COL.WARNING : 'var(--ok)';
    return '<span class="chg" title="' + (ch >= 0 ? '+' : '') + ch.toFixed(1) + ' %"><span class="cbar"><i style="' + (ch >= 0 ? 'left:50%' : 'right:50%') + ';width:' + Math.max(ch ? 1 : 0, w) + '%;background:' + col + '"></i><u></u></span>' +
      '<b style="color:' + (Math.abs(ch) >= 20 ? 'var(--warn)' : 'var(--muted)') + '">' + (ch >= 0 ? '+' : '') + (Math.abs(ch) < 10 ? ch.toFixed(1) : Math.round(ch)) + ' %</b></span>';
  }

  // ------------------------------------------------------------------ at a glance (overview charts)
  function renderGlance(f) {
    var box = $('glance');
    if (!box) return;
    var inst = (f.instances || []).filter(function (s) { return s.overall !== 'DISABLED'; });
    if (!inst.length) { patch(box, ''); return; }
    var cards = [];
    function card(key, icon, title, body, span) {
      cards.push('<section class="panel gcard' + (span ? ' wide' : '') + '" data-key="' + key + '"><div class="th"><h3>' + ic(icon, 'sm') + esc(title) + '</h3>' + grip() + '</div>' + body + '</section>');
    }
    // 1. environment status
    var cnt = { OK: 0, WARNING: 0, CRITICAL: 0, UNKNOWN: 0 };
    inst.forEach(function (s) { var o = s.overall in cnt ? s.overall : 'UNKNOWN'; cnt[o]++; });
    var st = [['Healthy', cnt.OK, COL.OK], ['Warning', cnt.WARNING, COL.WARNING], ['Critical', cnt.CRITICAL, COL.CRITICAL], ['Not checked yet', cnt.UNKNOWN, COL.UNKNOWN]];
    card('g-status', 'server', 'Environment status', '<div class="dwrap">' + donut(st, cnt.OK + ' / ' + inst.length, 'healthy') + legend(st) + '</div>');
    // 2. open alerts
    var crit = 0, warn = 0, per = {};
    (f.openAlerts || []).forEach(function (a) {
      if (a.severity === 'CRITICAL') crit++; else warn++;
      var k = a.instance || '-'; per[k] = per[k] || [0, 0]; per[k][a.severity === 'CRITICAL' ? 0 : 1]++;
    });
    var al = [['Critical', crit, COL.CRITICAL], ['Warning', warn, COL.WARNING]];
    var top = Object.keys(per).sort(function (a, b) { return (per[b][0] * 100 + per[b][1]) - (per[a][0] * 100 + per[a][1]); }).slice(0, 4);
    card('g-alerts', 'siren', 'Open alerts', '<div class="dwrap">' + donut(crit + warn ? al : [['None', 1, COL.OK]], String(crit + warn), crit + warn ? 'open' : 'all clear') +
      '<div>' + legend(al) + (top.length ? '<div class="perenv">' + top.map(function (k) {
        return '<div class="pe"><span translate="no">' + esc(nm(k)) + '</span>' + stackbar([['Critical', per[k][0], COL.CRITICAL], ['Warning', per[k][1], COL.WARNING]]) + '<b>' + (per[k][0] + per[k][1]) + '</b></div>';
      }).join('') + '</div>' : '') + '</div></div>');
    // 3. response times
    var lat = inst.map(function (s) {
      var h = s.health || {}, d = s.database || {};
      var up = h.status === 'UP', sb = h.status === 'STANDBY';
      return { label: nm(s.id), value: up ? h.latencyMs : null, sub: d.status === 'UP' ? d.latencyMs : null,
        color: !up ? COL.CRITICAL : h.latencyMs > 2000 ? COL.WARNING : 'var(--main)',
        text: up ? num(h.latencyMs) + ' ms' : sb ? '<span class="muted" title="DR environment waiting in standby">standby</span>' : '<b class="tcrit">' + esc(h.status || 'DOWN') + '</b>' };
    });
    card('g-latency', 'globe', 'Response time', hbars(lat, null, []) + '<div class="legend mini"><span class="li"><i style="background:var(--main)"></i><span>EBX</span></span><span class="li"><i style="background:var(--blue);opacity:.45"></i><span>Database</span></span></div>');
    // 4. memory after GC
    var memRows = inst.filter(function (s) { return s.jvm && s.jvm.status === 'OK'; }).map(function (s) {
      var j = s.jvm, v = j.oldGenAfterGcPercent !== null && j.oldGenAfterGcPercent !== undefined ? j.oldGenAfterGcPercent : j.heapPercent;
      return { label: nm(s.id), value: v, color: level(v) === 'crit' ? COL.CRITICAL : level(v) === 'warn' ? COL.WARNING : 'var(--ok)', text: '<span title="of ' + gb(j.heapMaxMb) + '">' + pct(v) + '</span>' };
    });
    card('g-memory', 'mem', 'Memory after GC', memRows.length ? hbars(memRows, 100, [[85, 'Warning at 85 %'], [95, 'Critical at 95 %']]) : '<div class="muted">JMX not configured</div>');
    // 5. business data (Full)
    if (f.edition === 'full') {
      var ok = 0, att = 0, err = 0;
      inst.forEach(function (s) { (s.checks || []).forEach(function (c) { if (c.status === 'OK') ok++; else if (c.status === 'ERROR' || c.status === 'CRITICAL') err++; else att++; }); });
      var dd = [['As expected', ok, COL.OK], ['Needs a look', att, COL.WARNING], ['Failed', err, COL.CRITICAL]];
      card('g-data', 'shield', 'Business data checks', ok + att + err ? '<div class="dwrap">' + donut(dd, ok + ' / ' + (ok + att + err), 'OK') + legend(dd) + '</div>'
        : '<div class="muted">No data chosen yet. <a href="#config" data-goto="data">Choose data</a>.</div>');
    }
    patch(box, cards.join(''), function (el) {
      el.querySelectorAll('[data-goto]').forEach(function (a) { a.onclick = function () { state.cfgPane = a.dataset.goto; }; });
    });
  }

  function renderEnvs(list) {
    if (!list.length) {
      patch($('envs'), '<div class="panel empty">No EBX environment yet. Open <a href="#config">Configuration</a> and add one.</div>');
      return;
    }
    var order = { prod: 0, dr: 1, uat: 2, stage: 3, test: 4, dev: 5 };
    var rank = function (e) { e = (e || '').toLowerCase(); return e in order ? order[e] : 9; };
    list = list.slice().sort(function (a, b) { return rank(a.environment) - rank(b.environment); });
    patch($('envs'), list.map(function (s) {
      var h = s.health || {}, d = s.database || {}, lg = s.logs || {}, jv = s.jvm || {}, tc = s.tomcat || {}, p = s.platform || {};
      var heap = jv.oldGenAfterGcPercent !== null && jv.oldGenAfterGcPercent !== undefined ? jv.oldGenAfterGcPercent : jv.heapPercent;
      var rows = [
        ['globe', 'EBX', statusChip(h.status, s, 'ebx') + (h.status === 'UP' ? ' <span class="muted">' + esc(h.latencyMs) + ' ms</span>' : '') +
          (h.status === 'STANDBY' ? ' <span class="muted" title="' + esc(h.error || '') + '">DR, ready to take over</span>' : '') + (p.ebxVersion ? ' <span class="muted">v' + esc(p.ebxVersion) + '</span>' : '')],
        ['db', 'Database', statusChip(d.status, s, 'database') + (d.status === 'UP' ? ' <span class="muted">' + esc(d.product) + ' · ' + esc(d.latencyMs) + ' ms</span>' : '')]
      ];
      if (jv.status === 'OK') rows.push(['mem', 'Heap', '<span class="inline">' + meter(heap) + '<span>' + pct(heap) + ' of ' + gb(jv.heapMaxMb) + '</span></span>' + why(s, 'jvm')]);
      else if (jv.status && jv.status !== 'OFF') rows.push(['mem', 'JVM', statusChip('ERROR', s, 'jvm')]);
      if (tc.enabled) rows.push(['server', 'App Server', esc(srvVersion(s)) + ' · ' + esc(tc.requests) + ' req · ' + (tc.errors5xx ? '<b style="color:var(--crit)">' + esc(tc.errors5xx) + ' 5xx</b>' : '0 5xx') + (busyThreads(jv) ? ' · threads ' + esc(busyThreads(jv)) : '') + why(s, 'tomcat')]);
      if (lg.enabled) rows.push(['file', 'Logs', esc(lg.errors) + ' errors · ' + esc(lg.warnings) + ' warnings · ' + esc(lg.ignored) + ' known' + why(s, 'logs')]);
      if (s.edition === 'full' && s.dataNote) rows.push(['shield', 'Data', '<span class="muted" title="' + esc(s.dataNote) + '">' + (s.ebx5 ? 'Not supported on EBX 5' : h.status === 'STANDBY' ? 'Not checked in standby' : esc(s.dataNote)) + '</span>']);
      else if (s.edition === 'full' && (s.checks || []).length) {
        var bad = s.checks.filter(function (c) { return c.status !== 'OK'; }).length;
        rows.push(['shield', 'Data', (bad ? chip(bad + ' to check', 'WARNING') : chip('OK')) + ' <span class="muted">' + s.checks.length + ' data sets</span>' + why(s, 'data')]);
      }
      return '<div class="env ' + esc(s.overall) + (state.selected === s.id ? ' selected' : '') + '" data-id="' + esc(s.id) + '" data-key="' + esc(s.id) + '">' +
        '<div class="head"><a class="name" href="' + esc(s.ebxUrl || s.baseUrl) + '" target="_blank" rel="noopener" title="Open EBX in a new tab"><span translate="no">' + esc(nm(s.id)) + '</span>' + ic('ext', 'sm') + '</a>' + chip(s.environment, 'envtag') + '<span style="flex:1"></span>' + chip(s.overall) + grip() + '</div>' +
        '<div class="url">' + esc(s.baseUrl) + '</div>' +
        '<div class="lines">' + rows.map(function (r) { return '<span class="ic">' + ic(r[0], 'sm') + '</span><span class="k">' + r[1] + '</span><span>' + r[2] + '</span>'; }).join('') + '</div>' +
        '<div class="hint" style="margin-top:8px">' + esc(s.openCritical || 0) + ' critical · ' + esc(s.openWarning || 0) + ' warning · checked ' + ago(s.collectedAt) + '</div></div>';
    }).join(''), function (el) {
      el.addEventListener('click', function (e) {
        if (e.target.closest('a') || e.target.closest('[data-why]') || e.target.closest('.grip') || e.target.closest('.rsz')) return;
        state.selected = state.selected === el.dataset.id ? null : el.dataset.id;
        renderEnvs(state.fleet.instances);
        renderDetail(state.selected, true);
      });
    });
  }

  // ------------------------------------------------------------------ drill-down for one environment
  function fact(icon, k, v) { return '<span class="ic">' + ic(icon, 'sm') + '</span><span class="k">' + esc(k) + '</span><span class="v">' + (v === null || v === undefined || v === '' ? '<span class="muted">-</span>' : esc(v)) + '</span>'; }
  function ring(p, label, sub) {
    var r = 32, c = 2 * Math.PI * r, v = Math.min(100, Math.max(0, p || 0));
    var col = level(p) === 'crit' ? 'var(--crit)' : level(p) === 'warn' ? '#E3A008' : 'var(--main)';
    return '<div class="gauge"><svg viewBox="0 0 84 84"><circle cx="42" cy="42" r="' + r + '" fill="none" stroke="#EEEEF2" stroke-width="10"/>' +
      '<circle cx="42" cy="42" r="' + r + '" fill="none" stroke="' + col + '" stroke-width="10" stroke-linecap="round" stroke-dasharray="' + (c * v / 100).toFixed(1) + ' ' + c.toFixed(1) + '" transform="rotate(-90 42 42)"/>' +
      '<text x="42" y="47" text-anchor="middle" font-size="15" font-weight="700" fill="var(--text)">' + (p === null || p === undefined ? '-' : Math.round(p) + '%') + '</text></svg>' +
      '<div><div class="gv">' + esc(label) + '</div><div class="gl">' + sub + '</div></div></div>';
  }

  var CHARTS = [
    ['EBX response', 'health_latency_ms', ' ms'], ['Database response', 'db_latency_ms', ' ms'], ['Heap used', 'jvm_heap_percent', ' %'],
    ['GC time', 'jvm_gc_time_percent', ' %'], ['JVM CPU', 'jvm_cpu_percent', ' %'], ['Busy request threads', 'tomcat_busy_threads', ''],
    ['Requests per minute', 'http_requests_per_min', ''], ['HTTP 5xx per minute', 'http_5xx_per_min', ''], ['Repository heartbeat', 'db_heartbeat_ms', ' ms'],
    ['Free machine RAM', 'machine_free_ram_mb', ' MB']
  ];

  // ------------------------------------------------------------------ diagnostics on the EBX JVM (administrators)
  // Thread dump, flight recording (JFR), class histogram and garbage collection, over the JMX connection.
  var diag = {};   // environment id -> { rec: recording status, msg: last result, busy: action running }
  function diagState(id) { return diag[id] || (diag[id] = { rec: null, msg: '', busy: '' }); }
  function diagBody(s) {
    var j = s.jvm || {};
    if (!j.status || j.status === 'OFF') {
      return '<div class="diag">' + logsRow(s) +
        '<div class="hint">Turn on memory and threads monitoring (JMX) for this environment to use the other diagnostics (thread dump, flight recording, class histogram).</div></div>';
    }
    var d = diagState(s.id), rec = d.rec || { state: 'none' }, busy = d.busy;
    var dis = busy ? ' disabled' : '';
    var recHtml;
    if (rec.state === 'running') {
      recHtml = '<span class="diagrec">' + ic('timer', 'sm') + 'Recording: <b>' + dur(rec.secondsLeft) + '</b> left</span>' +
        '<button class="secondary small" type="button" data-diag="cancel"' + dis + '>Discard</button>';
    } else if (rec.state === 'ready') {
      recHtml = '<button class="small" type="button" data-diag="download"' + dis + '>' + ic('file', 'sm') + 'Download recording (.jfr' + (rec.sizeBytes ? ', ' + Math.max(1, Math.round(rec.sizeBytes / 1048576)) + ' MB' : '') + ')</button>' +
        '<button class="secondary small" type="button" data-diag="cancel"' + dis + '>Discard</button>';
    } else {
      var secs = d.secs || 120;
      recHtml = '<select id="diagSecs">' + [[60, '1 minute'], [120, '2 minutes'], [300, '5 minutes'], [600, '10 minutes']].map(function (o) {
        return '<option value="' + o[0] + '"' + (o[0] === secs ? ' selected' : '') + '>' + o[1] + '</option>'; }).join('') + '</select>' +
        '<button class="secondary small" type="button" data-diag="record"' + dis + '>' + ic('zap', 'sm') + 'Start recording</button>';
    }
    return '<div class="diag">' +
      '<div class="drow"><div><b>Thread dump</b><div class="hint">Every thread and what it waits for, like jstack. Safe at any time: take two or three, a few seconds apart, when EBX is slow or stuck.</div></div>' +
        '<button class="secondary small" type="button" data-diag="threads"' + dis + '>' + ic('file', 'sm') + 'Download (.txt)</button></div>' +
      '<div class="drow"><div><b>Flight recording (JFR)</b><div class="hint">What EBX spends its time and memory on, with low overhead. Open it in JDK Mission Control.</div></div>' +
        '<span class="dact">' + recHtml + '</span></div>' +
      '<div class="drow"><div><b>Class histogram</b><div class="hint">Which classes fill the memory. Runs a full garbage collection first: EBX pauses briefly.</div></div>' +
        '<button class="secondary small" type="button" data-diag="histogram"' + dis + '>' + ic('file', 'sm') + 'Download (.txt)</button></div>' +
      '<div class="drow"><div><b>Garbage collection</b><div class="hint">Asks Java to free unused memory now. EBX pauses while it runs, and it rarely helps: Java does this by itself.</div></div>' +
        '<button class="danger small" type="button" data-diag="gc"' + dis + '>' + ic('refresh', 'sm') + 'Run now</button></div>' +
      logsRow(s) +
      (busy ? '<div class="hint diagmsg">' + esc(busy) + '...</div>' : d.msg ? '<div class="diagmsg ' + (d.err ? 'pathbad' : 'pathok') + '">' + esc(d.msg) + '</div>' : '') +
      '<div class="hint">Administrators only. Each action is recorded in Events.</div></div>';
  }
  // ---- log files: a zip of the EBX and application-server logs for a period, made in the background
  function isoDay(dt) { return dt.getFullYear() + '-' + ('0' + (dt.getMonth() + 1)).slice(-2) + '-' + ('0' + dt.getDate()).slice(-2); }
  function logsRow(s) {
    var d = diagState(s.id), today = isoDay(new Date());
    var from = d.lFrom || today, to = d.lTo || from, scope = d.lScope || 'critical';
    return '<div class="drow logarch"><div><b>Log files</b><div class="hint">One zip of the EBX logs and the ' + esc(srvName(s)) + ' logs for the days you choose, made in the background: ' +
        'you get a download link when it is ready, kept 24 hours. <b>Critical</b>: EBX kernel and persistence logs, and the ' + esc(srvName(s)) + ' logs. <b>Full</b>: every EBX log, and the ' + esc(srvName(s)) + ' logs.</div></div>' +
      '<span class="dact"><label class="plain">From <input type="date" id="lgFrom" value="' + esc(from) + '" max="' + today + '"></label>' +
        '<label class="plain">to <input type="date" id="lgTo" value="' + esc(to) + '" max="' + today + '"></label>' +
        '<select id="lgScope"><option value="critical"' + (scope === 'critical' ? ' selected' : '') + '>Critical</option><option value="full"' + (scope === 'full' ? ' selected' : '') + '>Full</option></select>' +
        '<button class="secondary small" type="button" data-logs="create"' + (d.lBusy ? ' disabled' : '') + '>' + ic('box', 'sm') + 'Create zip</button></span></div>' +
      '<div id="lgJobs">' + logJobsHtml(s.id) + '</div>';
  }
  function logJobsHtml(id) {
    var d = diagState(id), jobs = d.logs || [];
    var rows = jobs.map(function (j) {
      var what = (j.scope === 'full' ? 'Full' : 'Critical') + ' · ' + esc(j.from) + (j.to !== j.from ? ' to ' + esc(j.to) : '');
      var st;
      if (j.state === 'running' || j.state === 'queued') {
        st = '<span class="inline">' + meter(j.percent, 101, 101) + '<span>' + (j.state === 'queued' ? 'waiting' : j.percent + ' %') + ' · ' + j.filesDone + '/' + j.files + ' files · ' + size(j.bytesDone) + ' of ' + size(j.bytesTotal) + '</span></span>' +
          ' <button class="secondary small" type="button" data-logdel="' + esc(j.id) + '">Cancel</button>';
      } else if (j.state === 'ready') {
        var left = Math.max(0, Math.round((Date.parse(j.expiresAt) - Date.now()) / 3600000));
        st = '<a class="btn small" href="' + esc(j.download) + '" download="' + esc(j.name) + '">' + ic('file', 'sm') + 'Download ' + esc(j.name) + ' (' + size(j.sizeBytes) + ')</a>' +
          ' <span class="muted">deleted in ' + (left < 1 ? 'less than an hour' : left + ' h') + '</span>' +
          ' <button class="danger small" type="button" data-logdel="' + esc(j.id) + '" title="Delete now">' + ic('trash', 'sm') + '</button>';
      } else if (j.state === 'failed') {
        st = '<span class="pathbad">' + esc(j.error || 'Failed') + '</span> <button class="secondary small" type="button" data-logdel="' + esc(j.id) + '">Remove</button>';
      } else {
        st = '<span class="muted">Cancelled</span> <button class="secondary small" type="button" data-logdel="' + esc(j.id) + '">Remove</button>';
      }
      return '<div class="logjob"><span class="lw">' + ic('box', 'sm') + what + (j.by ? ' <span class="muted">by ' + esc(j.by) + '</span>' : '') + '</span><span class="dact">' + st + '</span></div>';
    }).join('');
    return (d.lMsg ? '<div class="diagmsg ' + (d.lErr ? 'pathbad' : 'pathok') + '">' + esc(d.lMsg) + '</div>' : '') + rows;
  }
  function logsShow(id) { var box = $('lgJobs'); if (box && state.selected === id) { box.innerHTML = logJobsHtml(id); wireLogJobs(id); } }
  function logsPoll(id) {
    var d = diagState(id);
    clearTimeout(d.lTimer);
    return api('GET', diagUrl(id, 'logs')).then(function (jobs) {
      d.logs = jobs || [];
      var active = d.logs.some(function (j) { return j.state === 'running' || j.state === 'queued'; });
      if (!active && d.lInfo) { d.lMsg = ''; d.lInfo = false; }   // the "Zipping ..." note goes once the link is there
      logsShow(id);
      if (active && state.selected === id) {
        d.lTimer = setTimeout(function () { logsPoll(id); }, 1500);
      }
    }).catch(function () { });
  }
  function wireLogJobs(id) {
    var d = diagState(id);
    document.querySelectorAll('#lgJobs [data-logdel]').forEach(function (b) {
      b.onclick = function () {
        var j = (d.logs || []).filter(function (x) { return x.id === b.dataset.logdel; })[0];
        if (j && j.state === 'ready' && !confirm('Delete this zip now? The link stops working.')) return;
        api('DELETE', diagUrl(id, 'logs/' + encodeURIComponent(b.dataset.logdel))).then(function () { d.lMsg = ''; return logsPoll(id); })
          .catch(function (e) { d.lMsg = e.message; d.lErr = true; logsShow(id); });
      };
    });
  }
  function wireLogs(s) {
    var id = s.id, d = diagState(id);
    if (!$('lgFrom')) return;
    $('lgFrom').onchange = function () {
      d.lFrom = $('lgFrom').value;
      if (!d.lTo || d.lTo < d.lFrom) { d.lTo = d.lFrom; $('lgTo').value = d.lFrom; }
    };
    $('lgTo').onchange = function () { d.lTo = $('lgTo').value; };
    $('lgScope').onchange = function () { d.lScope = $('lgScope').value; };
    var btn = document.querySelector('#detail [data-logs="create"]');
    btn.onclick = function () {
      var from = $('lgFrom').value, to = $('lgTo').value || from, scope = $('lgScope').value;
      if (!from) { d.lMsg = 'Choose the start date.'; d.lErr = true; logsShow(id); return; }
      if (to < from) { d.lMsg = 'The end date is before the start date.'; d.lErr = true; logsShow(id); return; }
      d.lBusy = true; btn.disabled = true; d.lMsg = 'Listing the log files...'; d.lErr = false; logsShow(id);
      api('POST', diagUrl(id, 'logs?from=' + from + '&to=' + to + '&logs=' + scope)).then(function (j) {
        d.lBusy = false; btn.disabled = false;
        d.lMsg = 'Zipping ' + j.files + ' files (' + size(j.bytesTotal) + ' of logs). The download link appears here when it is ready; you can leave this page.';
        d.lErr = false; d.lInfo = true;
        return logsPoll(id);
      }).catch(function (e) { d.lBusy = false; btn.disabled = false; d.lMsg = e.message; d.lErr = true; logsShow(id); });
    };
    wireLogJobs(id);
    // archives made earlier (maybe by someone else), or still being made when this page was left
    var active = (d.logs || []).some(function (j) { return j.state === 'running' || j.state === 'queued'; });
    if (!d.lPolled || active) { d.lPolled = true; logsPoll(id); }
  }
  function diagUrl(id, path) { return 'api/v1/admin/diagnostics/' + encodeURIComponent(id) + '/' + path; }
  // a file answer (thread dump, histogram, recording) becomes a download in the browser
  function diagDownload(method, url, fallbackName) {
    return fetch(url, { method: method, credentials: 'same-origin' }).then(function (r) {
      if (!r.ok) return r.text().then(function (t) { var m; try { m = JSON.parse(t).error; } catch (e) { m = null; } throw new Error(m || ('HTTP ' + r.status)); });
      var cd = r.headers.get('Content-Disposition') || '', m = /filename="?([^";]+)"?/.exec(cd);
      return r.blob().then(function (b) {
        var a = document.createElement('a');
        a.href = URL.createObjectURL(b); a.download = m ? m[1] : fallbackName;
        document.body.appendChild(a); a.click();
        setTimeout(function () { URL.revokeObjectURL(a.href); a.remove(); }, 1000);
        return b.size;
      });
    });
  }
  function diagRefresh(id) { if (state.selected === id) renderDetail(id, false); }
  function diagPoll(id) {
    var d = diagState(id);
    clearTimeout(d.timer);
    api('GET', diagUrl(id, 'recording')).then(function (rec) {
      d.rec = rec;
      diagRefresh(id);
      if (rec.state === 'running') d.timer = setTimeout(function () { diagPoll(id); }, Math.min(5000, Math.max(1000, (rec.secondsLeft || 1) * 1000)));
    }).catch(function () { });
  }
  function wireDiag(s) {
    wireLogs(s);
    var id = s.id, d = diagState(id);
    if (!d.polled) { d.polled = true; diagPoll(id); }   // a recording started earlier, maybe by someone else
    function run(label, p) {
      d.busy = label; d.msg = ''; d.err = false; diagRefresh(id);
      return p.then(function (msg) { d.busy = ''; d.msg = msg; d.err = false; diagRefresh(id); })
        .catch(function (e) { d.busy = ''; d.msg = e.message; d.err = true; diagRefresh(id); });
    }
    if ($('diagSecs')) $('diagSecs').onchange = function () { d.secs = Number($('diagSecs').value); };
    document.querySelectorAll('#detail [data-diag]').forEach(function (b) {
      b.onclick = function () {
        var a = b.dataset.diag, name = nm(id);
        if (a === 'threads') run('Taking a thread dump', diagDownload('POST', diagUrl(id, 'thread-dump'), id + '-threads.txt').then(function (n) { return 'Thread dump downloaded (' + Math.max(1, Math.round(n / 1024)) + ' KB).'; }));
        if (a === 'histogram') {
          if (!confirm('Take a class histogram of ' + name + '? Java runs a full garbage collection first, so EBX pauses briefly.')) return;
          run('Taking a class histogram', diagDownload('POST', diagUrl(id, 'class-histogram'), id + '-classes.txt').then(function (n) { return 'Class histogram downloaded (' + Math.max(1, Math.round(n / 1024)) + ' KB).'; }));
        }
        if (a === 'gc') {
          if (!confirm('Run a full garbage collection on ' + name + ' now? EBX pauses while it runs (longer on a large heap).')) return;
          run('Running garbage collection', api('POST', diagUrl(id, 'gc')).then(function (r) {
            return 'Heap ' + r.beforeMb + ' MB before, ' + r.afterMb + ' MB after: ' + r.freedMb + ' MB freed in ' + r.tookMs + ' ms.';
          }));
        }
        if (a === 'record') {
          var secs = Number(($('diagSecs') || {}).value || 120);
          run('Starting the recording', api('POST', diagUrl(id, 'recording?seconds=' + secs)).then(function (rec) { d.rec = rec; diagPoll(id); return 'Recording started.'; }));
        }
        if (a === 'download') run('Downloading the recording', diagDownload('GET', diagUrl(id, 'recording/download'), id + '.jfr').then(function (n) {
          d.rec = { state: 'none' }; return 'Recording downloaded (' + Math.max(1, Math.round(n / 1048576)) + ' MB).';
        }));
        if (a === 'cancel') {
          if (!confirm('Discard this recording?')) return;
          run('Discarding', api('DELETE', diagUrl(id, 'recording')).then(function () { d.rec = { state: 'none' }; return 'Recording discarded.'; }));
        }
      };
    });
  }

  function renderDetail(id, scroll) {
    var box = $('detail');
    var s = id && (state.fleet.instances || []).filter(function (x) { return x.id === id; })[0];
    if (!s) { box.classList.add('hidden'); box.dataset.id = ''; return; }
    box.classList.remove('hidden');
    var p = s.platform || {}, j = s.jvm || {}, t = s.tomcat || {}, d = s.jvmDetail;
    var heapMax = p.maxHeapMb || j.heapMaxMb, heapUsed = p.usedHeapMb || j.heapUsedMb;
    var ramUsedPct = p.machineRamMb && p.machineFreeRamMb !== null && p.machineFreeRamMb !== undefined ? 100 * (p.machineRamMb - p.machineFreeRamMb) / p.machineRamMb : null;
    var adv = s.advice || [];
    var head = '<div class="row" style="align-items:center"><div><h2 style="margin:0">' + ic('monitor') +
      '<a href="' + esc(s.ebxUrl) + '" target="_blank" rel="noopener" style="color:inherit" translate="no">' + esc(nm(s.id)) + '</a> ' + chip(s.environment, 'envtag') + ' ' + chip(s.overall) + '</h2>' +
      '<div class="hint">Checked ' + ago(s.collectedAt) + ' · took ' + esc(s.cycleMs) + ' ms' + (s.dataCollectedAt ? ' · data checked ' + ago(s.dataCollectedAt) : '') + '</div></div>' +
      '<div class="auto"><button class="secondary" id="aiOne">' + ic('spark', 'sm') + 'AI summary</button></div><div class="auto"><button class="secondary" id="closeDetail">Close</button></div></div>';

    var secs = [];
    function sec(key, span, icon, title, body, extra) {
      secs.push('<section class="panel tile span-' + span + '" data-key="' + key + '"><div class="th"><h3>' + ic(icon, 'sm') + esc(title) + '</h3>' + (extra || '') + grip() + '</div>' + body + '</section>');
    }
    sec('platform', 4, 'box', 'Platform', '<div class="facts">' +
      fact('layers', 'EBX version', p.ebxVersion) + fact('globe', 'Application server', p.tomcatVersion) + fact('coffee', 'Java', p.javaVersion ? p.javaVersion + (p.javaVendor ? ' (' + p.javaVendor + ')' : '') : null) +
      fact('monitor', 'Operating system', p.os) + fact('cpu', 'Processors', p.cpus) + fact('clock', 'Running since', p.startTime ? time(p.startTime) : null) +
      fact('timer', 'Uptime', p.uptimeSeconds ? dur(p.uptimeSeconds) : null) + fact('hash', 'Process id', p.pid) + '</div>');
    sec('memory', 4, 'mem', 'Memory',
      ring(heapMax ? 100 * heapUsed / heapMax : null, 'Heap ' + gb(heapUsed) + ' of ' + gb(heapMax), 'Allocated max heap (-Xmx) ' + gb(heapMax) + (p.committedHeapMb ? ' · committed ' + gb(p.committedHeapMb) : '')) +
      ring(j.oldGenAfterGcPercent, 'After garbage collection', 'Old generation still in use after the last GC: the real memory pressure') +
      ring(ramUsedPct, 'Machine RAM ' + gb(p.machineRamMb), p.machineFreeRamMb ? gb(p.machineFreeRamMb) + ' free' + (p.systemLoad ? ' · load ' + p.systemLoad.toFixed(2) : '') : 'not available'));
    sec('activity', 4, 'pulse', 'Activity', '<div class="facts">' +
      fact('cpu', 'JVM CPU', pct(j.cpuPercent)) + fact('refresh', 'GC time (last interval)', pct(j.gcTimePercent)) + fact('flow', 'Threads', j.threads) +
      fact('alert', 'Deadlocked threads', j.deadlocked) + fact('server', srvName(s) + ' threads busy', j.tomcatBusyThreads !== null && j.tomcatBusyThreads !== undefined ? j.tomcatBusyThreads + (j.tomcatMaxThreads ? ' of ' + j.tomcatMaxThreads : '') : null) +
      fact('globe', 'Requests (last interval)', t.enabled ? t.requests : null) + fact('warn', 'HTTP 5xx / 4xx', t.enabled ? t.errors5xx + ' / ' + t.errors4xx : null) +
      fact('file', 'Log errors (last interval)', s.logs && s.logs.enabled ? s.logs.errors : null) + '</div>');
    sec('attention', 12, 'alert', 'What needs attention', adv.length ? adv.map(function (a) {
      return '<div class="adv"><span class="ic ' + esc(a.level) + '">' + ic(a.level === 'INFO' ? 'info' : 'alert') + '</span><div><b>' + esc(a.reason) + '</b>' + (a.fix ? '<div class="fix">' + ic('check', 'sm') + ' ' + esc(a.fix) + '</div>' : '') + '</div></div>';
    }).join('') : '<div class="allgood">' + ic('check') + ' Nothing to fix. Everything on this environment looks as expected.</div>');
    sec('trends', 12, 'chart', 'Live trends', '<div class="hint" style="margin:-4px 0 10px">Moves with every check. Click a chart to enlarge it; drag its handle to reorder.</div><div class="charts" data-sort="charts">' +
      CHARTS.map(function (c) { return '<div class="chart" data-key="' + c[1] + '" data-metric="' + c[1] + '" data-title="' + esc(c[0]) + '" data-unit="' + esc(c[2]) + '"><div class="t"><span>' + esc(c[0]) + '</span><span class="tv"><b id="v-' + c[1] + '">-</b>' + grip() + '</span></div><svg id="c-' + c[1] + '"></svg></div>'; }).join('') + '</div>',
      '<div class="charttools" id="ranges">' + RANGES.map(function (r) { return '<button data-range="' + r[0] + '" class="' + (state.range === r[0] ? 'on' : '') + '">' + r[1] + '</button>'; }).join('') + '</div>');

    if (s.edition === 'full') {
      var rowsHtml = (s.checks || []).map(function (c) {
        return '<tr><td><b>' + esc(c.table.replace('/root/', '')) + '</b><div class="hint">' + esc(c.dataspace) + ' / ' + esc(c.dataset) + ' · ' + esc(c.table) + '</div></td>' +
          '<td>' + statusChip(c.status === 'OK' ? 'OK' : c.status, s, 'data:' + c.subject) + (c.error ? '<div class="hint">' + esc(c.error) + '</div>' : '') + '</td>' +
          '<td class="right">' + num(c.rows) + '</td><td>' + (c.ageSeconds === null ? '-' : dur(c.ageSeconds) + (c.ageApproximate ? ' (est.)' : '')) + (c.freshnessLimitSeconds ? ' <span class="muted">/ ' + dur(c.freshnessLimitSeconds) + '</span>' : '') + '</td>' +
          '<td class="right">' + (c.baseline ? num(Math.round(c.baseline)) : '-') + '</td><td>' + changeBar(c.rows, c.baseline) + '</td></tr>';
      }).join('');
      sec('data', 12, 'shield', 'Business data health', s.dataNote ? '<div class="muted">' + esc(s.dataNote) + '</div>' : rowsHtml ? '<div class="scrollx"><table><thead><tr><th>Data</th><th>Status</th><th class="right">Records</th><th>Last change / limit</th><th class="right">24 h average</th><th>Change</th></tr></thead><tbody>' + rowsHtml + '</tbody></table></div>'
        : '<div class="muted">No data chosen yet. <a href="#config" data-goto="data">Choose data</a>.</div>');
      if (d) {
        sec('pools', 4, 'mem', 'Memory pools', memoryPools(d.pools || []));
        var gcs = d.collectors || [];
        sec('gc', 4, 'refresh', 'Garbage collectors and classes', (gcs.length ? '<div class="mhead"><span>Time spent collecting</span></div>' + hbars(gcs.map(function (g) {
          return { label: g.name.replace(/^G1 /, ''), value: g.timeMs || 0, color: 'var(--blue)', text: num(g.timeMs) + ' ms <span class="muted">· ' + num(g.count) + ' runs</span>' };
        })) : '') + '<div class="facts" style="margin-top:12px">' +
          fact('box', 'Classes loaded', num(d.classesLoaded)) + fact('flow', 'Peak / daemon threads', (d.peakThreads || '-') + ' / ' + (d.daemonThreads || '-')) +
          fact('file', 'Open files', d.openFiles !== null ? num(d.openFiles) + (d.maxFiles ? ' of ' + num(d.maxFiles) : '') : null) + fact('server', 'Active web sessions', d.activeSessions) + '</div>');
        sec('requests', 4, 'globe', srvName(s) + ' requests and pools', tomcatPools(d.requests || [], d.connectionPools || []));
      }
    }

    var timings = s.timings || {};
    var slowMs = (state.fleet && state.fleet.slowCheckMs) || 10000;
    var maxMs = Math.max.apply(null, Object.keys(timings).map(function (k) { return timings[k]; }).concat([1]));
    sec('timings', 6, 'timer', 'How long each check took', '<div class="timings">' + Object.keys(timings).map(function (k) {
      var ms = timings[k], slow = ms > slowMs;
      return '<span class="k">' + (slow ? ic('warn', 'sm') + ' ' : '') + esc(k) + '</span><span class="bar' + (slow ? ' slow' : '') + '"><i style="width:' + Math.max(2, 100 * ms / maxMs).toFixed(1) + '%"></i></span><span class="v' + (slow ? ' slow' : '') + '">' + (ms >= 1000 ? (ms / 1000).toFixed(1) + ' s' : ms + ' ms') + '</span>';
    }).join('') + '</div><div class="hint" style="margin-top:8px">Every call has a time limit, so EBX is never kept busy. Anything slower than ' + Math.round(slowMs / 1000) + ' s raises a warning.</div>');

    if (state.me.admin) sec('diag', 6, 'cpu', 'Diagnostics', diagBody(s));
    if (s.logs && s.logs.lastError) sec('lasterror', 6, 'file', 'Last error in the EBX logs', '<div class="mono logline">' + esc(s.logs.lastError) + '</div>');
    // frame refresh: the panel is built once per environment; afterwards only the sections that changed are replaced,
    // and never one being worked in (a date being picked in Log files, a list open, text selected)
    var sort = 'detail-' + (s.edition === 'full' ? 'full' : 'lite');
    var grid = box.querySelector(':scope > .dgrid');
    var fresh = box.dataset.id !== s.id || !grid || grid.dataset.sort !== sort;
    if (fresh) {
      box.innerHTML = '<div class="panel"><div id="dHead"></div><div id="aiOneOut" class="ai hidden" style="margin-top:12px"></div></div>' +
        '<div class="dgrid" data-sort="' + sort + '"></div>';
      box.dataset.id = s.id;
      grid = box.querySelector(':scope > .dgrid');
    }
    swap($('dHead'), head);
    patch(grid, secs.join(''), function (el) {
      // charts inside a section that was put in: their own order and handles
      el.querySelectorAll('[data-sort]').forEach(applyOrder);
    });
    // handlers: plain assignments, so wiring again after a refresh never doubles them
    $('aiOne').onclick = function () { aiSummary(s.id, $('aiOneOut')); };
    if (state.me.admin) wireDiag(s);
    $('closeDetail').onclick = function () { state.selected = null; renderEnvs(state.fleet.instances); renderDetail(null); };
    box.querySelectorAll('#ranges [data-range]').forEach(function (b) { b.onclick = function () { state.range = Number(b.dataset.range); renderDetail(s.id, false); }; });
    box.querySelectorAll('.chart').forEach(function (c) { c.onclick = function (e) { if (!e.target.closest('.grip') && !e.target.closest('.rsz')) openModal(s.id, c.dataset.metric, c.dataset.title, c.dataset.unit); }; });
    box.querySelectorAll('[data-goto]').forEach(function (a) { a.onclick = function () { state.cfgPane = a.dataset.goto; }; });
    loadCharts(s.id, fresh || scroll);
    if (scroll) box.scrollIntoView({ behavior: 'smooth' });
  }
  // Charts: on a refresh only the charts on screen ask the server for points; the others are marked and load when
  // they are scrolled into view. Fewer requests, same picture.
  function nearView(el) {
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.bottom > -150 && r.top < window.innerHeight + 150;
  }
  function loadCharts(id, all) {
    CHARTS.forEach(function (c) {
      var svg = $('c-' + c[1]);
      if (!svg) return;
      if (all || nearView(svg)) { svg._stale = false; loadChart(id, c[1], c[2]); } else svg._stale = true;
    });
  }
  window.addEventListener('scroll', function () {
    if (loadCharts.h || !state.selected) return;
    loadCharts.h = setTimeout(function () {
      loadCharts.h = null;
      CHARTS.forEach(function (c) { var svg = $('c-' + c[1]); if (svg && svg._stale && nearView(svg)) { svg._stale = false; loadChart(state.selected, c[1], c[2]); } });
    }, 200);
  }, { passive: true });

  // ------------------------------------------------------------------ charts: time axis always ends at "now", so the line scrolls
  function drawChart(svg, pts, minutes, unit, big) {
    var W = svg._w || svg.clientWidth || 300, H = svg._h || svg.clientHeight || 76;
    svg._w = svg._h = 0;
    var padL = big ? 52 : 4, padB = big ? 26 : 4, padT = 6, padR = big ? 14 : 4;
    var now = Date.now(), x0 = now - minutes * 60000;
    var main = drawChart.main || getComputedStyle(document.documentElement).getPropertyValue('--main').trim() || '#7F17FF';
    svg.setAttribute('viewBox', '0 0 ' + W + ' ' + H);
    if (!pts || !pts.length) { svg.innerHTML = '<text x="' + W / 2 + '" y="' + H / 2 + '" text-anchor="middle" fill="#909090" font-size="11">no data in this window</text>'; return; }
    var ys = pts.map(function (p) { return p[1]; });
    var yMax = Math.max.apply(null, ys) * 1.15 || 1;
    var X = function (t) { return padL + (t - x0) / (now - x0) * (W - padL - padR); };
    var Y = function (v) { return H - padB - v / yMax * (H - padB - padT); };
    var line = pts.filter(function (p) { return p[0] >= x0; }).map(function (p, i) { return (i ? 'L' : 'M') + X(p[0]).toFixed(1) + ' ' + Y(p[1]).toFixed(1); }).join(' ');
    var first = pts.filter(function (p) { return p[0] >= x0; })[0];
    var last = pts[pts.length - 1];
    var g = '';
    if (big) {
      for (var k = 0; k <= 4; k++) {
        var v = yMax * k / 4, y = Y(v);
        g += '<line x1="' + padL + '" x2="' + (W - padR) + '" y1="' + y + '" y2="' + y + '" stroke="#EEEEF2"/><text x="' + (padL - 6) + '" y="' + (y + 4) + '" text-anchor="end" font-size="11" fill="#909090">' + (v >= 100 ? Math.round(v) : v.toFixed(1)) + '</text>';
      }
      for (var m = 0; m <= 6; m++) {
        var tt = x0 + (now - x0) * m / 6, xx = X(tt), dt = new Date(tt);
        var lab = minutes > 1440 ? dt.toLocaleDateString() : dt.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
        g += '<text x="' + xx + '" y="' + (H - 6) + '" text-anchor="middle" font-size="11" fill="#909090">' + lab + '</text>';
      }
    }
    svg.innerHTML = g + (first ? '<path d="' + line + ' L' + X(last[0]).toFixed(1) + ' ' + (H - padB) + ' L' + X(first[0]).toFixed(1) + ' ' + (H - padB) + ' Z" fill="' + main + '" fill-opacity=".10"/>' : '') +
      '<path d="' + line + '" fill="none" stroke="' + main + '" stroke-width="' + (big ? 2 : 1.6) + '"/>' +
      '<circle cx="' + X(last[0]).toFixed(1) + '" cy="' + Y(last[1]).toFixed(1) + '" r="3" fill="' + main + '"/>';
    svg._pts = pts; svg._X = X; svg._Y = Y; svg._unit = unit;
  }
  // chart repaints are gathered and done in one animation frame: every size is read first, then every chart drawn,
  // so the browser lays the page out once instead of once per chart
  var paintQueue = {};
  function paintChart(metric, pts, unit) {
    if (!$('c-' + metric)) return;
    var first = !Object.keys(paintQueue).length;
    paintQueue[metric] = [pts, unit];
    if (first) requestAnimationFrame(flushPaints);
  }
  function flushPaints() {
    var q = paintQueue; paintQueue = {};
    var jobs = Object.keys(q).map(function (metric) { return { metric: metric, svg: $('c-' + metric), pts: q[metric][0], unit: q[metric][1] }; })
      .filter(function (j) { return j.svg; });
    jobs.forEach(function (j) { j.svg._w = j.svg.clientWidth; j.svg._h = j.svg.clientHeight; });   // reads
    drawChart.main = getComputedStyle(document.documentElement).getPropertyValue('--main').trim();
    jobs.forEach(function (j) {                                                                     // writes
      drawChart(j.svg, j.pts, state.range, j.unit, false);
      if (j.pts && j.pts.length) { var v = $('v-' + j.metric), t = (Math.round(j.pts[j.pts.length - 1][1] * 10) / 10) + j.unit; if (v.textContent !== t) v.textContent = t; }
    });
    drawChart.main = null;
  }
  function redrawCharts() {
    CHARTS.forEach(function (c) { var hit = state.cache[state.selected + '|' + c[1] + '|' + state.range]; if (hit) paintChart(c[1], hit, c[2]); });
  }
  function loadChart(id, metric, unit) {
    var ck = id + '|' + metric + '|' + state.range;
    if (state.cache[ck]) paintChart(metric, state.cache[ck], unit);
    api('GET', 'api/v1/instances/' + encodeURIComponent(id) + '/series?minutes=' + state.range + '&metric=' + metric).then(function (pts) {
      state.cache[ck] = pts;
      if (!drag) paintChart(metric, pts, unit);
    }).catch(function () { });
  }
  function openModal(id, metric, title, unit) {
    var m = $('modal');
    m.classList.remove('hidden');
    $('mTitle').textContent = title + ' · ' + id;
    var draw = function () {
      api('GET', 'api/v1/instances/' + encodeURIComponent(id) + '/series?minutes=' + state.range + '&metric=' + metric).then(function (pts) { drawChart($('mChart'), pts, state.range, unit, true); });
    };
    $('mRanges').innerHTML = RANGES.map(function (r) { return '<button data-r="' + r[0] + '" class="' + (state.range === r[0] ? 'on' : '') + '">' + r[1] + '</button>'; }).join('');
    document.querySelectorAll('#mRanges [data-r]').forEach(function (b) {
      b.onclick = function () { state.range = Number(b.dataset.r); document.querySelectorAll('#mRanges button').forEach(function (x) { x.classList.toggle('on', x === b); }); draw(); };
    });
    draw();
    clearInterval(state.modalTimer);
    state.modalTimer = setInterval(draw, Math.max(3000, ((state.fleet && state.fleet.interval) || 5) * 1000));
  }
  $('mClose').onclick = function () { $('modal').classList.add('hidden'); clearInterval(state.modalTimer); $('tip').classList.add('hidden'); if (state.selected) renderDetail(state.selected, false); };
  $('mChart').addEventListener('mousemove', function (e) {
    var svg = $('mChart'), pts = svg._pts;
    if (!pts || !pts.length) return;
    var r = svg.getBoundingClientRect(), x = (e.clientX - r.left) * (svg.viewBox.baseVal.width / r.width);
    var best = pts[0];
    pts.forEach(function (p) { if (Math.abs(svg._X(p[0]) - x) < Math.abs(svg._X(best[0]) - x)) best = p; });
    var tip = $('tip');
    tip.classList.remove('hidden');
    tip.textContent = new Date(best[0]).toLocaleString() + '  ·  ' + (Math.round(best[1] * 10) / 10) + svg._unit;
    tip.style.left = (e.clientX + 12) + 'px';
    tip.style.top = (e.clientY - 30) + 'px';
  });
  $('mChart').addEventListener('mouseleave', function () { $('tip').classList.add('hidden'); });

  function aiSummary(instance, out) {
    out.classList.remove('hidden');
    out.textContent = 'Preparing summary...';
    api('GET', 'api/v1/ai/summary' + (instance ? '?instance=' + encodeURIComponent(instance) : '')).then(function (r) {
      out.textContent = r.summary + '\n\n— ' + (r.source === 'built-in' ? 'built-in summary (no AI provider configured or budget reached)' : r.source);
    }).catch(function (e) { out.textContent = 'Summary failed: ' + e.message; });
  }

  function fillInstanceSelects(list) {
    ['alertInstance', 'evInstance'].forEach(function (sid) {
      // rebuilt only when the environments change, and not while the list is open or in use
      var sel = $(sid), cur = sel.value, html = '<option value="">All</option>' + list.map(envOpt).join('');
      if (sel._src === html || document.activeElement === sel) return;
      sel.innerHTML = html;
      sel._src = html;
      sel.value = cur;
    });
  }

  // ------------------------------------------------------------------ alerts
  function loadAlerts() {
    var q = 'api/v1/alerts?status=' + $('alertStatus').value + ($('alertInstance').value ? '&instance=' + encodeURIComponent($('alertInstance').value) : '');
    api('GET', q).then(function (rows) {
      $('alertRows').innerHTML = rows.length ? rows.map(function (a) {
        return '<tr><td>' + chip(a.severity) + (a.status !== 'OPEN' ? ' ' + chip(a.status) : '') + '</td><td translate="no">' + esc(nm(a.instance)) + '</td>' +
          '<td><b>' + esc(a.title) + '</b><div class="muted">' + esc(a.detail) + '</div><div class="hint">' + esc(a.ruleKey) + ' · ' + esc(a.id) + (a.suppressedBy ? ' · known issue ' + esc(a.suppressedBy) : '') + '</div>' +
          '<div class="ai hidden" id="ex-' + esc(a.id) + '" style="margin-top:8px"></div></td>' +
          '<td>' + time(a.firstSeen) + '</td><td>' + ago(a.lastSeen) + '</td><td>' + esc(a.occurrences) + '</td>' +
          '<td><button class="secondary small" data-explain="' + esc(a.id) + '">' + ic('spark', 'sm') + 'Explain</button></td></tr>';
      }).join('') : '<tr><td colspan="7" class="empty">' + ic('check') + ' No alerts</td></tr>';
      document.querySelectorAll('[data-explain]').forEach(function (b) {
        b.onclick = function () {
          var out = $('ex-' + b.dataset.explain);
          out.classList.remove('hidden');
          out.textContent = 'Explaining...';
          api('GET', 'api/v1/ai/explain/' + encodeURIComponent(b.dataset.explain)).then(function (r) { out.textContent = r.summary || r.error; }).catch(function (e) { out.textContent = e.message; });
        };
      });
    }).catch(function (e) { toast(e.message, true); });
  }
  $('alertStatus').onchange = loadAlerts;
  $('alertInstance').onchange = loadAlerts;
  $('aiFleet').onclick = function () { aiSummary($('alertInstance').value, $('aiFleetOut')); };

  // ------------------------------------------------------------------ events
  // events: one page at a time (10, 50 or 100 rows); administrators can delete selected, similar or all matching events
  var ev = { page: 1, size: Number(store('obs.evSize')) || 50, pages: 1, total: 0, rows: [], selected: {} };
  if ([10, 50, 100].indexOf(ev.size) < 0) ev.size = 50;
  $('evSize').value = String(ev.size);
  function evFilter() {
    return { q: $('evQ').value, instance: $('evInstance').value, level: $('evLevel').value, hours: Number($('evHours').value), includeIgnored: $('evIgnored').checked };
  }
  function evSelectedIds() { return Object.keys(ev.selected).map(Number); }
  function evSelBar() {
    var n = evSelectedIds().length;
    $('evSelBar').classList.toggle('hidden', !n);
    $('evSelCount').textContent = n === 1 ? '1 selected' : n + ' selected';
    var boxes = document.querySelectorAll('#evRows input[data-ev]');
    var on = Array.prototype.filter.call(boxes, function (b) { return b.checked; }).length;
    $('evAll').checked = boxes.length > 0 && on === boxes.length;
    $('evAll').indeterminate = on > 0 && on < boxes.length;
  }
  function loadEvents(page) {
    if (page) ev.page = page;
    var f = evFilter();
    var p = new URLSearchParams({ q: f.q, instance: f.instance, level: f.level, hours: f.hours, includeIgnored: f.includeIgnored, page: ev.page, size: ev.size });
    api('GET', 'api/v1/events/page?' + p.toString()).then(function (r) {
      ev.rows = r.rows || []; ev.total = r.total || 0; ev.page = r.page || 1; ev.pages = Math.max(1, Math.ceil(ev.total / (r.size || ev.size)));
      var admin = state.me.admin;
      $('evRows').innerHTML = ev.rows.length ? ev.rows.map(function (e) {
        return '<tr' + (ev.selected[e.id] ? ' class="sel"' : '') + '>' + (admin ? '<td class="evck"><input type="checkbox" data-ev="' + esc(e.id) + '"' + (ev.selected[e.id] ? ' checked' : '') + '></td>' : '') +
          '<td style="white-space:nowrap">' + time(e.ts) + '</td><td translate="no">' + esc(nm(e.instance)) + '</td><td>' + chip(e.level) + (e.ignoredBy ? '<div class="hint">known ' + esc(e.ignoredBy) + '</div>' : '') + '</td>' +
          '<td>' + esc(e.source) + '<div class="hint">' + esc(e.category) + '</div></td><td class="msg">' + esc(e.message) + '</td>' +
          '<td>' + (admin && !e.ignoredBy ? '<button class="secondary small" data-known="' + esc(e.id) + '">Known issue</button>' : '') + '</td></tr>';
      }).join('') : '<tr><td colspan="7" class="empty">No events in this window</td></tr>';
      var from = ev.total ? (ev.page - 1) * ev.size + 1 : 0, to = Math.min(ev.total, ev.page * ev.size);
      $('evTotal').textContent = ev.total ? from + '–' + to + ' of ' + ev.total + ' events' : '';
      $('evPageInfo').textContent = 'Page ' + ev.page + ' of ' + ev.pages;
      $('evFirst').disabled = $('evPrev').disabled = ev.page <= 1;
      $('evNext').disabled = $('evLast').disabled = ev.page >= ev.pages;
      $('evDelAll').disabled = !ev.total;
      document.querySelectorAll('#evRows input[data-ev]').forEach(function (b) {
        b.onchange = function () {
          if (b.checked) ev.selected[b.dataset.ev] = true; else delete ev.selected[b.dataset.ev];
          b.closest('tr').classList.toggle('sel', b.checked);
          evSelBar();
        };
      });
      evSelBar();
      document.querySelectorAll('[data-known]').forEach(function (b) {
        b.onclick = function () {
          var e = ev.rows.filter(function (r) { return String(r.id) === b.dataset.known; })[0];
          var first = (e.message || '').split('\n')[0];
          $('kText').value = first.length > 120 ? first.substring(0, 120) : first;
          $('kSource').value = e.source || '';
          $('kScope').value = e.instance || '*';
          location.hash = '#known';
        };
      });
    }).catch(function (e) { toast(e.message, true); });
  }
  function evDelete(body, what) {
    var dry = Object.assign({}, body, { dryRun: true });
    api('POST', 'api/v1/admin/events/delete', dry).then(function (r) {
      if (!r.count) { toast('Nothing to delete'); return; }
      if (!confirm('Delete ' + r.count + (r.count === 1 ? ' event' : ' events') + ' (' + what + ')? This cannot be undone.')) return;
      return api('POST', 'api/v1/admin/events/delete', body).then(function (d) {
        toast(d.deleted + (d.deleted === 1 ? ' event deleted' : ' events deleted'));
        ev.selected = {};
        loadEvents();
      });
    }).catch(function (e) { toast(e.message, true); });
  }
  $('evAll').onchange = function () {
    var on = $('evAll').checked;
    document.querySelectorAll('#evRows input[data-ev]').forEach(function (b) {
      b.checked = on;
      if (on) ev.selected[b.dataset.ev] = true; else delete ev.selected[b.dataset.ev];
      b.closest('tr').classList.toggle('sel', on);
    });
    evSelBar();
  };
  $('evDelSel').onclick = function () { evDelete({ ids: evSelectedIds(), similar: false }, 'the selected ones'); };
  $('evDelSim').onclick = function () { evDelete({ ids: evSelectedIds(), similar: true }, 'the selected ones and all similar events: same environment, source and level, same message apart from numbers'); };
  $('evDelAll').onclick = function () { evDelete(Object.assign({ matching: true }, evFilter()), 'all events matching this search'); };
  $('evSize').onchange = function () { ev.size = Number($('evSize').value); store('obs.evSize', String(ev.size)); loadEvents(1); };
  $('evFirst').onclick = function () { loadEvents(1); };
  $('evPrev').onclick = function () { loadEvents(Math.max(1, ev.page - 1)); };
  $('evNext').onclick = function () { loadEvents(Math.min(ev.pages, ev.page + 1)); };
  $('evLast').onclick = function () { loadEvents(ev.pages); };
  $('evSearch').onclick = function () { ev.selected = {}; loadEvents(1); };
  $('evQ').addEventListener('keydown', function (e) { if (e.key === 'Enter') { ev.selected = {}; loadEvents(1); } });

  // ------------------------------------------------------------------ known issues
  function loadKnown() {
    api('GET', 'api/v1/ignore-rules?q=' + encodeURIComponent($('kSearch').value)).then(function (r) {
      var counts = r.absorbed24h || {};
      $('kRows').innerHTML = r.rules.length ? r.rules.map(function (k) {
        return '<tr><td>' + chip(k.state) + '</td><td class="msg">' + esc(k.text) + '<div class="hint">' + esc(k.type) + ' · ' + esc(k.id) + '</div></td>' +
          '<td>' + esc(k.scope) + '<div class="hint">' + esc(k.source || 'any source') + '</div></td><td>' + esc(k.action) + '</td>' +
          '<td>' + esc(k.owner) + '<div class="hint">' + esc(k.reason) + '</div></td><td>' + esc(k.expires) + '</td><td class="right">' + esc(counts[k.id] || 0) + '</td>' +
          '<td>' + (state.me.admin ? '<button class="danger small" data-rm="' + esc(k.id) + '">' + ic('trash', 'sm') + '</button>' : '') + '</td></tr>';
      }).join('') : '<tr><td colspan="8" class="empty">No known-issue rules</td></tr>';
      document.querySelectorAll('[data-rm]').forEach(function (b) {
        b.onclick = function () { api('DELETE', 'api/v1/ignore-rules/' + encodeURIComponent(b.dataset.rm)).then(function () { toast('Rule removed'); loadKnown(); }).catch(function (e) { toast(e.message, true); }); };
      });
    }).catch(function (e) { toast(e.message, true); });
    if (state.me.admin) loadProposals();
  }
  function ruleForm() {
    return { text: $('kText').value, type: $('kType').value, action: $('kAction').value, scope: $('kScope').value,
      source: $('kSource').value, owner: $('kOwner').value, reason: $('kReason').value, expires: $('kExpires').value };
  }
  $('kSearch').addEventListener('input', function () { clearTimeout(loadKnown.h); loadKnown.h = setTimeout(loadKnown, 250); });
  $('kAdd').onclick = function () {
    api('POST', 'api/v1/ignore-rules', ruleForm()).then(function (r) { toast('Rule ' + r.id + ' added'); $('kText').value = ''; $('kReason').value = ''; $('kMsg').textContent = ''; loadKnown(); })
      .catch(function (e) { $('kMsg').textContent = e.message; toast('Rule not added', true); });
  };
  $('kTryBtn').onclick = function () {
    api('POST', 'api/v1/ignore-rules/test', { text: $('kTry').value, source: $('kSource').value, instance: $('kScope').value === '*' ? '' : $('kScope').value })
      .then(function (r) { $('kMsg').textContent = r.matched ? 'Matched by rule ' + r.rule + ' (' + r.action + ')' : 'No active rule matches this text.'; })
      .catch(function (e) { $('kMsg').textContent = e.message; });
  };
  (function () { var d = new Date(); d.setDate(d.getDate() + 90); $('kExpires').value = d.toISOString().substring(0, 10); })();
  function loadProposals() {
    api('GET', 'api/v1/proposals').then(function (rows) {
      $('pRows').innerHTML = rows.length ? rows.map(function (p) {
        var r = {}; try { r = JSON.parse(p.payload); } catch (e) { }
        return '<tr><td>' + time(p.ts) + '</td><td>' + esc(p.client) + '</td><td class="msg">' + esc(r.match && r.match.text) + '<div class="hint">' + esc(r.action) + ' · scope ' + esc(r.scope) + ' · until ' + esc(r.expires) + ' · ' + esc(r.reason) + '</div></td>' +
          '<td style="white-space:nowrap"><button class="small" data-ap="' + esc(p.id) + '">Approve</button> <button class="secondary small" data-rj="' + esc(p.id) + '">Reject</button></td></tr>';
      }).join('') : '<tr><td colspan="4" class="empty">No pending proposals</td></tr>';
      document.querySelectorAll('[data-ap]').forEach(function (b) { b.onclick = function () { api('POST', 'api/v1/proposals/' + b.dataset.ap + '/approve').then(function () { toast('Approved'); loadKnown(); }).catch(function (e) { toast(e.message, true); }); }; });
      document.querySelectorAll('[data-rj]').forEach(function (b) { b.onclick = function () { api('POST', 'api/v1/proposals/' + b.dataset.rj + '/reject').then(function () { toast('Rejected'); loadKnown(); }).catch(function (e) { toast(e.message, true); }); }; });
    }).catch(function () { });
  }

  // ------------------------------------------------------------------ configuration
  function cfgPane(name) {
    state.cfgPane = name;
    document.querySelectorAll('#cfgNav [data-cfg]').forEach(function (b) { b.classList.toggle('on', b.dataset.cfg === name); });
    document.querySelectorAll('[data-cfgpane]').forEach(function (p) { p.classList.toggle('hidden', p.dataset.cfgpane !== name); });
    if (name === 'data' && state.cfg && state.cfg.edition === 'full') pickerInit();
    if (name === 'file' && !$('raw').value) $('rawLoad').click();
    if (name === 'secrets') loadSecrets();
    if (name === 'server') loadServer();
  }
  document.querySelectorAll('#cfgNav [data-cfg]').forEach(function (b) { b.onclick = function () { cfgPane(b.dataset.cfg); }; });
  document.addEventListener('click', function (e) { var a = e.target.closest('[data-goto]'); if (a) { state.cfgPane = a.dataset.goto; if (state.tab === 'config') cfgPane(a.dataset.goto); } });

  function val(id) { return $(id).value.trim(); }
  function saveValues(values, msg) {
    return api('PUT', 'api/v1/config/values', values).then(function (r) { toast(msg || 'Saved'); renderWarnings(r.warnings || []); loadConfig(); loadFleet(); })
      .catch(function (e) { toast(e.message, true); });
  }

  function loadConfig() {
    api('GET', 'api/v1/config').then(function (c) {
      state.cfg = c;
      learnNames(c.instances);
      $('cfgFile').textContent = 'File: ' + c.file + ' · store: ' + c.store;
      // environments
      $('cfgEnvs').innerHTML = c.instances.length ? c.instances.map(function (i) {
        var paths = (i.paths || []).map(function (p) {
          return '<div class="' + (p.reachable ? 'pathok' : 'pathbad') + '" title="' + esc(p.path) + '">' + ic(p.reachable ? 'check' : 'warn', 'sm') + esc(p.what) + (p.reachable ? '' : ': not reachable') + '</div>';
        }).join('');
        return '<tr><td><b translate="no">' + esc(i.label || i.id) + '</b>' + (i.label && i.label !== i.id ? '<div class="hint" translate="no">id ' + esc(i.id) + '</div>' : '') + (i.enabled ? '' : ' ' + chip('disabled')) + '</td><td>' + chip(i.environment, 'envtag') + '</td><td><a href="' + esc(i.baseUrl) + '/ebx/" target="_blank" rel="noopener">' + esc(i.baseUrl) + '</a></td>' +
          '<td>' + esc(i.user || '-') + '<div class="hint">' + esc(i.password) + '</div></td><td>' + (paths || '<span class="muted">none</span>') + '</td>' +
          '<td>' + (i.databaseMonitored ? esc(i.databaseSource) + '<div class="hint">' + esc(i.databaseUrl || i.ebxProperties || '') + '</div>' : chip('not monitored')) + '</td>' +
          '<td>' + (i.jmxEnabled ? 'JMX ' + (i.jmxLocal ? 'local' + (i.jmxLocalMatch ? ' (' + esc(i.jmxLocalMatch) + (i.jmxLocalHttpPort ? ', http ' + esc(i.jmxLocalHttpPort) : '') + ')' : '') : esc(i.jmxUrl || ((i.jmxHost || 'localhost') + ':' + (i.jmxPort || '')))) : '<span class="muted">JMX off</span>') + '</td>' +
          '<td style="white-space:nowrap">' + (state.me.admin ? '<button class="secondary small" data-edit="' + esc(i.id) + '">' + ic('edit', 'sm') + 'Edit</button> <button class="danger small" data-del="' + esc(i.id) + '">' + ic('trash', 'sm') + '</button>' : '') + '</td></tr>';
      }).join('') : '<tr><td colspan="8" class="empty">No environments configured</td></tr>';
      document.querySelectorAll('[data-edit]').forEach(function (b) { b.onclick = function () { openWizard(c.instances.filter(function (i) { return i.id === b.dataset.edit; })[0]); }; });
      document.querySelectorAll('[data-del]').forEach(function (b) {
        b.onclick = function () {
          if (!confirm('Remove environment ' + b.dataset.del + ' from monitoring? Its history stays in the store.')) return;
          api('DELETE', 'api/v1/config/instances/' + encodeURIComponent(b.dataset.del)).then(function () { toast('Removed'); loadConfig(); loadFleet(); }).catch(function (e) { toast(e.message, true); });
        };
      });
      renderChecks(c);
      // alerts
      var a = c.alerts;
      $('cfgRouting').innerHTML = (a.routing || []).map(function (r, n) {
        var sel = function (k, v) { return '<select data-r="' + n + '" data-k="' + k + '">' + ['email', 'email,webhook', 'webhook', 'none'].map(function (o) { return '<option' + (o === (v || 'email') ? ' selected' : '') + '>' + o + '</option>'; }).join('') + '</select>'; };
        return '<tr data-env="' + esc(r.environment) + '"><td>' + chip(r.environment, 'envtag') + '</td><td>' + esc((r.instances || []).join(', ') || '-') + '</td>' +
          '<td>' + sel('critical', r.critical) + '</td><td><input data-r="' + n + '" data-k="critical-email" value="' + esc(r.criticalEmail || '') + '" placeholder="' + esc(a.criticalEmail || 'default') + '"></td>' +
          '<td>' + sel('warning', r.warning) + '</td><td><input data-r="' + n + '" data-k="warning-email" value="' + esc(r.warningEmail || '') + '" placeholder="' + esc(a.warningEmail || 'default') + '"></td></tr>';
      }).join('');
      $('mHost').value = a.smtpHost || ''; $('mPort').value = a.smtpPort || ''; $('mFrom').value = a.smtpFrom || ''; $('mUser').value = a.smtpUser || '';
      $('mPwd').value = ''; $('mPwd').placeholder = a.smtpPassword && a.smtpPassword !== '(not set)' ? 'keep ' + a.smtpPassword : 'not set';
      $('mCrit').value = a.criticalEmail || ''; $('mWarn').value = a.warningEmail || ''; $('mDigest').value = a.digest || '';
      // monitoring
      $('edSel').value = c.edition === 'full' ? 'full' : 'lite';
      $('edHint').textContent = c.edition === 'full' ? 'Platform, application server and business data.' : 'Platform and application server: EBX, database ping, logs, JMX, failover.';
      $('iPlatform').value = c.interval || ''; setDataInterval(c.dataInterval);
      var t = c.thresholds || {};
      $('tSlow').value = t.slowCheck || ''; $('tHeapW').value = t.heapWarningPercent || ''; $('tHeapC').value = t.heapCriticalPercent || ''; $('tGc').value = t.gcTimePercent || '';
      $('tThreads').value = t.tomcatThreadsPercent || ''; $('t5xx').value = t.http5xxPercent || ''; $('tDb').value = t.dbSlow || '';
      $('dataEvery').textContent = dur(durSeconds(c.dataInterval) || 300);
      $('cfgMetrics').innerHTML = '<div>Prometheus: ' + (c.metrics.prometheus ? chip('on', 'OK') + ' <code>' + esc(location.origin) + '/actuator/prometheus</code>' : chip('off')) + '</div>' +
        '<div>OTLP push: ' + (c.metrics.otlp ? chip('on', 'OK') : chip('off')) + '</div><div class="hint">Works with Grafana, Datadog, Dynatrace, Splunk and Elastic.</div>';
      var fs = c.full || {};
      $('cfgFull').innerHTML = '<div class="facts">' + [['db', 'Deeper database checks', fs.deepDatabaseChecks], ['box', 'Archive to a database', fs.archive],
        ['bell', 'On-call (critical alerts)', fs.oncall], ['plug', 'Companion tools', fs.integrations]].map(function (r) { return fact(r[0], r[1], r[2]); }).join('') + '</div><div class="hint">Settings under obs.full.* in the properties file.</div>';
      // failover: policy, then one standby card per environment
      var fo = c.failover || {};
      $('foAfter').value = fo.afterFailures || 5; $('foCool').value = fo.cooldown || '';
      $('foWait').value = fo.activationTimeout || '';
      $('foLegacy').classList.toggle('hidden', !fo.legacy);
      renderStandbys(c.instances);
      $('foState').textContent = fo.automatic ? fo.automatic + (fo.automatic === 1 ? ' environment fails' : ' environments fail') + ' over automatically.'
        : 'No environment fails over automatically: standbys are activated with Activate now.';
      renderSso(c.sso || {});
      // AI
      var ai = c.ai;
      $('aiProv').value = ai.provider || 'none'; $('aiModel').value = ai.model || ''; $('aiEndpoint').value = ai.endpoint || '';
      $('aiKey').value = ''; $('aiKey').placeholder = ai.apiKey && ai.apiKey !== '(not set)' ? 'keep ' + ai.apiKey : 'not set';
      $('aiProxy').value = ai.proxy || ''; $('aiVer').value = ai.apiVersion || ''; $('aiTimeout').value = ai.timeout || ''; $('aiBudget').value = ai.dailyTokenBudget || '';
      $('aiLogs').checked = ai.allowLogText !== false; $('aiHeaders').value = ''; $('aiHeaders').placeholder = (ai.headers || []).length ? 'configured: ' + ai.headers.join(', ') + ' (type to replace)' : $('aiHeaders').placeholder;
      $('cfgMcp').innerHTML = '<div class="facts">' + fact('plug', 'MCP server', ai.mcpEnabled ? location.origin + (ai.mcpPath || '/mcp') : 'off') + fact('server', 'Clients', (ai.mcpClients || []).join(', ') || 'none') +
        fact('edit', 'Assistants may propose known issues', ai.writeTools ? 'yes (admin approves)' : 'no') + '</div>';
      renderWarnings(c.warnings || []);
      cfgPane(state.cfgPane || 'envs');
    }).catch(function (e) { toast(e.message, true); });
  }

  // environments dropdown for a data check: All environments, each environment, and the saved value if it is a list
  function envOptions(insts, cur) {
    cur = (cur || '*').trim();
    var all = (window.OBSF && OBSF.t('env.all')) || 'All environments';
    var list = [['*', all, 'env.all']].concat(insts.map(function (i) { return [i.id, (i.label || i.id) + (i.environment ? ' (' + i.environment + ')' : '')]; }));
    if (!list.some(function (o) { return o[0] === cur; })) list.push([cur, cur]);
    return list.map(function (o) { return '<option value="' + esc(o[0]) + '"' + (o[2] ? ' data-msg="' + o[2] + '"' : '') + (o[0] === cur ? ' selected' : '') + '>' + esc(o[1]) + '</option>'; }).join('');
  }

  // ---- memory pools: heap and non-heap, each pool on one line with a bar against its limit
  var POOL_ORDER = ['eden', 'survivor', 'old', 'tenured', 'metaspace', 'compressed class', 'codeheap'];
  function poolRank(name) {
    var n = name.toLowerCase();
    for (var i = 0; i < POOL_ORDER.length; i++) { if (n.indexOf(POOL_ORDER[i]) >= 0) return i; }
    return POOL_ORDER.length;
  }
  /** plain names for the JVM's memory pools; the technical name stays in the tooltip */
  function poolLabel(name) {
    var n = String(name || ''), l = n.toLowerCase();
    if (l.indexOf('eden') >= 0) return 'Eden (new objects)';
    if (l.indexOf('survivor') >= 0) return 'Survivor';
    if (l.indexOf('old') >= 0 || l.indexOf('tenured') >= 0) return 'Old generation';
    if (l.indexOf("'non-nmethods'") >= 0) return 'Code cache (JVM internals)';
    if (l.indexOf("'profiled nmethods'") >= 0) return 'Code cache (profiled code)';
    if (l.indexOf("'non-profiled nmethods'") >= 0) return 'Code cache (optimized code)';
    if (l.indexOf('compressed class') >= 0) return 'Class space';
    return n.replace(/^(G1|PS|ZGC|Shenandoah) /, '');
  }
  function memoryPools(pools) {
    if (!pools.length) return '<div class="muted">not available</div>';
    var groups = [['HEAP', 'Heap'], ['NON_HEAP', 'Non-heap']];
    return groups.map(function (g) {
      var list = pools.filter(function (m) { return (m.type || '').toUpperCase().replace('-', '_') === g[0]; })
        .sort(function (a, b) { return poolRank(a.name) - poolRank(b.name) || a.name.localeCompare(b.name); });
      if (!list.length) return '';
      var used = list.reduce(function (t, m) { return t + (m.usedMb || 0); }, 0);
      var PAL = ['var(--main)', 'var(--blue)', '#4DE1FF', '#E3A008', '#1F9D6B', '#D46C62', '#8A8A99'];
      var comp = list.map(function (m, i) { return [poolLabel(m.name), m.usedMb || 0, PAL[i % PAL.length]]; });
      return '<div class="mgroup"><div class="mhead"><span>' + g[1] + '</span><b>' + gb(used) + ' used</b></div>' +
        stackbar(comp, gb) + '<div class="legend mini">' + comp.map(function (x) { return '<span class="li"><i style="background:' + x[2] + '"></i><span>' + esc(x[0]) + '</span></span>'; }).join('') + '</div>' +
        list.map(function (m) {
          var bar = m.percent !== null && m.percent !== undefined
            ? '<span class="meter ' + level(m.percent) + '"><i style="width:' + Math.min(100, Math.max(1, m.percent)) + '%"></i></span>'
            : '<span class="nolimit">no limit</span>';
          var val = gb(m.usedMb) + (m.maxMb ? '<small>of ' + gb(m.maxMb) + '</small>' : '');
          return '<div class="mrow" title="' + esc(m.name) + '"><span class="mname">' + esc(poolLabel(m.name)) + '</span>' + bar +
            '<span class="mpct">' + (m.percent !== null && m.percent !== undefined ? pct(m.percent) : '') + '</span><span class="mval">' + val + '</span></div>';
        }).join('') + '</div>';
    }).join('');
  }

  // ---- the application server's name: Tomcat, JBoss or Liberty
  function srvName(s) { return (s && s.appServerName) || 'Tomcat'; }
  /** "Tomcat 10.1.28", "WildFly 36.0.0.Final", "Liberty 24.0.0.9", or the server name when the version is not known yet */
  function srvVersion(s) {
    var v = s && s.platform && s.platform.tomcatVersion;
    if (!v) return srvName(s);
    v = String(v).replace(/^Apache\s+/i, '').replace('/', ' ');
    return /^jboss$|^liberty$/i.test(v) ? srvName(s) : v;
  }
  /** "4/200" (busy of max), or "4" when the server sets no maximum (Liberty), or '' */
  function busyThreads(j) {
    if (j.tomcatBusyThreads === null || j.tomcatBusyThreads === undefined) return '';
    return j.tomcatBusyThreads + (j.tomcatMaxThreads ? '/' + j.tomcatMaxThreads : '');
  }
  // ---- application server: connectors (requests, error rate, times) and connection pools (one line per pool name)
  function connectorLabel(name) {
    var n = String(name || '').replace(/"/g, '');
    var m = /^(https?|ajp)-(?:nio2?|apr|bio)-(?:([\d.:a-f\[\]]+)-)?(\d+)$/i.exec(n);
    if (!m) return { title: n, sub: '' };
    return { title: m[1].toUpperCase() + ' ' + m[3], sub: m[2] ? m[2] : 'all addresses' };
  }
  function tomcatPools(requests, pools) {
    var html = '';
    if (requests.length) {
      html += '<div class="mhead"><span>Connectors</span></div>' + requests.map(function (r) {
        var l = connectorLabel(r.connector), req = r.requestCount || 0, err = r.errorCount || 0, hasErr = r.errorCount !== null && r.errorCount !== undefined;
        var rate = req ? 100 * err / req : 0;
        var avg = req && r.processingTimeMs !== null && r.processingTimeMs !== undefined ? Math.round(r.processingTimeMs / req) : null;
        return '<div class="conn' + (req ? ' withd' : ' quiet') + '">' +
          (req && hasErr ? '<div class="cd">' + donut([['Answered', req - err, COL.OK], ['Errors', err, rate >= 10 ? COL.CRITICAL : COL.WARNING]], Math.round(100 - rate) + '%', 'answered', 64) + '</div>' : '') +
          '<div class="cname"><b>' + esc(l.title) + '</b><span class="hint">' + esc(l.sub) + '</span></div>' +
          '<div class="cstats"><span><b>' + num(req) + '</b> requests</span>' +
          (hasErr ? '<span class="' + (rate >= 10 ? 'tcrit' : rate >= 2 ? 'twarn' : '') + '" title="' + num(err) + ' responses with status 400 or above"><b>' + (req ? (rate < 10 ? rate.toFixed(1) : Math.round(rate)) : 0) + ' %</b> errors</span>' : '') +
          (avg !== null ? '<span>avg <b>' + num(avg) + ' ms</b></span>' : '') +
          (r.maxTimeMs !== null && r.maxTimeMs !== undefined ? '<span>max <b>' + num(r.maxTimeMs) + ' ms</b></span>' : '') + '</div>' +
          (req && hasErr ? '<span class="meter ' + (rate >= 10 ? 'crit' : rate >= 2 ? 'warn' : '') + '" title="share of requests ending in an error"><i style="width:' + Math.min(100, Math.max(rate ? 1 : 0, rate)) + '%"></i></span>' : '') +
          '</div>';
      }).join('');
    }
    // the same pool appears once per web application that links it: show it once
    var byName = {};
    pools.forEach(function (c) {
      var k = c.name || '?', p = byName[k];
      if (!p) byName[k] = p = { name: k, active: null, idle: null, max: null, apps: 0 };
      p.apps++;
      ['active', 'idle', 'max'].forEach(function (f) { if (c[f] !== null && c[f] !== undefined) p[f] = Math.max(p[f] || 0, c[f]); });
    });
    var list = Object.keys(byName).map(function (k) { return byName[k]; })
      .sort(function (a, b) { return ((b.active || 0) / (b.max || 1)) - ((a.active || 0) / (a.max || 1)) || a.name.localeCompare(b.name); });
    if (list.length) {
      html += '<div class="mhead" style="margin-top:14px"><span>Connection pools</span><b>' + list.filter(function (p) { return p.active; }).length + ' of ' + list.length + ' in use</b></div>' +
        list.map(function (p) {
          var use = p.max ? 100 * (p.active || 0) / p.max : null;
          var notes = [];
          if (p.idle !== null) notes.push(p.idle + ' idle');
          if (p.apps > 1) notes.push('used by ' + p.apps + ' apps');
          return '<div class="mrow pool" title="' + esc(p.name) + '"><span class="mname">' + ic('db', 'sm') + '<span class="mtxt">' + esc(p.name.replace(/^jdbc\//, '')) +
            (notes.length ? '<span class="hint">' + notes.map(function (x) { return '<span>' + x + '</span>'; }).join(' · ') + '</span>' : '') + '</span></span>' +
            (use !== null ? '<span class="meter ' + level(use, 80, 95) + '"><i style="width:' + Math.min(100, use ? Math.max(1, use) : 0) + '%"></i></span>' : '<span class="nolimit">no limit</span>') +
            '<span class="mval">' + (p.active || 0) + '<small>of ' + (p.max !== null ? num(p.max) : '-') + '</small></span></div>';
        }).join('');
    }
    return html || '<div class="muted">not available</div>';
  }

  // data-health checks: inline edit
  // ---- business-critical data: edits are kept per row until saved, so nothing typed is lost when the list refreshes
  var CHECK_FIELDS = ['instances', 'freshness', 'volumeDeviation', 'minRows', 'maxRows'];
  var drafts = {};   // check key -> { field: typed value }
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
      maxRows: g('maxRows') !== '' ? Number(g('maxRows')) : null, dateField: k.dateField };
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
  $('cfgChecks').addEventListener('input', noteCheckEdit);
  $('cfgChecks').addEventListener('change', noteCheckEdit);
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
  $('chkSaveAll').onclick = function () { var l = dirtyChecks(); if (l.length) saveChecks(l); };
  $('chkUndo').onclick = function () { drafts = {}; renderChecks(state.cfg); };
  window.addEventListener('beforeunload', function (e) { if (dirtyChecks().length) { e.preventDefault(); e.returnValue = ''; } });

  function renderChecks(c) {
    // forget drafts of rows that are gone (removed here or in the settings file)
    var keys = {}; (c.checks || []).forEach(function (k) { keys[checkKey(k)] = 1; });
    Object.keys(drafts).forEach(function (key) { if (!keys[key]) delete drafts[key]; });
    $('cfgChecks').innerHTML = c.checks.length ? c.checks.map(function (k) {
      var ro = !state.me.admin ? ' disabled' : '';
      var v = function (f) { return esc(shown(k, f)); };
      return '<tr data-idx="' + k.index + '" data-key="' + esc(checkKey(k)) + '"><td><b>' + esc((k.table || '').replace('/root/', '')) + '</b><div class="hint">' + esc(k.dataspace) + ' / ' + esc(k.dataset) + ' · ' + esc(k.table) + '</div></td>' +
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
  function pickerInit() {
    var envs = state.cfg.instances.filter(function (i) { return i.enabled; });
    var sel = $('pkEnv'), cur = sel.value;
    sel.innerHTML = envs.map(envOpt).join('');
    if (cur) sel.value = cur;
    if (state.pick.env !== sel.value) { state.pick.env = sel.value; loadSpaces(null, $('pkSpaces'), 0); }
    renderBasket();
  }
  $('pkEnv').onchange = function () { state.pick = { env: $('pkEnv').value, space: null, set: null, chosen: state.pick.chosen }; $('pkSets').innerHTML = '<div class="empty">Pick a dataspace</div>'; $('pkTables').innerHTML = '<div class="empty">Pick a dataset</div>'; loadSpaces(null, $('pkSpaces'), 0); };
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
        return '<label class="node" style="cursor:pointer"><input type="checkbox" data-k="' + esc(k) + '"' + (on || already ? ' checked' : '') + (already ? ' disabled' : '') + '>' + ic('table', 'sm') + '<span>' + esc(t.label) + (already ? ' <span class="chip OK">watched</span>' : '') + '</span><small>' + esc(t.path) + '</small></label>';
      }).join('') : '<div class="empty">No table found</div>';
      document.querySelectorAll('#pkTables input[data-k]').forEach(function (cb) {
        cb.onchange = function () { if (cb.checked) state.pick.chosen[cb.dataset.k] = true; else delete state.pick.chosen[cb.dataset.k]; renderBasket(); };
      });
    }).catch(function (e) { $('pkTables').innerHTML = '<div class="empty">' + esc(e.message) + '</div>'; });
  }
  $('pkAll').onclick = function () { document.querySelectorAll('#pkTables input[data-k]:not(:disabled)').forEach(function (cb) { cb.checked = true; state.pick.chosen[cb.dataset.k] = true; }); renderBasket(); };
  function renderBasket() {
    var ks = Object.keys(state.pick.chosen);
    $('pkBasket').innerHTML = ks.map(function (k) { var p = k.split('|'); return '<span class="chip">' + ic('table', 'sm') + esc(p[0] + ' / ' + p[2]) + '<button data-unpick="' + esc(k) + '" title="Remove">×</button></span>'; }).join('');
    $('pkMsg').textContent = ks.length ? ks.length + ' table(s) selected' : 'Select tables on the right; you can pick from several dataspaces before saving.';
    document.querySelectorAll('[data-unpick]').forEach(function (b) { b.onclick = function () { delete state.pick.chosen[b.dataset.unpick]; renderBasket(); var cb = document.querySelector('#pkTables input[data-k="' + b.dataset.unpick.replace(/"/g, '\\"') + '"]'); if (cb) cb.checked = false; }; });
  }
  $('pkClear').onclick = function () { state.pick.chosen = {}; renderBasket(); document.querySelectorAll('#pkTables input[data-k]:not(:disabled)').forEach(function (cb) { cb.checked = false; }); };
  $('pkSave').onclick = function () {
    var ks = Object.keys(state.pick.chosen);
    if (!ks.length) { toast('Select at least one table', true); return; }
    var scope = $('pkScope').value === 'this' ? state.pick.env : '*';
    var items = ks.map(function (k) { var p = k.split('|'); return { dataspace: p[0], dataset: p[1], table: p[2], instances: scope, freshness: val('pkFresh') || null, volumeDeviation: val('pkDev') ? Number(val('pkDev')) : null }; });
    api('POST', 'api/v1/config/checks/bulk', { items: items, mode: 'append' }).then(function (r) { toast(r.added + ' data set(s) added; checked from the next data cycle'); state.pick.chosen = {}; renderBasket(); loadConfig(); })
      .catch(function (e) { toast(e.message, true); });
  };

  // alert routing, mail, monitoring, failover, AI
  $('saveRouting').onclick = function () {
    var v = {};
    document.querySelectorAll('#cfgRouting tr').forEach(function (tr) {
      var env = tr.dataset.env;
      tr.querySelectorAll('[data-k]').forEach(function (el) { v['obs.environments.' + env + '.alerts.' + el.dataset.k] = el.value.trim(); });
    });
    saveValues(v, 'Alert routing saved');
  };
  $('saveMail').onclick = function () {
    var v = { 'obs.mail.host': val('mHost'), 'obs.mail.port': val('mPort'), 'obs.mail.from': val('mFrom'), 'obs.mail.user': val('mUser'),
      'obs.alerts.critical.email': val('mCrit'), 'obs.alerts.warning.email': val('mWarn'), 'obs.alerts.warning.digest': val('mDigest') };
    if (val('mPwd')) v['obs.mail.password'] = val('mPwd');
    saveValues(v, 'Mail settings saved');
  };
  $('testNotify').onclick = function () { api('POST', 'api/v1/notify/test').then(function (r) { toast(r.results.join(' | ')); }).catch(function (e) { toast(e.message, true); }); };
  $('saveMonitoring').onclick = function () {
    saveValues({ 'obs.edition': $('edSel').value, 'obs.interval': val('iPlatform'), 'obs.data-interval': val('iData'), 'obs.thresholds.slow-check': val('tSlow'),
      'obs.thresholds.heap-warning-percent': val('tHeapW'), 'obs.thresholds.heap-critical-percent': val('tHeapC'), 'obs.thresholds.gc-time-percent': val('tGc'),
      'obs.thresholds.tomcat-threads-percent': val('tThreads'), 'obs.thresholds.http-5xx-percent': val('t5xx'), 'obs.thresholds.db-slow': val('tDb') }, 'Monitoring settings saved');
  };
  // failover: one optional hot standby per environment, each in its own collapsible section
  var SB_MODES = [['none', 'None'], ['activate', 'Remote activation']];
  var SB_TRIGGERS = [['manual', 'Manual'], ['automatic', 'Automatic']];
  var sbOpen = {};   // environment id -> section open (kept across refreshes)
  function sbSummary(sb) {
    if (sb.mode !== 'activate') return '<span class="sbmode off">No standby</span>';
    return '<span class="sbmode on">' + ic('swap', 'sm') + 'Remote activation</span>' + chip(sb.trigger === 'automatic' ? 'Automatic' : 'Manual', sb.trigger === 'automatic' ? 'OK' : 'off') +
      '<span class="sbaddr" translate="no">' + esc(sb.url || 'no address') + '</span>';
  }
  var TRIG_HINT = {
    manual: 'The standby takes over only when an administrator clicks Activate now.',
    automatic: 'The standby takes over when the main EBX stays down for the failed checks, its repository database answers, and no live EBX holds the repository (the holder\'s heartbeat in the repository has stopped, or nobody holds it).'
  };
  function renderStandbys(insts) {
    var admin = state.me.admin, ro = admin ? '' : ' disabled';
    var withStandby = insts.filter(function (i) { return i.standby && i.standby.mode === 'activate'; }).length;
    $('foCount').textContent = withStandby + ' of ' + insts.length + ' with a standby';
    $('foCards').innerHTML = insts.map(function (i) {
      var sb = i.standby || { mode: 'none' };
      var f = function (name, label, val, extra) {
        return '<div class="field"><label>' + label + '</label><input data-f="' + name + '" value="' + esc(val || '') + '"' + (extra || '') + ro + ' translate="no"></div>';
      };
      var open = sbOpen[i.id] === undefined ? false : sbOpen[i.id];
      return '<details class="sbitem" data-id="' + esc(i.id) + '" data-mode="' + esc(sb.mode) + '"' + (open ? ' open' : '') + '>' +
        '<summary><span class="sbchev">' + ic('chev', 'sm') + '</span><b translate="no">' + esc(i.label || i.id) + '</b>' + chip(i.environment, 'envtag') +
          '<span class="sbsum">' + sbSummary(sb) + '</span>' +
          '<span class="hint sbstate" translate="no">' + esc(sb.mode === 'activate' ? (sb.state || '') : '') + '</span></summary>' +
        '<div class="sbinner">' +
          '<div class="segmented small" role="radiogroup">' + SB_MODES.map(function (m) {
            return '<label title="' + m[1] + '"><input type="radio" name="sb-' + esc(i.id) + '" value="' + m[0] + '"' + (sb.mode === m[0] ? ' checked' : '') + ro + '><span>' + m[1] + '</span></label>';
          }).join('') + '</div>' +
          '<div class="sb-activate">' +
            '<div class="fgrid bottom">' +
              f('sbUrl', 'Activation URL', sb.url, ' placeholder="http://ebx-standby:8080"') +
              '<div class="field"><label>Activation key</label><input data-f="sbKey" type="password" autocomplete="new-password" placeholder="' +
                esc(sb.activationKey && sb.activationKey !== '(not set)' ? 'keep ' + sb.activationKey : 'ebx.repository.ownership.activationkey') + '"' + ro + '></div>' +
            '</div>' +
            '<div class="field"><label>Failover</label><div class="segmented small" role="radiogroup">' + SB_TRIGGERS.map(function (m) {
              return '<label title="' + m[1] + '"><input type="radio" data-trig name="sbt-' + esc(i.id) + '" value="' + m[0] + '"' + ((sb.trigger || 'manual') === m[0] ? ' checked' : '') + ro + '><span>' + m[1] + '</span></label>';
            }).join('') + '</div>' +
              '<div class="hint sbtrighint">' + esc(TRIG_HINT[sb.trigger === 'automatic' ? 'automatic' : 'manual']) + '</div>' +
              '<div class="pathbad sbtrigdb' + (sb.trigger === 'automatic' && i.databaseMonitored === false ? '' : ' hidden') + '">' + ic('warn', 'sm') +
                'This environment\'s repository database is not monitored, so automatic failover never starts: monitor it, or choose Manual.</div></div>' +
            (sb.curl ? '<details class="sbcurl"><summary>curl</summary><div class="curlbox"><pre translate="no">' + esc(sb.curl) + '</pre>' +
              '<button class="secondary small" type="button" data-copycurl>' + ic('copy', 'sm') + 'Copy</button></div>' +
              '<div class="hint">Set EBX_ACTIVATION_KEY first. Line 1 reads the state (S waiting and ready, O owns the repository: up); line 2 activates.</div></details>' : '') +
            '<div class="sbfoot">' +
              (admin ? '<button class="secondary small" type="button" data-sbtest>' + ic('zap', 'sm') + 'Test</button>' +
                '<button class="danger small" type="button" data-sbactivate>' + ic('swap', 'sm') + 'Activate now</button>' : '') + '</div>' +
            '<div class="sbres"></div>' +
          '</div>' +
        '</div></details>';
    }).join('') || '<div class="empty">Add an environment first.</div>';
    if (window.OBSF) OBSF.enhance($('foCards'));
    document.querySelectorAll('#foCards .sbitem').forEach(function (card) {
      card.addEventListener('toggle', function () { sbOpen[card.dataset.id] = card.open; });
      card.querySelectorAll('input[type=radio]:not([data-trig])').forEach(function (r) {
        r.onchange = function () {
          card.dataset.mode = r.value;
          var t = card.querySelector('input[data-trig]:checked');
          card.querySelector('.sbsum').innerHTML = sbSummary({ mode: r.value, url: (card.querySelector('[data-f="sbUrl"]') || {}).value, trigger: t ? t.value : 'manual' });
        };
      });
      var url = card.querySelector('[data-f="sbUrl"]');
      var trig = function () { var r = card.querySelector('input[data-trig]:checked'); return r ? r.value : 'manual'; };
      var sum = function () { if (card.dataset.mode === 'activate') card.querySelector('.sbsum').innerHTML = sbSummary({ mode: 'activate', url: url ? url.value : '', trigger: trig() }); };
      if (url) url.addEventListener('input', sum);
      card.querySelectorAll('input[data-trig]').forEach(function (r) {
        r.onchange = function () {
          card.querySelector('.sbtrighint').textContent = TRIG_HINT[trig()];
          var db = card.querySelector('.sbtrigdb');
          var inst = insts.filter(function (x) { return x.id === card.dataset.id; })[0] || {};
          db.classList.toggle('hidden', !(trig() === 'automatic' && inst.databaseMonitored === false));
          sum();
        };
      });
      var copy = card.querySelector('[data-copycurl]');
      if (copy) copy.onclick = function () {
        var t = card.querySelector('.sbcurl pre').textContent;
        try { navigator.clipboard.writeText(t).then(function () { toast('Copied'); }, function () { toast('Select the text and copy it', true); }); } catch (e) { toast('Select the text and copy it', true); }
      };
      var test = card.querySelector('[data-sbtest]');
      if (test) test.onclick = function () { testStandby(card); };
      var act = card.querySelector('[data-sbactivate]');
      if (act) act.onclick = function () {
        if (!confirm('Activate the standby of ' + card.querySelector('summary b').textContent + ' now? It takes over the repository; the main EBX, if it still runs, is shut down cleanly by EBX. Save your changes first.')) return;
        api('POST', 'api/v1/config/failover/activate?id=' + encodeURIComponent(card.dataset.id), { confirm: true })
          .then(function (r) { toast(r.message); card.querySelector('.sbstate').textContent = r.state; }).catch(function (e) { toast(e.message, true); });
      };
    });
  }
  $('foExpand').onclick = function () { document.querySelectorAll('#foCards .sbitem').forEach(function (d) { d.open = true; }); };
  $('foCollapse').onclick = function () { document.querySelectorAll('#foCards .sbitem').forEach(function (d) { d.open = false; }); };
  function sbLine(ok, k, v) { return '<div class="' + (ok ? 'pathok' : 'pathbad') + '">' + ic(ok ? 'check' : 'warn', 'sm') + '<b>' + esc(k) + '</b> <span translate="no">' + esc(v) + '</span></div>'; }
  function testStandby(card) {
    var out = card.querySelector('.sbres');
    out.innerHTML = '<div class="hint">Checking...</div>';
    api('POST', 'api/v1/config/failover/test?id=' + encodeURIComponent(card.dataset.id), {}).then(function (r) {
      if (r.error) { out.innerHTML = sbLine(false, 'Standby', r.error); return; }
      out.innerHTML = sbLine(!!r.answered && r.state !== 'N' && r.state !== 'D', 'Standby', (r.standby || '-') + (r.heartBeats != null ? ' · ' + r.heartBeats + ' heartbeats' : '')) +
        (r.details ? '<div class="sbdetails"><b>Details</b> <span translate="no">' + esc(r.details) + '</span></div>' : '') +
        sbLine(!!r.keyOk, 'Activation key', r.key || '-') +
        (r.ownership ? sbLine(!!r.ownershipOk, 'Repository', r.ownership) : '') +
        (r.ready ? '<div class="hint">Ready: the standby waits (S) and the key is set.</div>' : '');
    }).catch(function (e) { out.innerHTML = sbLine(false, 'Test', e.message); });
  }
  $('saveFailover').onclick = function () {
    var standbys = [];
    document.querySelectorAll('#foCards .sbitem').forEach(function (card) {
      var g = function (f) { var el = card.querySelector('[data-f="' + f + '"]'); return el ? el.value.trim() : ''; };
      var t = card.querySelector('input[data-trig]:checked');
      standbys.push({ id: card.dataset.id, mode: card.dataset.mode || 'none', url: g('sbUrl'), activationKey: g('sbKey') || null,   // empty key box: keep the saved key
        trigger: t ? t.value : 'manual' });
    });
    api('PUT', 'api/v1/config/failover', { afterFailures: val('foAfter'), cooldown: val('foCool'),
      activationTimeout: val('foWait'), standbys: standbys })
      .then(function (r) { toast('Failover settings saved'); renderWarnings(r.warnings || []); loadConfig(); }).catch(function (e) { toast(e.message, true); });
  };
  // single sign-on (Configuration > Sign-in): choose, check, save (and restart for a new provider), test, switch on
  var ssoSaved = {};
  function ssoType() { var r = document.querySelector('input[name="ssoType"]:checked'); return r ? r.value : 'none'; }
  function ssoForm() {
    return { type: ssoType(), issuerUri: val('ssoIssuer'), clientId: val('ssoClient'), clientSecret: val('ssoSecret'), idpMetadataUri: val('ssoMeta'),
      signingKeyFile: val('ssoSignKey'), signingCertificateFile: val('ssoSignCert') };
  }
  function ssoShow() {
    var t = ssoType();
    document.querySelectorAll('#ssoModes .mode').forEach(function (m) { m.classList.toggle('on', m.querySelector('input').checked); });
    document.querySelectorAll('.sso-on').forEach(function (el) { el.classList.toggle('hidden', t === 'none'); });
    document.querySelectorAll('.sso-oidc').forEach(function (el) { el.classList.toggle('hidden', t !== 'oidc'); });
    document.querySelectorAll('.sso-saml2').forEach(function (el) { el.classList.toggle('hidden', t !== 'saml2'); });
    var base = location.origin + location.pathname.replace(/\/[^\/]*$/, '');
    var rows = t === 'oidc' ? [['Redirect URI (sign-in)', base + '/login/oauth2/code/sso'], ['Sign-out page', base + '/signed-out.html'],
        ['Application type', 'Web application, authorization code flow, with a client secret']]
      : t === 'saml2' ? [['Entity id (identifier)', val('ssoEntity') || base + '/saml2/service-provider-metadata/sso'],
        ['Reply URL (Assertion Consumer Service)', base + '/login/saml2/sso/sso'], ['Metadata of this service', base + '/saml2/service-provider-metadata/sso'],
        ['Name id', 'the login id: user name or e-mail']] : [];
    $('ssoUrls').innerHTML = rows.map(function (r) { return fact('globe', r[0], r[1]); }).join('') +
      '<div class="hint" style="grid-column:1/-1">To map groups, also send them ' + (t === 'oidc' ? 'in the ID token (a "groups" or "roles" claim)' : 'as an attribute (for example http://schemas.microsoft.com/ws/2008/06/identity/claims/groups)') + '.</div>';
  }
  function ssoLine(l) { var c = { ok: 'pathok', info: 'hint', warn: 'pathwarn', error: 'pathbad' }[l.level] || 'hint';
    return '<div class="' + c + '">' + ic(l.level === 'ok' ? 'check' : l.level === 'info' ? 'info' : 'warn', 'sm') + '<b>' + esc(l.item) + '</b> <span translate="no">' + esc(l.text) + '</span></div>'; }
  // where it stands: saved, loaded (restart), tested, switched on
  function ssoState() {
    return api('GET', 'api/v1/admin/sso/state').then(function (st) {
      var names = { none: 'built-in accounts only', oidc: 'OIDC', saml2: 'SAML 2.0' };
      var step = function (done, now, text) { return '<li class="' + (done ? 'done' : now ? 'now' : '') + '">' + text + '</li>'; };
      var cfgd = st.saved !== 'none';
      $('ssoSteps').innerHTML = !cfgd ? step(true, false, 'Sign-in with the built-in accounts' + (st.running !== 'none' ? ' (restart to unload ' + names[st.running] + ')' : '')) :
        step(true, false, names[st.saved] + ' saved') +
        step(st.loaded, !st.loaded, st.loaded ? 'Loaded' : 'Restart to load it (scripts\\restart.cmd)') +
        step(st.tested, st.loaded && !st.tested, st.tested ? 'Sign-in tested' : 'Test a sign-in') +
        step(st.active, st.tested && !st.active, st.active ? 'Switched on' : 'Switch on');
      $('ssoTest').disabled = !(cfgd && st.loaded);
      $('ssoOn').disabled = !(st.loaded && st.tested) || st.active;
      $('ssoOff').disabled = !st.enabled;
      $('ssoSwitchMsg').textContent = st.active ? 'On: people sign in with ' + names[st.saved] + '.' : st.enabled ? 'On in the file, but not loaded: restart.' : 'Off: nothing changes for anyone yet.';
      var t = st.test;
      $('ssoTestOut').innerHTML = !t ? '' : '<div class="ssotest">' +
        (t.ok ? ssoLine({ level: t.roles && t.roles.length ? 'ok' : 'warn', item: 'Signed in as', text: t.user + (t.email && t.email !== t.user ? ' (' + t.email + ')' : '') }) +
          ssoLine({ level: t.roles && t.roles.length ? 'ok' : 'warn', item: 'Role', text: t.roles && t.roles.length ? (t.roles.indexOf('ADMIN') >= 0 ? 'administrator' : 'viewer') + ' (' + t.reason + ')' : 'not authorized: ' + t.reason }) +
          ssoLine({ level: 'info', item: 'Groups', text: (t.groups || []).join(', ') || 'none sent' }) +
          '<details class="hint"><summary>Everything the identity provider sent (' + Object.keys(t.attributes || {}).length + ')</summary><table class="kv">' +
            Object.keys(t.attributes || {}).map(function (k) { return '<tr><td translate="no">' + esc(k) + '</td><td translate="no">' + esc(t.attributes[k]) + '</td></tr>'; }).join('') + '</table></details>'
          : ssoLine({ level: 'error', item: 'Test failed', text: t.error })) +
        '<div class="hint">Tested ' + ago(t.at) + (st.tested ? '' : ' with other settings than the ones loaded now: test again') + '.</div></div>';
      return st;
    }).catch(function () { });
  }
  function renderSso(s) {
    ssoSaved = s;
    document.querySelectorAll('input[name="ssoType"]').forEach(function (r) { r.checked = r.value === (s.type || 'none'); r.onchange = ssoShow; });
    var o = s.oidc || {}, sa = s.saml2 || {};
    $('ssoIssuer').value = o.issuerUri || ''; $('ssoClient').value = o.clientId || ''; $('ssoScopes').value = o.scopes || ''; $('ssoUserClaim').value = o.usernameClaim || '';
    $('ssoSecret').value = ''; $('ssoSecret').placeholder = o.clientSecret && o.clientSecret !== '(not set)' ? 'keep ' + o.clientSecret : 'secret from the identity provider';
    $('ssoMeta').value = sa.idpMetadataUri || ''; $('ssoEntity').value = sa.entityId || ''; $('ssoSignKey').value = sa.signingKeyFile || ''; $('ssoSignCert').value = sa.signingCertificateFile || '';
    $('ssoLabel').value = s.label || ''; $('ssoAdminGroups').value = s.adminGroups || ''; $('ssoViewerGroups').value = s.viewerGroups || '';
    $('ssoAdminUsers').value = s.adminUsers || ''; $('ssoViewerUsers').value = s.viewerUsers || '';
    $('ssoGroupsAttr').value = s.groupsAttribute || ''; $('ssoGroupsAttr').placeholder = s.defaultGroupsAttribute || 'groups';
    $('ssoDirect').value = s.directAccess || 'any';
    $('ssoEntity').oninput = ssoShow;
    ssoShow();
    ssoState();
  }
  $('ssoCheck').onclick = function () {
    $('ssoCheckOut').innerHTML = '<div class="hint">Reading the identity provider...</div>';
    api('POST', 'api/v1/admin/sso/check', ssoForm()).then(function (r) {
      $('ssoCheckOut').innerHTML = r.lines.map(ssoLine).join('') + (r.ready ? '<div class="hint">Looks right. Save, restart if asked, then test a sign-in.</div>' : '');
    }).catch(function (e) { $('ssoCheckOut').innerHTML = ssoLine({ level: 'error', item: 'Check', text: e.message }); });
  };
  $('ssoSave').onclick = function () {
    var t = ssoType();
    var v = { 'obs.security.sso.type': t, 'obs.security.sso.label': val('ssoLabel'), 'obs.security.sso.admin-groups': val('ssoAdminGroups'),
      'obs.security.sso.viewer-groups': val('ssoViewerGroups'), 'obs.security.sso.admin-users': val('ssoAdminUsers'), 'obs.security.sso.viewer-users': val('ssoViewerUsers'),
      'obs.security.sso.groups-attribute': val('ssoGroupsAttr'), 'obs.security.sso.direct-access': $('ssoDirect').value,
      'obs.security.sso.oidc.issuer-uri': val('ssoIssuer'), 'obs.security.sso.oidc.client-id': val('ssoClient'),
      'obs.security.sso.oidc.scopes': val('ssoScopes'), 'obs.security.sso.oidc.username-claim': val('ssoUserClaim'),
      'obs.security.sso.saml2.idp-metadata-uri': val('ssoMeta'), 'obs.security.sso.saml2.entity-id': val('ssoEntity'),
      'obs.security.sso.saml2.signing-key-file': val('ssoSignKey'), 'obs.security.sso.saml2.signing-certificate-file': val('ssoSignCert') };
    if (val('ssoSecret')) v['obs.security.sso.oidc.client-secret'] = val('ssoSecret');   // empty box: keep the saved secret
    if (t === 'none') v['obs.security.sso.enabled'] = 'false';
    if (t !== 'none' && $('ssoDirect').value === 'off' && !val('ssoAdminUsers') && !val('ssoAdminGroups')) {
      toast('Map a login id to the admin role first: with direct sign-in off, nobody could change settings.', true); return;
    }
    saveValues(v, 'Sign-in saved').then(ssoState);
  };
  var ssoWin = null;
  $('ssoTest').onclick = function () {
    ssoWin = window.open('sso/test', 'ssotest', 'width=640,height=760');
    $('ssoSwitchMsg').textContent = 'Sign in in the new window...';
    var since = Date.now();
    (function poll() {
      ssoState().then(function (st) {
        var fresh = st && st.test && Date.parse(st.test.at) >= since - 2000;
        if (!fresh && Date.now() - since < 300000 && !(ssoWin && ssoWin.closed && Date.now() - since > 3000)) setTimeout(poll, 2000);
      });
    })();
  };
  function ssoSwitch(on) {
    if (!on && !confirm('Switch single sign-on off? People sign in with the built-in accounts again, at once.')) return;
    api('PUT', 'api/v1/admin/sso/enabled', { enabled: on, directAccess: $('ssoDirect').value }).then(function () {
      toast(on ? 'Single sign-on is on' : 'Single sign-on is off'); ssoState();
    }).catch(function (e) { toast(e.message, true); });
  }
  $('ssoOn').onclick = function () { ssoSwitch(true); };
  $('ssoOff').onclick = function () { ssoSwitch(false); };
  $('saveAi').onclick = function () {
    var v = { 'obs.ai.llm.provider': $('aiProv').value, 'obs.ai.llm.model': val('aiModel'), 'obs.ai.llm.endpoint': val('aiEndpoint'), 'obs.ai.llm.proxy': val('aiProxy'),
      'obs.ai.llm.api-version': val('aiVer'), 'obs.ai.llm.timeout': val('aiTimeout'), 'obs.ai.summary.daily-token-budget': val('aiBudget'), 'obs.ai.llm.allow-log-text': String($('aiLogs').checked) };
    if (val('aiKey')) v['obs.ai.llm.api-key'] = val('aiKey');
    $('aiHeaders').value.split('\n').forEach(function (l) { var i = l.indexOf('='); if (i > 0) v['obs.ai.llm.headers.' + l.substring(0, i).trim()] = l.substring(i + 1).trim(); });
    saveValues(v, 'AI settings saved');
  };
  $('aiTest').onclick = function () {
    $('aiMsg').textContent = 'Testing...';
    api('POST', 'api/v1/admin/ai/test').then(function (r) { $('aiMsg').innerHTML = (r.ok ? '<span class="pathok">' + ic('check', 'sm') : '<span class="pathbad">' + ic('warn', 'sm')) + esc(r.message) + '</span>'; })
      .catch(function (e) { $('aiMsg').textContent = e.message; });
  };

  // server ports and storage
  function size(b) { return b >= 1073741824 ? (b / 1073741824).toFixed(1) + ' GB' : b >= 1048576 ? (b / 1048576).toFixed(1) + ' MB' : b >= 1024 ? Math.round(b / 1024) + ' KB' : (b || 0) + ' B'; }
  function loadServer() {
    api('GET', 'api/v1/admin/server').then(function (r) {
      var now = [];
      if (r.runningHttp) now.push('<a href="http://' + location.hostname + ':' + r.runningHttp + '/">http://' + esc(location.hostname) + ':' + esc(r.runningHttp) + '</a>');
      if (r.runningHttps) now.push('<a href="https://' + location.hostname + ':' + r.runningHttps + '/">https://' + esc(location.hostname) + ':' + esc(r.runningHttps) + '</a>');
      var ov = r.overrides || {};
      $('srvNow').innerHTML = '<span class="ic">' + ic('globe', 'sm') + '</span><span class="k">Running now</span><span class="v">' + (now.join(' · ') || '-') + '</span>' +
        (ov['obs.server.port'] || ov['obs.home'] ? '<div class="hint" style="grid-column:1/-1">Given at start, over the settings file: ' +
          [ov['obs.server.port'] ? 'port ' + esc(ov['obs.server.port']) : null, ov['obs.home'] ? 'data and logs in ' + esc(ov['obs.home']) : null].filter(Boolean).join(', ') +
          ' (' + (r.startOptions ? 'from <code>' + esc(r.startOptions) + '</code>, or ' : '') + 'start option --port / --home). ' +
          'The port below applies only when neither sets one.</div>' :
          r.startOptions ? '<div class="hint" style="grid-column:1/-1">The start scripts take the port and the data folder from <code>' + esc(r.startOptions) +
          '</code> when it sets them; change them there, then restart.</div>' : '');
      $('srvHttpOn').checked = r.httpEnabled; $('srvPort').value = r.port; $('srvAddr').value = r.address || '';
      $('srvHttpsOn').checked = r.httpsEnabled; $('srvHttpsPort').value = r.httpsPort; $('srvRedirect').checked = r.redirectHttp;
      $('srvKs').value = r.keyStore || ''; $('srvKsType').value = r.keyStoreType || 'PKCS12'; $('srvAlias').value = r.keyAlias || '';
      $('srvKsPwd').value = ''; $('srvKsPwd').placeholder = r.keyStorePassword !== '(not set)' ? 'keep ' + r.keyStorePassword : 'not set';
      var p = r.runningProblem || r.keyStoreProblem;
      $('srvMsg').innerHTML = p ? '<div class="pathbad" style="margin:6px 0">' + ic('warn', 'sm') + esc(p) + '</div>' : (r.httpsEnabled ? '<div class="pathok" style="margin:6px 0">' + ic('check', 'sm') + 'Certificate opens with this password.</div>' : '');
    }).catch(function (e) { toast(e.message, true); });
    api('GET', 'api/v1/admin/storage').then(function (r) {
      var d = r.data, l = r.logs, rows = d.rows || {};
      var line = function (icon, name, path, what) { return '<div class="sline">' + ic(icon, 'sm') + '<b>' + esc(name) + '</b><code>' + esc(path) + '</code><span>' + what + '</span></div>'; };
      $('stoTree').innerHTML = line('box', 'Service folder', r.home, 'obs.home') +
        '<div class="ssub">' + line('db', 'data', d.file, size(d.bytes) + ' · ' + num((rows.samples || 0) + (rows.samples_1m || 0)) + ' readings · ' + num(rows.events) + ' events · ' + num(rows.alerts) + ' alerts' + (d.oldest ? ' · since ' + new Date(d.oldest).toLocaleDateString() : '')) +
        line('file', 'logs', l.dir, l.files + ' files · ' + size(l.bytes)) +
        line('key', 'secrets', r.secretsDir, 'master key, certificates') + '</div>' +
        line('gear', 'Settings', r.configFile, 'kept outside the service folder');
      $('stoKeep').value = d.retention || ''; $('stoRaw').value = d.rawRetention || ''; $('stoMem').value = d.memoryLimit || '';
      $('logKeep').value = l.keepDays; $('logMax').value = l.maxTotalSize || ''; $('logLevel').value = (l.level || 'INFO').toUpperCase();
    }).catch(function (e) { toast(e.message, true); });
  }
  $('srvSave').onclick = function () {
    var v = { 'obs.server.port': val('srvPort'), 'obs.server.address': val('srvAddr'), 'obs.server.http.enabled': String($('srvHttpOn').checked),
      'obs.server.https.enabled': String($('srvHttpsOn').checked), 'obs.server.https.port': val('srvHttpsPort'), 'obs.server.https.redirect-http': String($('srvRedirect').checked),
      'obs.server.https.key-store': val('srvKs'), 'obs.server.https.key-store-type': $('srvKsType').value, 'obs.server.https.key-alias': val('srvAlias') };
    if (!$('srvHttpOn').checked && !$('srvHttpsOn').checked) { toast('Keep HTTP or HTTPS on, or the report cannot be reached', true); return; }
    if ($('srvKsPwd').value) v['obs.server.https.key-store-password'] = $('srvKsPwd').value;
    api('PUT', 'api/v1/config/values', v).then(function (r) { toast('Saved. Restart the service (scripts\\restart.cmd) to use the new ports.'); renderWarnings(r.warnings || []); loadServer(); })
      .catch(function (e) { toast(e.message, true); });
  };
  $('stoSave').onclick = function () {
    saveValues({ 'obs.store.retention': val('stoKeep'), 'obs.store.raw-retention': val('stoRaw'), 'obs.store.memory-limit': val('stoMem'),
      'obs.logging.keep-days': val('logKeep'), 'obs.logging.max-total-size': val('logMax'), 'obs.logging.level': $('logLevel').value }, 'Storage settings saved');
  };
  $('stoLogs').onclick = function () {
    api('POST', 'api/v1/admin/storage/clear-logs').then(function (r) { toast(r.deleted + ' old log file(s) deleted, ' + size(r.bytes) + ' freed'); loadServer(); }).catch(function (e) { toast(e.message, true); });
  };
  $('stoClear').onclick = function () {
    if (!confirm('Delete all monitoring history (charts, events, closed alerts)? Settings, open alerts and known-issue rules are kept. This cannot be undone.')) return;
    api('POST', 'api/v1/admin/storage/clear-history').then(function (r) { toast('History cleared (' + num(r.rows) + ' rows)'); state.cache = {}; loadServer(); }).catch(function (e) { toast(e.message, true); });
  };

  // passwords: plain or encrypted
  // one password, set directly from its row: typed (encrypted in Encrypted mode) or a reference
  function secEdit(tr, mode) {
    var open = tr.nextElementSibling && tr.nextElementSibling.classList.contains('secedit');
    document.querySelectorAll('#secRows .secedit').forEach(function (x) { x.remove(); });
    if (open) return;
    var key = tr.dataset.key, ed = document.createElement('tr');
    ed.className = 'secedit';
    ed.innerHTML = '<td colspan="4"><div class="row" style="align-items:flex-end">' +
      '<div class="field" style="flex:2 1 320px;margin:0"><label>New value for ' + esc(key) + '</label>' +
        '<input type="password" autocomplete="new-password" placeholder="the password itself, or env:NAME / file:C:/path.txt / vault:path#field"></div>' +
      '<div class="auto"><label class="plain"><input type="checkbox" data-show> Show</label></div>' +
      '<div class="auto"><button class="small" type="button" data-save>' + ic('lock', 'sm') + (mode === 'encrypted' ? 'Save encrypted' : 'Save') + '</button></div>' +
      (tr.dataset.removable ? '<div class="auto"><button class="danger small" type="button" data-remove title="For a feature that is not used">' + ic('trash', 'sm') + 'Remove</button></div>' : '') +
      '<div class="auto"><button class="secondary small" type="button" data-cancel>Cancel</button></div></div>' +
      '<div class="hint" data-note>A value starting with env:, file: or vault: is kept as a reference; anything else is the password itself.</div></td>';
    tr.after(ed);
    var input = ed.querySelector('input[type=password]');
    input.focus();
    ed.querySelector('[data-show]').onchange = function () { input.type = this.checked ? 'text' : 'password'; };
    input.oninput = function () {
      var ref = /^(env|file|vault):/.test(input.value.trim());
      ed.querySelector('[data-note]').textContent = ref ? 'Kept as a reference: the service reads it from there.' :
        mode === 'encrypted' ? 'Stored as ENC(...) with the master key; never shown again.' : 'Stored as typed (Plain text mode).';
    };
    var send = function (body, msg) {
      api('PUT', 'api/v1/admin/secrets/value', body).then(function (r) {
        toast(msg(r), r.resolves === false); renderWarnings(r.warnings || []); loadSecrets();
      }).catch(function (e) { toast(e.message, true); });
    };
    ed.querySelector('[data-save]').onclick = function () {
      if (!input.value.trim()) { toast('Type the password or a reference first', true); return; }
      send({ key: key, value: input.value }, function (r) {
        return r.resolves ? key + ' saved' + (r.stored === 'encrypted' ? ' encrypted' : r.stored === 'reference' ? ' as a reference' : '') + ' and usable.' : 'Saved, but not usable yet: ' + r.problem;
      });
    };
    input.onkeydown = function (e) { if (e.key === 'Enter') ed.querySelector('[data-save]').click(); if (e.key === 'Escape') ed.remove(); };
    var rm = ed.querySelector('[data-remove]');
    if (rm) rm.onclick = function () {
      if (!confirm('Remove ' + key + ' from the configuration? Only do this for a feature that is not used.')) return;
      send({ key: key, remove: true }, function () { return key + ' removed'; });
    };
    ed.querySelector('[data-cancel]').onclick = function () { ed.remove(); };
  }
  function loadSecrets() {
    api('GET', 'api/v1/admin/secrets').then(function (r) {
      document.querySelectorAll('input[name="secMode"]').forEach(function (x) { x.checked = x.value === r.mode; x.closest('.mode').classList.toggle('on', x.checked); });
      $('secKey').innerHTML = fact('key', 'Master key', r.masterKey) +
        '<span class="ic">' + ic(r.keyAvailable ? 'check' : 'warn', 'sm') + '</span><span class="k">Available on this server</span><span class="v">' +
        (r.keyAvailable ? '<span class="pathok">yes · fingerprint ' + esc(r.fingerprint) + '</span>' : '<span class="pathbad">no</span>') + '</span>';
      $('secKeyFile').classList.toggle('hidden', !!r.keyAvailable);
      var plain = r.secrets.filter(function (x) { return x.kind === 'plain' && x.key !== 'obs.alerts.webhook.url'; }).length;
      $('secEncAll').disabled = !plain || !r.keyAvailable;
      $('secEncAll').title = !r.keyAvailable ? 'Needs a master key first' : plain ? 'Rewrites ' + plain + ' plain password(s) as ENC(...)' : 'No plain passwords left';
      $('secMsg').textContent = plain ? plain + ' password(s) in plain text.' : 'No plain-text passwords.';
      var mode = r.mode;
      $('secRows').innerHTML = r.secrets.length ? r.secrets.map(function (x) {
        var cls = x.kind === 'encrypted' ? 'OK' : x.kind === 'reference' ? 'INFO' : (r.mode === 'encrypted' ? 'CRITICAL' : 'WARNING');
        var fix = !x.resolves || (x.kind === 'plain' && r.mode === 'encrypted');
        return '<tr data-key="' + esc(x.key) + '" data-removable="' + (x.removable ? '1' : '') + '"><td><code>' + esc(x.key) + '</code></td><td>' + chip(x.kind, cls) + ' <span class="muted">' + esc(x.kind === 'reference' ? x.value : '') + '</span></td>' +
          '<td>' + (x.resolves ? '<span class="pathok">' + ic('check', 'sm') + 'yes</span>' : '<span class="pathbad" title="' + esc(x.problem || '') + '">' + ic('warn', 'sm') + 'no</span>' +
            (x.problem ? '<div class="hint">' + esc(x.problem) + '</div>' : '')) + '</td>' +
          '<td class="right" style="white-space:nowrap"><button class="' + (fix ? '' : 'secondary ') + 'small" type="button" data-secfix>' + ic(fix ? 'key' : 'edit', 'sm') + (fix ? 'Fix' : 'Change') + '</button></td></tr>';
      }).join('') : '<tr><td colspan="4" class="empty">No passwords configured</td></tr>';
      document.querySelectorAll('#secRows [data-secfix]').forEach(function (b) { b.onclick = function () { secEdit(b.closest('tr'), mode); }; });
    }).catch(function (e) { toast(e.message, true); });
  }
  document.querySelectorAll('input[name="secMode"]').forEach(function (x) {
    x.onchange = function () { document.querySelectorAll('#secModes .mode').forEach(function (m) { m.classList.toggle('on', m.querySelector('input').checked); }); };
  });
  $('secSave').onclick = function () {
    var m = document.querySelector('input[name="secMode"]:checked');
    if (!m) return;
    api('PUT', 'api/v1/config/values', { 'obs.secrets.mode': m.value }).then(function (r) {
      toast(m.value === 'encrypted' ? 'Passwords set to Encrypted' + (r.encrypted ? '; ' + r.encrypted + ' plain password(s) encrypted in the file.' : '.') : 'Passwords set to Plain text. Existing ENC(...) values keep working.');
      renderWarnings(r.warnings || []); loadSecrets(); loadFleet();
    }).catch(function (e) { toast(e.message, true); });
  };
  $('secKeyFile').onclick = function () {
    api('POST', 'api/v1/admin/secrets/key-file').then(function (r) { toast((r.created ? 'Master key created: ' : 'Using existing key: ') + r.file + '. Back it up.'); loadSecrets(); })
      .catch(function (e) { toast(e.message, true); });
  };
  $('secEncAll').onclick = function () {
    if (!confirm('Rewrite every plain-text password in the properties file as ENC(...)?')) return;
    $('secEncAll').disabled = true;
    api('POST', 'api/v1/admin/secrets/encrypt-all').then(function (r) { toast(r.encrypted + ' password(s) encrypted'); loadSecrets(); loadConfig(); })
      .catch(function (e) { toast(e.message, true); loadSecrets(); });
  };
  $('secEnc').onclick = function () {
    if (!$('secPlain').value) { toast('Type the password first', true); return; }
    api('POST', 'api/v1/admin/secrets/encrypt', { value: $('secPlain').value }).then(function (r) {
      $('secPlain').value = '';
      $('secOut').textContent = r.encrypted;
      $('secOutBox').classList.remove('hidden');
    }).catch(function (e) { toast(e.message, true); });
  };
  $('secCopy').onclick = function () {
    var t = $('secOut').textContent;
    try { navigator.clipboard.writeText(t).then(function () { toast('Copied'); }, function () { toast('Select the text and copy it', true); }); } catch (e) { toast('Select the text and copy it', true); }
  };

  // environment wizard
  function step(n) {
    document.querySelectorAll('#wizard .step').forEach(function (s) { var k = Number(s.dataset.step); s.className = 'step' + (k === n ? ' active' : k < n ? ' done' : ''); });
    document.querySelectorAll('#wizard [data-pane]').forEach(function (p) { p.classList.toggle('hidden', Number(p.dataset.pane) !== n); });
  }
  function openWizard(i) {
    i = i || {};
    state.editingId = i.id || null;
    $('wLabel').value = i.label || i.id || '';
    $('wId').value = i.id || '';
    $('wEnv').value = i.environment || 'prod';
    $('wUrl').value = i.baseUrl || '';
    $('wUser').value = i.user || '';
    $('wPwd').value = '';
    $('wPwd').placeholder = i.password && i.password !== '(not set)' ? 'keep ' + i.password : 'not set';
    $('wLogDir').value = i.logDir || '';
    $('wProps').value = i.ebxProperties || '';
    $('wDbUrl').value = i.databaseUrl || '';
    $('wDbUser').value = i.databaseUser || ''; $('wDbPwd').value = '';
    $('wDbPwd').placeholder = i.databasePassword && i.databasePassword !== '(not set)' ? 'keep ' + i.databasePassword : '';
    $('wDbOn').checked = i.databaseMonitored !== false;
    $('wDbRow').classList.toggle('hidden', !$('wDbOn').checked);
    $('wServerLogs').value = i.serverLogDir || i.tomcatLogDir || '';
    $('wServerType').value = i.serverType || 'auto';
    $('wJmxClientJar').value = i.jmxClientJar || '';
    setJmxMode(i.jmxEnabled ? (i.jmxLocal ? 'local' : 'remote') : 'off');
    $('wJmxMatch').value = i.jmxLocalMatch || '';
    $('wJmxHttpPort').value = i.jmxLocalHttpPort || '';
    $('wJmxHost').value = i.jmxHost || ''; $('wJmxPort').value = i.jmxPort || ''; $('wJmxUrl').value = i.jmxUrl || '';
    $('wJmxUser').value = i.jmxUser || ''; $('wJmxPwd').value = '';
    $('wJmxList').innerHTML = '';
    clearFound();
    $('wFound').innerHTML = '';
    $('wFilled').classList.add('hidden');
    $('wGaps').classList.add('hidden');
    $('wizard').classList.remove('hidden');
    step(1);
    $('wizard').scrollIntoView({ behavior: 'smooth' });
    // a new environment: look for EBX on this machine at once, so it can be picked before typing anything
    if (!state.editingId) findEbx();
  }
  // the id shown under the name: a preview of what the service makes from it (it adds -2 when taken)
  function slugId(label) {
    var x = String(label || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
    x = x.slice(0, 40).replace(/-+$/, '');
    return x || 'ebx';
  }
  $('wLabel').addEventListener('input', function () { if (!state.editingId) $('wId').value = val('wLabel') ? slugId(val('wLabel')) : ''; });
  function instanceForm() {
    return { id: state.editingId || null, label: val('wLabel'), environment: val('wEnv'), baseUrl: val('wUrl'), user: val('wUser'), password: val('wPwd'),
      logDir: val('wLogDir'), ebxProperties: val('wProps'), databaseEnabled: $('wDbOn').checked,
      databaseSource: val('wDbUrl') ? 'url' : 'auto', serverLogDir: val('wServerLogs'), serverType: val('wServerType') || 'auto',
      jmxClientJar: val('wJmxClientJar'),
      jmxEnabled: jmxMode() !== 'off', jmxLocal: jmxMode() === 'local', jmxLocalMatch: val('wJmxMatch'),
      jmxLocalHttpPort: val('wJmxHttpPort') ? Number(val('wJmxHttpPort')) : null,
      jmxHost: val('wJmxHost'), jmxPort: val('wJmxPort') ? Number(val('wJmxPort')) : null, jmxUrl: val('wJmxUrl'),
      jmxUser: val('wJmxUser'), jmxPassword: val('wJmxPwd'),
      databaseUrl: val('wDbUrl'), databaseUser: val('wDbUser'), databasePassword: val('wDbPwd') };
  }
  /** What cannot be observed with the form as it is: shown with the test; saving stays possible. */
  function showGaps() {
    var g = [];
    if (!val('wLogDir')) g.push('<b>No EBX log folder</b>: EBX errors and warnings from its logs are not followed (log alerts, error counts).');
    if (!val('wProps') && $('wDbOn').checked && !val('wDbUrl')) g.push('<b>No ebx.properties</b> (and no JDBC URL): the repository database is not found, so its availability, response time and heartbeat are not checked.');
    else if (!val('wProps')) g.push('<b>No ebx.properties</b>: the repository settings of EBX are not read from this machine.');
    if (!val('wServerLogs') && (val('wServerType') === 'auto' || !val('wServerType')) && jmxMode() !== 'local') g.push('<b>No server log folder</b>: application server errors, request rate and HTTP 5xx are not shown.');
    if (jmxMode() === 'off') g.push('<b>JMX off</b>: memory, GC and threads are not shown.');
    if (state.cfg && state.cfg.edition === 'full' && !val('wUser')) g.push('<b>No EBX user</b>: the Data health checks cannot read the tables of this environment.');
    $('wGaps').innerHTML = g.length ? ic('info', 'sm') + ' <b>Not all features can be observed</b> with these settings. You can save now and add them later (Configuration → Environments → Edit).<ul><li>' + g.join('</li><li>') + '</li></ul>' : '';
    $('wGaps').classList.toggle('hidden', !g.length);
  }
  function runTest() {
    showGaps();
    $('wTest').innerHTML = '<span class="muted">Testing ' + esc(val('wUrl')) + '...</span>';
    api('POST', 'api/v1/config/instances/test', instanceForm()).then(function (r) {
      function line(name, v, extra) { return '<tr><td>' + esc(name) + '</td><td>' + (v ? chip(v.status) : chip('skipped')) + '</td><td>' + esc(extra || (v && v.error) || '') + '</td></tr>'; }
      $('wTest').innerHTML = '<table><tbody>' +
        line('EBX health check (no login needed)', r.health, r.health && r.health.status === 'UP' ? r.health.latencyMs + ' ms' : null) +
        (r.ebx5 ? '<tr><td>Sign-in with the EBX user (for Data health)</td><td>' + chip('skipped') + '</td><td>' + esc('EBX 5 has no data health, so the EBX user is not needed') + '</td></tr>'
          : r.signIn && r.signIn.status === 'OFF' ? '<tr><td>Sign-in with the EBX user (for Data health)</td><td>' + chip('skipped') + '</td><td>' + esc('No user given: only the Data health checks (EBX Data Observability) need one') + '</td></tr>'
          : line('Sign-in with the EBX user (for Data health)', r.signIn, r.signIn && r.signIn.status === 'OK' ? r.signIn.latencyMs + ' ms' : null)) +
        line('Repository database', r.database, r.database && r.database.status === 'UP' ? r.database.product + ', ' + r.database.latencyMs + ' ms' : null) +
        line('JVM over JMX', r.jmx, r.jmx && r.jmx.status === 'OK' ? 'heap ' + pct(r.jmx.heapPercent) + ' of ' + gb(r.jmx.heapMaxMb) + ', ' + r.jmx.threads + ' threads' : null) +
        '<tr><td>EBX log folder</td><td colspan="2">' + esc(r.logs) + '</td></tr><tr><td>' + esc((r.serverName || 'Application server') + ' log folder') + '</td><td colspan="2">' + esc(r.serverLogs) + '</td></tr></tbody></table>';
    }).catch(function (e) { $('wTest').textContent = e.message; });
  }
  var SERVER_NAMES = { tomcat: 'Tomcat', jboss: 'JBoss', liberty: 'Liberty' };
  function jmxMode() { var r = document.querySelector('input[name="wJmx"]:checked'); return r ? r.value : 'off'; }
  function setJmxMode(m) {
    document.querySelectorAll('input[name="wJmx"]').forEach(function (r) { r.checked = r.value === m; });
    $('wJmxLocal').classList.toggle('hidden', m !== 'local');
    $('wJmxRemote').classList.toggle('hidden', m === 'off');
  }
  document.querySelectorAll('input[name="wJmx"]').forEach(function (r) { r.onchange = function () { setJmxMode(jmxMode()); }; });
  $('wDbOn').onchange = function () { $('wDbRow').classList.toggle('hidden', !$('wDbOn').checked); };
  // ---- find EBX on this machine and fill the form from it
  var FIELD_NAMES = { wLabel: 'name', wUrl: 'EBX URL', wLogDir: 'EBX log folder', wProps: 'ebx.properties', wServerType: 'server',
    wServerLogs: 'server log folder', wJmxMatch: 'Java process', wJmxHttpPort: 'HTTP port', wDbOn: 'database monitoring', wJmx: 'JMX',
    wDbUrl: 'database JDBC URL', wDbUser: 'database user', wDbPwd: 'database password' };
  var finder = { ebx: [], jvms: null };
  function fieldOf(id) { var e = $(id); return e && e.closest('.field'); }
  function badge(field, text, cls) {
    if (!field) return;
    var lab = field.querySelector('label'); if (!lab) return;
    var b = lab.querySelector('.fbadge'); if (!b) { b = document.createElement('span'); lab.appendChild(b); }
    b.className = 'fbadge' + (cls ? ' ' + cls : ''); b.textContent = text;
  }
  function unmark(field) {
    if (!field) return;
    field.classList.remove('found', 'needs');
    var b = field.querySelector('label .fbadge'); if (b) b.remove();
    var g = field.querySelector('.suggest'); if (g) g.remove();
  }
  function clearFound() {
    document.querySelectorAll('#wizard .field.found, #wizard .field.needs, #wizard .field .suggest').forEach(function (f) {
      if (f.classList.contains('suggest')) f.remove(); else unmark(f);
    });
    var seg = document.querySelector('#wizard .segmented'); if (seg) seg.classList.remove('found');
    document.querySelectorAll('#wFound .fcard.picked').forEach(function (c) { c.classList.remove('picked'); });
  }
  // a highlight goes away as soon as the field is changed by hand
  ['wLabel', 'wUrl', 'wUser', 'wPwd', 'wLogDir', 'wProps', 'wServerType', 'wServerLogs', 'wJmxMatch', 'wJmxHttpPort', 'wDbOn', 'wDbUrl', 'wDbUser', 'wDbPwd'].forEach(function (id) {
    var e = $(id); if (!e) return;
    ['input', 'change'].forEach(function (ev) { e.addEventListener(ev, function (x) { if (x.isTrusted) unmark(fieldOf(id)); }); });
  });
  /** Sets a found value: an empty field takes it; a field the user already filled differently keeps its value and offers it. */
  function offer(id, value, filled, kept) {
    if (value === null || value === undefined || value === '') return;
    var e = $(id), f = fieldOf(id), v = String(value);
    var cur = e.type === 'checkbox' ? null : String(e.value || '');
    var empty = cur === '' || (id === 'wServerType' && cur === 'auto');
    if (empty) {
      e.value = v; e.dispatchEvent(new Event('input')); e.dispatchEvent(new Event('change'));
      f.classList.add('found'); badge(f, 'found'); filled.push(FIELD_NAMES[id] || id);
    } else if (e.type !== 'password' && cur.replace(/\\/g, '/').toLowerCase() !== v.replace(/\\/g, '/').toLowerCase()) {
      var g = document.createElement('div'); g.className = 'suggest';
      g.innerHTML = 'Found here: <code translate="no">' + esc(id === 'wServerType' ? (SERVER_NAMES[v] || v) : v) + '</code> <button class="link small" type="button">Use it</button>';
      g.querySelector('button').onclick = function () { e.value = v; e.dispatchEvent(new Event('input')); e.dispatchEvent(new Event('change')); unmark(f); f.classList.add('found'); badge(f, 'found'); };
      f.appendChild(g); kept.push(FIELD_NAMES[id] || id);
    }
  }
  function applyFound(f, card) {
    clearFound();
    if (card) card.classList.add('picked');
    var filled = [], kept = [];
    if (!val('wLabel')) offer('wLabel', f.label || f.id, filled, kept);   // a name already given is never offered over
    offer('wUrl', f.baseUrl, filled, kept);
    offer('wLogDir', f.logDir, filled, kept);
    offer('wProps', f.ebxProperties, filled, kept);
    offer('wServerType', f.serverType, filled, kept);
    offer('wServerLogs', f.serverLogDir, filled, kept);
    if (jmxMode() === 'off') {
      setJmxMode('local');
      var seg = document.querySelector('#wizard .segmented'); if (seg) seg.classList.add('found');
      filled.push('JMX: this machine');
    }
    if (jmxMode() === 'local') {
      offer('wJmxMatch', f.jmxLocalMatch || f.pid, filled, kept);
      offer('wJmxHttpPort', f.httpPort, filled, kept);
    }
    // the repository database: from ebx.properties (read when checking), from the JNDI datasource jdbc/EBX_REPOSITORY
    // of the server (filled in here), or to be typed in
    var dbTodo = false;
    if ($('wDbOn').checked && !f.databaseEmbedded) {
      if (f.databaseUrl) {
        offer('wDbUrl', f.databaseUrl, filled, kept);
        offer('wDbUser', f.databaseUser, filled, kept);
        if (f.databasePassword && !val('wDbPwd') && !/^keep /.test($('wDbPwd').placeholder || '')) offer('wDbPwd', f.databasePassword, filled, kept);
      } else if (!f.databaseFrom && !val('wDbUrl')) {
        ['wDbUrl', 'wDbUser', 'wDbPwd'].forEach(function (id) { var x = fieldOf(id); x.classList.add('needs'); badge(x, 'to fill', 'needs'); });
        dbTodo = true;
      }
    }
    // an embedded H2 repository is held open by EBX: it cannot be checked from here
    if (f.databaseEmbedded && $('wDbOn').checked) {
      $('wDbOn').checked = false; $('wDbOn').onchange();
      var df = fieldOf('wDbOn'); df.classList.add('found'); badge(df, 'off: embedded H2'); filled.push('database monitoring off (embedded H2)');
    }
    // what only a person can give: the read-only account
    var todo = [];
    var needsUser = state.cfg && state.cfg.edition === 'full';   // only data health signs in to EBX
    if (needsUser && !val('wUser')) { var uf = fieldOf('wUser'); uf.classList.add('needs'); badge(uf, 'to fill', 'needs'); todo.push('read-only EBX user'); }
    if (needsUser && !val('wPwd') && !/^keep /.test($('wPwd').placeholder || '')) { var pf = fieldOf('wPwd'); pf.classList.add('needs'); badge(pf, 'to fill', 'needs'); todo.push('its password'); }
    var missing = [];
    if (!f.logDir) missing.push('EBX log folder');
    if (!f.ebxProperties) missing.push('ebx.properties');
    if (dbTodo) todo.push('the database JDBC URL, user and password (ebx.properties has no ebx.persistence.url, and the JNDI datasource jdbc/EBX_REPOSITORY was not found in context.xml or server.xml; or untick the database check)');
    var dbNote = f.databaseUrl && f.databaseFrom ? ' Database connection read from ' + esc(f.databaseFrom) + ' (JNDI jdbc/EBX_REPOSITORY); it is used read-only.' : '';
    $('wFilled').innerHTML = ic('check', 'sm') + '<span><b>' + filled.length + ' field' + (filled.length === 1 ? '' : 's') + ' filled in</b> from ' +
      esc(f.baseUrl || ('process ' + (f.pid || ''))) + (filled.length ? ' (' + esc(filled.join(', ')) + ')' : '') + '. Check the highlighted fields.' +
      (kept.length ? ' Kept what you typed for ' + esc(kept.join(', ')) + ': the value found is offered under each.' : '') +
      (todo.length ? ' Still to fill: <b>' + esc(todo.join(' and ')) + '</b>.' : '') +
      (missing.length ? ' Not found: ' + esc(missing.join(' and ')) + ' (optional; you can save without them).' : '') + dbNote +
      '</span><span style="flex:1"></span><button class="link small" type="button" id="wClearFound">Clear highlights</button>';
    $('wFilled').classList.remove('hidden');
    $('wClearFound').onclick = function () { clearFound(); $('wFilled').classList.add('hidden'); };
    var first = document.querySelector('#wizard .field.needs input') || document.querySelector('#wizard .field.found input');
    if (first) { first.scrollIntoView({ behavior: 'smooth', block: 'center' }); if (first.closest('.field.needs')) setTimeout(function () { first.focus({ preventScroll: true }); }, 400); }
  }
  // a Java process that is not EBX: only its JVM part (JMX, server type and logs) is used
  function applyJvm(j, card) {
    clearFound();
    if (card) card.classList.add('picked');
    var filled = [], kept = [];
    if (jmxMode() === 'off') { setJmxMode('local'); var seg = document.querySelector('#wizard .segmented'); if (seg) seg.classList.add('found'); filled.push('JMX: this machine'); }
    if (jmxMode() === 'local') {
      offer('wJmxMatch', j.ebxHome || j.serverBase || j.pid, filled, kept);
      offer('wJmxHttpPort', (j.httpPorts || [])[0], filled, kept);
    }
    offer('wServerType', j.serverType, filled, kept);
    offer('wServerLogs', j.serverLogDir, filled, kept);
    $('wFilled').innerHTML = ic('check', 'sm') + '<span><b>' + filled.length + ' field' + (filled.length === 1 ? '' : 's') + ' filled in</b> from process ' + esc(j.pid) +
      ' (JVM only: it is not an EBX, so the EBX URL and folders are yours to give).</span>';
    $('wFilled').classList.remove('hidden');
  }
  function shortProcess(t) {
    t = String(t || '');
    return t.length > 140 ? t.slice(0, 137) + '...' : t;
  }
  // the same EBX: same address (localhost, 127.0.0.1 and this host's name count as one), or the same Java process folder
  function sameUrl(a, b) {
    function n(u) { return String(u || '').trim().toLowerCase().replace(/\/+$/, '').replace(/\/ebx$/, '')
      .replace(/\/\/(127\.0\.0\.1|\[::1\]|0\.0\.0\.0)(?=[:\/]|$)/, '//localhost').replace('//' + location.hostname.toLowerCase(), '//localhost'); }
    return !!a && !!b && n(a) === n(b);
  }
  function samePath(a, b) {
    function n(x) { return String(x || '').trim().replace(/\\/g, '/').replace(/\/+$/, '').toLowerCase(); }
    return !!a && !!b && n(a) === n(b);
  }
  function configuredAs(f) {
    var known = (state.cfg && state.cfg.instances) || [];
    return known.filter(function (i) {
      return i.id !== state.editingId && (sameUrl(f.baseUrl, i.baseUrl) || (i.jmxLocal && samePath(f.jmxLocalMatch, i.jmxLocalMatch)));
    })[0];
  }
  function renderFound() {
    // EBX already configured as an environment are left out (the one being edited stays)
    var skipped = [];
    var fresh = finder.ebx.filter(function (f) { var c = configuredAs(f); if (c) skipped.push(c.label || c.id); return !c; });
    finder.fresh = fresh;
    var html = fresh.map(function (f, n) {
      var meta = [f.folder || f.ebxHome, f.serverType ? (SERVER_NAMES[f.serverType] || f.serverType) : null, f.javaVersion ? 'Java ' + f.javaVersion : null,
        f.pid ? 'PID ' + f.pid : null, f.database ? 'database ' + f.database + (f.databaseUrl ? ' (JNDI)' : '') : (f.databaseFrom ? null : 'database: not found')].filter(Boolean);
      return '<div class="fcard" data-found="' + n + '"><div class="fi">' + ic('server') + '</div><div><b translate="no">' + esc(f.baseUrl || 'EBX (HTTP port not found)') + '</b>' +
        '<div class="hint" translate="no">' + esc(meta.join(' · ')) + '</div></div>' +
        '<div class="auto"><button type="button" data-use="' + n + '">' + ic('check', 'sm') + 'Use this EBX</button></div></div>';
    }).join('');
    if ($('wFindAll').checked && finder.jvms) {
      var others = finder.jvms.filter(function (j) { return !j.ebx && j.pid && !j.error; });
      html += others.map(function (j, n) {
        return '<div class="fcard other" data-jvm="' + n + '"><div class="fi">' + ic('cpu') + '</div><div><b>PID ' + esc(j.pid) + '</b> ' + chip('not EBX', 'off') +
          (j.serverType ? ' ' + chip(SERVER_NAMES[j.serverType] || j.serverType, 'envtag') : '') +
          '<div class="hint" translate="no">' + esc(shortProcess(j.displayName)) + (j.httpPorts && j.httpPorts.length ? ' · HTTP ' + esc(j.httpPorts.join(', ')) : '') + '</div></div>' +
          '<div class="auto"><button class="secondary small" type="button" data-usejvm="' + n + '">Use for JMX only</button></div></div>';
      }).join('') || '<div class="hint">No other Java process.</div>';
      finder.others = others;
    }
    var skippedNote = skipped.length ? '<div class="hint">Already configured, so not shown: <span translate="no">' + esc(skipped.join(', ')) + '</span>.</div>' : '';
    if (!fresh.length) {
      html = '<div class="hint">' + (skipped.length ? 'No other EBX is running on this machine.' :
        'No EBX is running on this machine (or it runs under another OS user).') + ' Start it and search again, or fill in the form below for an EBX elsewhere.</div>' + html;
    }
    html += skippedNote;
    $('wFound').innerHTML = html;
    $('wFound').querySelectorAll('[data-use]').forEach(function (b) {
      b.onclick = function () { applyFound(finder.fresh[Number(b.dataset.use)], b.closest('.fcard')); };
    });
    $('wFound').querySelectorAll('[data-usejvm]').forEach(function (b) {
      b.onclick = function () { applyJvm(finder.others[Number(b.dataset.usejvm)], b.closest('.fcard')); };
    });
  }
  function findEbx() {
    $('wFindBtn').disabled = true;
    $('wFound').innerHTML = '<div class="hint">Looking for EBX on this machine...</div>';
    var wantAll = $('wFindAll').checked;
    Promise.all([api('GET', 'api/v1/setup/discover'), wantAll ? api('GET', 'api/v1/jmx/local') : Promise.resolve(null)]).then(function (r) {
      finder.ebx = r[0] || []; finder.jvms = r[1];
      renderFound();
    }).catch(function (e) {
      $('wFound').innerHTML = '<div class="hint">' + esc(e.message) + ' Fill in the form below instead.</div>';
    }).then(function () { $('wFindBtn').disabled = false; });
  }
  $('wFindBtn').onclick = findEbx;
  $('wFindAll').onchange = function () {
    if ($('wFindAll').checked && !finder.jvms) {
      api('GET', 'api/v1/jmx/local').then(function (l) { finder.jvms = l; renderFound(); }).catch(function (e) { toast(e.message, true); });
    } else renderFound();
  };

  // JMX section: Java processes on this machine, EBX ones first; others behind "show all"
  var jmxShowAll = false;
  function renderJmxList(list) {
    var shown = jmxShowAll ? list : list.filter(function (j) { return j.ebx; });
    var hidden = list.length - shown.length;
    $('wJmxList').innerHTML = (shown.length ? '<table><thead><tr><th>PID</th><th>Process</th><th>EBX</th><th></th></tr></thead><tbody>' + shown.map(function (j) {
        return '<tr><td>' + esc(j.pid || '-') + '</td><td>' + esc(shortProcess(j.displayName)) + '<div class="hint">' + esc(j.error || j.ebxHome || j.serverBase || j.workingDir || '') +
          (j.httpPorts && j.httpPorts.length ? ' · HTTP ' + j.httpPorts.join(', ') : '') + '</div></td><td>' + (j.ebx ? chip('EBX', 'OK') : '') + (j.serverType ? ' ' + chip(SERVER_NAMES[j.serverType] || j.serverType, 'envtag') : '') + '</td>' +
          '<td>' + (j.pid && !j.error ? '<button class="secondary small" data-pick="' + esc(j.ebxHome || j.serverBase || j.pid) + '" data-port="' + esc((j.httpPorts || [])[0] || '') +
            '" data-type="' + esc(j.serverType || '') + '" data-logs="' + esc(j.serverLogDir || '') + '">Use</button>' : '') + '</td></tr>';
      }).join('') + '</tbody></table>' : '<span class="muted">' + (list.length ? 'No EBX among the Java processes on this machine.' : 'No other Java process found.') + '</span>') +
      (hidden ? ' <button class="link small" type="button" id="wJmxAll">Show the ' + hidden + ' other Java process' + (hidden === 1 ? '' : 'es') + '</button>' :
        jmxShowAll && list.some(function (j) { return !j.ebx; }) ? ' <button class="link small" type="button" id="wJmxAll">EBX only</button>' : '');
    if ($('wJmxAll')) $('wJmxAll').onclick = function () { jmxShowAll = !jmxShowAll; renderJmxList(list); };
    document.querySelectorAll('[data-pick]').forEach(function (b) { b.onclick = function () {
      $('wJmxMatch').value = b.dataset.pick; $('wJmxHttpPort').value = b.dataset.port || '';
      // the server type and log folder come with it, unless already filled in
      if (b.dataset.type && val('wServerType') === 'auto') $('wServerType').value = b.dataset.type;
      if (b.dataset.logs && !val('wServerLogs')) $('wServerLogs').value = b.dataset.logs;
    }; });
  }
  $('wJmxFind').onclick = function () {
    $('wJmxList').innerHTML = '<span class="muted">Looking for Java processes on this machine...</span>';
    api('GET', 'api/v1/jmx/local').then(renderJmxList).catch(function (e) { $('wJmxList').textContent = e.message; });
  };
  $('addEnv').onclick = function () { openWizard(null); };
  $('wCancel').onclick = function () { $('wizard').classList.add('hidden'); };
  $('wNext1').onclick = function () { if (!val('wLabel') || !val('wUrl')) { toast('Name and EBX URL are required', true); return; } step(2); runTest(); };
  $('wBack2').onclick = function () { step(1); };
  $('wRetest').onclick = runTest;
  $('wNext2').onclick = function () {
    api('POST', 'api/v1/config/instances', instanceForm()).then(function (r) { toast('Environment ' + r.saved + ' saved'); step(3); loadConfig(); loadFleet(); }).catch(function (e) { toast(e.message, true); });
  };
  $('wDone').onclick = function () { $('wizard').classList.add('hidden'); };

  // raw file
  $('rawLoad').onclick = function () { api('GET', 'api/v1/admin/config-file').then(function (r) { $('raw').value = r.text; $('rawMsg').textContent = r.file; }).catch(function (e) { toast(e.message, true); }); };
  $('rawSave').onclick = function () {
    api('PUT', 'api/v1/admin/config-file', { text: $('raw').value }).then(function (r) {
      var ws = (r.warnings || []).filter(function (w) { return w.level !== 'INFO'; });
      $('rawMsg').textContent = (r.saved ? 'Saved. ' : 'Not saved: fix the errors first. ') + ws.map(function (w) { return w.key + ': ' + w.message; }).join('  |  ');
      if (r.saved) { toast('Configuration saved'); loadConfig(); loadFleet(); }
    }).catch(function (e) { $('rawMsg').textContent = e.message; });
  };

  $('checkNow').onclick = function () {
    $('checkNow').disabled = true;
    api('POST', 'api/v1/collect').then(function () { toast('Checks finished'); return loadFleet(); }).catch(function (e) { toast(e.message, true); }).then(function () { $('checkNow').disabled = false; });
  };

  // ------------------------------------------------------------------ start
  loadLayoutFromServer().then(function () {
    applyPreset();
    if (state.fleet) { renderKpis(state.fleet); renderGlance(state.fleet); renderEnvs(state.fleet.instances || []); }
  });
  api('GET', 'api/v1/me').then(function (me) {
    state.me = me;
    $('user').textContent = me.user + (me.admin ? ' · admin' : ' · viewer');
    if (me.signOut) {
      var out = document.createElement('a');
      out.href = 'logout'; out.className = 'signout'; out.textContent = 'Sign out';
      $('user').after(out);
    }
    $('checkNow').classList.toggle('hidden', !me.admin);
    document.querySelectorAll('.admin-only').forEach(function (el) { el.classList.toggle('hidden', !me.admin); });
  }).catch(function () { }).then(function () {
    loadFleet().then(function () { show(location.hash.replace('#', '') || 'overview'); });
  });
})();
