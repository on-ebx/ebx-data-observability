package com.on.ebx.observability.collect;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The processor of EBX's machine, read over JMX with Java's own diagnostic command VM.info (Java 9 and later), the
 * same way as a thread dump: it only reads. Its text also holds the JVM's options and some environment variables, so
 * only the processor lines are kept from it: the rest is never stored, logged or shown.
 */
final class CpuInfo {

    private static final String DCMD = "com.sun.management:type=DiagnosticCommand";
    // "Host: Intel(R) Xeon(R) Gold 6338 CPU @ 2.00GHz, 32 cores, 251G, Red Hat Enterprise Linux release 8.8"
    private static final Pattern HOST = Pattern.compile("(?m)^Host: (.+?), \\d+ cores,");
    // Linux: "model name\t: AMD EPYC 7763 64-Core Processor"
    private static final Pattern MODEL = Pattern.compile("(?m)^model name\\s*: *(.+)$");
    private static final Pattern GHZ = Pattern.compile("@\\s*([0-9]+(?:\\.[0-9]+)?)\\s*GHz", Pattern.CASE_INSENSITIVE);
    // Windows: "  Max Mhz: 2611, Current Mhz: 1200, Mhz Limit: 2611", once for all processors or once per processor
    private static final Pattern WINDOWS = Pattern.compile("Max Mhz: (\\d+), Current Mhz: (\\d+), Mhz Limit: (\\d+)");
    // Linux: "BIOS frequency limitation: 2400000" (kHz) or "<Not Available>"
    private static final Pattern BIOS = Pattern.compile("(?m)^BIOS frequency limitation: (\\d+)");

    private CpuInfo() { }

    /** Reads it over JMX; null when the JVM has no VM.info (Java 8) or refuses it. */
    static Snapshot.Cpu read(MBeanServerConnection c) {
        try {
            Object text = c.invoke(new ObjectName(DCMD), "vmInfo", new Object[] {new String[0]}, new String[] {String[].class.getName()});
            return text instanceof String t ? parse(t, System.currentTimeMillis()) : null;
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    /** The processor lines of a VM.info text; null when it has none. */
    static Snapshot.Cpu parse(String vmInfo, long readAt) {
        if (vmInfo == null) {
            return null;
        }
        String model = first(HOST, vmInfo);
        if (model == null) {
            model = first(MODEL, vmInfo);
        }
        model = model == null ? null : clean(model);
        Double ghz = null;
        if (model != null) {
            Matcher g = GHZ.matcher(model);
            ghz = g.find() ? Double.valueOf(g.group(1)) : null;
        }
        Integer max = null;
        Integer current = null;
        Integer limit = null;
        String by = null;
        Matcher w = WINDOWS.matcher(vmInfo);
        while (w.find()) {
            int m = Integer.parseInt(w.group(1));
            int cur = Integer.parseInt(w.group(2));
            int lim = Integer.parseInt(w.group(3));
            max = max == null ? m : Math.max(max, m);
            current = current == null ? cur : Math.min(current, cur);
            limit = limit == null ? lim : Math.min(limit, lim);
            by = "windows";
        }
        if (by == null) {
            String bios = first(BIOS, vmInfo);
            if (bios != null) {
                limit = (int) (Long.parseLong(bios) / 1000);
                by = "bios";
            }
        }
        if (model == null && max == null && limit == null) {
            return null;
        }
        return new Snapshot.Cpu(model, ghz, max, current, limit, by, readAt);
    }

    /** "Intel(R) Xeon(R) Gold 6338 CPU @ 2.00GHz" as people write it: "Intel Xeon Gold 6338 CPU @ 2.00GHz". */
    static String clean(String model) {
        String m = model.replaceAll("\\((R|r|TM|tm)\\)", "").replaceAll("\\s+", " ").trim();
        return m.isEmpty() ? null : m.length() > 120 ? m.substring(0, 120) : m;
    }

    private static String first(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1).trim() : null;
    }
}
