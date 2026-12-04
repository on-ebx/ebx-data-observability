/* Configuration > Properties file: the settings file as text, colour-coded as it is typed. */
import { $, api, toast } from './core.js';
import { loadConfig } from './config.js';
import { loadFleet } from './fleet.js';

// The text box stays the editor (typing, cursor, undo, copy and paste as before) with transparent text; a coloured
// copy of the same text lies exactly under it. Both use the same font, padding and no wrapping, and scroll together.

/** Settings the last Validate and save warned about, by key: their lines are marked (WARNING or ERROR). */
var rawWarned = {};

function rawEsc(s) { return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;'); }
function rawSpan(cls, s) { return s ? '<span class="' + cls + '">' + rawEsc(s) + '</span>' : ''; }
/** Words in comments worth noticing: (restart), and setting names. */
function rawComment(s) {
  return s.split(/(\(restart\)|\bobs\.[A-Za-z0-9_.\[\]-]+)/).map(function (part, i) {
    if (i % 2 === 0) return rawEsc(part);
    return part === '(restart)' ? rawSpan('pr-restart', part) : rawSpan('pr-ref-key', part);
  }).join('');
}
/** The kind of a value, for its colour. */
function rawValueClass(v) {
  var t = v.trim();
  if (/^ENC\(.*\)$/.test(t)) return 'pr-secret';
  if (/^(env|file|vault):/.test(t)) return 'pr-secret';
  if (/^(true|false|on|off|yes|no)$/i.test(t)) return 'pr-bool';
  if (/^-?\d+(\.\d+)?\s*(ms|s|m|h|d|KB|MB|GB|TB|KiB|MiB|GiB|%)?$/i.test(t)) return 'pr-num';
  if (/^(https?|jdbc|ldaps?|smtps?):/i.test(t)) return 'pr-url';
  return 'pr-val';
}
/** key = value: key, the separator with its spaces, and the value. */
function rawPair(line) {
  var m = /^(\s*)((?:\\.|[^\s=:\\])+)(\s*[=:]\s*|\s+)(.*)$/.exec(line);
  if (!m) return null;
  return { lead: m[1], key: m[2], sep: m[3], value: m[4] };
}

/**
 * The settings file as coloured HTML, line for line and character for character the same text (only wrapped in
 * spans), so it lines up under the text box. warned: { key: 'WARNING' | 'ERROR' } marks those settings' lines.
 * Exported for js-check, which checks that the text is kept exactly.
 */
export function highlightProperties(text, warned) {
  var lines = text.split('\n'), out = [], cont = false;
  warned = warned || {};
  for (var i = 0; i < lines.length; i++) {
    var line = lines[i], html, mark = '', comment = !cont && /^\s*[#!]/.test(line);
    if (cont) {
      html = rawSpan('pr-val', line);
    } else if (/^\s*$/.test(line)) {
      html = rawEsc(line);
    } else if (comment) {
      var body = line.replace(/^\s*[#!]\s?/, ''), off = rawPair(body);
      if (/^\s*[#!][=#*~-]{6,}\s*$/.test(line)) {
        html = rawSpan('pr-rule', line);
      } else if (/^\s*#\s*\d+\.\s+[A-Z][A-Z0-9 ,:&()\/.'-]*[A-Z)](\s+\(restart\))?\s*$/.test(line)) {
        // a section title: # 2. WEB SERVER: PORTS AND HTTPS   (restart)
        html = '<span class="pr-section">' + rawComment(line) + '</span>';
      } else if (off && /^obs\./.test(off.key) && line.indexOf(off.key) === line.length - body.length) {
        // an example switched off: #obs.some.key=value
        var hash = line.slice(0, line.length - body.length);
        html = '<span class="pr-off">' + rawSpan('pr-hash', hash) + rawSpan('pr-key', off.key) + rawSpan('pr-sep', off.sep) +
          rawSpan(rawValueClass(off.value), off.value) + '</span>';
      } else {
        html = '<span class="pr-comment">' + rawComment(line) + '</span>';
      }
    } else {
      var p = rawPair(line);
      if (p) {
        html = rawEsc(p.lead) + rawSpan('pr-key', p.key) + rawSpan('pr-sep', p.sep) + rawSpan(rawValueClass(p.value), p.value);
        var w = warned[p.key.replace(/\\(.)/g, '$1')];
        if (w) mark = w === 'ERROR' ? ' pr-error' : ' pr-warning';
      } else {
        html = rawSpan('pr-key', line);
      }
    }
    // a value going on to the next line: an odd number of \ at the end
    cont = !comment && /(^|[^\\])(\\\\)*\\$/.test(line);
    out.push(mark ? '<span class="pr-line' + mark + '">' + html + '</span>' : html);
  }
  // a last empty line keeps its height (the text box shows it)
  return out.join('\n') + '\n';
}

/** Colours the text again (at most once a frame) and keeps the coloured copy scrolled with the text box. */
function rawPaint() {
  var box = $('raw'), hl = $('rawHl');
  if (!box || !hl) return;
  if (box._painting) return;
  box._painting = true;
  requestAnimationFrame(function () {
    box._painting = false;
    hl.innerHTML = highlightProperties(box.value, rawWarned);
    rawSync();
  });
}
function rawSync() {
  var box = $('raw'), hl = $('rawHl');
  hl.scrollTop = box.scrollTop;
  hl.scrollLeft = box.scrollLeft;
}
function rawShow(text) {
  $('raw').value = text;
  rawPaint();
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('raw').addEventListener('input', function () { rawWarned = {}; rawPaint(); });
  $('raw').addEventListener('scroll', rawSync);
  // the box resized by its corner: the coloured copy follows its size by itself (same box); only the scroll changes
  $('rawLoad').onclick = function () { api('GET', 'api/v1/admin/config-file').then(function (r) { rawWarned = {}; rawShow(r.text); $('rawMsg').textContent = r.file; }).catch(function (e) { toast(e.message, true); }); };
  $('rawSave').onclick = function () {
    api('PUT', 'api/v1/admin/config-file', { text: $('raw').value }).then(function (r) {
      var ws = (r.warnings || []).filter(function (w) { return w.level !== 'INFO'; });
      rawWarned = {};
      ws.forEach(function (w) { if (w.key && rawWarned[w.key] !== 'ERROR') rawWarned[w.key] = w.level; });
      rawPaint();
      $('rawMsg').textContent = (r.saved ? 'Saved. ' : 'Not saved: fix the errors first. ') + ws.map(function (w) { return w.key + ': ' + w.message; }).join('  |  ');
      if (r.saved) { toast('Configuration saved'); loadConfig(); loadFleet(); }
    }).catch(function (e) { $('rawMsg').textContent = e.message; });
  };
  $('checkNow').onclick = function () {
    $('checkNow').disabled = true;
    api('POST', 'api/v1/collect').then(function () { toast('Checks finished'); return loadFleet(); }).catch(function (e) { toast(e.message, true); }).then(function () { $('checkNow').disabled = false; });
  };
}
