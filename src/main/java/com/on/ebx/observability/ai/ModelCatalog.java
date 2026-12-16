package com.on.ebx.observability.ai;

import com.on.ebx.observability.config.HttpCalls;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The models an AI provider offers, read from the provider itself (Configuration > AI > Load models), so the list is
 * always the current one: no model name is built into this service. One GET, with a time limit, through the outbound
 * proxy; only chat models are kept, newest first, each marked free (price 0, a free tier, or a model on your own
 * server) and recommended (fast and light: enough for short summaries).
 */
@Component
public class ModelCatalog {

    /** Most models listed: a gateway can serve hundreds. */
    static final int MAX_MODELS = 400;
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    /** Models that do not chat: embeddings, speech, images, moderation. */
    private static final Pattern NOT_CHAT = Pattern.compile("embed|whisper|tts|dall-e|moderation|image|imagen|audio|speech|voice|orpheus|playai|"
            + "transcribe|realtime|native-audio|live|rerank|guard|vision-preview|veo|sora|lyria|music|aqa|computer-use");
    /** A summary sends the alert facts and gets a few paragraphs back: a model that reads less than this is too small. */
    static final long MIN_CONTEXT = 8_000;
    /** Fast, light models: enough for a summary of a few alerts, and cheap or free. */
    private static final Pattern LIGHT = Pattern.compile("flash|haiku|(?<![a-z])mini|nano|small|instant|8b|20b|versatile|turbo|gpt-oss");
    /** Models still being tried out by their provider: they change or go away without notice. */
    private static final Pattern UNSTABLE = Pattern.compile("preview|experimental|-exp\\b|beta|alpha|-test\\b");
    /** How many of the best models are marked Recommended. */
    static final int RECOMMENDED = 3;

    /**
     * One model.
     *
     * @param id            the name to put in Model
     * @param created       when the provider published it (epoch seconds), or null
     * @param contextTokens how much text it reads at once, or null
     * @param free          no price (an OpenRouter :free model, a price of 0), a free tier (Gemini, Groq) or your own server
     * @param recommended   fast and light, enough for short summaries
     */
    public record Model(String id, Long created, Long contextTokens, boolean free, boolean recommended) { }

    /** A provider's list stays this long: opening the wizard again, or the form and then the wizard, asks it once. */
    static final Duration KEEP = Duration.ofMinutes(10);
    private static final int MAX_KEPT = 50;

    private record Kept(long at, List<Model> models) { }

    private final LlmClient llm;
    private final SecretResolver secrets;
    private final ObjectMapper mapper;
    /** provider|endpoint|digest of the key and headers -> its list (the key itself is never kept) */
    private final Map<String, Kept> kept = new ConcurrentHashMap<>();

    public ModelCatalog(LlmClient llm, SecretResolver secrets, ObjectMapper mapper) {
        this.llm = llm;
        this.secrets = secrets;
        this.mapper = mapper;
    }

