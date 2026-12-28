package com.on.ebx.observability.access;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Last sign-in times: kept over a restart, and the file is not written on every call of a script. */
class SignInsTest {

    @Test
    void theLastSignInIsKeptOverARestart(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            SignIns s = new SignIns(env.config);
            assertThat(s.last("jane")).as("never signed in").isNull();
            Instant t = Instant.parse("2026-12-01T10:00:00Z");
            s.record("jane", t);
            assertThat(new SignIns(env.config).last("jane")).isEqualTo(t);
            s.forget("jane");
            assertThat(new SignIns(env.config).last("jane")).isNull();
        }
    }

    @Test
    void aScriptSigningInOnEveryCallDoesNotWriteEachTime(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            SignIns s = new SignIns(env.config);
            Instant t = Instant.parse("2026-12-01T10:00:00Z");
            s.record("script", t);
            s.record("script", t.plusSeconds(60));
            assertThat(s.last("script")).as("in memory at once").isEqualTo(t.plusSeconds(60));
            assertThat(new SignIns(env.config).last("script")).as("the file still has the first time").isEqualTo(t);
            s.flush();
            assertThat(new SignIns(env.config).last("script")).as("written when the service stops").isEqualTo(t.plusSeconds(60));
        }
    }

    @Test
    void aBrokenFileStartsAgainFromNow(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            Path f = new SignIns(env.config).file();
            Files.createDirectories(f.getParent());
            Files.writeString(f, "not json");
            SignIns s = new SignIns(env.config);
            assertThat(s.last("jane")).isNull();
            s.record("jane", Instant.parse("2026-12-01T10:00:00Z"));
            assertThat(new SignIns(env.config).last("jane")).isNotNull();
        }
    }
}
