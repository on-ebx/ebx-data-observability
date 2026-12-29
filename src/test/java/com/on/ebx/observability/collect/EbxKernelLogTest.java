package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The EBX license and start-up times, read from kernel.log and its dated older copies. */
class EbxKernelLogTest {

    @TempDir
    Path dir;

    private static final ZoneId UTC = ZoneId.of("UTC");

    /** One EBX start in kernel.log: EBX's start line, the license, the VM start time, "repository is ready" (not the end), then "EBX(R) started and initialized." */
    static String start(String day, String vmStart, String serverStarted, String ready, String license) {
        String p = day + " ";
        return p + serverStarted + ",845 UTC INFO   log.kernel 6.2.3-hf-3 [main] **** Server Started (logVersion=1.4) ****\n"
                + p + serverStarted + ",853 UTC INFO   log.setup 6.2.3-hf-3 [main] **** Server Started (logVersion=1.4) ****\n"
                + (license == null ? "" : p + serverStarted + ",894 UTC INFO   log.kernel 6.2.3-hf-3 [ebx-license] EBX(R) license [" + license + "\n")
                + p + serverStarted + ",953 UTC INFO   log.kernel 6.2.3-hf-3 [main] Initialized EBX(R) core configuration:\n"
                + "--------------------------EBX(R) CONFIGURATION--------------------------\n"
                + "  EBX(R) product version                    : 6.2.3 HF-3\n"
                + (vmStart == null ? "" : "  VM start time                             : " + day.replace('-', '/') + "-" + vmStart + "-0600 UTC\n")
                + p + serverStarted + ",990 UTC INFO   log.kernel 6.2.3-hf-3 [ebx-boot] EBX(R) repository is ready!\n"
                + p + ready + ",100 UTC INFO   log.kernel 6.2.3-hf-3 [ebx-boot] Registering EBX(R) modules...\n"
                + p + ready + ",548 UTC INFO   log.kernel 6.2.3-hf-3 [ebx-boot] ******** EBX(R) started and initialized. ********\n"
                + p + ready + ",600 UTC INFO   log.kernel 6.2.3-hf-3 [ebx-scheduler-worker-1] Starting procedure on branch \"ebx-scheduler\"\n";
    }

    private ObsConfig.Instance env() {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("prod");
        in.setLogDir(dir.toString());
        in.setTimezone("UTC");
        return in;
    }

    @Test
    void licenseAndStartUpsComeFromKernelLogAndItsOlderCopies() throws Exception {
        // an older dated copy, and a gzipped one older still
        try (OutputStream gz = new GZIPOutputStream(Files.newOutputStream(dir.resolve("kernel.log.2026-12-01.gz")))) {
            gz.write(start("2026-12-01", "08:00:00", "08:00:05", "08:01:00", "Trial - Evaluation only (expires in 19 days)].").getBytes(StandardCharsets.UTF_8));
        }
        Files.setLastModifiedTime(dir.resolve("kernel.log.2026-12-01.gz"), FileTime.from(Instant.parse("2026-12-01T23:00:00Z")));
        Files.writeString(dir.resolve("kernel.log.2026-12-03"), start("2026-12-03", "09:00:00", "09:00:04", "09:00:40", null));
        Files.setLastModifiedTime(dir.resolve("kernel.log.2026-12-03"), FileTime.from(Instant.parse("2026-12-03T23:00:00Z")));
        // today's kernel.log: one start without its VM start time (EBX's own start line counts then)
        Files.writeString(dir.resolve("kernel.log"), start("2026-12-04", null, "10:09:24", "10:09:53",
                "Trial - Evaluation only (expires in 16 days)]."));

        EbxKernelLog log = new EbxKernelLog();
        Snapshot.Ebx e = log.read(new ObsConfig(), env());
        assertThat(e.startups().count()).isEqualTo(3);
        // 08:00:00 -> 08:01:00.548, 09:00:00 -> 09:00:40.548, 10:09:24.845 -> 10:09:53.548
        assertThat(e.startups().recentSeconds()).containsExactly(60.5, 40.5, 28.7);
        assertThat(e.startups().lastSeconds()).isEqualTo(28.7);
        assertThat(e.startups().lastAt()).isEqualTo(Instant.parse("2026-12-04T10:09:53.548Z"));
        assertThat(e.startups().averageSeconds()).isEqualTo(43.3);
        // the newest license line wins: 16 days from 2026-12-04
        assertThat(e.license().expires()).isEqualTo("2026-12-20");
        assertThat(e.license().text()).isEqualTo("Trial - Evaluation only");

        // EBX restarts: new lines in kernel.log are read from where the last check stopped
        Files.writeString(dir.resolve("kernel.log"), start("2026-12-05", "07:00:00", "07:00:03", "07:00:33", "Trial - Evaluation only (expires in 15 days)]."),
                StandardOpenOption.APPEND);
        e = log.read(new ObsConfig(), env());
        assertThat(e.startups().count()).isEqualTo(4);
        assertThat(e.startups().lastSeconds()).isEqualTo(33.5);
        assertThat(e.license().seenAt()).isEqualTo(Instant.parse("2026-12-05T07:00:03.894Z"));

        // kernel.log rotated at midnight: its lines now also in a dated copy; nothing counted twice
        Files.move(dir.resolve("kernel.log"), dir.resolve("kernel.log.2026-12-05"));
        Files.writeString(dir.resolve("kernel.log"), "2026-12-06 00:00:01,000 UTC INFO   log.kernel 6.2.3-hf-3 [main] Logs update\n");
        e = log.read(new ObsConfig(), env());
        assertThat(e.startups().count()).isEqualTo(4);
        assertThat(e.startups().lastSeconds()).isEqualTo(33.5);
    }

