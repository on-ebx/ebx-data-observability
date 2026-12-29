/* What each figure means: a short explanation shown on hover, keyboard focus or tap, in the chosen language. */
import { esc } from './core.js';

// label on the screen -> what it means (English; the screen translation shows it in French or Spanish)
var TIPS = {
  "Platform": "What runs this environment: versions, machine and process.",
  "Memory": "Memory of the EBX Java process and of its machine.",
  "Activity": "How busy EBX is right now.",
  "What needs attention": "Every open problem on this environment, with why and what to do.",
  "Live trends": "The main figures over time. Pick a period above the charts; click a chart to enlarge it.",
  "Business data health": "The tables you chose to watch: are they still changing, and are their record counts normal.",
  "Memory pools": "How the Java memory of EBX is divided, and how full each part is.",
  "Garbage collectors and classes": "How much time Java spends cleaning its memory, and what it has loaded.",
  "Server requests and pools": "Requests per port and the database connection pools of the application server.",
  "How long each check took": "Each call of the last check (to EBX, its database, its logs and its JVM) and how long it took.",
  "Diagnostics": "Tools to investigate a slow or stuck EBX, and the state of this service. Each action is recorded in Events.",
  "Last error in the EBX logs": "The latest ERROR line written to the EBX logs.",
  "License": "The EBX license as EBX writes it in kernel.log when it starts: days left until its end date. Limits in Configuration, Monitoring.",
  "Last start-up": "Time from the start of the EBX Java process until EBX has started and is initialized, read from kernel.log, and when that was.",
  "Average start-up": "Average of the last start-ups found in kernel.log and its older dated copies (up to 10).",
  "License and start-up": "Reading kernel.log for the license and start-up lines: only the new part of the file at each check.",
  "Disks": "The disks of the EBX repository folder (its indexes) and of the EBX log folder: space, and the times of a small test file written and read there.",
  "Database space": "Space the EBX tables could give back after deletes and updates, from the database's own statistics.",
  "Filling": "How fast free space shrinks, over the last hour, and when the disk would be full at that pace.",
  "Read time": "Time to read the test file straight from the disk, not from memory. Limit in Configuration, Monitoring.",
  "Folder size": "All the files of this folder (ebxRepository or ebxLog), apart from the use of its disk, which other files share: measured every 30 minutes.",
  "Indexes": "The search indexes EBX 6 keeps in the indexes folders of its repository folder: their size, measured every 30 minutes.",
  "Write time": "Time to write the test file and force it to the disk, as EBX does with its indexes. Limit in Configuration, Monitoring.",
  "EBX version": "The EBX release this environment runs, read from its logs.",
  "Application server": "The server that runs EBX (Tomcat, JBoss or Liberty) and its version.",
  "Java": "The Java runtime that runs EBX, and its vendor.",
  "Operating system": "The operating system of the machine that runs EBX.",
  "Processors": "Processor cores the Java process of EBX can use.",
  "Processor": "The processor of the machine EBX runs on, as the machine names it (in a virtual machine: the host's processor).",
  "Processor speed": "The most the processors may run at; now: their speed when last read; held at: a limit below it, from the power plan, heat or the BIOS.",
  "Running since": "When the Java process of EBX started.",
  "Uptime": "How long EBX has been running since its last restart.",
  "Process id": "The process number of EBX on its machine, to find it in Task Manager or with ps.",
  "Heap": "Memory where Java keeps EBX's data, against the most it may use (-Xmx). It rises and falls all the time: a high value alone is not a problem.",
  "After garbage collection": "Memory still in use right after Java cleaned up: the real memory pressure. Above 85 % for long, EBX needs more memory or keeps too much.",
  "Memory forecast": "Where the memory left after each clean-up of Java is heading, over the last 6 hours. Shown for information only: it never raises an alert.",
  "Machine RAM": "Memory of the whole machine in use, by EBX and everything else that runs on it.",
  "Non-heap": "Memory Java uses for itself: class definitions and compiled code. It grows at start, then stays about the same.",
  "Eden (new objects)": "Where new objects are created. It fills and empties many times a minute: that is normal.",
  "Survivor": "Objects that survived one cleanup, on their way to the old generation.",
  "Old generation": "Long-lived objects: caches, sessions, loaded data. If it stays high after each cleanup, memory is short.",
  "Metaspace": "Definitions of the Java classes loaded by EBX and the server. No limit unless one is set.",
  "Class space": "Compact class information, part of Metaspace, with its own limit.",
  "Code cache (JVM internals)": "Compiled code of the Java runtime itself.",
  "Code cache (optimized code)": "EBX code compiled to fast machine code after it ran often.",
  "Code cache (profiled code)": "EBX code compiled once and still being measured before full optimization.",
  "JVM CPU": "Share of the machine's processors used by the Java process of EBX.",
  "GC time (last interval)": "Share of time Java spent cleaning memory instead of working, since the last check. Above 10 %, EBX slows down.",
  "Threads": "Threads alive in the Java process: requests, background jobs and the server's own.",
  "Deadlocked threads": "Threads blocked waiting for each other forever. Above 0, take a thread dump, then restart EBX.",
  "Stuck threads": "Request threads waiting for the database, a lock or an outside call for longer than the limit (5 min by default). Above 0, see below what they wait for, and take a thread dump before restarting EBX.",
  "Blocked threads": "Threads waiting right now to enter code another thread holds. A few come and go; many for long point to one slow thread.",
  "Database connections": "The connections of EBX to its databases, per data source: what the pool of the application server says, and what the database says of its user.",
  "In use": "Connections the pool has lent out right now, against the most it opens.",
  "Stale": "Connections unused for longer than 30 minutes (obs.thresholds.stale-connection-after): the pool keeps more than EBX needs.",
  "Idle in transaction": "Connections that opened a transaction and stopped: they hold locks. One open for more than 10 minutes raises a warning.",
  "Daily peak (7 days)": "The most connections in use each day, over the last 7 days: what sizing the pool should be based on.",
  "Whole database": "All sessions of the database, from every program, against its limit.",
  "Stuck threads and long tasks": "Requests stuck on the database, a lock or an outside call (the only ones alerted on), then long work shown for information: add-on work such as Match and Merge, other long requests, and EBX tasks at work.",
  "Server threads busy": "Request threads of the application server working right now, against its maximum. When all are busy, new requests wait.",
  "Requests (last interval)": "HTTP requests answered since the last check, read from the access log.",
  "HTTP 5xx / 4xx": "Answers with a server error (5xx) or a client error (4xx, such as not found) since the last check.",
  "Log errors (last interval)": "ERROR lines written to the EBX logs since the last check, known issues left out.",
  "EBX response": "Time EBX takes to answer its health check.",
  "Database response": "Time the repository database takes to answer a simple query.",
  "Heap used": "Java heap in use, as a share of its maximum (-Xmx).",
  "GC time": "Share of time Java spent on garbage collection.",
  "Busy request threads": "Request threads of the application server busy at each check.",
  "Requests per minute": "HTTP requests answered per minute.",
  "HTTP 5xx per minute": "Answers with a server error, per minute.",
  "Repository heartbeat": "Longest time EBX took for its regular write to the repository database, read from its log. Above 1 s, the database or EBX is slow.",
  "Free machine RAM": "Memory left free on the machine.",
  "Time spent collecting": "Total time each garbage collector has run since EBX started, and how many times.",
  "Young collection": "Quick cleanups of new objects. Frequent and short: that is normal.",
  "Old collection": "Full cleanups of the whole heap. EBX pauses while they run: many of them mean memory is short.",
  "Concurrent collection": "Cleanup work done while EBX keeps running, with only short pauses.",
  "Collection pauses": "Short pauses of a low-latency garbage collector (ZGC or Shenandoah).",
  "Classes loaded": "Java classes loaded right now. It levels off after start; constant growth can mean a leak.",
  "Peak / daemon threads": "Most threads alive at once since start / background threads among the current ones.",
  "Open files": "Files and network connections the process holds open, against the system limit.",
  "Active web sessions": "Users signed in to EBX in a browser right now (sessions not yet expired).",
  "Connectors": "Ports the application server listens on, with the requests each has answered since the server started.",
  "Connector requests": "Requests answered on this port since the application server started.",
  "Connector errors": "Share of answers with a status of 400 or above (client or server errors).",
  "Average time": "Average time to answer one request on this port.",
  "Longest time": "Longest time a single request took since start, often a large export or import.",
  "Connection pools": "Database connections EBX keeps open and ready. When all are in use, requests wait for one.",
  "Connection pool": "Connections in use now, against the pool's maximum. Idle ones are open and ready.",
  "EBX health": "Call to EBX's health check address.",
  "Repository database": "Query to the repository database: is it up, and how fast.",
  "EBX logs": "Reading the new lines of the EBX logs.",
  "Server logs": "Reading the new lines of the application server's logs and access log.",
  "JMX": "Reading memory, threads and garbage collection over JMX.",
  "JMX details": "The detailed JVM view (Data edition): memory pools, collectors and server pools.",
  "Database details": "Deeper database statistics (Data edition): connections, long queries and blocking.",
  "Data check": "Record count and last change of one watched table.",
  "EBX": "Does EBX answer its health check, and how fast.",
  "Database": "Does the repository database answer, and how fast.",
  "JVM": "Memory and threads of the EBX Java process, read over JMX.",
  "App Server": "The application server: requests and server errors (5xx) since the last check, and busy request threads.",
  "Logs": "Errors and warnings in the EBX logs since the last check. Known: lines matched by a known-issue rule.",
  "Data": "Watched business tables: still changing, and normal record counts.",
  "Service heap": "Java memory used by this monitoring service, against its maximum (-Xmx, java-options in start-options.properties).",
  "Service history database": "Memory of the history database (DuckDB), outside the Java heap, against obs.store.memory-limit.",
  "Service other memory": "Java memory outside the heap: loaded classes and compiled code of this service."
};

