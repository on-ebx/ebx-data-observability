/*
 * Field help, dropdowns and language, shared by the dashboard (index.html) and the guided setup (setup.html).
 *
 *  - Texts live in messages files, not here: i18n/messages.properties (English, the default) and
 *    i18n/messages_<lang>.properties (fr, es). A key missing in a translation falls back to English.
 *  - Every field with a "help.<id>" message gets a small "?" button next to its label. Hover, focus or
 *    click it to read the help; Escape closes it.
 *  - Fields listed in CHOICES become dropdowns with the usual values. A value already in the
 *    properties file that is not in the list is kept and shown as "(current)", so nothing is lost.
 *  - The language picker (#langSlot) switches all of these at once and is remembered in this browser.
 *    ?lang=fr in the address also works.
 *  - Every password box gets an eye button at its right end to show what was typed, and hide it again.
 *    The eye and the "?" buttons are left out of the Tab order, so Tab goes from one box to the next.
 *
 * Load this file before app.js / setup.js; they call OBSF.enhance(root) after drawing rows.
 */
(function () {
  'use strict';

  var LANGUAGES = ['en', 'fr', 'es'];
  var BASE = 'i18n/messages';

  // ------------------------------------------------------------- dropdown values
  // kind: how a value is shown (dur 15m, ms 500ms, pct 85, frac 0.2, size 1GB, days 14, checks 5, tokens 200000, env, port, raw)
  // empty: what the empty value means (off, choose, plain) or def: the built-in default shown as "Default (...)"
  var DUR_OFF = { kind: 'dur', empty: 'off', values: ['15m', '30m', '1h', '2h', '4h', '6h', '12h', '1d', '2d', '7d'] };
  var DEVIATION = { kind: 'frac', empty: 'off', values: ['0.1', '0.2', '0.3', '0.5', '1'] };
  var ENV_TYPES = { kind: 'env', values: ['dev', 'test', 'stage', 'uat', 'prod', 'dr'] };
  var PORTS = { kind: 'port', empty: 'choose', values: ['587', '465', '25'] };

  /** id (or "f:" + data-f) -> dropdown spec */
  var CHOICES = {
    wEnv: ENV_TYPES, 'f:environment': ENV_TYPES,
    pkFresh: DUR_OFF, 'f:freshness': DUR_OFF,
    pkDev: DEVIATION, 'f:volumeDeviation': DEVIATION,
    mPort: PORTS, sPort: PORTS,
    mDigest: { kind: 'dur', def: '15m', values: ['5m', '15m', '30m', '1h', '4h', '1d'] },
    nRenotify: { kind: 'dur', def: '30m', values: ['15m', '30m', '1h', '2h', '4h', '1d'] },
    noWindow: { kind: 'dur', def: '30s', values: ['0', '15s', '30s', '1m', '2m', '5m'] },
    'f:wait': { kind: 'dur', empty: 'off', values: ['1m', '2m', '5m', '10m', '15m', '30m'] },
    'f:escalateAfter': { kind: 'dur', def: '15m', values: ['5m', '10m', '15m', '30m', '1h'] },
    iPlatform: { kind: 'dur', def: '5s', values: ['5s', '10s', '15s', '30s', '1m'] },
    iData: { kind: 'dur', def: '5m', values: ['30s', '1m', '2m', '5m'] },
    tSlow: { kind: 'dur', def: '10s', values: ['5s', '10s', '15s', '30s'] },
    tHeapW: { kind: 'pct', def: '85', values: ['70', '75', '80', '85', '90'] },
    tHeapC: { kind: 'pct', def: '95', values: ['85', '90', '95', '98'] },
    tGc: { kind: 'pct', def: '10', values: ['5', '10', '15', '20'] },
    tThreads: { kind: 'pct', def: '90', values: ['75', '80', '90', '95'] },
    t5xx: { kind: 'pct', def: '5', values: ['1', '2', '5', '10'] },
    tDb: { kind: 'ms', def: '500ms', values: ['100ms', '250ms', '500ms', '1000ms', '2000ms'] },
    tStart: { kind: 'dur', def: '10m', values: ['0', '5m', '10m', '15m', '30m', '1h'] },
    tStuck: { kind: 'dur', def: '5m', values: ['2m', '5m', '10m', '15m', '30m'] },
    tIdleTx: { kind: 'dur', def: '10m', values: ['5m', '10m', '15m', '30m', '1h'] },
    tLicW: { kind: 'days', def: '180', values: ['60', '90', '120', '180', '270', '365'] },
    tLicC: { kind: 'days', def: '60', values: ['14', '30', '45', '60', '90'] },
    tLicTW: { kind: 'days', def: '15', values: ['7', '10', '15', '21', '30'] },
    tLicTC: { kind: 'days', def: '7', values: ['3', '5', '7', '10', '14'] },
    wLicW: { kind: 'days', empty: 'default', values: ['60', '90', '120', '180', '270', '365'] },
    wLicC: { kind: 'days', empty: 'default', values: ['14', '30', '45', '60', '90'] },
    wLicTW: { kind: 'days', empty: 'default', values: ['7', '10', '15', '21', '30'] },
    wLicTC: { kind: 'days', empty: 'default', values: ['3', '5', '7', '10', '14'] },
    tDiskW: { kind: 'pct', def: '85', values: ['70', '75', '80', '85', '90'] },
    tDiskC: { kind: 'pct', def: '95', values: ['85', '90', '95', '98'] },
    tDiskRead: { kind: 'ms', def: '2ms', values: ['1ms', '2ms', '5ms', '10ms', '20ms'] },
    tDiskWrite: { kind: 'ms', def: '10ms', values: ['5ms', '10ms', '20ms', '50ms', '100ms'] },
    foAfter: { kind: 'checks', def: '5', values: ['3', '5', '10', '20'] },
    foCool: { kind: 'dur', def: '30m', values: ['10m', '30m', '1h', '2h', '4h'] },
    foWait: { kind: 'dur', def: '5m', values: ['2m', '5m', '10m', '15m', '30m'] },
    aiTimeout: { kind: 'dur', def: '1m', values: ['30s', '1m', '2m', '5m'] },
    aiBudget: { kind: 'tokens', def: '200000', values: ['50000', '100000', '200000', '500000', '1000000'] },
    aiVer: { kind: 'raw', empty: 'plain', values: ['2024-10-21', '2024-06-01', '2025-01-01-preview'] },
    stoKeep: { kind: 'dur', def: '30d', values: ['7d', '14d', '30d', '60d', '90d', '180d'] },
    stoRaw: { kind: 'dur', def: '2d', values: ['1d', '2d', '3d', '7d'] },
    stoAudit: { kind: 'dur', def: '365d', values: ['90d', '180d', '365d', '730d'] },
    stoMem: { kind: 'size', def: '512MB', values: ['256MB', '512MB', '1GB', '2GB'] },
    logKeep: { kind: 'days', def: '14', values: ['7', '14', '30', '60', '90'] },
    logMax: { kind: 'size', def: '1GB', values: ['250MB', '500MB', '1GB', '2GB', '5GB'] }
  };

  // ------------------------------------------------------------- messages
  var lang = pickLanguage();
  var en = {}, msg = {};
  var loaded = null;

  function pickLanguage() {
    var q = (location.search.match(/[?&]lang=([a-z]{2})/) || [])[1];
    var saved = null;
    try { saved = localStorage.getItem('obs.lang'); } catch (e) { saved = null; }
    var l = q || saved || 'en';
    return LANGUAGES.indexOf(l) >= 0 ? l : 'en';
  }

  /** a small .properties reader: key=value or key: value, # and ! comments, \ line continuation, \n \t \uXXXX */
  function parseProperties(text) {
    var out = {}, lines = text.replace(/\r\n?/g, '\n').split('\n'), buf = '';
    for (var i = 0; i < lines.length; i++) {
      var line = buf + lines[i].replace(/^\s+/, '');
      buf = '';
      if (!line || line.charAt(0) === '#' || line.charAt(0) === '!') continue;
      var bs = line.match(/\\+$/);
      if (bs && bs[0].length % 2 === 1) { buf = line.slice(0, -1); continue; }
      var m = line.match(/^((?:\\.|[^=:\s])+)\s*[=:\s]\s*([\s\S]*)$/);
      if (!m) continue;
      out[unescape(m[1])] = unescape(m[2]);
    }
    return out;
  }
  function unescape(s) {
    return s.replace(/\\u([0-9a-fA-F]{4})|\\(.)/g, function (all, u, c) {
      if (u) return String.fromCharCode(parseInt(u, 16));
      return c === 'n' ? '\n' : c === 't' ? '\t' : c;
    });
  }
  function fetchProps(url) {
    return fetch(url, { cache: 'no-cache', credentials: 'same-origin' })
      .then(function (r) { return r.ok ? r.text() : ''; })
      .then(parseProperties)
      .catch(function () { return {}; });
  }

  /** loads English (always, as the fallback) and the chosen language */
  function load(l) {
    var first = Object.keys(en).length ? Promise.resolve(en) : fetchProps(BASE + '.properties').then(function (m) { en = m; return m; });
    return first.then(function () {
      return l === 'en' ? {} : fetchProps(BASE + '_' + l + '.properties');
    }).then(function (m) {
      msg = m; lang = l;
      document.documentElement.lang = l;
      if (!exact) buildIndex(); else cache = {};
    });
  }

  /** the text for key in the current language (English when missing), with {0}, {1} replaced */
  function t(key) {
    var s = Object.prototype.hasOwnProperty.call(msg, key) ? msg[key] : en[key];
    if (s === undefined) return null;
    var args = Array.prototype.slice.call(arguments, 1);
    return s.replace(/\{(\d+)\}/g, function (all, n) { return args[n] !== undefined ? args[n] : all; });
  }
  function has(key) { return Object.prototype.hasOwnProperty.call(en, key) || Object.prototype.hasOwnProperty.call(msg, key); }

  // ------------------------------------------------------------- value labels
  function number(n) { try { return Number(n).toLocaleString(lang); } catch (e) { return String(n); } }
  function plural(unit, n) { return t('unit.' + unit + (Number(n) === 1 ? '.one' : '.other'), number(n)); }

  function label(kind, v) {
    var m;
    switch (kind) {
      case 'dur':
        if (v === '0') return t('choice.off');
        m = /^(\d+)\s*(ms|s|m|h|d)$/i.exec(v);
        if (!m) return v;
        if (m[2] === 'ms') return t('unit.ms', number(m[1]));
        return plural({ s: 'second', m: 'minute', h: 'hour', d: 'day' }[m[2].toLowerCase()], m[1]);
      case 'ms':
        m = /^(\d+)\s*ms$/i.exec(v);
        if (!m) return label('dur', v);
        return Number(m[1]) >= 1000 && Number(m[1]) % 1000 === 0 ? plural('second', Number(m[1]) / 1000) : t('unit.ms', number(m[1]));
      case 'pct': return isFinite(v) ? t('unit.percent', number(v)) : v;
      case 'frac': return isFinite(v) ? t('unit.percent', number(Math.round(Number(v) * 1000) / 10)) : v;
      case 'size':
        m = /^(\d+)\s*(MB|GB)$/i.exec(v);
        return m ? t(m[2].toUpperCase() === 'GB' ? 'unit.gb' : 'unit.mb', number(m[1])) : v;
      case 'days': return isFinite(v) ? plural('day', v) : v;
      case 'checks': return isFinite(v) ? plural('check', v) : v;
      case 'tokens': return isFinite(v) ? t('unit.tokens', number(v)) : v;
      case 'env': return t('env.type.' + v) || v;
      case 'port': return t('port.' + v) || v;
      default: return v;
    }
  }
  function emptyLabel(spec) {
    if (spec.def) return t('choice.default', label(spec.kind, spec.def));
    return t(spec.empty === 'off' ? 'choice.off' : spec.empty === 'choose' ? 'choice.choose' : 'choice.defaultPlain');
  }

  // ------------------------------------------------------------- dropdowns
  var nativeValue = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value');

  /** writes the option texts of a converted select in the current language */
  function relabel(sel) {
    var spec = sel._obsSpec;
    if (!spec || !Object.keys(en).length) return;
    Array.prototype.forEach.call(sel.options, function (o) {
      if (o.value === '' && (spec.def || spec.empty)) o.textContent = emptyLabel(spec);
      else if (o.dataset.current) o.textContent = t('choice.current', o.value);
      else o.textContent = label(spec.kind, o.value);
    });
  }

  /** makes sure the select can show v, adding "v (current)" when v is not one of the choices */
  function ensure(sel, v) {
    for (var i = 0; i < sel.options.length; i++) { if (sel.options[i].value === v) return; }
    var o = document.createElement('option');
    o.value = v; o.dataset.current = '1';
    o.textContent = Object.keys(en).length ? t('choice.current', v) : v;
    sel.appendChild(o);
  }

  /** a select whose value setter accepts values outside the list (keeps what is in the file) */
  function patch(sel) {
    if (sel._obsPatched) return sel;
    Object.defineProperty(sel, 'value', {
      configurable: true,
      get: function () { return nativeValue.get.call(this); },
      set: function (v) {
        v = v === null || v === undefined ? '' : String(v);
        var hasEmpty = Array.prototype.some.call(this.options, function (o) { return o.value === ''; });
        if (v === '' && !hasEmpty) { this.selectedIndex = this.options.length ? 0 : -1; return; }
        ensure(this, v); nativeValue.set.call(this, v);
      }
    });
    sel._obsPatched = true;
    return sel;
  }

  /** replaces an <input> by a <select> with the same id, data-f, classes and current value */
  function toSelect(inp, spec) {
    if (!inp || inp.tagName === 'SELECT' || inp.type === 'checkbox' || inp.type === 'radio') return inp;
    var sel = document.createElement('select');
    ['id', 'className', 'disabled', 'title'].forEach(function (k) { if (inp[k]) sel[k] = inp[k]; });
    if (inp.dataset.f) sel.dataset.f = inp.dataset.f;
    var values = (spec.def || spec.empty ? [''] : []).concat(spec.values);
    values.forEach(function (v) { var o = document.createElement('option'); o.value = v; o.textContent = v; sel.appendChild(o); });
    sel._obsSpec = spec;
    patch(sel);
    var cur = inp.value || inp.getAttribute('value') || '';
    inp.parentNode.replaceChild(sel, inp);
    sel.value = cur;
    relabel(sel);
    return sel;
  }

  function keyOf(el) {
    if (el.id && (CHOICES[el.id] || has('help.' + el.id) || !Object.keys(en).length)) return el.id;
    return el.dataset && el.dataset.f ? 'f:' + el.dataset.f : el.id;
  }
  function helpKey(key) { return 'help.' + String(key).replace(':', '.'); }

  // ------------------------------------------------------------- copy to the clipboard
  /**
   * Copies text; resolves true when it worked. The Clipboard API needs HTTPS or localhost: on plain HTTP elsewhere a
   * hidden text area is copied the older way instead.
   */
  function copyText(text) {
    var s = String(text === null || text === undefined ? '' : text);
    if (navigator.clipboard && window.isSecureContext) {
      return navigator.clipboard.writeText(s).then(function () { return true; }, function () { return legacyCopy(s); });
    }
    return Promise.resolve(legacyCopy(s));
  }
  function legacyCopy(s) {
    var ta = document.createElement('textarea');
    ta.value = s; ta.setAttribute('readonly', ''); ta.style.position = 'fixed'; ta.style.opacity = '0'; ta.style.left = '-9999px';
    document.body.appendChild(ta);
    ta.select();
    var ok = false;
    try { ok = document.execCommand('copy'); } catch (e) { ok = false; }
    ta.remove();
    return ok;
  }
  var COPY_ICON = '<svg viewBox="0 0 24 24" width="13" height="13" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">' +
    '<rect x="9" y="9" width="12" height="12" rx="2"/><path d="M5 15H4a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h10a1 1 0 0 1 1 1v1"/></svg>';
  /** A small copy button for tips: copies what text() returns and says Copied for a moment. */
  function copyButton(text, cls) {
    var b = document.createElement('button');
    b.type = 'button'; b.className = 'tcopy' + (cls ? ' ' + cls : ''); b.innerHTML = COPY_ICON;
    var label = t('ui.copy') || 'Copy';
    b.title = label; b.setAttribute('aria-label', label);
    b.addEventListener('click', function (e) {
      e.preventDefault(); e.stopPropagation();
      copyText(text()).then(function (ok) {
        var done = ok ? (t('ui.copied') || 'Copied') : (t('ui.select_the_text_and_copy_it') || 'Select the text and copy it');
        b.classList.toggle('done', ok); b.title = done; b.setAttribute('aria-label', done);
        setTimeout(function () { b.classList.remove('done'); b.title = label; b.setAttribute('aria-label', label); }, 1500);
      });
    });
    return b;
  }

  // ------------------------------------------------------------- tooltip
  // It stays open while the mouse is on the ? or on the tip itself (so its text can be selected and copied), and when
  // the ? was clicked until a click elsewhere or Escape.
  var tip, owner, pinned = false, hideTimer = 0;
  var HIDE_DELAY = 250;
  function ensureTip() {
    if (tip) return tip;
    tip = document.createElement('div');
    tip.className = 'qtip hidden'; tip.id = 'qtip'; tip.setAttribute('role', 'tooltip');
    tip.addEventListener('mouseenter', function () { clearTimeout(hideTimer); });
    tip.addEventListener('mouseleave', function () { if (!pinned) laterHide(); });
    document.body.appendChild(tip);
    document.addEventListener('keydown', function (e) { if (e.key === 'Escape') hide(); });
    document.addEventListener('click', function (e) { if (owner && !e.target.closest('.qhelp') && !e.target.closest('#qtip')) hide(); });
    window.addEventListener('scroll', function (e) { if (!tip.contains(e.target)) hide(); }, true);
    return tip;
  }
  function laterHide() { clearTimeout(hideTimer); hideTimer = setTimeout(hide, HIDE_DELAY); }
  function show(btn) {
    var tt = ensureTip();
    clearTimeout(hideTimer);
    if (owner !== btn) pinned = false;
    owner = btn;
    var text = t(btn.dataset.helpKey) || '';
    render(tt, text);
    tt.classList.remove('hidden');
    btn.setAttribute('aria-describedby', 'qtip');
    // help with examples (several lines, `code`) gets more room
    var wide = text.indexOf('\n') >= 0 || text.indexOf('`') >= 0;
    tt.classList.toggle('wide', wide);
    var r = btn.getBoundingClientRect(), w = Math.min(wide ? 460 : 320, window.innerWidth - 24);
    tt.style.maxWidth = w + 'px';
    var tw = tt.offsetWidth, th = tt.offsetHeight;
    var left = Math.max(12, Math.min(r.left + r.width / 2 - tw / 2, window.innerWidth - tw - 12));
    var top = r.top - th - 10;
    if (top < 8) top = r.bottom + 10;
    tt.style.left = left + 'px'; tt.style.top = top + 'px';
  }
  /**
   * Help text as text nodes: a new line per \n, and `...` shown as code (a pattern to copy, with its own copy button).
   * A copy button in the corner copies the whole help. Never parsed as HTML.
   */
  function render(el, text) {
    el.textContent = '';
    var plain = String(text).replace(/`/g, '');
    el.appendChild(copyButton(function () { return plain; }, 'tall'));
    String(text).split('\n').forEach(function (line, i) {
      var row = document.createElement('div');
      row.className = 'qline';
      String(line).split('`').forEach(function (part, j) {
        if (!part) return;
        if (j % 2) {
          var c = document.createElement('code'); c.textContent = part; row.appendChild(c);
          row.appendChild(copyButton(function () { return part; }));
        } else row.appendChild(document.createTextNode(part));
      });
      if (!row.childNodes.length) row.innerHTML = '&nbsp;';
      el.appendChild(row);
    });
  }
  function hide() {
    clearTimeout(hideTimer);
    if (tip) tip.classList.add('hidden');
    if (owner) owner.removeAttribute('aria-describedby');
    owner = null; pinned = false;
  }

  function helpButton(key, name) {
    var b = document.createElement('button');
    b.type = 'button'; b.className = 'qhelp'; b.textContent = '?';
    // out of the Tab order: Tab goes from one box to the next; the mouse opens the help
    b.tabIndex = -1;
    b.dataset.helpKey = key; b.dataset.helpName = name || '';
    b.setAttribute('aria-label', t('help.button', name || '') || 'Help');
    b.addEventListener('mouseenter', function () { show(b); });
    // a short delay, so the mouse can move onto the tip to select or copy its text
    b.addEventListener('mouseleave', function () { if (!pinned && document.activeElement !== b) laterHide(); });
    b.addEventListener('focus', function () { show(b); });
    b.addEventListener('blur', function (e) { if (!pinned && !(e.relatedTarget && tip && tip.contains(e.relatedTarget))) laterHide(); });
    // a click keeps it open (pinned) until a click elsewhere or Escape; a second click closes it
    b.addEventListener('click', function (e) {
      e.preventDefault(); e.stopPropagation();
      if (owner === b && pinned && !tip.classList.contains('hidden')) { hide(); return; }
      show(b); pinned = true;
    });
    return b;
  }

  // ------------------------------------------------------------- show or hide a password
  // An eye button inside the right end of each password box shows what was typed, and hides it again. It is left out of
  // the Tab order (Tab goes from one box to the next) and keeps the cursor in the box. Its texts are written in English
  // and translated with the rest of the page (ui.show_password, ui.hide_password). A box with data-reveal="off" (one
  // that already has its own Show box) is left as it is; data-password stays on the box, so code can still tell it holds
  // a password while it is shown.
  var EYE = '<svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">' +
    '<path d="M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z"/><circle cx="12" cy="12" r="3"/></svg>';
  var EYE_OFF = '<svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">' +
    '<path d="M3 3l18 18"/><path d="M10.6 5.1A10.4 10.4 0 0 1 12 5c6.5 0 10 7 10 7a17.6 17.6 0 0 1-3.2 4.1"/>' +
    '<path d="M6.6 6.6C3.8 8.4 2 12 2 12s3.5 7 10 7a9.7 9.7 0 0 0 5.4-1.6"/><path d="M9.9 9.9a3 3 0 0 0 4.2 4.2"/></svg>';

  function showPassword(inp, b, shown) {
    inp.type = shown ? 'text' : 'password';
    var text = shown ? 'Hide password' : 'Show password';
    b.innerHTML = shown ? EYE_OFF : EYE;
    b.title = text; b.setAttribute('aria-label', text);
    b.setAttribute('aria-pressed', shown ? 'true' : 'false');
  }
  function addReveal(inp) {
    if (inp._obsReveal || inp.type !== 'password' || inp.dataset.reveal === 'off' || !inp.parentNode) return;
    inp._obsReveal = true;
    inp.setAttribute('data-password', '');
    var focused = document.activeElement === inp;
    var box = document.createElement('span');
    box.className = 'pwbox';
    inp.parentNode.insertBefore(box, inp);
    box.appendChild(inp);
    var b = document.createElement('button');
    b.type = 'button'; b.className = 'pweye'; b.tabIndex = -1;
    showPassword(inp, b, false);
    // the cursor stays in the box while the eye is clicked
    b.addEventListener('mousedown', function (e) { e.preventDefault(); });
    b.addEventListener('click', function (e) {
      e.preventDefault();
      showPassword(inp, b, inp.type === 'password');
      inp.focus();
    });
    box.appendChild(b);
    if (focused) inp.focus();
  }
  function addReveals(root) {
    if (!root || !root.querySelectorAll) return;
    if (root.matches && root.matches('input[type=password]')) addReveal(root);
    root.querySelectorAll('input[type=password]').forEach(addReveal);
  }
  // a password is hidden again before its form is sent, so the browser does not keep it as plain text
  document.addEventListener('submit', function (e) {
    e.target.querySelectorAll('.pwbox .pweye[aria-pressed="true"]').forEach(function (b) {
      showPassword(b.parentNode.querySelector('input'), b, false);
    });
  }, true);
  // password boxes the screens draw later (dialogs, wizards, rows) get their eye too
  if (window.MutationObserver) {
    new MutationObserver(function (list) {
      list.forEach(function (m) { m.addedNodes.forEach(function (n) { if (n.nodeType === 1) addReveals(n); }); });
    }).observe(document.documentElement, { subtree: true, childList: true });
  }

  // ------------------------------------------------------------- enhance
  function convert(root) {
    root.querySelectorAll('input, select').forEach(function (el) {
      var key = keyOf(el);
      if (key && CHOICES[key]) toSelect(el, CHOICES[key]);
    });
  }
  function addHelp(root) {
    root.querySelectorAll('input, select, textarea').forEach(function (el) {
      var key = keyOf(el);
      if (!key || !has(helpKey(key))) return;
      var field = el.closest('.field') || el.parentNode;
      var lab = el.closest('label') || (field && field.querySelector('label'));
      if (!lab || lab.querySelector('.qhelp')) return;
      lab.appendChild(helpButton(helpKey(key), (lab.textContent || '').trim()));
    });
    root.querySelectorAll('[data-help-key]').forEach(function (h) {
      if (h.classList.contains('qhelp') || h.querySelector('.qhelp')) return;
      var k = 'help.' + h.dataset.helpKey.replace(':', '.');
      if (has(k)) h.appendChild(helpButton(k, (h.textContent || '').trim()));
    });
  }
  /** texts of everything already drawn: option labels, [data-msg] elements, help button names */
  function applyTexts(root) {
    root = root || document;
    root.querySelectorAll('select').forEach(function (s) { if (s._obsSpec) relabel(s); });
    root.querySelectorAll('[data-msg]').forEach(function (e) { var s = t(e.dataset.msg); if (s !== null) e.textContent = s; });
    root.querySelectorAll('.qhelp').forEach(function (b) { b.setAttribute('aria-label', t('help.button', b.dataset.helpName) || 'Help'); });
    if (owner) show(owner);
    if (root === document) { translateTree(document); translateTitle(); watch(); }
    var picker = document.getElementById('langSel');
    if (picker) { picker.value = lang; picker.setAttribute('aria-label', t('lang.label') || 'Language'); picker.title = t('lang.label') || 'Language'; }
  }

  /** dropdowns now, help and texts as soon as the messages are loaded */
  function enhance(root) {
    root = root || document;
    convert(root);
    addReveals(root);
    loaded.then(function () { addHelp(root); applyTexts(root); });
  }

  /** a dropdown of environments: All environments, then each one */
  function envSelect(sel, envs, allValue) {
    var cur = sel.value;
    sel.innerHTML = '<option value="' + esc(allValue) + '" data-msg="env.all">' + esc(t('env.all') || 'All environments') + '</option>' +
      (envs || []).map(function (e) { return '<option value="' + esc(e.id) + '">' + esc(e.id + (e.environment ? ' (' + e.environment + ')' : '')) + '</option>'; }).join('');
    patch(sel);
    sel.value = cur || allValue;
  }
  function esc(s) { return String(s === null || s === undefined ? '' : s).replace(/[&<>"']/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]; }); }


  // ------------------------------------------------------------- whole-screen translation
  // Screens are written in English. Every text on the page whose English matches a ui.* message is
  // shown in the chosen language; {0}, {1} in a message stand for values kept from the screen text
  // (numbers, names), themselves translated again when they match. New content drawn by the dashboard
  // (every refresh, toasts, dialogs) is translated as it appears. Elements marked translate="no"
  // (data from EBX, the properties file editor) are left as they are.
  var exact = null, patterns = [], cache = {};
  var nodes = new WeakMap(), attrs = new WeakMap();
  var ATTRS = ['placeholder', 'title', 'aria-label'];
  var SKIP = 'script,style,textarea,code,pre,[translate="no"],.qtip';

  function reEsc(s) { return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'); }
  function buildIndex() {
    exact = {}; patterns = []; cache = {};
    Object.keys(en).forEach(function (k) {
      if (k.indexOf('ui.') !== 0) return;
      var v = en[k].trim();
      if (/\{\d\}/.test(v)) {
        var order = [], src = '^' + v.split(/(\{\d\})/).map(function (part) {
          var m = /^\{(\d)\}$/.exec(part);
          if (m) { order.push(Number(m[1])); return '(.+?)'; }
          return reEsc(part);
        }).join('') + '$';
        var fixed = v.replace(/\{\d\}/g, '');
        // a short text with a value on both sides ("{0} of {1}") is for figures and names ("13 MB of 1.5 GB"), not for
        // whole sentences that happen to contain its words ("The disk of the EBX log folder is 90 % full.")
        var loose = /^\{\d\}/.test(v) && /\{\d\}$/.test(v) && fixed.length < 10 && /[A-Za-z]/.test(fixed);
        patterns.push({ key: k, re: new RegExp(src), order: order, weight: fixed.length, loose: loose });
      } else if (!(v in exact)) {
        exact[v] = k;
      }
    });
    patterns.sort(function (a, b) { return b.weight - a.weight; });
  }

  /** the English text s in the current language (s itself when nothing matches) */
  function translateText(s) {
    if (lang === 'en' || !s || !exact) return s;
    var lead = s.match(/^\s*/)[0], trail = s.match(/\s*$/)[0], core = s.trim();
    if (!core || !/[A-Za-z]/.test(core)) return s;
    if (Object.prototype.hasOwnProperty.call(cache, core)) return lead + cache[core] + trail;
    var out = core, k = exact[core.replace(/\s+/g, ' ')];
    if (k) out = t(k);
    else {
      for (var i = 0; i < patterns.length; i++) {
        var p = patterns[i], m = p.re.exec(core);
        if (!m) continue;
        if (p.loose && m.slice(1).some(function (x) { return x.trim().split(/\s+/).length > 4; })) continue;
        var args = [];
        p.order.forEach(function (n, j) { args[n] = translateText(m[j + 1]); });
        out = t.apply(null, [p.key].concat(args));
        break;
      }
    }
    cache[core] = out;
    return lead + out + trail;
  }

  function skipped(el) { return !el || (el.closest && el.closest(SKIP)); }
  function doNode(n) {
    if (skipped(n.parentElement)) return;
    var cur = n.nodeValue, rec = nodes.get(n);
    var english = rec && cur === rec.shown ? rec.en : cur;
    var shown = translateText(english);
    if (shown !== cur) n.nodeValue = shown;
    nodes.set(n, { en: english, shown: shown });
  }
  function doAttrs(el) {
    if (skipped(el)) return;
    var recs = attrs.get(el) || {};
    ATTRS.forEach(function (a) {
      if (!el.hasAttribute(a) || (a === 'aria-label' && el.classList.contains('qhelp'))) return;
      var cur = el.getAttribute(a), rec = recs[a];
      var english = rec && cur === rec.shown ? rec.en : cur;
      var shown = translateText(english);
      if (shown !== cur) el.setAttribute(a, shown);
      recs[a] = { en: english, shown: shown };
    });
    attrs.set(el, recs);
  }
  function translateTree(root) {
    if (!exact) return;
    if (root.nodeType === 3) { doNode(root); return; }
    if (root.nodeType !== 1 && root.nodeType !== 9) return;
    var base = root.nodeType === 9 ? root.body : root;
    if (!base) return;
    if (base.nodeType === 1) doAttrs(base);
    var w = document.createTreeWalker(base, NodeFilter.SHOW_TEXT | NodeFilter.SHOW_ELEMENT), n;
    while ((n = w.nextNode())) { if (n.nodeType === 3) doNode(n); else doAttrs(n); }
  }
  var titleEn = null;
  function translateTitle() {
    if (titleEn === null || (document.title !== translateText(titleEn) && document.title !== titleEn)) titleEn = document.title;
    var want = translateText(titleEn);
    if (document.title !== want) document.title = want;
  }

  var observer = null;
  function watch() {
    if (observer || !window.MutationObserver) return;
    observer = new MutationObserver(function (list) {
      // in English the screen already reads right: nothing to walk on every refresh
      // (switching language translates or restores the whole page itself)
      if (lang === 'en') return;
      list.forEach(function (m) {
        if (m.type === 'characterData') doNode(m.target);
        else if (m.type === 'attributes') doAttrs(m.target);
        else m.addedNodes.forEach(function (n) { translateTree(n); });
      });
    });
    observer.observe(document.body, { subtree: true, childList: true, characterData: true, attributes: true, attributeFilter: ATTRS });
  }

  // dialogs opened by the dashboard are translated too
  var nativeConfirm = window.confirm.bind(window), nativeAlert = window.alert.bind(window);
  window.confirm = function (m) { return nativeConfirm(translateText(String(m))); };
  window.alert = function (m) { return nativeAlert(translateText(String(m))); };

  // ------------------------------------------------------------- language picker
  function setLanguage(l) {
    if (LANGUAGES.indexOf(l) < 0) l = 'en';
    try { localStorage.setItem('obs.lang', l); } catch (e) { /* private window: the choice lasts this page only */ }
    loaded = load(l).then(function () { addHelp(document); applyTexts(document); });
    return loaded;
  }
  function picker() {
    var slot = document.getElementById('langSlot');
    if (!slot || document.getElementById('langSel')) return;
    var sel = document.createElement('select');
    sel.id = 'langSel'; sel.className = 'lang';
    LANGUAGES.forEach(function (l) {
      var o = document.createElement('option');
      o.value = l; o.dataset.msg = 'lang.' + l; o.textContent = l.toUpperCase();
      sel.appendChild(o);
    });
    sel.value = lang;
    sel.addEventListener('change', function () { setLanguage(sel.value); });
    slot.appendChild(sel);
  }

  window.OBSF = {
    enhance: enhance, toSelect: toSelect, patch: patch, envSelect: envSelect, t: t, tr: translateText, setLanguage: setLanguage,
    copy: copyText, copyButton: copyButton,
    language: function () { return lang; }, languages: LANGUAGES.slice(), choices: CHOICES,
    ready: function () { return loaded; }
  };

  loaded = load(lang);
  picker();
  enhance(document);
  loaded.then(function () { applyTexts(document); });
})();
