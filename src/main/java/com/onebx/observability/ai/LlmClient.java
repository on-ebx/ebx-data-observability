package com.onebx.observability.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.onebx.observability.config.ObsConfig;
import com.onebx.observability.config.SecretResolver;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Minimal chat client for the supported AI providers. Only the alert and
 * event facts prepared by {@link SummaryService} are sent; never data records.
 */
@Component
public class LlmClient {

    public record Reply(String text, long tokens) { }

    private final SecretResolver secrets;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public LlmClient(SecretResolver secrets, ObjectMapper mapper) {
        this.secrets = secrets;
        this.mapper = mapper;
    }

    public boolean configured(ObsConfig.Llm llm) {
        String p = provider(llm);
        if (p.equals("none") || llm.getModel() == null || llm.getModel().isBlank()) {
            return false;
        }
        return p.equals("ollama") || secrets.canResolve(llm.getApiKey());
    }

    public Reply chat(ObsConfig.Llm llm, String system, String user) throws Exception {
        String p = provider(llm);
        String key = secrets.resolve(llm.getApiKey());
        int max = Math.max(100, llm.getMaxTokens());
        HttpRequest.Builder b = null;
        Map<String, Object> body = null;
        switch (p) {
            case "anthropic" -> {
                String base = llm.getEndpoint() != null && !llm.getEndpoint().isBlank() ? strip(llm.getEndpoint()) : "https://api.anthropic.com";
                body = Map.of("model", llm.getModel(), "max_tokens", max, "system", system,
                        "messages", List.of(Map.of("role", "user", "content", user)));
                b = HttpRequest.newBuilder(URI.create(base + "/v1/messages"))
                        .header("x-api-key", key)
                        .header("anthropic-version", "2023-06-01");
            }
            case "openai" -> {
                String base = llm.getEndpoint() != null && !llm.getEndpoint().isBlank() ? strip(llm.getEndpoint()) : "https://api.openai.com";
                body = Map.of("model", llm.getModel(), "max_tokens", max,
                        "messages", List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", user)));
                b = HttpRequest.newBuilder(URI.create(base + "/v1/chat/completions"))
                        .header("Authorization", "Bearer " + key);
            }
            case "azure-openai" -> {
                body = Map.of("max_tokens", max,
                        "messages", List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", user)));
                b = HttpRequest.newBuilder(URI.create(strip(llm.getEndpoint()) + "/openai/deployments/" + llm.getModel()
                                + "/chat/completions?api-version=2024-10-21"))
                        .header("api-key", key);
            }
            case "ollama" -> {
                String base = llm.getEndpoint() != null && !llm.getEndpoint().isBlank() ? strip(llm.getEndpoint()) : "http://localhost:11434";
                body = Map.of("model", llm.getModel(), "stream", false,
                        "messages", List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", user)));
                b = HttpRequest.newBuilder(URI.create(base + "/api/chat"));
            }
            default -> throw new IllegalStateException("AI provider is not configured");
        }
        HttpRequest req = b.timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> rsp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (rsp.statusCode() / 100 != 2) {
            throw new IllegalStateException("AI provider returned HTTP " + rsp.statusCode());
        }
        JsonNode n = mapper.readTree(rsp.body());
        return switch (p) {
            case "anthropic" -> new Reply(n.path("content").path(0).path("text").asText(""),
                    n.path("usage").path("input_tokens").asLong() + n.path("usage").path("output_tokens").asLong());
            case "ollama" -> new Reply(n.path("message").path("content").asText(""),
                    n.path("prompt_eval_count").asLong() + n.path("eval_count").asLong());
            default -> new Reply(n.path("choices").path(0).path("message").path("content").asText(""),
                    n.path("usage").path("total_tokens").asLong());
        };
    }

    private static String provider(ObsConfig.Llm llm) {
        return llm.getProvider() == null ? "none" : llm.getProvider().toLowerCase(Locale.ROOT);
    }

    private static String strip(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