// garbage collector names differ per collector (G1, Parallel, Serial, ZGC, Shenandoah): one explanation per kind
var GC_KINDS = [[/young|scavenge|^copy$|parnew/i, 'Young collection'], [/concurrent|cycles/i, 'Concurrent collection'],
  [/pauses/i, 'Collection pauses'], [/old|marksweep|tenured|mixed/i, 'Old collection']];
var SERVER = /^(Tomcat|JBoss|Liberty|WildFly)\b/;

/** What a label means, or '' when there is nothing to add. Server names (Tomcat, JBoss, Liberty) are read as "Server". */
export function tipText(label) {
  var l = String(label === null || label === undefined ? '' : label);
  if (TIPS[l]) return TIPS[l];
  var generic = l.replace(SERVER, 'Server');
  if (TIPS[generic]) return TIPS[generic];
  if (l.indexOf('Data: ') === 0) return TIPS['Data check'];
  return '';
}
/** The explanation of a garbage collector, from its JVM name. */
export function gcTip(name) {
  for (var i = 0; i < GC_KINDS.length; i++) { if (GC_KINDS[i][0].test(name)) return TIPS[GC_KINDS[i][1]]; }
  return '';
}
/**
 * The attribute that gives an element its explanation (data-tip). An optional note (a JVM pool name, say) goes on a
 * line of its own. Empty when there is nothing to explain.
 */
