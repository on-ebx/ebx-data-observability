package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** The disks of EBX: space, fill rate and the disk test in a disk-test folder of its own inside each folder. */
class DiskProbeTest {

    @TempDir
    Path dir;

    private ObsConfig.Instance instance(Path props, Path logs, Path repo, boolean diskTest) {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("prod");
        in.setEbxProperties(props == null ? null : props.toString());
        in.setLogDir(logs == null ? null : logs.toString());
        in.getStorage().setRepositoryDir(repo == null ? null : repo.toString());
        in.getStorage().setWriteTest(diskTest);
        return in;
    }

    @Test
    void theRepositoryFolderIsReadFromEbxProperties() throws Exception {
        Path home = Files.createDirectories(dir.resolve("ebx-home"));
        Path props = home.resolve("ebx.properties");
        Files.writeString(props, "ebx.repository.directory=${ebx.home}/ebxRepository\n");
        assertThat(DiskProbe.repositoryDir(instance(props, null, null, true))).isEqualTo(home.resolve("ebxRepository").normalize().toString());
        Files.writeString(props, "ebx.repository.directory=data/repo\n");
        assertThat(DiskProbe.repositoryDir(instance(props, null, null, true))).isEqualTo(home.resolve("data/repo").normalize().toString());
        // set by hand: wins over ebx.properties
        assertThat(DiskProbe.repositoryDir(instance(props, null, dir.resolve("other"), true))).isEqualTo(dir.resolve("other").toString());
        Files.writeString(props, "ebx.persistence.url=jdbc:h2:mem:x\n");
        assertThat(DiskProbe.repositoryDir(instance(props, null, null, true))).isNull();
    }

    @Test
    void theDiskTestIsOnByDefault() {
        assertThat(new ObsConfig.Instance().getStorage().isWriteTest()).isTrue();
        assertThat(new ObsConfig.Thresholds().getDiskReadSlow()).isEqualTo(Duration.ofMillis(2));
        assertThat(new ObsConfig.Thresholds().getDiskWriteSlow()).isEqualTo(Duration.ofMillis(10));
    }

    @Test
    void eachFolderIsTestedInItsOwnDiskTestFolderAndNothingElseIsWritten() throws Exception {
        Path repo = Files.createDirectories(dir.resolve("repo/indexes"));
        Files.write(repo.resolve("segment_1"), new byte[200_000]);
        Path logs = Files.createDirectories(dir.resolve("logs"));
        Files.writeString(logs.resolve("kernel.log"), "started\n");
        try (TestEnv env = new TestEnv(dir, TestEnv.instance("prod", "prod", "http://127.0.0.1:1", dir))) {
            DiskProbe p = new DiskProbe(env.store);
            ObsConfig.Instance in = instance(null, logs, dir.resolve("repo"), true);
            List<Snapshot.Disk> disks = p.check(env.config.get(), in, true);
            assertThat(disks).extracting(Snapshot.Disk::kind).containsExactly(DiskProbe.REPOSITORY, DiskProbe.LOGS);
            for (Snapshot.Disk d : disks) {
                assertThat(d.status()).isEqualTo("OK");
                assertThat(d.error()).isNull();
                assertThat(d.totalMb()).isPositive();
                assertThat(d.usedPercent()).isBetween(0d, 100d);
                assertThat(d.writeTest()).isTrue();
                assertThat(d.writeMs()).isNotNull();
                assertThat(d.readMs()).isNotNull();
            }
            // only an empty disk-test folder is added, nothing else is touched
            for (Path f : List.of(dir.resolve("repo"), logs)) {
                try (var left = Files.list(f.resolve(DiskProbe.TEST_FOLDER))) {
                    assertThat(left).isEmpty();
                }
            }
            try (var files = Files.walk(dir.resolve("repo"))) {
                assertThat(files.filter(Files::isRegularFile).map(f -> f.getFileName().toString())).containsExactly("segment_1");
            }
            // not due again yet: the same figures
            assertThat(p.check(env.config.get(), in, false)).isSameAs(p.check(env.config.get(), in, false));
        }
    }

