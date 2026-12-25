package com.on.ebx.observability.collect;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import com.sun.management.OperatingSystemMXBean;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The machines of the Server card. This machine (where the service runs) is read here, at most every
 * {@link #EVERY}, in one thread of its own so a check never waits for it: memory (available the way each system
 * counts it, see {@link HostMemory}), swap, CPU, every local disk ({@link HostDisks}) and the applications that use
 * them ({@link ProcessTable}). Every command and disk read has a time limit. Other machines come from what each
 * environment's check already read (EBX's JVM over JMX, and the disks of its folders): nothing more is asked of them.
 *
 * <p>Read-only volumes (disk images, CDs, the sealed macOS system volume) are left out: they are always full or
 * never fill, so they would only raise false alarms. {@code obs.host.enabled=false} switches all of this off.
 *
 * <p>Alerts: a disk of this machine almost full raises a warning, then a critical alert, with the disk limits of
 * Configuration → Monitoring. They belong to one environment running on this machine (the first by id), so the usual
 * notifications, hiding and switching off apply, and are raised once whatever the number of environments. A disk
 * holding an EBX repository or log folder is left out: the disk check of that environment alerts for it already.
 */
@Component
public class HostProbe {

    private static final Logger LOG = LoggerFactory.getLogger(HostProbe.class);
    /** How often this machine is read. */
    static final Duration EVERY = Duration.ofSeconds(30);
    /** Longest wait for ps, tasklist or vm_stat. */
    static final Duration COMMAND_LIMIT = Duration.ofSeconds(10);
    /** Longest wait for one disk (a disk that does not answer is shown with an error). */
    static final Duration DISK_LIMIT = Duration.ofSeconds(5);
    /** Applications listed before the rest becomes "Other". */
    static final int TOP_APPS = 8;
    static final String RULE = "disk-machine:";
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");
    private static final boolean MAC = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("mac");
    private static final long MB = 1024 * 1024;

    private final ThreadPoolExecutor reader = pool("obs-host", 1, 1);
    private final ThreadPoolExecutor diskReads = pool("obs-host-disk", 2, 32);
    private volatile HostInfo.Machine local;
    private volatile List<HostInfo.Machine> others = List.of();
    private volatile String ownerId;
    private volatile Instant lastRead;
    private volatile String hostName;
    // CPU time per process at the last reading (reader thread only), for the recent CPU of each application
    private Map<Long, Double> lastCpu = Map.of();
    private long lastCpuAt;

