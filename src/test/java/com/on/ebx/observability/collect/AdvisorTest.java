package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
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
        s.setChecks(new ArrayList<>(List.of(new Snapshot.TableCheck("ds/d/root/T", "ds", "d", "/root/T", null, null, false, null, null,
                "ERROR", "HTTP 401 (Unauthorized)"))));
        assertThat(Advisor.advise(cfg, cfg.getInstances().get(0), s)).anySatisfy(x -> {
            assertThat(x.component()).isEqualTo("signin");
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
    void startingEbxIsOnlyInformation() {
        Snapshot s = new Snapshot();
        s.setHealth(new Snapshot.Health(Probes.STARTING, 0, 0, "EBX is starting: its JVM started 40 s ago"));
        assertThat(Advisor.advise(cfg, cfg.getInstances().get(0), s))
                .noneMatch(x -> "ERROR".equals(x.level()))
                .anySatisfy(x -> assertThat(x.level() + x.component()).isEqualTo("INFOebx"));
    }

    @Test
    void aLicenseEndingSoonSaysWhatToDoWithoutRepeatingTheDays() {
        Snapshot s = new Snapshot();
        s.setHealth(new Snapshot.Health("UP", 200, 20, null));
        s.setEbx(new Snapshot.Ebx(new Snapshot.License("WARNING", "Trial - Evaluation only", "2026-12-20", 15L, null), null));
        assertThat(Advisor.advise(cfg, cfg.getInstances().get(0), s)).anySatisfy(x -> {
            assertThat(x.level() + x.component()).isEqualTo("WARNINGlicense");
            assertThat(x.reason()).isEqualTo("Renew the EBX license");
            assertThat(x.fix()).contains("ebx.license.file");
        });
        s.setEbx(new Snapshot.Ebx(new Snapshot.License("EXPIRED", "Trial - Evaluation only", "2026-12-01", -4L, null), null));
        assertThat(Advisor.advise(cfg, cfg.getInstances().get(0), s))
                .anySatisfy(x -> assertThat(x.level() + x.reason()).isEqualTo("ERRORThe EBX license has expired."));
    }

    @Test
    void healthyEnvironmentNeedsNoAdvice() {
        Snapshot s = new Snapshot();
        s.setHealth(new Snapshot.Health("UP", 200, 20, null));
        assertThat(Advisor.advise(cfg, cfg.getInstances().get(0), s)).noneMatch(x -> "ERROR".equals(x.level()));
    }
}