    @Test
    void withTheTestOffNothingIsWritten() throws Exception {
        Path repo = Files.createDirectories(dir.resolve("repo"));
        Files.writeString(repo.resolve("a.idx"), "x");
        try (TestEnv env = new TestEnv(dir, TestEnv.instance("prod", "prod", "http://127.0.0.1:1", dir))) {
            Snapshot.Disk d = new DiskProbe(env.store).check(env.config.get(), instance(null, null, repo, false), true).get(0);
            assertThat(d.status()).isEqualTo("OK");
            assertThat(d.writeTest()).isFalse();
            assertThat(d.writeMs()).isNull();
            assertThat(d.readMs()).isNotNull();
            assertThat(repo.resolve(DiskProbe.TEST_FOLDER)).doesNotExist();
        }
    }

    @Test
    void aRemovedEnvironmentIsForgottenWithWhatIsKeptPerFolder() throws Exception {
        Path repo = Files.createDirectories(dir.resolve("repo"));
        try (TestEnv env = new TestEnv(dir, TestEnv.instance("prod", "prod", "http://127.0.0.1:1", dir))) {
            DiskProbe p = new DiskProbe(env.store);
            p.check(env.config.get(), instance(null, null, repo, false), true);
            assertThat(p.keptFolders()).isPositive();

            p.forget("prod");
            assertThat(p.keptFolders()).isZero();
        }
    }

    @Test
    void aMissingFolderIsReportedWithoutItsPath() throws Exception {
        try (TestEnv env = new TestEnv(dir, TestEnv.instance("prod", "prod", "http://127.0.0.1:1", dir))) {
            Path gone = dir.resolve("secret-share/repo");
            Snapshot.Disk d = new DiskProbe(env.store).check(env.config.get(), instance(null, null, gone, true), true).get(0);
            assertThat(d.status()).isEqualTo("ERROR");
            assertThat(d.error()).doesNotContain("secret-share");
            assertThat(gone).doesNotExist();
        }
    }

    @Test
    void aTestFolderThatCannotBeMadeIsSaidButTheDiskIsStillMeasured() throws Exception {
        Path repo = Files.createDirectories(dir.resolve("repo"));
        Files.writeString(repo.resolve(DiskProbe.TEST_FOLDER), "a file where the folder should be");
        try (TestEnv env = new TestEnv(dir, TestEnv.instance("prod", "prod", "http://127.0.0.1:1", dir))) {
            Snapshot.Disk d = new DiskProbe(env.store).check(env.config.get(), instance(null, null, repo, true), true).get(0);
            assertThat(d.status()).isEqualTo("OK");
            assertThat(d.writeMs()).isNull();
            assertThat(d.readMs()).isNotNull();
            assertThat(d.error()).contains("Disk test failed");
        }
    }

    @Test
    void theFillRateIsALineThroughHalfAnHourOrMore() {
        long now = 10_000_000_000L;
        List<long[]> pts = new ArrayList<>();
        // 1,000 MB free, shrinking 120 MB an hour, a point a minute for 20 minutes: too short to say
        for (int m = 20; m >= 0; m--) {
            pts.add(new long[] {now - m * 60_000L, 1000 + 2L * m});
        }
        assertThat(DiskProbe.slope(pts, now)).isNull();
        pts.clear();
        for (int m = 40; m >= 0; m--) {
            pts.add(new long[] {now - m * 60_000L, 1000 + 2L * m});
        }
        assertThat(DiskProbe.slope(pts, now)).isEqualTo(120d);
        // a big file deleted in the last minute moves the line, not into a wild figure
        pts.set(pts.size() - 1, new long[] {now, 9000});
        assertThat(DiskProbe.slope(pts, now)).isLessThan(0d).isGreaterThan(-15_000d);
    }

    @Test
    void timesUnderOneMillisecondCompareWithTheLimits() {
        assertThat(DiskProbe.over(2.5, Duration.ofMillis(2))).isTrue();
        assertThat(DiskProbe.over(1.99, Duration.ofMillis(2))).isFalse();
        assertThat(DiskProbe.over(null, Duration.ofMillis(2))).isFalse();
        assertThat(DiskProbe.ms(1_234_567)).isEqualTo(1.23);
    }