    /** The chat models of this provider, newest first; the error says what to fix. */
    public List<Model> list(ObsConfig.Llm cfg) throws Exception {
        String p = cfg.getProvider() == null ? "none" : cfg.getProvider().trim().toLowerCase(Locale.ROOT);
        if (p.equals("none")) {
            throw new IllegalArgumentException("Choose a provider first.");
        }
        if (p.equals("azure-openai")) {
            throw new IllegalArgumentException("Azure OpenAI does not list its deployments here: type the deployment name from the Azure portal.");
        }
        HttpRequest req = request(p, cfg);
        String cacheKey = p + '|' + req.uri() + '|' + digest(req.headers().map().toString());
        Kept k = kept.get(cacheKey);
        if (k != null && System.currentTimeMillis() - k.at() < KEEP.toMillis()) {
            return k.models();
        }
        HttpResponse<String> rsp;
        try {
            rsp = HttpCalls.send(llm.client(cfg), req, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new IllegalStateException("The AI service at " + req.uri().getHost() + " did not answer within " + TIMEOUT.toSeconds() + " s.");
        } catch (IOException e) {
            throw new IllegalStateException(LlmClient.unreachable(req.uri(), e));
        }
        if (rsp.statusCode() / 100 != 2) {
            throw new IllegalStateException(llm.httpProblem(rsp.statusCode(), rsp.body()).replace("the request was refused", "the model list was refused"));
        }
        List<Model> models = parse(p, req.uri().getHost(), mapper.readTree(rsp.body()));
        if (kept.size() >= MAX_KEPT) {
            kept.clear();
        }
        kept.put(cacheKey, new Kept(System.currentTimeMillis(), models));
        return models;
    }

    /** A one-way digest, so the cache key carries no API key. */
    private static String digest(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private HttpRequest request(String p, ObsConfig.Llm cfg) {
        String key = secrets.resolveLenient(cfg.getApiKey());
        String ep = cfg.getEndpoint() == null || cfg.getEndpoint().isBlank() ? null : cfg.getEndpoint().trim().replaceAll("/+$", "");
        HttpRequest.Builder b = switch (p) {
            case "anthropic" -> HttpRequest.newBuilder(URI.create((ep == null ? "https://api.anthropic.com" : ep) + "/v1/models?limit=1000"))
                    .header("x-api-key", key == null ? "" : key).header("anthropic-version", "2023-06-01");
            case "ollama" -> HttpRequest.newBuilder(URI.create((ep == null ? "http://localhost:11434" : ep) + "/api/tags"));
            case "openai" -> bearer(HttpRequest.newBuilder(URI.create((ep == null ? "https://api.openai.com" : ep) + "/v1/models")), key);
            case "openai-compatible" -> {
                if (ep == null) {
                    throw new IllegalArgumentException("Type the endpoint first (the address of the gateway or service).");
                }
                yield bearer(HttpRequest.newBuilder(URI.create(ep.replaceAll("/chat/completions$", "") + "/models")), key);
            }
            default -> throw new IllegalArgumentException("Unknown provider '" + cfg.getProvider() + "'.");
        };
        for (Map.Entry<String, String> h : cfg.getHeaders().entrySet()) {
            String v = secrets.resolveLenient(h.getValue());
            if (v != null) {
                b.header(h.getKey(), v);
            }
        }
        return b.timeout(TIMEOUT).GET().build();
    }

    private static HttpRequest.Builder bearer(HttpRequest.Builder b, String key) {
        return key == null || key.isBlank() ? b : b.header("Authorization", "Bearer " + key);
    }

    /** The models of a provider's answer (OpenAI form, Anthropic, Ollama and OpenRouter, with its prices). */
    static List<Model> parse(String provider, String host, JsonNode n) {
        boolean freeTier = host != null && (host.endsWith("generativelanguage.googleapis.com") || host.endsWith("api.groq.com"));
        boolean local = provider.equals("ollama");
        List<Model> found = new ArrayList<>();
        for (JsonNode m : local ? n.path("models") : n.path("data")) {
            String id = (local ? m.path("name") : m.path("id")).asString("").replaceFirst("^models/", "");
            Long ctx = context(m);
            if (id.isBlank() || !chat(id, m) || (ctx != null && ctx < MIN_CONTEXT)) {
                continue;
            }
            JsonNode price = m.path("pricing");
            boolean priced0 = price.isObject() && isZero(price.path("prompt")) && isZero(price.path("completion"));
            found.add(new Model(id, created(m), ctx, local || freeTier || priced0 || id.endsWith(":free"), false));
        }
        return ranked(found);
    }

    /**
     * Newest first, with the {@link #RECOMMENDED} best ones marked and put on top (the first is the one picked when none
     * is chosen yet): light and fast, reading enough, stable rather than a preview, newer rather than older.
     */
    static List<Model> ranked(List<Model> found) {
        List<Model> byDate = new ArrayList<>(found);
        byDate.sort(Comparator.comparing((Model x) -> x.created() == null ? 0L : x.created()).reversed().thenComparing(Model::id));
        List<Model> best = new ArrayList<>(byDate);
        best.sort(Comparator.comparingInt(ModelCatalog::score).reversed());   // stable: the newer first among equals
        List<Model> out = new ArrayList<>();
        for (Model m : best.subList(0, Math.min(RECOMMENDED, best.size()))) {
            if (score(m) > 0) {
                out.add(new Model(m.id(), m.created(), m.contextTokens(), m.free(), true));
            }
        }
        for (Model m : byDate) {
            if (out.stream().noneMatch(r -> r.id().equals(m.id()))) {
                out.add(m);
            }
        }
        return out.size() > MAX_MODELS ? List.copyOf(out.subList(0, MAX_MODELS)) : List.copyOf(out);
    }

    /** How well a model fits short summaries: light and fast (+3), reads 32 000 tokens or more (+2), a preview (-4). */
    static int score(Model m) {
        String id = m.id().toLowerCase(Locale.ROOT);
        return (LIGHT.matcher(id).find() ? 3 : 0) + (m.contextTokens() != null && m.contextTokens() >= 32_000 ? 2 : 0)
                - (UNSTABLE.matcher(id).find() ? 4 : 0);
    }

    /** A model that writes text: its name, and what the provider says of it (Groq: active; OpenRouter: what it outputs). */
    private static boolean chat(String id, JsonNode m) {
        if (NOT_CHAT.matcher(id.toLowerCase(Locale.ROOT)).find() || (m.has("active") && !m.path("active").asBoolean(true))) {
            return false;
        }
        JsonNode out = m.path("architecture").path("output_modalities");
        if (out.isArray() && out.size() > 0) {
            for (JsonNode o : out) {
                if ("text".equals(o.asString(""))) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    /** How much a model reads at once, from whichever field its provider uses; null when it does not say. */
    private static Long context(JsonNode m) {
        for (String f : new String[] {"context_length", "context_window", "max_input_tokens", "inputTokenLimit"}) {
            if (m.path(f).isNumber()) {
                return m.path(f).asLong();
            }
        }
        return null;
    }

    /** When it was published: epoch seconds (created), or an ISO date (Anthropic created_at, Ollama modified_at). */
    private static Long created(JsonNode m) {
        if (m.path("created").isNumber()) {
            return m.path("created").asLong();
        }
        String iso = m.path("created_at").asString(m.path("modified_at").asString(""));
        try {
            return iso.isBlank() ? null : OffsetDateTime.parse(iso).toEpochSecond();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static boolean isZero(JsonNode v) {
        try {
            return !v.isMissingNode() && Double.parseDouble(v.asString(v.toString()).replace("\"", "")) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