export function tipAttr(label, note) {
  var t = tipText(label);
  return tipFor(t, note);
}
/** The same for a text already chosen (gcTip, say). */
export function tipFor(text, note) {
  if (!text && !note) return '';
  return ' data-tip="' + esc(text || '') + '"' + (note ? ' data-tip-note="' + esc(note) + '"' : '');
}

// ------------------------------------------------------------------ the bubble
// It stays open while the mouse is on the label or on the bubble itself, so its text can be selected or copied.
var bubble = null, owner = null, timer = 0, hideTimer = 0;
var SHOW_DELAY = 350, HIDE_DELAY = 250;
function tipBubble() {
  if (bubble) return bubble;
  bubble = document.createElement('div');
  bubble.className = 'qtip htip hidden';
  bubble.id = 'htip';
  bubble.setAttribute('role', 'tooltip');
  bubble.addEventListener('mouseenter', function () { clearTimeout(hideTimer); });
  bubble.addEventListener('mouseleave', laterHideTip);
  document.body.appendChild(bubble);
  return bubble;
}
function translated(text) { return window.OBSF && window.OBSF.tr ? window.OBSF.tr(text) : text; }
function showTip(el) {
  var text = el.getAttribute('data-tip'), note = el.getAttribute('data-tip-note');
  if (!text && !note) return;
  var b = tipBubble();
  clearTimeout(hideTimer);
  if (owner && owner !== el) owner.removeAttribute('aria-describedby');
  owner = el;
  b.textContent = '';
  var shown = text ? translated(text) : '';
  if (window.OBSF && window.OBSF.copyButton) {
    b.appendChild(window.OBSF.copyButton(function () { return [shown, note].filter(Boolean).join('\n'); }, 'tall'));
  }
  if (text) { var main = document.createElement('div'); main.textContent = shown; b.appendChild(main); }
  if (note) { var n = document.createElement('div'); n.className = 'tnote'; n.textContent = note; n.setAttribute('translate', 'no'); b.appendChild(n); }
  b.classList.remove('hidden');
  el.setAttribute('aria-describedby', 'htip');
  // above the element, or below when there is no room; always inside the window
  var r = el.getBoundingClientRect(), bw = b.offsetWidth, bh = b.offsetHeight;
  var left = Math.max(8, Math.min(r.left + r.width / 2 - bw / 2, window.innerWidth - bw - 8));
  var top = r.top - bh - 8;
  if (top < 8) top = r.bottom + 8;
  b.style.left = left + 'px';
  b.style.top = top + 'px';
}
function hideTip() {
  clearTimeout(timer);
  clearTimeout(hideTimer);
  if (bubble) bubble.classList.add('hidden');
  if (owner) owner.removeAttribute('aria-describedby');
  owner = null;
}
function laterHideTip() { clearTimeout(hideTimer); hideTimer = setTimeout(hideTip, HIDE_DELAY); }
function inBubble(node) { return !!(bubble && node && bubble.contains(node)); }
function tipTarget(e) { return e.target && e.target.closest ? e.target.closest('[data-tip]') : null; }

