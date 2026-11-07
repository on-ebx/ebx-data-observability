package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AdvisorTest {

    private final ObsConfig cfg = bind();

    private static ObsConfig bind() {
        try {
            return ConfigService.bind(String.join("\n",
                    "obs.instances[0].id=fasttrack",
                    "obs.instances[0].environment=FT",
                    "obs.instances[0].base-url=http://localhost:8080",
                    "obs.instances[0].user=obs-reader", ""));
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void refusedSignInExplainsWhyAndHowToFix() {
        Snapshot s = new Snapshot();
        s.setHealth(new Snapshot.Health("UP", 200, 20, null));
        s.setWorkflow(new Snapshot.Workflow("AUTH", 5, "HTTP 401"));
        assertThat(Advisor.advise(cfg, cfg.getInstances().get(0), s)).anySatisfy(x -> {
            assertThat(x.component()).isEqualTo("workflow");
            assertThat(x.reason()).contains("obs-reader");
        });
    }

    @Test
    void unreachableEbxIsAnError() {
        Snapshot s = new Snapshot();
        s.setHealth(new Snapshot.Health("UNREACHABLE", 0, 0, "Connection refused"));
        assertThat(Advisor.advise(cfg, cfg.getInstances().get(0), s))
                .anySatisfy(x -> assertThat(x.level() + x.component()).isEqualTo("ERRORebx"));
    }

    @Test
    void healthyEnvironmentNeedsNoAdvice() {
        Snapshot s = new Snapshot();
        s.setHealth(new Snapshot.Health("UP", 200, 20, null));
        s.setWorkflow(new Snapshot.Workflow("OK", 10, null));
        assertThat(Advisor.advise(cfg, cfg.getInstances().get(0), s)).noneMatch(x -> "ERROR".equals(x.level()));
    }
}
