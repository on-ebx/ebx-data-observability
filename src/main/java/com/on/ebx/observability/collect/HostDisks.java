package com.on.ebx.observability.collect;

import java.nio.file.FileStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which disks of this machine the Server card shows: local disks only, without the system's pseudo file systems
 * (proc, tmpfs, devfs...), network shares (they can hang and belong to another machine) or the hidden volumes of
 * macOS; volumes that share one space (the system and data volumes of an APFS disk) are shown once.
 */
final class HostDisks {

    /** A disk as read: where it is mounted, its type, its size and free space in bytes, and the EBX folders on it. */
    record Store(String mount, String type, long total, long free, Set<String> ebxFolders) { }

    private static final Set<String> PSEUDO = Set.of("proc", "sysfs", "devfs", "devtmpfs", "tmpfs", "ramfs", "autofs",
            "cgroup", "cgroup2", "mqueue", "debugfs", "tracefs", "securityfs", "pstore", "bpf", "fusectl", "configfs",
            "hugetlbfs", "efivarfs", "binfmt_misc", "nsfs", "overlay", "squashfs", "nullfs", "devpts", "rpc_pipefs", "selinuxfs");
    private static final Set<String> NETWORK = Set.of("nfs", "nfs4", "smbfs", "cifs", "smb3", "afpfs", "webdav",
            "fuse.sshfs", "9p", "ncpfs");

    private HostDisks() {
    }

    /** Where a disk is mounted, from its description: "/data (/dev/sdb1)" is /data, "Local Disk (C:)" is C:\. */
    static String mount(FileStore fs) {
        return mount(fs.toString());
    }

    static String mount(String described) {
        int open = described.lastIndexOf('(');
        if (open < 0 || !described.endsWith(")")) {
            return described;
        }
        String inside = described.substring(open + 1, described.length() - 1);
        if (inside.matches("[A-Za-z]:")) {
            return inside.toUpperCase(Locale.ROOT) + "\\";
        }
        return open > 0 && described.charAt(open - 1) == ' ' ? described.substring(0, open - 1) : described;
    }

    /** Whether a disk is shown: a local one with a size, not a pseudo file system, share or hidden macOS volume. */
    static boolean shown(String mount, String type, long total) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (total <= 0 || PSEUDO.contains(t) || NETWORK.contains(t) || t.startsWith("fuse.") && !t.equals("fuse.ntfs-3g")) {
            return false;
        }
        if (mount.startsWith("/System/Volumes/") && !mount.equals("/System/Volumes/Data")) {
            return false;   // VM, Preboot, Update, xarts...: parts of the macOS system disk
        }
        return !(mount.equals("/dev") || mount.startsWith("/dev/") || mount.startsWith("/proc") || mount.startsWith("/sys/")
                || mount.startsWith("/run") || mount.startsWith("/snap/") || mount.startsWith("/private/var/vm")
                || mount.startsWith("/boot/efi"));
    }

    /**
     * Volumes with the same size and free space (within 1 MB) are one disk seen twice (the APFS system and data
     * volumes, a folder mounted again elsewhere): kept once, under the shortest mount, with the EBX folders of both.
     */
    static List<Store> distinct(List<Store> stores) {
        List<Store> out = new ArrayList<>();
        for (Store s : stores) {
            int same = -1;
            for (int i = 0; i < out.size(); i++) {
                Store o = out.get(i);
                if (o.total() == s.total() && Math.abs(o.free() - s.free()) < 1024 * 1024) {
                    same = i;
                }
            }
            if (same < 0) {
                out.add(s);
            } else {
                Store o = out.get(same);
                Set<String> folders = new TreeSet<>(o.ebxFolders());
                folders.addAll(s.ebxFolders());
                String mount = s.mount().length() < o.mount().length() ? s.mount() : o.mount();
                String type = s.mount().length() < o.mount().length() ? s.type() : o.type();
                out.set(same, new Store(mount, type, o.total(), Math.min(o.free(), s.free()), folders));
            }
        }
        return out;
    }
}
