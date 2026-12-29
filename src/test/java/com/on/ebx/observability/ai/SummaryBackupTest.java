package com.on.ebx.observability.ai;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.harness.TestEnv;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** When the main AI model fails, the backup model answers, and the summary and the status say so. */
class SummaryBackupTest {

    @TempDir
    Path dir;

    private static final String MAIN_DOWN = "obs.ai.llm.provider=openai-compatible\nobs.ai.llm.model=m\n"
            + "obs.ai.llm.api-key=plain-test-key\nobs.ai.llm.endpoint=http://127.0.0.1:9/v1\nobs.ai.llm.timeout=5s\n";

    /** The explanation of an alert, and the status line afterwards. */
    private record Result(Map<String, Object> answer, Map<String, Object> usage) { }

    private Result explain(String properties) throws Exception {
        try (TestEnv env = new TestEnv(dir, TestEnv.instance("prod", "prod", "http://127.0.0.1:9", dir) + properties)) {
            env.protect();   // the API keys are encrypted, as at the start of the service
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
            SummaryService s = new SummaryService(env.config, mock(CollectorService.class), env.alerts, env.store,
                    new LlmClient(env.secrets, new ObjectMapper()));
            return new Result(s.explain("A1"), s.usage());
        }
    }

    @Test
    void theBackupModelAnswersWhenTheMainOneFails() throws Exception {
        HttpServer ollama = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ollama.createContext("/api/chat", ex -> {
            byte[] b = "{\"message\": {\"content\": \"EBX prod is down.\"}, \"prompt_eval_count\": 10, \"eval_count\": 5}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        ollama.start();
        try {
            Result r = explain(MAIN_DOWN + "obs.ai.backup.provider=ollama\nobs.ai.backup.model=local-model\n"
                    + "obs.ai.backup.endpoint=http://127.0.0.1:" + ollama.getAddress().getPort() + "\n");
            assertThat(r.answer().get("summary")).isEqualTo("EBX prod is down.");
            assertThat(r.answer().get("answeredBy")).isEqualTo("backup");
            assertThat(r.answer().get("model")).isEqualTo("local-model");
            assertThat(r.usage().get("lastAnsweredBy")).isEqualTo("backup");
            assertThat(r.usage().get("backupModel")).isEqualTo("local-model");
            assertThat(r.usage().get("tokensUsedToday")).isEqualTo(15L);
        } finally {
            ollama.stop(0);
        }
    }

    @Test
    void withoutABackupOrWhenItFailsTooTheBuiltInSummaryIsShown() throws Exception {
        assertThat(explain(MAIN_DOWN).answer().get("fallbackReason")).isEqualTo("error");
        Map<String, Object> both = explain(MAIN_DOWN + "obs.ai.backup.provider=ollama\nobs.ai.backup.model=x\nobs.ai.backup.endpoint=http://127.0.0.1:9\n").answer();
        assertThat(both.get("fallbackReason")).isEqualTo("error");
        assertThat((String) both.get("aiError")).contains(" / backup: ");
    }
}
