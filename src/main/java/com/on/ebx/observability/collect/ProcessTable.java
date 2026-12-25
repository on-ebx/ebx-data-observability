package com.on.ebx.observability.collect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The processes of this machine, read from {@code ps} (macOS, Linux) or {@code tasklist} (Windows), and grouped by
 * application for the Server card: the 30 helpers of a browser count as one browser. An EBX of an environment and
 * this service are marked, so the card can say how much of the machine EBX uses next to everything else.
 */
final class ProcessTable {

    /** One process: its id, resident memory, CPU time used since it started (null on Windows) and its program. */
    record Proc(long pid, long rssKb, Double cpuSeconds, String command) { }

    private static final Pattern PS_LINE = Pattern.compile("^\\s*(\\d+)\\s+(\\d+)\\s+(\\S+)\\s+(.+?)\\s*$");
    private static final Pattern CSV_FIELD = Pattern.compile("\"([^\"]*)\"");
    private static final Pattern REVERSE_DNS = Pattern.compile("(com|org|net|io)\\.[A-Za-z0-9-]+\\.[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*");
    /** Service families of macOS shown as one application under a name a person knows. */
    private static final Map<String, String> KNOWN_FAMILIES = Map.of(
            "com.apple.WebKit", "WebKit (web pages inside apps)",
            "com.apple.Virtualization", "Virtual machines (macOS Virtualization)",
            "com.apple.Safari", "Safari",
            "com.apple.mail", "Mail",
            "com.apple.Photos", "Photos");

    private ProcessTable() {
    }

    /** ps with the same columns on macOS and Linux: pid, resident set (KB), CPU time and program. */
    static List<String> psCommand() {
        return List.of("ps", "-A", "-o", "pid=,rss=,time=,comm=");
    }

    /** tasklist as CSV without a header: image, pid, session, session number, memory ("123,456 K"). */
    static List<String> tasklistCommand() {
        return List.of("tasklist", "/fo", "csv", "/nh");
    }

    /** The lines of ps; processes without memory (kernel threads) are left out. */
    static List<Proc> parsePs(String out) {
        List<Proc> procs = new ArrayList<>();
        for (String line : out.split("\\R")) {
            Matcher m = PS_LINE.matcher(line);
            if (!m.matches()) {
                continue;
            }
            long rss = Long.parseLong(m.group(2));
            if (rss > 0) {
                procs.add(new Proc(Long.parseLong(m.group(1)), rss, cpuSeconds(m.group(3)), m.group(4)));
            }
        }
        return procs;
    }

    /** The lines of tasklist; the memory keeps its digits only, whatever the thousands separator of the language. */
    static List<Proc> parseTasklist(String out) {
        List<Proc> procs = new ArrayList<>();
        for (String line : out.split("\\R")) {
            List<String> f = new ArrayList<>();
            Matcher m = CSV_FIELD.matcher(line);
            while (m.find()) {
                f.add(m.group(1));
            }
            if (f.size() < 5 || !f.get(1).matches("\\d+")) {
                continue;
            }
            String digits = f.get(4).replaceAll("\\D", "");
            long kb = digits.isEmpty() ? 0 : Long.parseLong(digits);
            if (kb > 0) {
                procs.add(new Proc(Long.parseLong(f.get(1)), kb, null, f.get(0)));
            }
        }
        return procs;
    }

