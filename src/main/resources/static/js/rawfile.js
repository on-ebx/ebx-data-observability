/* Configuration > Properties file. */
import { $, api, toast } from './core.js';
import { loadConfig } from './config.js';
import { loadFleet } from './fleet.js';


/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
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
}
