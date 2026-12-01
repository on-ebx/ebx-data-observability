package com.on.ebx.observability.store;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** The event search matches the words as typed: % and _ are plain characters, not wildcards. */
class ObsStoreSearchTest {

    @TempDir
    Path dir;

    @Test
    void percentAndUnderscoreAreMatchedAsTyped() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            env.store.event("prod", "kernel", "log", "ERROR", "Disk 100% full on /data", null, Instant.now());
            env.store.event("prod", "kernel", "log", "ERROR", "Disk 1000 blocks left", null, Instant.now());
            env.store.event("prod", "kernel", "log", "ERROR", "table EBX_RRO locked", null, Instant.now());
            env.store.event("prod", "kernel", "log", "ERROR", "table EBXARRO locked", null, Instant.now());
            env.store.event("prod", "kernel", "log", "ERROR", "path C:\\ebx\\logs missing", null, Instant.now());

            assertThat(env.store.searchEvents("100%", null, null, 1, 50, true)).extracting(e -> e.message()).containsExactly("Disk 100% full on /data");
            assertThat(env.store.searchEvents("EBX_RRO", null, null, 1, 50, true)).extracting(e -> e.message()).containsExactly("table EBX_RRO locked");
            assertThat(env.store.searchEvents("c:\\ebx", null, null, 1, 50, true)).hasSize(1);
            assertThat(env.store.pageEvents("100%", null, null, 1, true, 1, 10).total()).isEqualTo(1);
            assertThat(env.store.searchEvents("disk", null, null, 1, 50, true)).hasSize(2);
        }
    }

    @Test
    void likeLiteralEscapesTheWildcardsAndTheEscape() {
        assertThat(ObsStore.likeLiteral("a%b_c\\d")).isEqualTo("a\\%b\\_c\\\\d");
    }
}