    /** CPU time of ps: [[dd-]hh:]mm:ss with optional hundredths (macOS: 12:34.56, Linux: 1-02:03:04); null if unreadable. */
    static Double cpuSeconds(String t) {
        try {
            double days = 0;
            String rest = t;
            int dash = t.indexOf('-');
            if (dash > 0) {
                days = Double.parseDouble(t.substring(0, dash));
                rest = t.substring(dash + 1);
            }
            double s = 0;
            for (String part : rest.split(":")) {
                s = s * 60 + Double.parseDouble(part);
            }
            return days * 86400 + s;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The application a program belongs to: the first {@code .app} of a macOS path ("Google Chrome" for its helpers),
     * else the file name of a path, without {@code .exe}.
     */
    static String appName(String command) {
        String c = command.trim();
        int app = c.indexOf(".app/");
        if (app < 0 && c.endsWith(".app")) {
            app = c.length() - 4;
        }
        if (app > 0) {
            String before = c.substring(0, app);
            return before.substring(before.lastIndexOf('/') + 1);
        }
        if (c.startsWith("/") || c.contains("\\")) {
            c = c.substring(Math.max(c.lastIndexOf('/'), c.lastIndexOf('\\')) + 1);
        }
        return readable(c.toLowerCase(Locale.ROOT).endsWith(".exe") ? c.substring(0, c.length() - 4) : c);
    }

    /**
     * A macOS service is named by its reverse-DNS id (com.apple.WebKit.WebContent): shown by what it is, its
     * family grouped as one application where it is well known (every WebKit helper is WebKit), else the part
     * after the vendor (com.apple.Safari.History is "Safari History"). Other names are kept as they are.
     */
    static String readable(String name) {
        if (!REVERSE_DNS.matcher(name).matches()) {
            return name;
        }
        String[] p = name.split("\\.");
        String known = KNOWN_FAMILIES.get(p[0] + "." + p[1] + "." + p[2]);
        return known != null ? known : String.join(" ", Arrays.copyOfRange(p, 2, p.length));
    }

    /**
     * The applications using the most memory, largest first. An EBX (by its process id) and this service are always
     * listed, under their own names; past {@code top} entries the rest is one "Other" line.
     *
     * @param cpuShare recent CPU per process, in percent of the machine (missing entries: not known)
     * @param ebxPids  the process of each local EBX, with the environments it serves
     * @param selfPid  this service's process
     */
    static List<HostInfo.App> group(List<Proc> procs, Map<Long, Double> cpuShare, Map<Long, List<String>> ebxPids,
                                    long selfPid, int top) {
        Map<String, Acc> byApp = new LinkedHashMap<>();
        for (Proc p : procs) {
            String key;
            String name;
            String kind;
            List<String> envs = List.of();
            if (ebxPids.containsKey(p.pid())) {
                envs = ebxPids.get(p.pid());
                key = "ebx:" + p.pid();
                name = "EBX " + String.join(", ", envs);
                kind = "ebx";
            } else if (p.pid() == selfPid) {
                key = "self";
                name = "EBX Observability";
                kind = "self";
            } else {
                name = appName(p.command());
                key = "app:" + name.toLowerCase(Locale.ROOT);
                kind = "other";
            }
            Acc acc = byApp.get(key);
            if (acc == null) {
                acc = new Acc(name, kind, envs);
                byApp.put(key, acc);
            }
            acc.add(p.rssKb(), cpuShare.get(p.pid()));
        }
        List<Acc> sorted = new ArrayList<>(byApp.values());
        sorted.sort(Comparator.comparingLong((Acc a) -> a.kb).reversed());
        List<HostInfo.App> out = new ArrayList<>();
        Acc rest = new Acc("Other", "rest", List.of());
        for (Acc a : sorted) {
            if (out.size() < top || !"other".equals(a.kind)) {
                out.add(a.app());
            } else {
                rest.merge(a);
            }
        }
        if (rest.processes > 0) {
            out.add(rest.app());
        }
        return out;
    }

    /** Processes of one application added up. */
    private static final class Acc {
        final String name;
        final String kind;
        final List<String> envs;
        int processes;
        long kb;
        Double cpu;

        Acc(String name, String kind, List<String> envs) {
            this.name = name;
            this.kind = kind;
            this.envs = envs;
        }

        void add(long rssKb, Double share) {
            processes++;
            kb += rssKb;
            if (share != null) {
                cpu = (cpu == null ? 0 : cpu) + share;
            }
        }

        void merge(Acc o) {
            processes += o.processes;
            kb += o.kb;
            if (o.cpu != null) {
                cpu = (cpu == null ? 0 : cpu) + o.cpu;
            }
        }

        HostInfo.App app() {
            Double c = cpu == null ? null : Math.round(Math.min(100, cpu) * 10) / 10.0;
            return new HostInfo.App(name, kind, processes, Math.round(kb / 1024.0), c, envs);
        }
    }
}
