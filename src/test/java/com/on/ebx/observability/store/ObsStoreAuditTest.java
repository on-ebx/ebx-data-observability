package com.on.ebx.observability.store;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The audit trail outlives the history and cannot be deleted from the screens. */
class ObsStoreAuditTest {

    @TempDir
    Path dir;

    @Test
    void theAuditTrailIsKeptLongerAndNeverDeletedFromTheScreens() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            Instant old = Instant.now().minus(Duration.ofDays(60));
            Instant ancient = Instant.now().minus(Duration.ofDays(400));
            env.store.event("prod", "collector", "check", "ERROR", "old check", null, old);
            long audit = env.store.event("service", ObsStore.AUDIT, ObsStore.AUDIT, "INFO", "admin: PUT /api/v1/config/values done", null, old);
            env.store.event("service", ObsStore.AUDIT, ObsStore.AUDIT, "INFO", "ancient change", null, ancient);
            env.store.event("prod", "collector", "check", "ERROR", "new check", null, Instant.now());

            env.store.purge(Duration.ofDays(30), Duration.ofDays(365));
            assertThat(messages(env)).containsExactlyInAnyOrder("admin: PUT /api/v1/config/values done", "new check");

            // the Events tab cannot delete it, by id, by similar ones, nor by search
            assertThat(env.store.deleteEvents(List.of(audit), true, false)).isZero();
            assertThat(env.store.deleteMatchingEvents("admin", null, null, 24 * 400, true, false)).isZero();
            assertThat(env.store.deleteMatchingEvents("", null, null, 24 * 400, true, false)).isEqualTo(1);
            // clearing the history keeps it too
            env.store.event("prod", "collector", "check", "ERROR", "another", null, Instant.now());
            env.store.clearHistory();
            assertThat(messages(env)).containsExactly("admin: PUT /api/v1/config/values done");
            // an audit retention shorter than the history counts as the history's
            env.store.purge(Duration.ofDays(90), Duration.ofDays(1));
            assertThat(messages(env)).hasSize(1);
        }
    }

    private static List<String> messages(TestEnv env) {
        return env.store.searchEvents("", null, null, 24 * 500, 100, true).stream().map(e -> e.message()).toList();
    }
}
