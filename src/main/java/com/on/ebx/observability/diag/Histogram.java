package com.on.ebx.observability.diag;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A class histogram read for the screen: the classes that fill the memory most, and what grew since the previous
 * histogram of the same environment (the quickest sign of a leak), from 1 MB more: smaller changes are noise. The text comes from the JVM's GC.class_histogram:
 * {@code   1:   123456   7890123  [B (java.base@21)}.
 */
final class Histogram {

    /** Classes shown on the screen, in each list. */
    static final int SHOWN = 10;
    /** Growth below this is noise (a few objects more between two looks), never shown as a sign of a leak. */
    static final long MIN_GROWTH = 1024 * 1024;
    /** Classes kept for the next comparison: the largest ones (a few thousand small ones are noise). */
    static final int KEPT = 2000;
    private static final Pattern ROW = Pattern.compile("^\\s*\\d+:\\s+(\\d+)\\s+(\\d+)\\s+(\\S+)(?:\\s+\\(.*\\))?\\s*$");

    /** One class: how many objects and how many bytes. */
    record Row(String cls, long instances, long bytes) { }

    /** A class that grew: its bytes before and now. */
    record Growth(String cls, long before, long after, long delta) { }

    /** What the screen shows; growth is empty when there is no earlier histogram (previousAt null). */
    record Summary(long totalBytes, long totalInstances, int classes, List<Row> top, Instant previousAt, List<Growth> growth) { }

    /** The bytes of the largest classes of a histogram, kept for the next one. */
    record Kept(Instant at, Map<String, Long> bytes) { }

    private Histogram() { }

    static List<Row> parse(String text) {
        List<Row> rows = new ArrayList<>();
        for (String line : text.split("\\R")) {
            Matcher m = ROW.matcher(line);
            if (m.matches()) {
                rows.add(new Row(m.group(3), Long.parseLong(m.group(1)), Long.parseLong(m.group(2))));
            }
        }
        rows.sort(Comparator.comparingLong(Row::bytes).reversed());
        return rows;
    }

    static Summary summary(List<Row> rows, Kept previous) {
        long bytes = rows.stream().mapToLong(Row::bytes).sum();
        long instances = rows.stream().mapToLong(Row::instances).sum();
        List<Growth> growth = new ArrayList<>();
        if (previous != null) {
            for (Row r : rows) {
                Long was = previous.bytes().get(r.cls());
                if (was == null && previous.bytes().size() >= KEPT) {
                    continue;   // too small to be kept last time: its size then is unknown
                }
                long before = was == null ? 0 : was;
                if (r.bytes() - before >= MIN_GROWTH) {
                    growth.add(new Growth(r.cls(), before, r.bytes(), r.bytes() - before));
                }
            }
            growth.sort(Comparator.comparingLong(Growth::delta).reversed());
        }
        return new Summary(bytes, instances, rows.size(), List.copyOf(rows.subList(0, Math.min(SHOWN, rows.size()))),
                previous == null ? null : previous.at(), List.copyOf(growth.subList(0, Math.min(SHOWN, growth.size()))));
    }

    static Kept keep(List<Row> rows, Instant at) {
        Map<String, Long> m = new LinkedHashMap<>();
        rows.stream().limit(KEPT).forEach(r -> m.put(r.cls(), r.bytes()));
        return new Kept(at, m);
    }
}
