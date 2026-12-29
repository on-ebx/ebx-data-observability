package com.on.ebx.observability.ai;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.HttpCalls;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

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
    private record Proxied(String proxy, HttpClient client) { }
    /** The client of the outbound proxy last used: one, not a new client (and its thread) per request. */
    private final AtomicReference<Proxied> proxied = new AtomicReference<>();

    public LlmClient(SecretResolver secrets, ObjectMapper mapper) {
        this.secrets = secrets;
        this.mapper = mapper;
    }

    public boolean configured(ObsConfig.Llm llm) {
        String p = provider(llm);
        if (p.equals("none") || llm.getModel() == null || llm.getModel().isBlank()) {
            return false;
        }
        return p.equals("ollama") || secrets.canResolve(llm.getApiKey())
                || (p.equals("openai-compatible") && !llm.getHeaders().isEmpty());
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
                body = chatBody(llm, max, system, user, true);
                b = HttpRequest.newBuilder(URI.create(base + "/v1/chat/completions"))
                        .header("Authorization", "Bearer " + key);
            }
            case "azure-openai" -> {
                body = chatBody(llm, max, system, user, false);
                b = HttpRequest.newBuilder(URI.create(strip(llm.getEndpoint()) + "/openai/deployments/" + llm.getModel()
                                + "/chat/completions?api-version=" + (llm.getApiVersion() == null ? "2024-10-21" : llm.getApiVersion())))
                        .header("api-key", key);
            }
            case "openai-compatible" -> {
                // enterprise AI gateways (LiteLLM, Kong, Apigee, Portkey, a company proxy...) and the services that speak the
                // OpenAI chat API (Google Gemini, Groq...)
                body = chatBody(llm, max, system, user, true);
                String base = strip(llm.getEndpoint());
                b = HttpRequest.newBuilder(URI.create(base.endsWith("/chat/completions") ? base : base + "/chat/completions"));
                if (key != null && !key.isBlank()) {
                    b.header("Authorization", "Bearer " + key);
                }
            }
            case "ollama" -> {
                String base = llm.getEndpoint() != null && !llm.getEndpoint().isBlank() ? strip(llm.getEndpoint()) : "http://localhost:11434";
                body = Map.of("model", llm.getModel(), "stream", false,
                        "messages", List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", user)));
                b = HttpRequest.newBuilder(URI.create(base + "/api/chat"));
            }
            default -> throw new IllegalStateException("AI provider is not configured");
        }
        for (Map.Entry<String, String> h : llm.getHeaders().entrySet()) {
            String v = secrets.resolve(h.getValue());
            if (v != null) {
                b.header(h.getKey(), v);
            }
        }
        HttpRequest req = b.timeout(llm.getTimeout() == null ? Duration.ofSeconds(60) : llm.getTimeout())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> rsp;
        try {
            rsp = HttpCalls.send(client(llm), req, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new IllegalStateException("The AI service at " + req.uri().getHost() + " did not answer within "
                    + req.timeout().map(Duration::toSeconds).orElse(60L) + " s.");
        } catch (IOException e) {
            throw new IllegalStateException(unreachable(req.uri(), e));
        }
        if (rsp.statusCode() / 100 != 2) {
            throw new IllegalStateException(httpProblem(rsp.statusCode(), rsp.body()));
        }
        JsonNode n = mapper.readTree(rsp.body());
        Reply r = switch (p) {
            case "anthropic" -> new Reply(n.path("content").path(0).path("text").asString(""),
                    n.path("usage").path("input_tokens").asLong() + n.path("usage").path("output_tokens").asLong());
            case "ollama" -> new Reply(n.path("message").path("content").asString(""),
                    n.path("prompt_eval_count").asLong() + n.path("eval_count").asLong());
            default -> new Reply(n.path("choices").path(0).path("message").path("content").asString(""),
                    n.path("usage").path("total_tokens").asLong());
        };
        if (r.text().isBlank()) {
            String stop = n.path("choices").path(0).path("finish_reason").asString(n.path("stop_reason").asString(""));
            throw new IllegalStateException(stop.equals("length") || stop.equals("max_tokens")
                    ? "The model used all of its " + max + " tokens before answering (thinking models do this): set the reasoning effort to low,"
                            + " or raise obs.ai.llm.max-tokens."
                    : "The AI provider answered with no text.");
        }
        return r;
    }

    /** The OpenAI chat body; reasoning_effort only when one is set, as models without thinking refuse it. */
    private static Map<String, Object> chatBody(ObsConfig.Llm llm, int max, String system, String user, boolean model) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (model) {
            body.put("model", llm.getModel());
        }
        body.put("max_tokens", max);
        String effort = llm.getReasoningEffort();
        if (effort != null && !effort.isBlank()) {
            body.put("reasoning_effort", effort.trim().toLowerCase(Locale.ROOT));
        }
        body.put("messages", List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", user)));
        return body;
    }

    /**
     * What an error answer means, with the provider's own message (they name the bad model or the exhausted quota); a
     * provider never echoes the key back, and the message is cut short.
     */
    String httpProblem(int status, String body) {
        String what = switch (status) {
            case 400 -> "the request was refused (check the model name and the settings)";
            case 401, 403 -> "the API key or gateway headers were refused";
            case 404 -> "not found (check the endpoint and the model name)";
            case 429 -> "rate limit or quota reached (free tiers allow only a few requests a minute or a day)";
            case 503, 529 -> "the service is overloaded or down for a moment; try again in a few minutes";
            default -> status >= 500 ? "the provider had a problem; try again later" : "unexpected answer";
        };
        String detail = "";
        try {
            JsonNode n = mapper.readTree(body == null || body.isBlank() ? "{}" : body);
            JsonNode e = n.isArray() ? n.path(0).path("error") : n.path("error");
            detail = e.isString() ? e.asString() : e.path("message").asString("");
        } catch (RuntimeException notJson) {
            // a proxy or gateway page: the status says enough
        }
        detail = detail.replaceAll("\\s+", " ").trim();
        if (detail.length() > 300) {
            detail = detail.substring(0, 300) + "...";
        }
        return "AI provider returned HTTP " + status + ": " + what + (detail.isEmpty() ? "." : ". " + detail);
    }

    /**
     * Why the AI service could not be reached, in words a person can act on (a refused connection or an unknown host
     * often carries no message of its own, only its class name, which says nothing to the reader).
     */
    static String unreachable(URI uri, IOException e) {
        String why = null;
        for (Throwable t = e; t != null && why == null; t = t.getCause()) {
            if (t instanceof ConnectException) {
                why = "nothing answers on port " + (uri.getPort() > 0 ? uri.getPort() : "https".equals(uri.getScheme()) ? 443 : 80)
                        + ". Check the address, that the service runs there, and that no firewall or proxy blocks it";
            } else if (t instanceof UnknownHostException) {
                why = "this name is not known on the network. Check the address, or set the outbound proxy";
            } else if (t instanceof SSLException) {
                why = "the secure connection failed. Check the address (https or http), or the outbound proxy";
            }
        }
        if (why == null) {
            String m = e.getMessage();
            why = m == null || m.isBlank() || m.matches("[\\w.$]*Exception") ? "the connection failed. Check the address and the outbound proxy" : m;
        }
        return "Cannot reach the AI service at " + uri.getHost() + ": " + why + ".";
    }

    /** Uses the configured outbound proxy (host:port) when one is set (also for the model list, {@link ModelCatalog}). */
    HttpClient client(ObsConfig.Llm llm) {
        String proxy = llm.getProxy();
        if (proxy == null || proxy.isBlank() || !proxy.contains(":")) {
            return http;
        }
        Proxied last = proxied.get();
        if (last != null && last.proxy().equals(proxy)) {
            return last.client();
        }
        String hostPort = proxy.replaceFirst("^https?://", "");
        int colon = hostPort.lastIndexOf(':');
        HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .proxy(ProxySelector.of(new InetSocketAddress(hostPort.substring(0, colon),
                        Integer.parseInt(hostPort.substring(colon + 1).replaceAll("/.*", "")))))
                .build();
        proxied.set(new Proxied(proxy, c));
        return c;
    }

    private static String provider(ObsConfig.Llm llm) {
        return llm.getProvider() == null ? "none" : llm.getProvider().toLowerCase(Locale.ROOT);
    }

    private static String strip(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
