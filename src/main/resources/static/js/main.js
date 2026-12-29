/* EBX Observability / EBX Data Observability - live dashboard and configuration.
 * Native ES modules, no build step, no external libraries. Each file is one area of the screen; this one starts the page. */
import { $, api, ic, state } from './core.js';
import { init as init_config } from './config.js';
import { applyPreset, loadLayoutFromServer, init as init_layout } from './layout.js';
import { show, init as init_shell } from './shell.js';
import { loadFleet, renderKpis, init as init_fleet } from './fleet.js';
import { renderEnvs, renderGlance } from './glance.js';
import { init as init_charts } from './charts.js';
import { init as init_alerts } from './alerts.js';
import { init as init_events } from './events.js';
import { init as init_known } from './known.js';
import { init as init_views } from './views.js';
import { init as init_datahealth } from './datahealth.js';
import { init as init_settings } from './settings.js';
import { init as init_notify } from './notify.js';
import './uikit.js';
import { init as init_notifyflow } from './notifyflow.js';
import './notifyroutes.js';
import './notifywizard.js';
import { init as init_notifyplus } from './notifyplus.js';
import { init as init_notifytimes } from './notifytimes.js';
import { init as init_notifytools } from './notifytools.js';
import { followLink, init as init_mynotify, showBell } from './mynotify.js';
import { init as init_failover } from './failover.js';
import { init as init_sso } from './sso.js';
import { init as init_server } from './server.js';
import { init as init_secrets } from './secrets.js';
import { init as init_pwdrules } from './pwdrules.js';
import { init as init_wizard } from './wizard.js';
import { init as init_rawfile } from './rawfile.js';
import { init as init_tips } from './tips.js';
import { init as init_aisetup } from './aisetup.js';
import { loadAbout, init as init_about } from './about.js';
import { init as init_users } from './users.js';
import { init as init_control } from './control.js';
import { init as init_controlsetup } from './controlsetup.js';
import { init as init_cfgviews } from './cfgviews.js';
import { showTheme, init as init_themepick } from './themepick.js';
import { applyAreas, visibleTab } from './access.js';
import { showPasswordChange } from './mypassword.js';
import { init as init_fieldhints } from './fieldhints.js';
import { startServiceBar, init as init_svcbar } from './svcbar.js';
import './minicharts.js';
import './diagnostics.js';

// shown in a frame of another application (EBX): ?embed=1 hides the top bar, &tabs=0 the tabs too, &env=<id> opens one environment (mynotify.js)
var page = new URLSearchParams(location.search);
var embedded = page.get('embed') === '1';
if (embedded) {
  document.body.classList.add('embed');
  if (page.get('tabs') === '0') document.body.classList.add('embed-bare');
}

// the wiring of each area, once, in this order (the order of the screen areas)
init_layout();
init_tips();
init_shell();
init_fleet();
init_charts();
init_alerts();
init_events();
init_known();
init_views();
init_config();
init_datahealth();
init_settings();
init_notify();
init_notifyflow();
init_notifyplus();
init_notifytimes();
init_notifytools();
init_mynotify();
init_failover();
init_sso();
init_server();
init_secrets();
init_pwdrules();
init_wizard();
init_rawfile();
init_aisetup();
init_about();
init_users();
init_fieldhints();
init_control();
init_controlsetup();
init_cfgviews();
init_themepick();
init_svcbar();

/** The roles in the top bar: admin, operator, viewer (every role may view, so viewer only when it is the only one). */
function roleText(me) {
  var r = [];
  if (me.admin) r.push('admin');
  if (me.operator) r.push('operator');
  return r.length ? r.join(' + ') : 'viewer';
}

// ------------------------------------------------------------------ start
loadLayoutFromServer().then(function () {
  applyPreset();
  if (state.fleet) { renderKpis(state.fleet); renderGlance(state.fleet); renderEnvs(state.fleet.instances || []); }
});
api('GET', 'api/v1/me').then(function (me) {
  state.me = me;
  showTheme(me);
  // the full name when one is set, with the user name and roles on hover; otherwise the user name and roles
  $('user').textContent = me.fullName || me.user + ' · ' + roleText(me);
  $('user').title = me.user + ' · ' + roleText(me);
  $('user').setAttribute('translate', 'no');
  if (me.signOut) {
    var out = document.createElement('a');
    out.href = '#'; out.className = 'signout'; out.title = 'Sign out'; out.setAttribute('aria-label', 'Sign out'); out.setAttribute('role', 'button');
    out.innerHTML = ic('signout');
    // Sign out is a POST (a link on another site cannot sign anyone out): a small form, sent from this page
    out.addEventListener('click', function (e) {
      e.preventDefault();
      var f = document.createElement('form');
      f.method = 'post';
      f.action = 'logout';
      document.body.appendChild(f);
      f.submit();
    });
    $('user').after(out);
  }
  $('checkNow').classList.toggle('hidden', !me.admin);
  showBell(me);
  document.querySelectorAll('.admin-only').forEach(function (el) { el.classList.toggle('hidden', !me.admin); });
  applyAreas();
  showPasswordChange(me);
  startServiceBar(me);
  loadAbout();
}).catch(function () { }).then(function () {
  loadFleet().then(function () {
    show(visibleTab(location.hash.replace('#', '') || 'overview'));
    // links in alert messages and frames: ?env=<id>, ?alert=<id>&action=ack|mute, ?action=mine
    followLink(page);
  });
});
