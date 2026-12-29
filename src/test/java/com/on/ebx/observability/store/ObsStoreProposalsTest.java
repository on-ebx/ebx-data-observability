package com.on.ebx.observability.store;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Decided AI proposals go with the history; pending ones wait for a person. */
class ObsStoreProposalsTest {

    @TempDir
    Path dir;

    @Test
    void decidedProposalsArePurgedPendingOnesStay() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            env.store.saveProposal("p1", "client", "{}");
            env.store.saveProposal("p2", "client", "{}");
            env.store.saveProposal("p3", "client", "{}");
            env.store.decideProposal("p1", "APPROVED", "admin");
            env.store.decideProposal("p2", "REJECTED", "admin");
            Thread.sleep(20);

            env.store.purge(Duration.ofMillis(5));

            assertThat(env.store.proposals(null)).extracting(p -> p.get("id")).containsExactly("p3");
        }
    }
}