/** Wiring done once at start: one set of listeners for the whole page (delegated), so tips cost nothing per element. */
export function init() {
  document.addEventListener('mouseover', function (e) {
    if (inBubble(e.target)) return;
    var el = tipTarget(e);
    if (el === owner) { clearTimeout(hideTimer); return; }
    if (!el) return;
    clearTimeout(timer);
    if (owner) { showTip(el); return; }          // moving from one tip to the next: no new delay
    timer = setTimeout(function () { showTip(el); }, SHOW_DELAY);
  });
  document.addEventListener('mouseout', function (e) {
    var el = tipTarget(e);
    if (!el || (e.relatedTarget && el.contains(e.relatedTarget))) return;
    clearTimeout(timer);
    // a short delay, so the mouse can move onto the bubble to select or copy its text
    if (el === owner && !inBubble(e.relatedTarget)) laterHideTip();
  });
  document.addEventListener('focusin', function (e) { var el = tipTarget(e); if (el && el === e.target) showTip(el); });
  document.addEventListener('focusout', function (e) { if (tipTarget(e) === owner && !inBubble(e.relatedTarget)) laterHideTip(); });
  // touch screens have no hover: a tap on a label shows its tip, a tap elsewhere hides it; a click in the bubble keeps it
  document.addEventListener('pointerdown', function (e) {
    if (inBubble(e.target)) return;
    if (e.pointerType === 'mouse') { if (owner) hideTip(); return; }
    var el = tipTarget(e);
    if (el && el !== owner) showTip(el); else hideTip();
  }, true);
  document.addEventListener('keydown', function (e) { if (e.key === 'Escape') hideTip(); });
  window.addEventListener('scroll', function (e) { if (!inBubble(e.target)) hideTip(); }, true);
}
