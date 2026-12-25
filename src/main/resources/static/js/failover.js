/* Configuration > Failover: hot standby per environment. */
import { $, api, chip, esc, ic, state, toast } from './core.js';
import { loadConfig, val } from './config.js';
import { renderWarnings } from './fleet.js';
import { certificateBox } from './wizard.js';

// failover: one optional hot standby per environment, each in its own collapsible section
var SB_MODES = [['none', 'None'], ['activate', 'Remote activation']];
var SB_TRIGGERS = [['manual', 'Manual'], ['automatic', 'Automatic']];
var sbOpen = {}; // environment id -> section open (kept across refreshes)
function sbSummary(sb) {
  if (sb.mode !== 'activate') return '<span class="sbmode off">No standby</span>';
  return '<span class="sbmode on">' + ic('swap', 'sm') + 'Remote activation</span>' + chip(sb.trigger === 'automatic' ? 'Automatic' : 'Manual', sb.trigger === 'automatic' ? 'OK' : 'off') +
    '<span class="sbaddr" translate="no">' + esc(sb.url || 'no address') + '</span>';
}
var TRIG_HINT = {
  manual: 'The standby takes over only when an administrator clicks Activate now.',
  automatic: 'The standby takes over when the main EBX stays down for the failed checks, its repository database answers, and no live EBX holds the repository (the holder\'s heartbeat in the repository has stopped, or nobody holds it).'
};
export function renderStandbys(insts) {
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
            (state.me.operator ? '<button class="secondary small" type="button" data-sbtest>' + ic('zap', 'sm') + 'Test</button>' +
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
      (r.ready ? '<div class="hint">Ready: the standby waits (S) and the key is set.</div>' : '') +
      '<div class="certbox hidden"></div>';
    standbyCertificate(card, r, out.querySelector('.certbox'));
  }).catch(function (e) { out.innerHTML = sbLine(false, 'Test', e.message); });
}
// HTTPS standby: a certificate Java does not trust can be trusted (its fingerprint) or, at the administrator's choice, not checked at all
function standbyCertificate(card, r, box) {
  var url = r.standbyAddress || '';
  if (!/^https:/i.test(url)) return;
  var id = card.dataset.id;
  var set = function (fp, msg) {
    api('PUT', 'api/v1/config/failover/certificate?id=' + encodeURIComponent(id), { fingerprint: fp || '' })
      .then(function () {
        toast(msg); testStandby(card);
        api('GET', 'api/v1/config/warnings').then(function (w) { renderWarnings(w || []); }).catch(function () { /* banner refreshes later */ });
      }).catch(function (e) { toast(e.message, true); });
  };
  var forget = function () { set(null, 'The standby certificate is checked by Java again'); };
  if (r.certificateNotChecked) {
    box.className = 'certbox warn';
    box.innerHTML = '<div class="certhead">' + ic('warn', 'sm') + '<b>Certificate not checked</b></div><div class="hint">The standby is called over HTTPS without checking its certificate (any certificate accepted). ' +
      'The failover goes ahead, and its messages say so. Safer: trust its exact certificate.</div>' +
      '<div class="row" style="justify-content:flex-end;margin-top:8px"><div class="auto"><button class="secondary small" type="button" data-certcheck>' + ic('lock', 'sm') + 'Check the certificate again</button></div></div>';
    box.querySelector('[data-certcheck]').onclick = forget;
    return;
  }
  if (!r.answered && /PKIX|certification path|SSLHandshake|CertificateException|not trusted/i.test(r.standby || '')) {
    certificateBox(box, url, null, function (fp) { set(fp, 'Standby certificate trusted'); }, null, null,
      function () { if (confirm('Accept any HTTPS certificate from ' + url + '? The activation key is then sent to whoever answers at that address, without checking it.')) set('any', 'Any certificate is accepted from this standby'); });
  } else if (r.tlsCertificate) {
    certificateBox(box, url, r.tlsCertificate, null, forget);
  }
}

/** Wiring done once at start (event handlers, timers); main.js calls it. */
export function init() {
  $('foExpand').onclick = function () { document.querySelectorAll('#foCards .sbitem').forEach(function (d) { d.open = true; }); };
  $('foCollapse').onclick = function () { document.querySelectorAll('#foCards .sbitem').forEach(function (d) { d.open = false; }); };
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
}
