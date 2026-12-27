/* The Control tab, EBX logs: how the new lines come. Pushed by the service as they are written (server-sent events,
 * /stream): the page asks nothing while nothing changes. When a stream cannot be opened or keeps failing (an old
 * proxy, too many people following at once), the page asks every 3 s instead, sending what it already has so only the
 * changes come back. One stream (or request) per environment: both of its logs at once, or one log per environment
 * when two environments are side by side. */
import { api } from './core.js';

/** The name of what the page has of each log, in the query. */
var KNOWN = { server: 'knownServer', kernel: 'knownKernel' };
var feed = { gen: 0, key: null, opts: null, streams: [], timer: null, push: !!window.EventSource, fails: 0 };

function feedBase(env) { return 'api/v1/control/logs/' + encodeURIComponent(env); }

/** The query of a group: how many lines, one log only when the group has one, and what the page has of each. */
function feedQuery(g) {
  var q = '?lines=' + feed.opts.lines + (g.which.length === 1 ? '&only=' + g.which[0] : '');
  g.which.forEach(function (w) {
    var k = feed.opts.known(g.slots[w]);
    if (k) q += '&' + KNOWN[w] + '=' + encodeURIComponent(k);
  });
  return q;
}

function apply(g, answer) {
  var changed = false;
  Object.keys(answer).forEach(function (w) { if (g.slots[w]) changed = feed.opts.onTail(g.slots[w], answer[w]) || changed; });
  feed.opts.onAny(changed);
}

function openStreams(gen) {
  feed.opts.groups.forEach(function (g) {
    var es = new window.EventSource(feedBase(g.env) + '/stream' + feedQuery(g));
    es.addEventListener('tail', function (ev) {
      if (gen !== feed.gen) return;
      feed.fails = 0;
      apply(g, JSON.parse(ev.data));
    });
    es.onerror = function () {
      es.close();
      if (gen !== feed.gen) return;
      // the stream ended (its time limit, a restart) or was refused: again with what the page has; after three failures
      // in a row, every 3 s for the rest of the visit
      var opts = feed.opts, key = feed.key;
      stopFeed();
      if (++feed.fails >= 3) feed.push = false;
      feed.timer = setTimeout(function () { startFeed(opts, key); }, feed.push ? 3000 : 0);
    };
    feed.streams.push(es);
  });
}

function poll(gen) {
  if (gen !== feed.gen) return;
  Promise.all(feed.opts.groups.map(function (g) {
    return api('GET', feedBase(g.env) + feedQuery(g)).then(function (r) { if (gen === feed.gen) apply(g, r); });
  })).catch(function (e) { if (gen === feed.gen) feed.opts.onError(e.message); })
    .then(function () { if (gen === feed.gen) feed.timer = setTimeout(function () { poll(gen); }, 3000); });
}

/**
 * Starts following, unless the same is already followed (key). opts: groups [{env, which: ['server', 'kernel'],
 * slots: {server: 'a', kernel: 'b'}}], lines, known(slot), onTail(slot, tail) (true when lines changed), onAny(changed),
 * onError(message).
 */
export function startFeed(opts, key) {
  if (key && key === feed.key) return;
  stopFeed();
  feed.opts = opts; feed.key = key;
  if (feed.push) openStreams(feed.gen); else poll(feed.gen);
}

/** Stops following: streams closed, no more requests. */
export function stopFeed() {
  feed.gen++;
  feed.key = null;
  feed.streams.forEach(function (es) { es.close(); });
  feed.streams = [];
  clearTimeout(feed.timer);
}

/** Pushed (live) or asked every 3 s. */
export function feedPushed() { return feed.push; }
