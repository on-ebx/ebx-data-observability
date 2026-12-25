package com.on.ebx.observability.collect;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The machines of the Server card and the disk alerts of this machine: almost full and filling up with the disk
 * limits of Monitoring, never for a disk whose EBX folder has its own disk check, and held by one environment only.
 * Also reads the machine the test runs on, to prove that it works on Windows, Linux and macOS alike.
 */
class HostProbeTest {

    private static HostInfo.Machine machine(HostInfo.Disk... disks) {
        return new HostInfo.Machine("host-a", true, "os", 4, null, null, List.of(disks), List.of(), null, List.of("a"), Instant.now(), null);
    }

    private static HostInfo.Disk disk(String name, double used, String... ebxFolders) {
        return new HostInfo.Disk(name, "ext4", 100_000L, Math.round(100_000 * (100 - used) / 100), used, List.of(ebxFolders), null);
    }

    private static ObsConfig.Instance instance(String id, String url) {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId(id);
        in.setBaseUrl(url);
        in.setEnabled(true);
        return in;
    }

    @Test
    void aDiskAlmostFullIsCriticalAndFillingUpAWarning() {
        ObsConfig.Thresholds th = new ObsConfig.Thresholds();
        List<AlertEngine.Candidate> c = HostProbe.diskAlerts(machine(disk("/", 97), disk("/data", 90), disk("/home", 40)), th);
        assertThat(c).extracting(AlertEngine.Candidate::ruleKey).containsExactly("disk-machine:/", "disk-machine:/data");
        assertThat(c).extracting(AlertEngine.Candidate::severity).containsExactly(Alert.Severity.CRITICAL, Alert.Severity.WARNING);
        assertThat(c.get(0).title()).isEqualTo("The disk / of the server host-a is almost full");
        assertThat(c.get(0).detail()).isEqualTo("97 % used, 2.9 GB free of 97.7 GB");
    }

    @Test
    void aDiskWithAnEbxFolderIsLeftToItsOwnDiskCheck() {
        ObsConfig.Thresholds th = new ObsConfig.Thresholds();
        assertThat(HostProbe.diskAlerts(machine(disk("/", 99, "EBX repository folder of a")), th)).isEmpty();
    }

    @Test
    void onlyOneEnvironmentHoldsTheAlerts() {
        ObsConfig.Thresholds th = new ObsConfig.Thresholds();
        HostInfo.Machine m = machine(disk("/", 99));
        assertThat(HostProbe.forOwner("a", m, instance("a", "http://localhost:8080"), th)).hasSize(1);
        assertThat(HostProbe.forOwner("a", m, instance("b", "http://localhost:8180"), th)).isEmpty();
        assertThat(HostProbe.forOwner(null, m, instance("a", "http://localhost:8080"), th)).isEmpty();
        assertThat(HostProbe.forOwner("a", null, instance("a", "http://localhost:8080"), th)).isEmpty();
    }

    @Test
    void addressesOfThisMachine() {
        assertThat(HostProbe.isLocal(HostProbe.host("http://localhost:8080/ebx"), null)).isTrue();
        assertThat(HostProbe.isLocal(HostProbe.host("http://127.0.0.1:8080"), null)).isTrue();
        assertThat(HostProbe.isLocal(HostProbe.host("http://[::1]:8080"), null)).isTrue();
        assertThat(HostProbe.isLocal(HostProbe.host("https://Build-01.corp.example:8443"), "build-01")).isTrue();
        assertThat(HostProbe.isLocal(HostProbe.host("https://build-01:8443"), "build-01.corp.example")).isTrue();
        assertThat(HostProbe.isLocal(HostProbe.host("https://ebx-prod.corp.example"), "build-01")).isFalse();
        assertThat(HostProbe.host("not a url")).isNull();
    }

    @Test
    void anotherMachineIsWhatItsEnvironmentsLastCheckRead() {
        Snapshot s = new Snapshot();
        s.setId("prod");
        s.setCollectedAt(Instant.now());
        s.setPlatform(new Snapshot.Platform("6.3.0", "Tomcat", "21", "vendor", "Linux 6.1", 8, 32768.0, 8192.0, 8192.0, 2048.0,
                4096.0, 0L, 60L, "77", null, null, 1.5));
        s.setDisks(List.of(new Snapshot.Disk(DiskProbe.REPOSITORY, "OK", 100_000L, 20_000L, 80.0, 0.5, 1.0, null, true, null, 0)));
        Map<String, List<ObsConfig.Instance>> byHost = new TreeMap<>(Map.of("ebx-prod", List.of(instance("prod", "https://ebx-prod"))));
        List<HostInfo.Machine> m = HostProbe.otherMachines(byHost, Map.of("prod", s));
        assertThat(m).singleElement().satisfies(x -> {
            assertThat(x.name()).isEqualTo("ebx-prod");
            assertThat(x.thisMachine()).isFalse();
            assertThat(x.memory().usedPercent()).isEqualTo(75.0);
            assertThat(x.memory().source()).isEqualTo("jmx");
            assertThat(x.cpu().load()).isEqualTo(1.5);
            assertThat(x.disks()).extracting(HostInfo.Disk::name).containsExactly("EBX repository folder of prod");
            assertThat(x.apps()).isEmpty();
            assertThat(x.appsNote()).isEqualTo("Applications are shown only for the machine EBX Observability runs on.");
        });
    }

    @Test
    void viewersSeeTheDisksOfThisMachineWithoutTheirPaths() {
        HostInfo.Machine v = machine(disk("/Users/admin/data", 40), disk("/", 50)).forViewer();
        assertThat(v.disks()).extracting(HostInfo.Disk::name).containsExactly("Disk 1", "Disk 2");
        assertThat(v.disks().get(0).usedPercent()).isEqualTo(40.0);
    }

    @Test
    void switchedOffItReadsNothingAndRaisesNoAlert() throws InterruptedException {
        HostProbe probe = new HostProbe();
        try {
            ObsConfig cfg = new ObsConfig();
            cfg.getHost().setEnabled(false);
            ObsConfig.Instance local = instance("local", "http://localhost:1");
            cfg.getInstances().add(local);
            probe.refresh(cfg, Map.of());
            Thread.sleep(500);
            assertThat(probe.machines(true)).isEmpty();
            assertThat(probe.candidates(cfg, local)).isEmpty();
        } finally {
            probe.stop();
        }
    }

    @Test
    void readsTheMachineTheTestsRunOn() throws InterruptedException {
        HostProbe probe = new HostProbe();
        try {
            ObsConfig cfg = new ObsConfig();
            cfg.getInstances().add(instance("local", "http://localhost:1"));
            probe.refresh(cfg, Map.of());
            List<HostInfo.Machine> seen = List.of();
            for (int i = 0; i < 150 && seen.isEmpty(); i++) {
                Thread.sleep(100);
                seen = probe.machines(true);
            }
            assertThat(seen).as("this machine read within 15 s").isNotEmpty();
            HostInfo.Machine m = seen.get(0);
            assertThat(m.thisMachine()).isTrue();
            assertThat(m.environments()).containsExactly("local");
            assertThat(m.memory().totalMb()).isPositive();
            assertThat(m.memory().availableMb()).isBetween(0L, m.memory().totalMb());
            assertThat(m.disks()).isNotEmpty();
            assertThat(m.apps()).as("applications of this machine: %s", m.error()).isNotEmpty()
                    .anyMatch(a -> "self".equals(a.kind()));
            assertThat(probe.machines(false).get(0).disks().get(0).name()).isEqualTo("Disk 1");
        } finally {
            probe.stop();
        }
    }
}
