/* Overview "Server" cards: memory, CPU, disks and the applications using them, one card per machine (HostProbe). */
import { esc, gb, ic, meter, nm, pct } from './core.js';

/** One Server card per machine, this machine first: [{ key, body }] for the charts of the Overview. */
export function serverCards(f) {
  return (f.servers || []).map(function (m) {
    return { key: 'g-server-' + String(m.name || '').toLowerCase().replace(/[^a-z0-9]+/g, '-'), body: serverBody(m) };
  });
}

function srvRow(icon, label, used, value, hint, cls) {
  return '<div class="mrow' + (cls ? ' ' + cls : '') + '"><span class="mname">' + ic(icon, 'sm') + '<span class="mtxt"><span>' + label + '</span>' +
    (hint ? '<span class="hint">' + hint + '</span>' : '') + '</span></span>' +
    (used === null || used === undefined ? '<span></span><span class="mpct"></span>' : meter(used) + '<span class="mpct">' + pct(used) + '</span>') +
    '<span class="mval">' + value + '</span></div>';
}

function serverBody(m) {
  var envs = (m.environments || []).map(function (id) { return esc(nm(id)); }).join(', ');
  var h = '<div class="srvhead"><b translate="no">' + esc(m.name) + '</b>' + (m.thisMachine ? '<span class="chip OK">This machine</span>' : '') +
    '<span class="muted" translate="no">' + esc([m.os, m.cpus ? m.cpus + ' CPUs' : null].filter(Boolean).join(' · ')) + '</span></div>' +
    (envs ? '<div class="hint srvenvs" translate="no">' + envs + '</div>' : '');
  h += srvMemory(m) + srvDisks(m) + srvApps(m);
  if (m.appsNote) h += '<p class="hint">' + esc(m.appsNote) + '</p>';
  if (m.error) h += '<p class="hint twarn" translate="no">' + esc(m.error) + '</p>';
  return h;
}

function srvMemory(m) {
  var mem = m.memory, cpu = m.cpu || {}, h = '';
  if (mem && mem.totalMb) {
    var used = mem.totalMb - (mem.availableMb || 0);
    h += srvRow('mem', 'Memory', mem.usedPercent, '<span>' + esc(gb(used) + ' of ' + gb(mem.totalMb)) + '</span>',
      mem.source === 'jmx' ? 'Free as EBX\'s Java reports it, without the file cache.' : '<span>' + esc(gb(mem.availableMb)) + ' available</span>');
    if (mem.swapTotalMb) {
      h += srvRow('swap', 'Swap', mem.swapUsedMb * 100 / mem.swapTotalMb, '<span>' + esc(gb(mem.swapUsedMb) + ' of ' + gb(mem.swapTotalMb)) + '</span>');
    }
  }
  if (cpu.usedPercent !== null && cpu.usedPercent !== undefined || cpu.load !== null && cpu.load !== undefined) {
    h += srvRow('cpu', 'CPU', cpu.usedPercent, cpu.load !== null && cpu.load !== undefined ? '<span class="hint">Load average</span> <span translate="no">' + esc(cpu.load.toFixed(2)) + '</span>' : '');
  }
  return h ? '<div class="srvsec">' + h + '</div>' : '';
}

function srvDisks(m) {
  var disks = m.disks || [];
  if (!disks.length) return '';
  return '<h4 class="srvsub">Disks</h4><div class="srvsec">' + disks.map(function (d) {
    var hint = d.error ? '<span translate="no">' + esc(d.error) + '</span>'
      : (m.thisMachine ? (d.ebxFolders || []).map(function (x) { return '<span>Holds the ' + esc(x) + '</span>'; }).join('<br>') : '');
    var value = d.totalMb ? '<span>' + esc(gb(d.freeMb) + ' free of ' + gb(d.totalMb)) + '</span>' : '';
    return srvRow('folder', '<span translate="' + (/^Disk \d+$|^EBX /.test(d.name) ? 'yes' : 'no') + '">' + esc(d.name) + '</span>', d.usedPercent, value, hint);
  }).join('') + '</div>';
}

function srvApps(m) {
  var apps = m.apps || [], total = m.memory && m.memory.totalMb;
  if (!apps.length) return '';
  return '<h4 class="srvsub">Applications</h4><div class="srvsec srvapps">' + apps.map(function (a) {
    var share = total ? a.memoryMb * 100 / total : null;
    var name = a.kind === 'rest' ? '<span>Other</span>' : '<span translate="no">' + esc(a.name) + '</span>';
    var tag = a.kind === 'ebx' ? ' <span class="chip srvtag">EBX</span>' : a.kind === 'self' ? ' <span class="chip srvtag">This service</span>' : '';
    var hint = '<span translate="no">' + esc(a.processes) + '</span> <span>' + (a.processes === 1 ? 'process' : 'processes') + '</span>' +
      (a.cpuPercent !== null && a.cpuPercent !== undefined ? ' · <span translate="no">' + esc(a.cpuPercent.toFixed(1)) + ' %</span> <span>CPU</span>' : '');
    return srvRow('box', name + tag, share, '<span translate="no">' + esc(gb(a.memoryMb)) + '</span>', hint, a.kind === 'ebx' || a.kind === 'self' ? 'srvebx' : '');
  }).join('') + '</div>';
}
