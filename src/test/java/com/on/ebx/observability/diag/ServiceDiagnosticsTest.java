package com.on.ebx.observability.diag;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

class ServiceDiagnosticsTest {

    @TempDir
    Path dir;

    @Test
    void statusTellsTheMemoryOfTheServiceAndItsStore() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            Map<String, Object> st = new ServiceDiagnostics(env.config, env.store).status();
            assertThat((Long) st.get("heapMaxMb")).isPositive();
            assertThat((Long) st.get("heapUsedMb")).isPositive().isLessThanOrEqualTo((Long) st.get("heapMaxMb"));
            assertThat(st.get("storeUsedMb")).isNotNull();
            assertThat(st.get("storeLimitMb")).isNotNull();
            assertThat((Integer) st.get("threads")).isPositive();
        }
    }

    @Test
    void logsOfThePeriodAreZippedAndNothingElse() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            Path logs = Files.createDirectories(env.config.get().logsDir());
            Files.writeString(logs.resolve("ebx-data-observability.log"), "today\n");
            Path old = Files.writeString(logs.resolve("ebx-data-observability.2026-01-01.0.log.gz"), "old");
            Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofDays(40))));
            Files.createDirectories(logs.resolve("sub"));                       // folders are never taken
            Files.writeString(dir.resolve("outside.log"), "not a service log");  // nor anything outside the log folder

            ServiceDiagnostics svc = new ServiceDiagnostics(env.config, env.store);
            assertThat(svc.logFiles(1).files()).extracting(p -> p.getFileName().toString()).containsExactly("ebx-data-observability.log");
            assertThat(svc.logFiles(0).files()).hasSize(2);
            assertThat(svc.logFiles(0).bytes()).isEqualTo(9);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            svc.zip(svc.logFiles(0), out);
            Map<String, String> entries = new LinkedHashMap<>();
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
                for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                    entries.put(e.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            // oldest first
            assertThat(entries).containsExactly(Map.entry("ebx-data-observability.2026-01-01.0.log.gz", "old"),
                    Map.entry("ebx-data-observability.log", "today\n"));
        }
    }

    @Test
    void noLogFolderMeansNoFiles() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            assertThat(new ServiceDiagnostics(env.config, env.store).logFiles(0).files()).isEmpty();
        }
    }
}
