package com.on.ebx.observability.diag;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LogArchiveServiceTest {

    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final LocalDate D11 = LocalDate.of(2026, 11, 11);
    private static final LocalDate D12 = LocalDate.of(2026, 11, 12);

    @TempDir
    Path dir;

    private static FileTime at(int day, int hour) {
        return FileTime.from(ZonedDateTime.of(2026, 11, day, hour, 0, 0, 0, UTC).toInstant());
    }

    @Test
    void aDateInTheNameDecides() {
        // EBX, Tomcat, JBoss and Undertow rotated names: the day they hold
        assertThat(LogArchiveService.inPeriod("kernel.log.2026-11-11", at(10, 0), at(12, 0), D11, D11, UTC)).isTrue();
        assertThat(LogArchiveService.inPeriod("catalina.2026-11-12.log", at(12, 0), at(13, 5), D11, D11, UTC)).isFalse();
        assertThat(LogArchiveService.inPeriod("localhost_access_log.2026-11-11.txt", at(11, 0), at(12, 5), D11, D12, UTC)).isTrue();
        assertThat(LogArchiveService.inPeriod("server.log.2026-11-10", at(10, 0), at(11, 0), D11, D12, UTC)).isFalse();
    }

    @Test
    void aFileWithoutDateIsTakenWhenItWasWrittenDuringThePeriod() {
        // written from the 10th to the 12th: holds lines of the 11th
        assertThat(LogArchiveService.inPeriod("kernel.log", at(10, 1), at(12, 9), D11, D11, UTC)).isTrue();
        // last written on the 10th: nothing of the 11th
        assertThat(LogArchiveService.inPeriod("catalina.out", at(1, 1), at(10, 23), D11, D11, UTC)).isFalse();
        // created on the 12th: nothing of the 11th
        assertThat(LogArchiveService.inPeriod("kernel.log", at(12, 0), at(12, 9), D11, D11, UTC)).isFalse();
        // creation time unknown (equal to the last change): taken when changed since the start
        assertThat(LogArchiveService.inPeriod("kernel.log", at(12, 9), at(12, 9), D11, D11, UTC)).isTrue();
    }

    @Test
    void libertyRotatedFilesEndOnTheirRotationDay() {
        assertThat(LogArchiveService.inPeriod("messages_26.11.10_23.59.59.0.log", at(9, 0), at(13, 0), D11, D11, UTC)).isFalse();
        assertThat(LogArchiveService.inPeriod("messages_26.11.12_08.00.00.0.log", at(10, 0), at(12, 8), D11, D11, UTC)).isTrue();
    }

    @Test
    void criticalMeansKernelAndPersistence() {
        assertThat(LogArchiveService.critical("kernel.log")).isTrue();
        assertThat(LogArchiveService.critical("kernel.log.2026-11-11")).isTrue();
        assertThat(LogArchiveService.critical("Persistence.log")).isTrue();
        assertThat(LogArchiveService.critical("d3.log")).isFalse();
        assertThat(LogArchiveService.critical("ebx-addon-dama.log")).isFalse();
    }

    @Test
    void selectListsTheFilesOfThePeriodUnderTheirFolder() throws Exception {
        for (String n : List.of("kernel.log.2026-11-11", "kernel.log.2026-11-10", "persistence.log.2026-11-11", "d3.log.2026-11-11", ".hidden")) {
            Files.writeString(dir.resolve(n), "x");
        }
        Files.createDirectories(dir.resolve("archive"));
        List<LogArchiveService.Source> all = LogArchiveService.select(dir, "ebx/", n -> true, D11, D11, UTC);
        assertThat(all).extracting(LogArchiveService.Source::entry)
                .containsExactly("ebx/d3.log.2026-11-11", "ebx/kernel.log.2026-11-11", "ebx/persistence.log.2026-11-11");
        List<LogArchiveService.Source> critical = LogArchiveService.select(dir, "ebx/", LogArchiveService::critical, D11, D11, UTC);
        assertThat(critical).extracting(LogArchiveService.Source::entry)
                .containsExactly("ebx/kernel.log.2026-11-11", "ebx/persistence.log.2026-11-11");
        assertThat(critical.get(0).size()).isEqualTo(1L);
    }

    @Test
    void fileNamesAndSizesAreReadable() {
        assertThat(LogArchiveService.safe("FT prod_1")).isEqualTo("FT-prod-1");
        assertThat(LogArchiveService.mb(500)).isEqualTo("1 KB");
        assertThat(LogArchiveService.mb(5L * 1024 * 1024)).isEqualTo("5 MB");
        assertThat(LogArchiveService.mb(3L * 1024 * 1024 * 1024)).isEqualTo("3.0 GB");
    }
}
