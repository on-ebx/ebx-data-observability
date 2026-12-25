package com.on.ebx.observability.collect;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Memory that applications can still get, the way each system counts it. The free memory Java reports leaves out
 * the file cache, which the system gives back at once when an application needs it, so on macOS and Linux it makes
 * any busy machine look almost full: these readers give the real figure.
 */
final class HostMemory {

    private static final Pattern PAGE_SIZE = Pattern.compile("page size of (\\d+) bytes");
    private static final Pattern MEM_AVAILABLE = Pattern.compile("(?m)^MemAvailable:\\s+(\\d+) kB");
    private static final Pattern MEM_TOTAL = Pattern.compile("(?m)^MemTotal:\\s+(\\d+) kB");

    private HostMemory() {
    }

    /**
     * macOS: free, inactive and speculative pages of {@code vm_stat}, in bytes (what Activity Monitor counts as not
     * used by applications); null when the output cannot be read.
     */
    static Long fromVmStat(String out) {
        Matcher ps = PAGE_SIZE.matcher(out);
        Long free = pages(out, "Pages free");
        Long inactive = pages(out, "Pages inactive");
        Long speculative = pages(out, "Pages speculative");
        if (!ps.find() || free == null || inactive == null) {
            return null;
        }
        long size = Long.parseLong(ps.group(1));
        return (free + inactive + (speculative == null ? 0 : speculative)) * size;
    }

    /** Linux: MemAvailable of /proc/meminfo, in bytes; null when missing (kernels older than 3.14). */
    static Long fromMeminfo(String text) {
        Matcher m = MEM_AVAILABLE.matcher(text);
        return m.find() ? Long.parseLong(m.group(1)) * 1024 : null;
    }

    /**
     * Linux: MemTotal of /proc/meminfo, in bytes. Used with MemAvailable, so both describe the same machine: in a
     * container Java reports the container's limit as the total, while /proc/meminfo describes the whole machine.
     */
    static Long totalFromMeminfo(String text) {
        Matcher m = MEM_TOTAL.matcher(text);
        return m.find() ? Long.parseLong(m.group(1)) * 1024 : null;
    }

    private static Long pages(String out, String label) {
        Matcher m = Pattern.compile("(?m)^" + Pattern.quote(label) + ":\\s+(\\d+)\\.?").matcher(out);
        return m.find() ? Long.parseLong(m.group(1)) : null;
    }
}
