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

    /** Test on the Known issues screen: a rule not added yet is tried, and saved rules that match are listed. */
    @Test
    void aRuleIsTriedBeforeItIsAddedAndOverlapsAreListed() throws Exception {
        IgnoreRuleService s = service("");
        String line = "WARN Perspective action is badly configured for x";
        ObsConfig.IgnoreRule draft = new ObsConfig.IgnoreRule();
        draft.getMatch().setText("badly configured");
        IgnoreRuleService.TryResult t = s.tryMessage(draft, null, null, null, line);
        assertThat(t.draftMatches()).isTrue();
        assertThat(t.draftProblem()).isNull();
        // the saved rule for kernel.log matches the same message: listed, active
        assertThat(t.existing()).singleElement().satisfies(h -> {
            assertThat(h.text()).isEqualTo("Perspective action is badly configured");
            assertThat(h.state()).isEqualTo("active");
            assertThat(h.source()).isEqualTo("kernel.log");
        });
        // another source than the saved rule's: no overlap
        assertThat(s.tryMessage(draft, null, null, "persistence.log", line).existing()).isEmpty();

        draft.getMatch().setText("Session \\S+ expired");
        draft.getMatch().setType("regex");
        t = s.tryMessage(draft, "prod", "prod", null, "Session ab12 expired");
        assertThat(t.draftMatches()).isTrue();
        assertThat(t.existing()).isEmpty();

        draft.getMatch().setText("Session (unclosed");
        t = s.tryMessage(draft, null, null, null, "Session ab12 expired");
        assertThat(t.draftMatches()).isNull();
        assertThat(t.draftProblem()).startsWith("Invalid regular expression");

        // no rule text yet: only the saved rules are tried; an expired one is shown as expired
        t = s.tryMessage(null, null, null, null, "some old noise that expired yesterday");
        assertThat(t.draftMatches()).isNull();
        assertThat(t.existing()).singleElement().satisfies(h -> assertThat(h.state()).isEqualTo("expired"));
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
