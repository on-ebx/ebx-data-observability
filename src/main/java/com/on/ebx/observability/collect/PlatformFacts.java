package com.on.ebx.observability.collect;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import java.util.Objects;
import java.util.Properties;

/**
 * What changes rarely about an EBX JVM: versions, machine, process, folders and processor. JmxProbe re-reads them
 * every 10 minutes and keeps them between; the processor only after a restart of EBX, or once an hour (VM.info is a
 * longer answer than the other figures, and the processor seldom changes).
 */
record PlatformFacts(String ebxVersion, String tomcat, String java, String vendor, String os, Integer cpus, Double ramMb,
                     Long start, String pid, String ebxHome, String catalina, Snapshot.Cpu cpu) {

    private static final double MB = 1024d * 1024d;
    static final long CPU_AGAIN_MS = 3_600_000;

    /** The facts kept from the last read (all null at first). */
    static PlatformFacts of(Snapshot.Platform p, String ebxVersionFromLogs) {
        if (p == null) {
            return new PlatformFacts(ebxVersionFromLogs, null, null, null, null, null, null, null, null, null, null, null);
        }
        return new PlatformFacts(p.ebxVersion() != null ? p.ebxVersion() : ebxVersionFromLogs, p.tomcatVersion(), p.javaVersion(),
                p.javaVendor(), p.os(), p.cpus(), p.machineRamMb(), p.startTime(), p.pid(), p.ebxHome(), p.catalinaBase(), p.cpu());
    }

    /** Reads them again over JMX, keeping what cannot be read now from before. */
    static PlatformFacts read(MBeanServerConnection c, AppServer server, PlatformFacts before) throws Exception {
        ObjectName rt = new ObjectName("java.lang:type=Runtime");
        ObjectName os = new ObjectName("java.lang:type=OperatingSystem");
        String java = str(attr(c, rt, "VmVersion"));
        if (java == null) {
            java = str(attr(c, rt, "SpecVersion"));
        }
        String osName = str(attr(c, os, "Name"));
        String osVersion = str(attr(c, os, "Version"));
        if (osName != null && osVersion != null) {
            osName = osName + " " + osVersion;
        }
        Object n = attr(c, os, "AvailableProcessors");
        Object total = attr(c, os, "TotalMemorySize");
        if (!(total instanceof Long)) {
            total = attr(c, os, "TotalPhysicalMemorySize");
        }
        Object st = attr(c, rt, "StartTime");
        Long start = st instanceof Long l ? l : null;
        String name = str(attr(c, rt, "Name"));
        Properties sys = JmxProbe.systemProperties(c);
        String ebxVersion = sys.getProperty("ebx.version", sys.getProperty("ebx.product.version"));
        String base = server.baseDir(sys);
        return new PlatformFacts(ebxVersion != null ? ebxVersion : before.ebxVersion(), JmxProbe.serverVersion(c, server), java,
                str(attr(c, rt, "VmVendor")), osName, n instanceof Integer i ? i : null, total instanceof Long l ? l / MB : null, start,
                name != null && name.contains("@") ? name.substring(0, name.indexOf('@')) : null,
                sys.getProperty("ebx.home") != null ? sys.getProperty("ebx.home") : before.ebxHome(),
                base != null ? base : before.catalina(), cpu(c, before, start, System.currentTimeMillis()));
    }

    /** The processor: kept while EBX runs on (same start time) and it is under an hour old, else read again. */
    static Snapshot.Cpu cpu(MBeanServerConnection c, PlatformFacts before, Long start, long now) {
        Snapshot.Cpu kept = before.cpu();
        if (kept != null && Objects.equals(before.start(), start) && kept.readAt() != null && now - kept.readAt() < CPU_AGAIN_MS) {
            return kept;
        }
        Snapshot.Cpu fresh = CpuInfo.read(c);
        return fresh != null ? fresh : kept;
    }

    private static Object attr(MBeanServerConnection c, ObjectName name, String attribute) {
        try {
            return c.getAttribute(name, attribute);
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
