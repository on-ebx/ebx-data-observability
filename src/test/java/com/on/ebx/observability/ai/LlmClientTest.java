package com.on.ebx.observability.ai;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The OpenAI-style calls used by the free presets (Google Gemini, Groq) and by company gateways. */
class LlmClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final LlmClient client = new LlmClient(new SecretResolver(mapper), mapper);
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> auth = new AtomicReference<>();
    private final AtomicReference<String> sent = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String answer;
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            path.set(ex.getRequestURI().getPath());
            auth.set(ex.getRequestHeaders().getFirst("Authorization"));
            sent.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = answer.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private ObsConfig.Llm llm(String endpointPath, String effort) {
        ObsConfig.Llm l = new ObsConfig.Llm();
        l.setProvider("openai-compatible");
        l.setModel("some-model");
        l.setApiKey("plain-test-key");
        l.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + endpointPath);
        l.setReasoningEffort(effort);
        return l;
    }

    @Test
    void sendsTheReasoningEffortOnlyWhenOneIsSet() throws Exception {
        answer = "{\"choices\":[{\"message\":{\"content\":\"OK\"},\"finish_reason\":\"stop\"}],\"usage\":{\"total_tokens\":12}}";

        LlmClient.Reply r = client.chat(llm("/v1beta/openai/", "LOW"), "system", "user");
        assertThat(r.text()).isEqualTo("OK");
        assertThat(r.tokens()).isEqualTo(12);
        assertThat(path.get()).isEqualTo("/v1beta/openai/chat/completions");
        assertThat(auth.get()).isEqualTo("Bearer plain-test-key");
        JsonNode body = mapper.readTree(sent.get());
        assertThat(body.path("model").asString()).isEqualTo("some-model");
        assertThat(body.path("reasoning_effort").asString()).isEqualTo("low");

        client.chat(llm("/openai/v1", " "), "system", "user");
        assertThat(path.get()).isEqualTo("/openai/v1/chat/completions");
        assertThat(mapper.readTree(sent.get()).has("reasoning_effort")).isFalse();
    }

    @Test
    void aReplyCutShortByThinkingSaysWhatToChange() {
        answer = "{\"choices\":[{\"message\":{\"content\":\"\"},\"finish_reason\":\"length\"}],\"usage\":{\"total_tokens\":600}}";
        assertThatThrownBy(() -> client.chat(llm("/v1", null), "system", "user"))
                .hasMessageContaining("reasoning effort to low").hasMessageContaining("max-tokens");
    }

    @Test
    void errorAnswersCarryTheirMeaningAndTheProvidersMessage() {
        status = 429;
        answer = "[{\"error\":{\"code\":429,\"message\":\"Quota exceeded for metric generate_content_free_tier_requests\"}}]";
        assertThatThrownBy(() -> client.chat(llm("/v1", null), "system", "user"))
                .hasMessageStartingWith("AI provider returned HTTP 429: rate limit or quota reached")
                .hasMessageContaining("generate_content_free_tier_requests");
    }

    @Test
    void anErrorPageThatIsNotJsonGivesTheStatusAlone() {
        assertThat(client.httpProblem(401, "<html>denied</html>"))
                .isEqualTo("AI provider returned HTTP 401: the API key or gateway headers were refused.");
        assertThat(client.httpProblem(404, "{\"error\":\"model 'x' not found\"}"))
                .isEqualTo("AI provider returned HTTP 404: not found (check the endpoint and the model name). model 'x' not found");
        assertThat(client.httpProblem(503, "")).startsWith("AI provider returned HTTP 503: the service is overloaded");
        assertThat(client.httpProblem(500, "")).startsWith("AI provider returned HTTP 500: the provider had a problem");
    }

    /** A connection that fails says why in words, never just an exception's class name. */
    @Test
    void anUnreachableServiceIsExplainedInWords() {
        URI uri = URI.create("http://127.0.0.1:9/v1/models");
        assertThat(LlmClient.unreachable(uri, new ConnectException()))
                .isEqualTo("Cannot reach the AI service at 127.0.0.1: nothing answers on port 9. Check the address, that the service runs there, "
                        + "and that no firewall or proxy blocks it.")
                .doesNotContain("Exception");
        assertThat(LlmClient.unreachable(uri, new IOException(new UnknownHostException("ai.example")))).contains("not known on the network");
        assertThat(LlmClient.unreachable(uri, new IOException("java.io.EOFException"))).contains("the connection failed").doesNotContain("Exception");
        assertThat(LlmClient.unreachable(uri, new IOException("Connection reset by peer"))).endsWith(": Connection reset by peer.");
    }

    @Test
    void oneClientPerOutboundProxyNotOnePerRequest() {
        ObsConfig.Llm l = llm("/v1/", null);
        assertThat(client.client(l)).isSameAs(client.client(l));
        l.setProxy("127.0.0.1:3128");
        HttpClient viaProxy = client.client(l);
        assertThat(client.client(l)).isSameAs(viaProxy);
        assertThat(viaProxy.proxy()).isPresent();
        l.setProxy("http://127.0.0.1:8080");
        assertThat(client.client(l)).isNotSameAs(viaProxy);
    }
}
