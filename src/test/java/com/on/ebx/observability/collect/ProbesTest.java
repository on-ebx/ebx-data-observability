package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.ebx.EbxClient;
import com.on.ebx.observability.harness.FakeEbx;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** What the probes keep per environment goes when the environment is removed from the settings. */
class ProbesTest {

    @TempDir
    Path dir;

    @Test
    void aRemovedEnvironmentIsForgotten() throws Exception {
        try (FakeEbx ebx = new FakeEbx(); TestEnv env = new TestEnv(dir, TestEnv.instance("prod", "prod", ebx.baseUrl(), dir))) {
            ObsConfig.Instance in = env.config.get().findInstance("prod");
            Probes probes = new Probes(new EbxClient(env.secrets), env.secrets, env.store);
            assertThat(probes.health(in).status()).isEqualTo("UP");
            assertThat(probes.kept()).isPositive();

            probes.forget("prod");
            assertThat(probes.kept()).isZero();
        }
    }
}
