package com.on.ebx.observability.collect;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * What the Server card of the Overview shows for each machine: its memory, CPU, disks and, for the machine this
 * service runs on, the applications that use them. Machines are this one (read here: every disk and every running
 * application) and the machines of other environments (as EBX's own JVM sees them over JMX, and the disks of their
 * repository and log folders). Information only, except the disks of this machine (see {@link HostProbe}).
 */
public final class HostInfo {

    private HostInfo() {
    }

    /**
     * One machine.
     *
     * @param name         the host name (this machine) or the host of the environments' address (another machine)
     * @param thisMachine  true for the machine this service runs on, whose applications and every disk can be read
     * @param os           operating system and version, when known
     * @param cpus         processors
     * @param memory       physical memory and swap
     * @param cpu          CPU use and load average
     * @param disks        this machine: every local disk; another machine: the disks of the repository and log folders
     * @param apps         this machine: the applications using the most memory, grouped by application; else empty
     * @param appsNote     why the applications are missing or what they leave out (another machine, no CPU on Windows)
     * @param environments the environments that run on this machine (their ids)
     * @param collectedAt  when it was read
     * @param error        what could not be read, or null
     */
    public record Machine(String name, boolean thisMachine, String os, Integer cpus, Memory memory, Cpu cpu,
                          List<Disk> disks, List<App> apps, String appsNote, List<String> environments,
                          Instant collectedAt, String error) {

        /**
         * The same machine without disk paths, for viewers (who never see folders): the disks of this machine are named
         * Disk 1, 2...; those of another machine are already named by their EBX folder, without a path.
         */
        public Machine forViewer() {
            if (!thisMachine) {
                return this;
            }
            List<Disk> named = new ArrayList<>();
            for (int i = 0; i < disks.size(); i++) {
                named.add(disks.get(i).named("Disk " + (i + 1)));
            }
            return new Machine(name, thisMachine, os, cpus, memory, cpu, named, apps, appsNote, environments, collectedAt, error);
        }
    }

    /**
     * Physical memory and swap, in MB.
     *
     * @param totalMb     physical memory
     * @param availableMb what applications can still get without swapping (macOS: free, inactive and speculative pages;
     *                    Linux: MemAvailable; Windows: available physical memory); for another machine, what its EBX
     *                    JVM reports as free (without the file cache, so lower than what is really available)
     * @param usedPercent total minus available, in percent of total
     * @param swapTotalMb swap size (this machine only)
     * @param swapUsedMb  swap in use (this machine only)
     * @param source      how available was read: vm_stat, meminfo, system or jmx
     */
    public record Memory(Long totalMb, Long availableMb, Double usedPercent, Long swapTotalMb, Long swapUsedMb, String source) { }

    /**
     * CPU use of the whole machine.
     *
     * @param usedPercent recent CPU use of the whole machine (this machine only), 0 to 100
     * @param load        load average of the last minute (none on Windows)
     */
    public record Cpu(Double usedPercent, Double load) { }

    /**
     * One disk.
     *
     * @param name        where it is mounted (/, /System/Volumes/Data, C:\) or, for another machine, its EBX folder
     * @param type        file system type, when known
     * @param totalMb     size
     * @param freeMb      free space
     * @param usedPercent used space, in percent
     * @param ebxFolders  the EBX folders on it ("repository of dev"): their own disk check alerts for it
     * @param error       why it could not be read, or null
     */
    public record Disk(String name, String type, Long totalMb, Long freeMb, Double usedPercent, List<String> ebxFolders, String error) {

        Disk named(String newName) {
            return new Disk(newName, type, totalMb, freeMb, usedPercent, ebxFolders, error);
        }
    }

    /**
     * An application of this machine: its processes added up.
     *
     * @param name         the application (Google Chrome, postgres, EBX ebx-ps-fasttrack, Other)
     * @param kind         ebx (an EBX of an environment), self (this service), other, or rest (all the others together)
     * @param processes    how many processes
     * @param memoryMb     memory in use (resident set)
     * @param cpuPercent   recent CPU use, in percent of the whole machine; null until the second reading, and on Windows
     * @param environments for kind ebx, the environments it serves
     */
    public record App(String name, String kind, int processes, Long memoryMb, Double cpuPercent, List<String> environments) { }
}
