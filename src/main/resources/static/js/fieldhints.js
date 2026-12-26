/* Text boxes everywhere: the grey suggestion becomes the value with Tab or the right arrow, and a field whose value
 * differs from what was saved is highlighted (class chgfield) until it is saved (core.js tells: obs:saved). */

/** Placeholders that are instructions or descriptions, not values to take. */
var NOT_A_VALUE = /^(keep |type |paste |choose |not set|configured|search|e\.g\.|for example)/i;
/** Where values are compared with the saved ones: the Configuration panes and dialogs, not the search boxes. */
var WATCHED = '#view-config, dialog';
var savedValues = new WeakMap();
var savedRadios = {};

/** The suggestion a field offers, or null: an empty text box whose placeholder is an example value. */
export function suggestion(el) {
  if (!el || !(el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') || el.value || el.readOnly || el.disabled) return null;
  if (el.tagName === 'INPUT' && !/^(text|url|email|number|)$/.test(el.getAttribute('type') || '')) return null;
  if (el.hasAttribute('data-nosuggest')) return null;
  var ph = (el.getAttribute('placeholder') || '').trim();
  if (!ph || NOT_A_VALUE.test(ph) || /[(<]|\.\.\./.test(ph)) return null;
  return ph;
}

function accept(el, value) {
  el.value = value;
  el.dispatchEvent(new Event('input', { bubbles: true }));
  el.dispatchEvent(new Event('change', { bubbles: true }));
}

function onKey(e) {
  if (e.altKey || e.ctrlKey || e.metaKey || e.shiftKey || (e.key !== 'Tab' && e.key !== 'ArrowRight')) return;
  var s = suggestion(e.target);
  if (s === null) return;
  accept(e.target, s);
  // Tab takes the suggestion and goes on to the next field; the right arrow stays here
  if (e.key === 'ArrowRight') e.preventDefault();
}

function watched(el) {
  return el && /^(INPUT|SELECT|TEXTAREA)$/.test(el.tagName) && el.type !== 'search' && el.type !== 'password' && !el.closest('[data-nochg]') && el.closest(WATCHED);
}
function fieldValue(el) { return el.type === 'checkbox' ? el.checked : el.value; }

/** Remembers the value a field had before it was touched. */
function remember(e) {
  var el = e.target;
  if (!watched(el)) return;
  if (el.type === 'radio') { if (el.name && !(el.name in savedRadios)) savedRadios[el.name] = checkedValue(el.name); return; }
  if (!savedValues.has(el)) savedValues.set(el, fieldValue(el));
}
function checkedValue(name) {
  var c = document.querySelector('input[type=radio][name="' + name + '"]:checked');
  return c ? c.value : null;
}

/** Marks a field (or a radio group's chosen choice) whose value differs from the remembered one. */
function compare(e) {
  var el = e.target;
  if (!watched(el)) return;
  if (el.type === 'radio') {
    document.querySelectorAll('input[type=radio][name="' + el.name + '"]').forEach(function (r) {
      (r.closest('label') || r).classList.toggle('chgfield', r.checked && savedRadios[el.name] !== undefined && r.value !== savedRadios[el.name]);
    });
    return;
  }
  if (savedValues.has(el)) el.classList.toggle('chgfield', fieldValue(el) !== savedValues.get(el));
}

/** After a save: what is shown is what is saved. */
function forget() {
  savedValues = new WeakMap();
  savedRadios = {};
  document.querySelectorAll('.chgfield').forEach(function (x) { x.classList.remove('chgfield'); });
}

/** Wiring done once at start (listeners on the whole page); main.js calls it. */
export function init() {
  document.addEventListener('keydown', onKey, true);
  ['focusin', 'pointerdown'].forEach(function (t) { document.addEventListener(t, remember, true); });
  ['input', 'change'].forEach(function (t) { document.addEventListener(t, compare, true); });
  document.addEventListener('obs:saved', forget);
}
