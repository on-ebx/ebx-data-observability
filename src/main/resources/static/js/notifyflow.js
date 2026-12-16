/* Configuration > Alerts and Notifications: the names and looks of kinds, destinations and languages, and its sections
 * (one open at a time, in setup order; the building blocks are in uikit.js). */
import { $, state } from './core.js';
import { accDone, accInit, accRefresh, accSummary } from './uikit.js';

export var KIND_NAMES = { ebx: 'EBX', database: 'Database', memory: 'Memory', threads: 'Threads', disk: 'Disk', license: 'License',
  logs: 'Logs', data: 'Data', failover: 'Failover', other: 'Other' };
export var KIND_LOOK = { ebx: ['server', 'indigo'], database: ['db', 'teal'], memory: ['mem', 'blue'], threads: ['cpu', 'orange'], disk: ['box', 'slate'],
  license: ['key', 'amber'], logs: ['file', 'slate'], data: ['table', 'green'], failover: ['swap', 'rose'], other: ['info', 'slate'] };
export var LANG_NAMES = { en: 'English', fr: 'French', es: 'Spanish' };
/** icon and colour of each kind of destination, and of rotas and people when they are ticked in the routes */
export var DEST_LOOK = { email: ['mail', 'blue'], teams: ['chat', 'indigo'], 'teams-legacy': ['chat', 'indigo'], slack: ['hash', 'magenta'],
  webhook: ['plug', 'orange'], rota: ['rota', 'pink'], person: ['users', 'teal'] };

// ------------------------------------------------------------------ the sections of this screen
/** The sections of this mode (Standard leaves out the advanced ones) and role (Check is for administrators). */
function visibleSections() {
  var std = document.querySelector('[data-cfgpane="alerting"]').classList.contains('std'), admin = !!state.me.admin;
  return Array.prototype.filter.call(document.querySelectorAll('#nAcc > .nacc'), function (d) {
    return !(std && d.classList.contains('nadv')) && !(!admin && d.classList.contains('admin-only'));
  });
}

/** Numbers the sections shown (Standard has fewer) and hides Continue on the last one. */
export function refreshAcc() { accRefresh(visibleSections()); }

/** The one-line summary shown on a closed section. */
export function setSummary(key, html) { accSummary('nSum-' + key, html); }

/** Marks a section as set up. */
export function setDone(key, done) { accDone($('nAcc'), key, done); }

/** Wiring done once at start (event handlers); main.js calls it. */
export function init() {
  accInit($('nAcc'), $('nExpand'), visibleSections);
}