    private static ThreadPoolExecutor pool(String name, int threads, int queue) {
        return new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(queue), r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardPolicy());
    }

    @PreDestroy
    void stop() {
        reader.shutdownNow();
        diskReads.shutdownNow();
    }

    /**
     * After each collection cycle: the other machines from the environments' last checks (cheap), and this machine
     * read again in the background when its last reading is older than {@link #EVERY}.
     */
    public void refresh(ObsConfig cfg, Map<String, Snapshot> latest) {
        if (!cfg.getHost().isEnabled()) {
            local = null;   // switched off (obs.host.enabled=false): no reading, no card, no disk alert
            others = List.of();
            ownerId = null;
            return;
        }
        List<ObsConfig.Instance> mine = new ArrayList<>();
        Map<String, List<ObsConfig.Instance>> elsewhere = new TreeMap<>();
        for (ObsConfig.Instance in : cfg.getInstances()) {
            if (!in.isEnabled()) {
                continue;
            }
            String host = host(in.getBaseUrl());
            if (isLocal(host, hostName)) {
                mine.add(in);
            } else if (host != null) {
                elsewhere.computeIfAbsent(host, h -> new ArrayList<>()).add(in);
            }
        }
        ownerId = mine.stream().map(ObsConfig.Instance::getId).sorted().findFirst().orElse(null);
        others = otherMachines(elsewhere, latest);
        if (lastRead == null || lastRead.plus(EVERY).isBefore(Instant.now())) {
            lastRead = Instant.now();
            reader.execute(() -> {
                try {
                    local = readThisMachine(mine, latest);
                } catch (Exception | LinkageError e) {
                    LOG.warn("Could not read this machine for the Server card: {}", e.toString());
                }
            });
        }
    }

    /** The machines for the screens: this one first. Viewers get the disks without their paths. */
    public List<HostInfo.Machine> machines(boolean admin) {
        List<HostInfo.Machine> all = new ArrayList<>();
        if (local != null) {
            all.add(local);
        }
        all.addAll(others);
        return admin ? all : all.stream().map(HostInfo.Machine::forViewer).toList();
    }

    /** The disk alerts of this machine, for the one environment that holds them (none for any other). */
    public List<AlertEngine.Candidate> candidates(ObsConfig cfg, ObsConfig.Instance in) {
        return forOwner(ownerId, local, in, cfg.thresholdsInUse());
    }

    /** The disk alerts of this machine when {@code in} is the environment that holds them, else none. */
    static List<AlertEngine.Candidate> forOwner(String owner, HostInfo.Machine m, ObsConfig.Instance in, ObsConfig.Thresholds th) {
        return m == null || owner == null || !owner.equals(in.getId()) ? List.of() : diskAlerts(m, th);
    }

    /** Almost full (critical) or filling up (warning), for each disk without an EBX folder. */
    static List<AlertEngine.Candidate> diskAlerts(HostInfo.Machine m, ObsConfig.Thresholds th) {
        List<AlertEngine.Candidate> c = new ArrayList<>();
        for (HostInfo.Disk d : m.disks()) {
            if (d.usedPercent() == null || !d.ebxFolders().isEmpty()) {
                continue;
            }
            String detail = String.format(Locale.ROOT, "%.0f %% used, %s free of %s", d.usedPercent(), size(d.freeMb()), size(d.totalMb()));
            String what = "The disk " + d.name() + " of the server " + m.name();
            if (d.usedPercent() >= th.getDiskCriticalPercent()) {
                c.add(new AlertEngine.Candidate(RULE + d.name(), Alert.Severity.CRITICAL, what + " is almost full", detail));
            } else if (d.usedPercent() >= th.getDiskWarningPercent()) {
                c.add(new AlertEngine.Candidate(RULE + d.name(), Alert.Severity.WARNING, what + " is filling up", detail));
            }
        }
        return c;
    }

    // ---------------------------------------------------------------- this machine

    private HostInfo.Machine readThisMachine(List<ObsConfig.Instance> mine, Map<String, Snapshot> latest) {
        if (hostName == null) {
            hostName = localHostName();
        }
        List<String> problems = new ArrayList<>();
        OperatingSystemMXBean os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        HostInfo.Memory memory = memory(os, problems);
        double cpuLoad = os.getCpuLoad();
        double load = os.getSystemLoadAverage();
        HostInfo.Cpu cpu = new HostInfo.Cpu(cpuLoad >= 0 ? Math.round(cpuLoad * 1000) / 10.0 : null, load >= 0 ? load : null);
        List<HostInfo.Disk> disks = disks(mine, problems);
        Map<Long, List<String>> ebxPids = new HashMap<>();
        List<String> envIds = new ArrayList<>();
        Map<Integer, Long> listening = null;
        for (ObsConfig.Instance in : mine) {
            envIds.add(in.getId());
            Snapshot s = latest.get(in.getId());
            String pid = s == null || s.getPlatform() == null ? null : s.getPlatform().pid();
            Long ebx = pid != null && pid.matches("\\d+") ? Long.valueOf(pid) : null;
            if (ebx == null) {   // no JMX: the process listening on the environment's port is its EBX
                listening = listening != null ? listening : listening(problems);
                ebx = listening.get(port(in.getBaseUrl()));
            }
            if (ebx != null) {
                ebxPids.computeIfAbsent(ebx, p -> new ArrayList<>()).add(in.displayName());
            }
        }
        List<HostInfo.App> apps = apps(ebxPids, problems);
        String note = WINDOWS ? "CPU per application is not shown on Windows." : apps.stream().allMatch(a -> a.cpuPercent() == null)
                ? "CPU per application shows from the next reading." : null;
        return new HostInfo.Machine(hostName, true, System.getProperty("os.name") + " " + System.getProperty("os.version"),
                Runtime.getRuntime().availableProcessors(), memory, cpu, disks, apps, note, envIds, Instant.now(),
                problems.isEmpty() ? null : String.join("; ", problems));
    }

    private HostInfo.Memory memory(OperatingSystemMXBean os, List<String> problems) {
        long total = os.getTotalMemorySize();
        Long available = null;
        String source = "system";
        if (MAC) {
            Result r = run(List.of("vm_stat"));
            available = r.exit() == 0 ? HostMemory.fromVmStat(r.out()) : null;
            source = "vm_stat";
            if (available == null) {
                problems.add("vm_stat: " + r.problem());
            }
        } else if (!WINDOWS) {
            try {
                String meminfo = Files.readString(Path.of("/proc/meminfo"), StandardCharsets.UTF_8);
                available = HostMemory.fromMeminfo(meminfo);
                Long machineTotal = HostMemory.totalFromMeminfo(meminfo);
                if (available != null && machineTotal != null) {
                    total = machineTotal;   // the same machine as MemAvailable, also inside a container
                }
                source = "meminfo";
            } catch (IOException e) {
                problems.add("/proc/meminfo: " + e.getMessage());
            }
        }
        if (available == null) {
            available = os.getFreeMemorySize();
            source = "system";
        }
        available = Math.max(0, Math.min(available, total));
        long swapTotal = os.getTotalSwapSpaceSize();
        long swapFree = os.getFreeSwapSpaceSize();
        Double used = total > 0 ? Math.round((total - available) * 1000.0 / total) / 10.0 : null;
        return new HostInfo.Memory(total / MB, available / MB, used, swapTotal / MB, Math.max(0, swapTotal - swapFree) / MB, source);
    }

    private List<HostInfo.Disk> disks(List<ObsConfig.Instance> mine, List<String> problems) {
        Map<FileStore, Set<String>> folders = new LinkedHashMap<>();
        for (ObsConfig.Instance in : mine) {
            for (DiskProbe.Folder f : DiskProbe.folders(in)) {
                FileStore fs = timed(() -> Files.getFileStore(f.dir()));
                if (fs != null) {
                    folders.computeIfAbsent(fs, k -> new TreeSet<>()).add(AlertEngine.diskName(f.kind()) + " of " + in.displayName());
                }
            }
        }
        List<HostDisks.Store> stores = new ArrayList<>();
        List<HostInfo.Disk> failed = new ArrayList<>();
        for (FileStore fs : FileSystems.getDefault().getFileStores()) {
            String mount = HostDisks.mount(fs);
            if (!HostDisks.shown(mount, fs.type(), 1) || fs.isReadOnly()) {
                continue;   // name and type alone (a share or pseudo file system is never read), or read-only:
            }               // a disk image or CD is always full, and the sealed macOS system volume never fills
            long[] space = timed(() -> new long[] {fs.getTotalSpace(), fs.getUsableSpace()});
            if (space == null) {
                failed.add(new HostInfo.Disk(mount, fs.type(), null, null, null, List.of(), "Does not answer within " + DISK_LIMIT.toSeconds() + " s"));
            } else if (space[0] > 0) {
                stores.add(new HostDisks.Store(mount, fs.type(), space[0], space[1], folders.getOrDefault(fs, Set.of())));
            }
        }
        List<HostInfo.Disk> out = new ArrayList<>();
        for (HostDisks.Store s : HostDisks.distinct(stores)) {
            double used = Math.round((s.total() - s.free()) * 1000.0 / s.total()) / 10.0;
            out.add(new HostInfo.Disk(s.mount(), s.type(), s.total() / MB, s.free() / MB, used, List.copyOf(s.ebxFolders()), null));
        }
        out.addAll(failed);
        if (!failed.isEmpty()) {
            problems.add(failed.size() + " disk(s) did not answer");
        }
        return out;
    }

    private List<HostInfo.App> apps(Map<Long, List<String>> ebxPids, List<String> problems) {
        Result r = run(WINDOWS ? ProcessTable.tasklistCommand() : ProcessTable.psCommand());
        if (r.exit() != 0) {
            problems.add((WINDOWS ? "tasklist: " : "ps: ") + r.problem());
            return List.of();
        }
        List<ProcessTable.Proc> procs = WINDOWS ? ProcessTable.parseTasklist(r.out()) : ProcessTable.parsePs(r.out());
        Map<Long, Double> share = new HashMap<>();
        Map<Long, Double> now = new HashMap<>();
        long at = System.nanoTime();
        double seconds = lastCpuAt == 0 ? 0 : (at - lastCpuAt) / 1e9;
        int cpus = Runtime.getRuntime().availableProcessors();
        for (ProcessTable.Proc p : procs) {
            if (p.cpuSeconds() == null) {
                continue;
            }
            now.put(p.pid(), p.cpuSeconds());
            Double before = lastCpu.get(p.pid());
            if (before != null && seconds > 1 && p.cpuSeconds() >= before) {
                share.put(p.pid(), (p.cpuSeconds() - before) / seconds / cpus * 100);
            }
        }
        lastCpu = now;
        lastCpuAt = at;
        return ProcessTable.group(procs, share, ebxPids, ProcessHandle.current().pid(), TOP_APPS);
    }

    /** The listening TCP ports of this machine and their processes (empty when no command answers). */
    private static Map<Integer, Long> listening(List<String> problems) {
        if (WINDOWS) {
            Result r = run(ListenPorts.netstatCommand());
            return r.exit() == 0 ? ListenPorts.fromNetstat(r.out()) : Map.of();
        }
        Result r = run(ListenPorts.lsofCommand());
        Map<Integer, Long> ports = r.exit() == -1 ? Map.of() : ListenPorts.fromLsof(r.out());
        if (ports.isEmpty() && !MAC) {
            Result ss = run(ListenPorts.ssCommand());
            ports = ss.exit() == 0 ? ListenPorts.fromSs(ss.out()) : Map.of();
        }
        if (ports.isEmpty()) {
            problems.add("listening ports: " + r.problem());
        }
        return ports;
    }

    /** The port of an address: its own, else 443 for https and 80 for http; -1 when it cannot be read. */
    static int port(String url) {
        try {
            URI u = URI.create(url == null ? "" : url.trim());
            return u.getPort() > 0 ? u.getPort() : "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
        } catch (IllegalArgumentException e) {
            return -1;
        }
    }

    // ---------------------------------------------------------------- other machines

    /** One machine per host of the other environments, from what their last check read. */
    static List<HostInfo.Machine> otherMachines(Map<String, List<ObsConfig.Instance>> byHost, Map<String, Snapshot> latest) {
        List<HostInfo.Machine> out = new ArrayList<>();
        for (Map.Entry<String, List<ObsConfig.Instance>> e : byHost.entrySet()) {
            Snapshot.Platform p = null;
            List<HostInfo.Disk> disks = new ArrayList<>();
            List<String> ids = new ArrayList<>();
            Instant at = null;
            for (ObsConfig.Instance in : e.getValue()) {
                ids.add(in.getId());
                Snapshot s = latest.get(in.getId());
                if (s == null) {
                    continue;
                }
                at = s.getCollectedAt();
                if (p == null && s.getPlatform() != null && s.getPlatform().machineRamMb() != null) {
                    p = s.getPlatform();
                }
                for (Snapshot.Disk d : s.getDisks() == null ? List.<Snapshot.Disk>of() : s.getDisks()) {
                    String folder = AlertEngine.diskName(d.kind()) + " of " + in.displayName();
                    disks.add(new HostInfo.Disk(folder, null, d.totalMb(), d.freeMb(), d.usedPercent(), List.of(folder), d.error()));
                }
            }
            HostInfo.Memory mem = null;
            HostInfo.Cpu cpu = null;
            if (p != null) {
                Double total = p.machineRamMb();
                Double free = p.machineFreeRamMb();
                Double used = total != null && free != null && total > 0 ? Math.round((total - free) * 1000.0 / total) / 10.0 : null;
                mem = new HostInfo.Memory(Math.round(total), free == null ? null : Math.round(free), used, null, null, "jmx");
                cpu = new HostInfo.Cpu(null, p.systemLoad());
            }
            out.add(new HostInfo.Machine(e.getKey(), false, p == null ? null : p.os(), p == null ? null : p.cpus(), mem, cpu,
                    disks, List.of(), "Applications are shown only for the machine EBX Observability runs on.", ids, at,
                    p == null ? "Memory and CPU need JMX for an environment on this machine." : null));
        }
        return out;
    }

    // ---------------------------------------------------------------- helpers

    /** The host of an address, lower case, or null. */
    static String host(String url) {
        try {
            String h = url == null ? null : URI.create(url.trim()).getHost();
            return h == null ? null : h.toLowerCase(Locale.ROOT).replace("[", "").replace("]", "");
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** An address of this machine, without asking a name server: localhost, a loopback address or its own name. */
    static boolean isLocal(String host, String ownName) {
        if (host == null) {
            return false;
        }
        if (host.equals("localhost") || host.endsWith(".localhost") || host.startsWith("127.") || host.equals("::1")
                || host.equals("0:0:0:0:0:0:0:1")) {
            return true;
        }
        if (ownName == null) {
            return false;
        }
        String own = ownName.toLowerCase(Locale.ROOT);
        String shortOwn = own.contains(".") ? own.substring(0, own.indexOf('.')) : own;
        return host.equals(own) || host.equals(shortOwn) || host.startsWith(shortOwn + ".");
    }

    private static String localHostName() {
        String env = System.getenv(WINDOWS ? "COMPUTERNAME" : "HOSTNAME");
        try {
            String n = InetAddress.getLocalHost().getHostName();
            return n == null || n.isBlank() ? env : n;
        } catch (IOException e) {
            return env != null ? env : "this machine";
        }
    }

    static String size(Long mb) {
        if (mb == null) {
            return "?";
        }
        return mb >= 1024 ? String.format(Locale.ROOT, "%.1f GB", mb / 1024.0) : mb + " MB";
    }

    /** A disk read with {@link #DISK_LIMIT}; null when it fails or does not answer in time. */
    private <T> T timed(IoCall<T> call) {
        Future<T> f;
        try {
            Callable<T> task = call::call;
            f = diskReads.submit(task);
        } catch (RuntimeException e) {
            return null;
        }
        try {
            return f.get(DISK_LIMIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** A call that reads a disk. */
    @FunctionalInterface
    private interface IoCall<T> {
        T call() throws IOException;
    }

    /** Exit code and output of a command; problem() says what went wrong. */
    record Result(int exit, String out) {
        String problem() {
            return exit == -1 ? out : "exit " + exit;
        }
    }

    /** Runs a command with {@link #COMMAND_LIMIT}, without input; never waits longer, even when the command does. */
    static Result run(List<String> cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true)
                    .redirectInput(ProcessBuilder.Redirect.from(Path.of(WINDOWS ? "NUL" : "/dev/null").toFile())).start();
            CompletableFuture<byte[]> out = CompletableFuture.supplyAsync(() -> {
                try {
                    return p.getInputStream().readAllBytes();
                } catch (IOException e) {
                    return new byte[0];
                }
            });
            if (!p.waitFor(COMMAND_LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                return new Result(-1, "no answer within " + COMMAND_LIMIT.toSeconds() + " s");
            }
            return new Result(p.exitValue(), new String(out.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, "interrupted");
        } catch (Exception e) {
            return new Result(-1, e.getMessage());
        }
    }
}
