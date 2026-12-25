package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The readers behind the Server card: available memory the way macOS and Linux count it (not Java's free memory,
 * which leaves out the file cache), and which disks are shown (local ones, each once).
 */
class HostReadersTest {

    @Test
    void availableMemoryOfMacOsCountsInactiveAndSpeculativePages() {
        String vmStat = String.join("\n",
                "Mach Virtual Memory Statistics: (page size of 16384 bytes)",
                "Pages free:                               12345.",
                "Pages active:                            400000.",
                "Pages inactive:                          300000.",
                "Pages speculative:                         5000.",
                "Pages wired down:                        150000.");
        assertThat(HostMemory.fromVmStat(vmStat)).isEqualTo((12345L + 300000 + 5000) * 16384);
        assertThat(HostMemory.fromVmStat("vm_stat: not found")).isNull();
    }

    @Test
    void availableMemoryOfLinuxIsMemAvailable() {
        String meminfo = "MemTotal:       16303460 kB\nMemFree:          512000 kB\nMemAvailable:    8000000 kB\nBuffers: 1 kB\n";
        assertThat(HostMemory.fromMeminfo(meminfo)).isEqualTo(8000000L * 1024);
        assertThat(HostMemory.fromMeminfo("MemTotal: 1 kB\n")).isNull();
        assertThat(HostMemory.totalFromMeminfo(meminfo)).isEqualTo(16303460L * 1024);
    }

    @Test
    void mountOfADisk() {
        assertThat(HostDisks.mount("/ (/dev/disk3s1s1)")).isEqualTo("/");
        assertThat(HostDisks.mount("/System/Volumes/Data (/dev/disk3s5)")).isEqualTo("/System/Volumes/Data");
        assertThat(HostDisks.mount("Local Disk (C:)")).isEqualTo("C:\\");
        assertThat(HostDisks.mount("(D:)")).isEqualTo("D:\\");
        assertThat(HostDisks.mount("/data")).isEqualTo("/data");
    }

    @Test
    void showsLocalDisksOnly() {
        assertThat(HostDisks.shown("/", "apfs", 1000)).isTrue();
        assertThat(HostDisks.shown("/System/Volumes/Data", "apfs", 1000)).isTrue();
        assertThat(HostDisks.shown("C:\\", "NTFS", 1000)).isTrue();
        assertThat(HostDisks.shown("/home", "ext4", 1000)).isTrue();
        assertThat(HostDisks.shown("/System/Volumes/VM", "apfs", 1000)).isFalse();
        assertThat(HostDisks.shown("/dev", "devfs", 1000)).isFalse();
        assertThat(HostDisks.shown("/run/user/1000", "tmpfs", 1000)).isFalse();
        assertThat(HostDisks.shown("/mnt/share", "nfs4", 1000)).isFalse();
        assertThat(HostDisks.shown("/mnt/remote", "fuse.sshfs", 1000)).isFalse();
        assertThat(HostDisks.shown("/snap/core/1", "squashfs", 1000)).isFalse();
        assertThat(HostDisks.shown("E:\\", "CDFS", 0)).isFalse();
    }

    @Test
    void volumesSharingOneSpaceAreOneDiskWithTheEbxFoldersOfBoth() {
        long gb = 1024L * 1024 * 1024;
        List<HostDisks.Store> d = HostDisks.distinct(List.of(
                new HostDisks.Store("/", "apfs", 994 * gb, 120 * gb, Set.of()),
                new HostDisks.Store("/System/Volumes/Data", "apfs", 994 * gb, 120 * gb + 1000, Set.of("EBX repository folder of dev")),
                new HostDisks.Store("/Volumes/Backup", "apfs", 2000 * gb, 1500 * gb, Set.of())));
        assertThat(d).hasSize(2);
        assertThat(d.get(0).mount()).isEqualTo("/");
        assertThat(d.get(0).ebxFolders()).containsExactly("EBX repository folder of dev");
        assertThat(d.get(1).mount()).isEqualTo("/Volumes/Backup");
    }
}
