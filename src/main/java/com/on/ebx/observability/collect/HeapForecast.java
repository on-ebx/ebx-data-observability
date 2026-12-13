package com.on.ebx.observability.collect;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where the memory of an EBX JVM is heading: the old generation still in use after garbage collection (what a leak or
 * an ever larger cache fills), followed over the last hours, for information (never alerted on).
 *
 * <p>The old generation's "after GC" figure also moves after the frequent small collections: on a quiet EBX with a
 * large heap (G1, the usual collector) garbage piles up there for hours and drops at once when the old generation is
 * cleaned. That climb is not a leak, so the forecast looks only at the low points just after each clean-up (a drop of
 * a point or more): when what is left after each clean-up keeps rising, memory really fills. It needs three clean-ups
 * in the last six hours and an hour of figures since EBX started (caches fill in the first hour), and counts as rising
 * only when the lows fit a steady climb of at least half a point an hour and three points in all, from 50 % up.
 */
@Component
public class HeapForecast {

    static final Duration WINDOW = Duration.ofHours(6);
    static final Duration MIN_SPAN = Duration.ofHours(1);
    static final Duration EVERY = Duration.ofMinutes(1);
    static final double CLEANUP_DROP = 1.0;
    static final int MIN_CLEANUPS = 3;
    static final double MIN_PER_HOUR = 0.5;
    static final double MIN_RISE = 3;
    static final double MIN_FIT = 0.5;
    static final double MIN_LEVEL = 50;

    private final Map<String, Deque<double[]>> history = new ConcurrentHashMap<>();
    /** The last forecast per environment: worked out again only when a new figure (one a minute) comes in. */
    private final Map<String, Snapshot.HeapForecast> last = new ConcurrentHashMap<>();

    /**
     * Adds the latest figure (percent of the old generation in use after GC, at time ms) and says where it is heading.
     * restarted: the JVM restarted, so earlier figures no longer count. Null when there is no figure to follow.
     */
    public Snapshot.HeapForecast update(String instanceId, Double percent, long nowMs, boolean restarted) {
        if (percent == null) {
            return null;
        }
        Deque<double[]> h = history.computeIfAbsent(instanceId, k -> new ArrayDeque<>());
        synchronized (h) {
            if (restarted) {
                h.clear();
            }
            Snapshot.HeapForecast kept = restarted ? null : last.get(instanceId);
            if (!h.isEmpty() && nowMs - h.peekLast()[0] < EVERY.toMillis() && kept != null) {
                return kept;
            }
            if (h.isEmpty() || nowMs - h.peekLast()[0] >= EVERY.toMillis()) {
                h.addLast(new double[] {nowMs, percent});
            }
            while (h.size() > 1 && nowMs - h.peekFirst()[0] > WINDOW.toMillis()) {
                h.pollFirst();
            }
            Snapshot.HeapForecast f = forecast(new ArrayList<>(h), nowMs, percent);
            last.put(instanceId, f);
            return f;
        }
    }

    /** Forgets an environment (removed from the settings). */
    public void forget(String instanceId) {
        history.remove(instanceId);
        last.remove(instanceId);
    }

    /** The low points after each clean-up of the old generation, and the line through them; see the class comment. */
    static Snapshot.HeapForecast forecast(List<double[]> points, long nowMs, double latest) {
        double l = Math.round(latest * 10) / 10d;
        int minutes = points.isEmpty() ? 0 : (int) Math.round((nowMs - points.get(0)[0]) / 60_000d);
        // the bottom of each drop of a point or more: what was left after a clean-up
        List<double[]> lows = new ArrayList<>();
        int i = 1;
        while (i < points.size()) {
            if (points.get(i - 1)[1] - points.get(i)[1] >= CLEANUP_DROP) {
                int j = i;
                while (j + 1 < points.size() && points.get(j + 1)[1] < points.get(j)[1]) {
                    j++;
                }
                lows.add(points.get(j));
                i = j + 1;
            } else {
                i++;
            }
        }
        if (points.isEmpty() || nowMs - points.get(0)[0] < MIN_SPAN.toMillis() || lows.size() < MIN_CLEANUPS) {
            return new Snapshot.HeapForecast(flat(points) ? "STEADY" : "LEARNING", null, null, l, minutes);
        }
        double n = lows.size();
        double sx = 0;
        double sy = 0;
        double sxx = 0;
        double sxy = 0;
        double syy = 0;
        for (double[] p : lows) {
            double x = (p[0] - nowMs) / 3_600_000d;
            sx += x;
            sy += p[1];
            sxx += x * x;
            sxy += x * p[1];
            syy += p[1] * p[1];
        }
        double den = n * sxx - sx * sx;
        double varY = n * syy - sy * sy;
        if (den <= 0) {
            return new Snapshot.HeapForecast("STEADY", 0d, null, l, minutes);
        }
        double slope = (n * sxy - sx * sy) / den;
        // how well the line fits: 1 for lows that climb steadily, near 0 for lows that go up and down
        double fit = varY <= 0 ? 0 : Math.pow(n * sxy - sx * sy, 2) / (den * varY);
        double[] last = lows.get(lows.size() - 1);
        double rise = last[1] - lows.get(0)[1];
        double perHour = Math.round(slope * 10) / 10d;
        if (slope < MIN_PER_HOUR || rise < MIN_RISE || fit < MIN_FIT || last[1] < MIN_LEVEL) {
            return new Snapshot.HeapForecast("STEADY", perHour, null, l, minutes);
        }
        double hours = Math.max(0, (100 - last[1]) / slope - (nowMs - last[0]) / 3_600_000d);
        return new Snapshot.HeapForecast("RISING", perHour, Math.round(hours * 10) / 10d, l, minutes);
    }

    /** Figures that barely move (within two points): nothing to wait for. */
    private static boolean flat(List<double[]> points) {
        if (points.size() < 30) {
            return false;
        }
        double lo = Double.MAX_VALUE;
        double hi = -Double.MAX_VALUE;
        for (double[] p : points) {
            lo = Math.min(lo, p[1]);
            hi = Math.max(hi, p[1]);
        }
        return hi - lo <= 2;
    }
}