    @Test
    void theEbx6IndexFoldersAreAddedUpAndOtherFoldersLeftOut() throws Exception {
        Path repo = Files.createDirectories(dir.resolve("ebxRepository"));
        assertThat(DiskProbe.indexSize(repo, 1000)).as("no indexes folder: another EBX version").isNull();
        Files.write(Files.createDirectories(repo.resolve("indexes-a/seg")).resolve("f1"), new byte[3 * 1024 * 1024]);
        Files.write(Files.createDirectories(repo.resolve("indexes-b")).resolve("f2"), new byte[1024 * 1024]);
        Files.write(Files.createDirectories(repo.resolve("archives")).resolve("big"), new byte[5 * 1024 * 1024]);
        Snapshot.Indexes ix = DiskProbe.indexSize(repo, 1000);
        assertThat(ix.sizeMb()).isEqualTo(4);
        assertThat(ix.folders()).isEqualTo(2);
        assertThat(ix.files()).isEqualTo(2);
        assertThat(ix.approximate()).isFalse();
        assertThat(DiskProbe.indexSize(repo, 1).approximate()).as("stopped at the limit of files").isTrue();
    }

    @Test
    void theIndexSizeIsMeasuredInTheBackgroundAndGivenAtTheNextCheck() throws Exception {
        Path repo = Files.createDirectories(dir.resolve("repo"));
        Files.write(Files.createDirectories(repo.resolve("indexes-x")).resolve("f"), new byte[2 * 1024 * 1024]);
        DiskProbe probe = new DiskProbe(mock(com.on.ebx.observability.store.ObsStore.class));
        ObsConfig.Instance in = instance(null, null, repo, false);
        Snapshot.Indexes ix = probe.indexes(in);
        for (int i = 0; i < 100 && ix == null; i++) {
            Thread.sleep(20);
            ix = probe.indexes(in);
        }
        assertThat(ix).isNotNull();
        assertThat(ix.sizeMb()).isEqualTo(2);
        probe.stop();
    }

    @Test
    void theFoldersOwnSizeIsTheirFilesNotTheUseOfTheirDisk() throws Exception {
        Path repo = Files.createDirectories(dir.resolve("ebxRepository"));
        Files.write(Files.createDirectories(repo.resolve("indexes-a")).resolve("f1"), new byte[3 * 1024 * 1024]);
        Files.write(Files.createDirectories(repo.resolve("archives/old")).resolve("big"), new byte[5 * 1024 * 1024]);
        DiskProbe.Walk w = DiskProbe.walk(DiskProbe.REPOSITORY, repo, 1000);
        assertThat(w.folder().sizeMb()).as("every file of the folder, the index folders included").isEqualTo(8);
        assertThat(w.folder().files()).isEqualTo(2);
        assertThat(w.folder().approximate()).isFalse();
        assertThat(w.indexes().sizeMb()).as("the same walk gives the index folders apart").isEqualTo(3);
        Path logs = Files.createDirectories(dir.resolve("ebxLog"));
        Files.write(logs.resolve("kernel.log"), new byte[2 * 1024 * 1024]);
        Files.write(Files.createDirectories(logs.resolve("indexes-x")).resolve("not-an-index"), new byte[1024 * 1024]);
        DiskProbe.Walk l = DiskProbe.walk(DiskProbe.LOGS, logs, 1000);
        assertThat(l.folder().sizeMb()).isEqualTo(3);
        assertThat(l.indexes()).as("only the repository has index folders").isNull();
        assertThat(DiskProbe.walk(DiskProbe.LOGS, logs, 1).folder().approximate()).as("stopped at the limit of files").isTrue();
    }

    @Test
    void theFolderSizesAreMeasuredInTheBackgroundWithTheIndexes() throws Exception {
        Path repo = Files.createDirectories(dir.resolve("repo2"));
        Files.write(Files.createDirectories(repo.resolve("indexes-x")).resolve("f"), new byte[2 * 1024 * 1024]);
        Files.write(repo.resolve("other"), new byte[1024 * 1024]);
        DiskProbe probe = new DiskProbe(mock(com.on.ebx.observability.store.ObsStore.class));
        ObsConfig.Instance in = instance(null, null, repo, false);
        assertThat(probe.folderSizes(in)).as("before the first walk").isEmpty();
        probe.indexes(in);
        for (int i = 0; i < 100 && probe.folderSizes(in).isEmpty(); i++) {
            Thread.sleep(20);
        }
        assertThat(probe.folderSizes(in)).extracting(Snapshot.FolderSize::kind, Snapshot.FolderSize::sizeMb)
                .contains(org.assertj.core.groups.Tuple.tuple(DiskProbe.REPOSITORY, 3L));
        probe.stop();
    }
}