    @Test
    void theAverageIsOverTheLastTen() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            // start-ups of 10 s, 11 s ... 21 s, one an hour
            String h = String.format("%02d", i);
            sb.append(start("2026-12-04", h + ":00:00", h + ":00:01", h + ":00:" + String.format("%02d", 10 + i), null));
        }
        Files.writeString(dir.resolve("kernel.log"), sb.toString().replace(",548 UTC INFO   log.kernel 6.2.3-hf-3 [ebx-boot] ******** EBX(R) started",
                ",000 UTC INFO   log.kernel 6.2.3-hf-3 [ebx-boot] ******** EBX(R) started"));
        Snapshot.Startups s = new EbxKernelLog().read(new ObsConfig(), env()).startups();
        assertThat(s.count()).isEqualTo(10);
        assertThat(s.recentSeconds()).first().isEqualTo(12.0);
        assertThat(s.lastSeconds()).isEqualTo(21.0);
        assertThat(s.averageSeconds()).isEqualTo(16.5);
    }

    @Test
    void theLicenseLinesEbxWritesAreUnderstood() {
        Instant at = Instant.parse("2026-12-04T10:09:24Z");
        LocalDate today = LocalDate.parse("2026-12-04");
        Snapshot.License trial = EbxKernelLog.license(EbxKernelLog.licenseLine(at, "Trial - Evaluation only (expires in 16 days)", ".", UTC), today, 30, 7);
        assertThat(trial.status()).isEqualTo("WARNING");
        assertThat(trial.daysLeft()).isEqualTo(16);
        // counted from the day of the line: two weeks later, 2 days are left
        assertThat(EbxKernelLog.license(EbxKernelLog.licenseLine(at, "Trial - Evaluation only (expires in 16 days)", ".", UTC),
                today.plusDays(14), 30, 7)).satisfies(l -> {
                    assertThat(l.daysLeft()).isEqualTo(2);
                    assertThat(l.status()).isEqualTo("CRITICAL");
                });
        Snapshot.License soon = EbxKernelLog.license(EbxKernelLog.licenseLine(at, "Trial - Evaluation only (expires in 3 days)", " expires soon!", UTC), today, 30, 7);
        assertThat(soon.status()).isEqualTo("CRITICAL");
        Snapshot.License expired = EbxKernelLog.license(EbxKernelLog.licenseLine(at, "Trial - Evaluation only - Trial - EXPIRED !", " has expired.", UTC), today, 30, 7);
        assertThat(expired.status()).isEqualTo("EXPIRED");
        assertThat(expired.text()).isEqualTo("Trial - Evaluation only");
        assertThat(EbxKernelLog.license(EbxKernelLog.licenseLine(at, "License key is missing !", ".", UTC), today, 30, 7).status()).isEqualTo("MISSING");
        Snapshot.License dated = EbxKernelLog.license(EbxKernelLog.licenseLine(at, "Production - expires on 2027-06-30", ".", UTC), today, 30, 7);
        assertThat(dated.expires()).isEqualTo("2027-06-30");
        assertThat(dated.status()).isEqualTo("OK");
        assertThat(EbxKernelLog.license(EbxKernelLog.licenseLine(at, "Production (valid until June 30, 2027)", ".", UTC), today, 30, 7).expires())
                .isEqualTo("2027-06-30");
        Snapshot.License none = EbxKernelLog.license(EbxKernelLog.licenseLine(at, "Production", ".", UTC), today, 30, 7);
        assertThat(none.status()).isEqualTo("OK");
        assertThat(none.expires()).isNull();
        assertThat(none.daysLeft()).isNull();
    }

    @Test
    void olderCopiesAreListedNowAndThenOrWhenKernelLogRotatesNotAtEveryCheck() throws Exception {
        Files.writeString(dir.resolve("kernel.log"), start("2026-12-04", "10:00:00", "10:00:01", "10:00:31", null));
        EbxKernelLog log = new EbxKernelLog();
        assertThat(log.read(new ObsConfig(), env()).startups().count()).isEqualTo(1);
        // a dated copy appears between two checks (copied in by hand): not looked for at every check
        Files.writeString(dir.resolve("kernel.log.2026-12-02"), start("2026-12-02", "09:00:00", "09:00:01", "09:00:21", null));
        Files.setLastModifiedTime(dir.resolve("kernel.log.2026-12-02"), FileTime.from(Instant.parse("2026-12-02T23:00:00Z")));
        assertThat(log.read(new ObsConfig(), env()).startups().count()).isEqualTo(1);
        // once the interval has passed, it is read
        log.olderFilesEvery = Duration.ZERO;
        assertThat(log.read(new ObsConfig(), env()).startups().count()).isEqualTo(2);
        // kernel.log rotated: the folder is listed again right away, whatever the interval
        log.olderFilesEvery = Duration.ofHours(1);
        Files.move(dir.resolve("kernel.log"), dir.resolve("kernel.log.2026-12-04"));
        Files.writeString(dir.resolve("kernel.log.2026-12-03"), start("2026-12-03", "08:00:00", "08:00:01", "08:00:11", null));
        Files.setLastModifiedTime(dir.resolve("kernel.log.2026-12-03"), FileTime.from(Instant.parse("2026-12-03T23:00:00Z")));
        Files.writeString(dir.resolve("kernel.log"), "2026-12-05 00:00:01,000 UTC INFO   log.kernel 6.2.3-hf-3 [main] Logs update\n");
        assertThat(log.read(new ObsConfig(), env()).startups().count()).isEqualTo(3);
    }

    @Test
    void olderCopiesNoLongerThereAreNotRememberedAndARemovedEnvironmentIsForgotten() throws Exception {
        Files.writeString(dir.resolve("kernel.log"), start("2026-12-04", "10:00:00", "10:00:01", "10:00:31", null));
        for (String day : new String[] {"2026-12-01", "2026-12-02", "2026-12-03"}) {
            Files.writeString(dir.resolve("kernel.log." + day), start(day, "09:00:00", "09:00:01", "09:00:21", null));
        }
        EbxKernelLog log = new EbxKernelLog();
        log.olderFilesEvery = Duration.ZERO;
        log.read(new ObsConfig(), env());
        assertThat(log.oldFilesKept("prod")).isEqualTo(3);
        // two copies deleted by the log rotation
        Files.delete(dir.resolve("kernel.log.2026-12-01"));
        Files.delete(dir.resolve("kernel.log.2026-12-02"));
        log.read(new ObsConfig(), env());
        assertThat(log.oldFilesKept("prod")).isEqualTo(1);

        log.forget("prod");
        assertThat(log.oldFilesKept("prod")).isZero();
        assertThat(log.productVersion("prod")).isNull();
    }

    @Test
    void aBigKernelLogIsReadInPiecesWithLinesCutBetweenThem() throws Exception {
        // well over one piece of 1 MB, with start-ups spread through it: none is lost where a piece ends
        StringBuilder sb = new StringBuilder();
        String filler = "2026-12-04 05:00:00,000 UTC INFO   log.kernel 6.2.3-hf-3 [worker] " + "x".repeat(180) + "\n";
        for (int i = 0; i < 6; i++) {
            String h = String.format("%02d", 10 + i);
            sb.append(start("2026-12-04", h + ":00:00", h + ":00:01", h + ":00:21", null));
            sb.append(filler.repeat(2000));
        }
        // and one line longer than a piece, which is skipped
        sb.append("2026-12-04 17:00:00,000 UTC INFO   log.kernel 6.2.3-hf-3 [worker] ").append("y".repeat(EbxKernelLog.CHUNK + 10)).append('\n');
        sb.append(start("2026-12-04", "18:00:00", "18:00:01", "18:00:21", null));
        Files.writeString(dir.resolve("kernel.log"), sb.toString());
        Snapshot.Startups s = new EbxKernelLog().read(new ObsConfig(), env()).startups();
        assertThat(s.count()).isEqualTo(7);
        assertThat(s.recentSeconds()).containsOnly(21.5);
    }

    @Test
    void ebx5WritesTmAndItsVersionOnlyInTheConfigurationBlock() throws Exception {
        // EBX 5.9: EBX(TM), a build number (1103:0032) where EBX 6 writes its version, and the version in the block only
        String p = "2026-12-05 ";
        Files.writeString(dir.resolve("kernel.log"), String.join("\n",
                p + "20:52:39,514 EST INFO   log.kernel 1103:0032 [localhost-startStop-1] **** Server Started (logVersion=1.4) ****",
                p + "20:52:39,600 EST INFO   log.kernel 1103:0032 [localhost-startStop-1] Initialized EBX(TM) core configuration:",
                "  EBX(TM) product version                   : 5.9.10 Enterprise Edition",
                "  VM start time                             : 2026/12/05-20:52:30-0652 EST",
                p + "20:52:45,771 EST INFO   log.kernel 1103:0032 [ebx-boot] EBX(TM) repository is ready!",
                p + "20:53:02,525 EST INFO   log.kernel 1103:0032 [ebx-boot] ******** EBX(TM) started and initialized. ********", ""));
        EbxKernelLog log = new EbxKernelLog();
        ObsConfig.Instance in = env();
        assertThat(log.productVersion(in.getId())).isNull();
        Snapshot.Ebx e = log.read(new ObsConfig(), in);
        assertThat(log.productVersion(in.getId())).isEqualTo("5.9.10");
        assertThat(e.startups().lastSeconds()).isEqualTo(32.5);
        // EBX 6 writes EBX(R): its version is read the same way, the newest start wins
        Files.writeString(dir.resolve("kernel.log"), start("2026-12-06", "08:00:00", "08:00:01", "08:00:31", null), StandardOpenOption.APPEND);
        log.read(new ObsConfig(), in);
        assertThat(log.productVersion(in.getId())).isEqualTo("6.2.3");
    }

    @Test
    void noLogFolderNoFigures() {
        ObsConfig.Instance in = env();
        in.setLogDir(dir.resolve("missing").toString());
        assertThat(new EbxKernelLog().read(new ObsConfig(), in)).isNull();
    }

    @Test
    void trialAndEnterpriseLicensesHaveTheirOwnLimitsPerEnvironment() {
        Instant at = Instant.parse("2026-12-04T10:09:24Z");
        LocalDate today = LocalDate.parse("2026-12-04");
        ObsConfig.Thresholds th = new ObsConfig().getThresholds();
        ObsConfig.Instance in = new ObsConfig.Instance();
        EbxKernelLog.LicenseLine trial16 = EbxKernelLog.licenseLine(at, "Trial - Evaluation only (expires in 16 days)", ".", UTC);
        EbxKernelLog.LicenseLine trial14 = EbxKernelLog.licenseLine(at, "Trial - Evaluation only (expires in 14 days)", ".", UTC);
        EbxKernelLog.LicenseLine prod = EbxKernelLog.licenseLine(at, "Production - expires on 2027-04-04", ".", UTC);
        assertThat(trial16.trial()).isTrue();
        assertThat(prod.trial()).isFalse();
        // trial: warning from 15 days, critical from 7
        assertThat(EbxKernelLog.license(trial16, today, th, in).status()).isEqualTo("OK");
        assertThat(EbxKernelLog.license(trial14, today, th, in)).satisfies(l -> {
            assertThat(l.status()).isEqualTo("WARNING");
            assertThat(l.trial()).isTrue();
            assertThat(l.warningDays()).isEqualTo(15);
        });
        // enterprise: 121 days left is a warning (180), 59 days critical (60)
        assertThat(EbxKernelLog.license(prod, today, th, in).status()).isEqualTo("WARNING");
        assertThat(EbxKernelLog.license(prod, today.plusDays(62), th, in).status()).isEqualTo("CRITICAL");
        // this environment's own limits win over the general ones
        in.getLicense().setWarningDays(90);
        in.getLicense().setCriticalDays(30);
        assertThat(EbxKernelLog.license(prod, today, th, in).status()).isEqualTo("OK");
        assertThat(EbxKernelLog.license(prod, today.plusDays(62), th, in).status()).isEqualTo("WARNING");
        assertThat(EbxKernelLog.trial("Evaluation license for ACME")).isTrue();
    }
}
