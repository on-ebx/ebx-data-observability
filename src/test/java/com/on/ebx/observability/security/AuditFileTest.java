package com.on.ebx.observability.security;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The audit files: one JSON object per line, one file a day, old days deleted. */
class AuditFileTest {

    @Test
    void eachEntryIsOneJsonLineInTheFileOfItsDay(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "obs.logging.keep-days=3\n")) {
            Path logs = env.config.get().logsDir();
            Files.createDirectories(logs);
            Path old = logs.resolve(AuditFile.name(LocalDate.now().minusDays(10)));
            Path recent = logs.resolve(AuditFile.name(LocalDate.now().minusDays(1)));
            Files.writeString(old, "{}\n");
            Files.writeString(recent, "{}\n");
            AuditFile f = new AuditFile(env.config);
            Instant now = Instant.now();
            f.write(now, "INFO", "Signed in: jane from 10.0.0.4");
            f.write(now, "WARN", "Sign-in refused for 'x \"quoted\"'");
            Path today = logs.resolve(AuditFile.name(LocalDate.ofInstant(now, ZoneId.systemDefault())));
            List<String> lines = Files.readAllLines(today);
            assertThat(lines).hasSize(2);
            JsonNode first = new ObjectMapper().readTree(lines.get(0));
            assertThat(first.path("level").asString()).isEqualTo("INFO");
            assertThat(first.path("message").asString()).isEqualTo("Signed in: jane from 10.0.0.4");
            assertThat(new ObjectMapper().readTree(lines.get(1)).path("message").asString()).contains("\"quoted\"");
            assertThat(old).doesNotExist();
            assertThat(recent).exists();
        }
    }
}
