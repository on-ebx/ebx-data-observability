/* Alerts of one environment switched off or on (administrators): the note on its card, the button and the dialog. */
import { $, api, esc, ic, state, toast } from './core.js';

// "18 Nov, 14:00": a short local date and time
function whenText(iso) {
  if (!iso) return '';
  var d = new Date(iso);
  if (isNaN(d.getTime())) return iso;
  return d.toLocaleString(document.documentElement.lang || undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
}

/**
 * One line for a card or a table: "Alerts off until 18 Nov, 14:00 · maintenance · by admin". Built from parts the
 * screens translate ("Alerts off until {0}", "{0} · {1}", "by {0}"), so the whole line reads in the chosen language.
 */
export function alertsOffText(off) {
  if (!off) return '';
  var more = [off.reason, off.by ? 'by ' + off.by : null].filter(Boolean).join(' · ');
  if (!off.until) return 'Alerts off until switched on' + (more ? ' · ' + more : '');
  return 'Alerts off until ' + whenText(off.until) + (more ? ' · ' + more : '');
}

/** What the checks would have raised while alerts are off: "would raise 1 critical alert, 2 warnings" (or "nothing to raise"). */
export function wouldRaiseText(off) {
  if (!off) return '';
  var c = off.wouldCritical || 0, w = off.wouldWarning || 0;
  if (!c && !w) return 'nothing to raise';
  return 'would raise ' + [c ? (c === 1 ? '1 critical alert' : c + ' critical alerts') : null, w ? (w === 1 ? '1 warning' : w + ' warnings') : null].filter(Boolean).join(', ');
}

/** The button (administrators only): turns alerts off (opens the dialog) or back on. */
export function alertingButton(id, name, off, small) {
  if (!state.me || !state.me.operator) return '';
  return '<button type="button" class="secondary' + (small ? ' small' : '') + '" data-alerting="' + esc(id) + '" data-alerting-name="' + esc(name || id) + '" data-alerting-off="' + (off ? '1' : '') + '"' +
    ' title="' + (off ? 'Alerts are off: turn them back on' : 'Stop alerts for this environment for a while (it is still checked)') + '">' +
    ic(off ? 'bell' : 'mute', 'sm') + (off ? 'Turn alerts on' : 'Turn alerts off') + '</button>';
}

/** Wires the alerting buttons under root; done() runs after a change (to refresh what is shown). */
export function wireAlerting(root, done) {
  (root || document).querySelectorAll('[data-alerting]').forEach(function (b) {
    b.onclick = function (e) {
      e.stopPropagation();
      var id = b.dataset.alerting, name = b.dataset.alertingName;
      if (b.dataset.alertingOff) {
        send(id, { enabled: true }, 'Alerts of ' + name + ' are on again', done);
      } else {
        offDialog(id, name, done);
      }
    };
  });
}

function send(id, body, ok, done) {
  api('PUT', 'api/v1/admin/alerting/' + encodeURIComponent(id), body)
    .then(function () { toast(ok); if (done) done(); })
    .catch(function (e) { toast(e.message, true); });
}

// the dialog: for how long, and why (optional)
function offDialog(id, name, done) {
  var dlg = $('alertingDialog');
  if (!dlg) {
    dlg = document.createElement('dialog');
    dlg.id = 'alertingDialog';
    dlg.className = 'alertdlg';
    document.body.appendChild(dlg);
  }
  dlg.innerHTML = '<form method="dialog">' +
    '<h3>' + ic('mute', 'sm') + 'Turn alerts off for <span translate="no">' + esc(name) + '</span></h3>' +
    '<p class="hint">It is still checked and its status still shown, but no alert is raised or sent. Alerts open now are closed without a message.</p>' +
    '<div class="field"><label>For</label><select id="adFor">' +
      '<option value="1">1 hour</option><option value="4" selected>4 hours</option><option value="8">8 hours</option><option value="24">24 hours</option>' +
      '<option value="72">3 days</option><option value="168">1 week</option><option value="">Until I turn them on again</option></select>' +
      '<div class="hint">They come back on by themselves at the end.</div></div>' +
    '<div class="field"><label>Reason (optional)</label><input id="adWhy" maxlength="200" placeholder="Planned maintenance, upgrade, known outage..."></div>' +
    '<div class="row" style="justify-content:flex-end"><div class="auto"><button class="secondary" value="cancel">Cancel</button></div>' +
    '<div class="auto"><button id="adGo" value="go">' + ic('mute', 'sm') + 'Turn alerts off</button></div></div></form>';
  dlg.onclose = function () {
    if (dlg.returnValue !== 'go') return;
    var h = $('adFor').value;
    send(id, { enabled: false, hours: h ? Number(h) : null, reason: $('adWhy').value || null }, 'Alerts of ' + name + ' are off', done);
  };
  // Enter in the reason confirms (the first button of the form would otherwise be Cancel)
  $('adWhy').onkeydown = function (e) { if (e.key === 'Enter') { e.preventDefault(); dlg.close('go'); } };
  dlg.showModal();
  $('adWhy').focus();
}
