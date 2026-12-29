package com.on.ebx.observability.ai;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** obs.ai.llm.allow-log-text=false keeps log lines out of what an alert explanation sends (free AI tiers may train on it). */
class SummaryLogTextTest {

    @TempDir
    Path dir;

    private Map<String, Object> explain(String properties) throws Exception {
        try (TestEnv env = new TestEnv(dir, TestEnv.instance("prod", "prod", "http://127.0.0.1:9", dir) + properties)) {
            env.protect();   // the API key is encrypted, as at the start of the service
            Alert a = new Alert();
            a.setId("A1");
            a.setInstance("prod");
            a.setEnvironment("prod");
            a.setRuleKey("health");
            a.setSeverity(Alert.Severity.CRITICAL);
            a.setStatus(Alert.Status.OPEN);
            a.setTitle("EBX is down");
            a.setFirstSeen(Instant.now());
            a.setLastSeen(Instant.now());
            a.setOccurrences(1);
            env.store.saveAlert(a);
            env.store.event("prod", "kernel", "log", "ERROR", "Connection refused by db-host-7", null, Instant.now());
            ObjectMapper m = new ObjectMapper();
            SummaryService s = new SummaryService(env.config, mock(CollectorService.class), env.alerts, env.store,
                    new LlmClient(env.secrets, m));
            return s.explain("A1");
        }
    }

    @Test
    void logLinesAreSentOnlyWhenAllowed() throws Exception {
        assertThat((String) explain("obs.ai.llm.allow-log-text=true\n").get("facts")).contains("EBX is down", "db-host-7");
        assertThat((String) explain("obs.ai.llm.allow-log-text=false\n").get("facts")).contains("EBX is down").doesNotContain("db-host-7");
    }

    @Test
    void theScreenIsToldWhyTheBuiltInSummaryIsShown() throws Exception {
        assertThat(explain("").get("fallbackReason")).isEqualTo("not-configured");
        assertThat(explain("obs.ai.summary.enabled=false\n").get("fallbackReason")).isEqualTo("off");
        // a provider that cannot be reached: the reason and the error come back, the built-in summary is still given
        Map<String, Object> r = explain("obs.ai.llm.provider=openai-compatible\nobs.ai.llm.model=m\nobs.ai.llm.api-key=plain-test-key\n"
                + "obs.ai.llm.endpoint=http://127.0.0.1:9/v1\nobs.ai.llm.timeout=5s\n");
        assertThat(r.get("fallbackReason")).isEqualTo("error");
        assertThat((String) r.get("aiError")).startsWith("Cannot reach the AI service at 127.0.0.1");
        assertThat((String) r.get("summary")).startsWith("Alert A1: EBX is down");
    }
}
