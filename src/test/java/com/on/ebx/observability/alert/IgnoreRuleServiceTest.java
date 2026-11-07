package com.on.ebx.observability.alert;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IgnoreRuleServiceTest {

    @TempDir
    Path dir;

    private IgnoreRuleService service(String extra) throws Exception {
        Path f = dir.resolve("ebx-data-observability.properties");
        Files.writeString(f, String.join("\n",
                "# test file",
                "obs.instances[0].id=prod",
                "obs.instances[0].environment=prod",
                "obs.instances[0].base-url=https://ebx-prod:8443",
                "obs.ignore[0].match.text=Perspective action is badly configured",
                "obs.ignore[0].source=kernel.log",
                "obs.ignore[0].owner=ops",
                "obs.ignore[0].reason=retired models",
                "obs.ignore[0].expires=" + LocalDate.now().plusDays(30),
                "obs.ignore[1].match.text=old noise that expired",
                "obs.ignore[1].expires=2020-01-01",
                extra, ""));
        MockEnvironment env = new MockEnvironment().withProperty("obs.config", f.toString());
        return new IgnoreRuleService(new ConfigService(env));
    }

    @Test
    void matchesActiveRulesOnly() throws Exception {
        IgnoreRuleService s = service("");
        assertThat(s.match("prod", "prod", "kernel.log", "log.kernel", "WARN Perspective action is badly configured for x")).isNotNull();
        assertThat(s.match("prod", "prod", "persistence.log", "log.persistence", "Perspective action is badly configured")).isNull();
        assertThat(s.match("prod", "prod", "kernel.log", "log.kernel", "old noise that expired")).isNull();
    }

    @Test
    void addSearchRemoveRoundTrip() throws Exception {
        IgnoreRuleService s = service("");
        ObsConfig.IgnoreRule r = new ObsConfig.IgnoreRule();
        r.getMatch().setText("Benchmark properties file is not found");
        r.setOwner("ops");
        r.setReason("add-on not licensed here");
        r.setExpires(LocalDate.now().plusDays(60).toString());
        String id = s.add(r);
        assertThat(s.list("benchmark")).extracting(IgnoreRuleService.RuleView::id).containsExactly(id);
        assertThat(s.match("prod", "prod", "ebx-addon-dint.log", null, "Benchmark properties file is not found or invalid.")).isNotNull();
        assertThat(s.remove(id)).isTrue();
        assertThat(s.list("benchmark")).isEmpty();
        assertThat(Files.readString(dir.resolve("ebx-data-observability.properties"))).contains("# test file");
    }

    @Test
    void guardrails() throws Exception {
        IgnoreRuleService s = service("");
        ObsConfig.IgnoreRule r = new ObsConfig.IgnoreRule();
        r.getMatch().setText(".*");
        r.getMatch().setType("regex");
        r.setSource("alert:ebx-down");
        r.setExpires(LocalDate.now().plusYears(2).toString());
        assertThat(s.check(r)).hasSizeGreaterThanOrEqualTo(4);
        assertThatThrownBy(() -> s.add(r)).isInstanceOf(IllegalArgumentException.class);
    }
}
