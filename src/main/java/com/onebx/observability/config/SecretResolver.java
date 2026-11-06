package com.onebx.observability.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves secret references. Values in the properties file are never
 * plain secrets; they are one of:
 * <ul>
 *   <li>env:NAME - environment variable (or JVM system property)</li>
 *   <li>file:/path - first line of a file (Docker / Kubernetes secrets)</li>
 *   <li>vault:secret/path[#field] - HashiCorp Vault KV v2, using VAULT_ADDR and VAULT_TOKEN</li>
 * </ul>
 * A value without a prefix is returned as is (and flagged by the config validator).
 */
@Component
public class SecretResolver {

    private static final Logger LOG = LoggerFactory.getLogger(SecretResolver.class);
    private static final Duration VAULT_CACHE = Duration.ofMinutes(5);

    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final Map<String, Cached> vaultCache = new ConcurrentHashMap<>();

    private record Cached(String value, long at) { }

    public SecretResolver(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public static boolean isReference(String value) {
        return value != null && (value.startsWith("env:") || value.startsWith("file:") || value.startsWith("vault:"));
    }

    /** Returns the secret, or null when the reference cannot be resolved. */
    public String resolve(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            if (value.startsWith("env:")) {
                String name = value.substring(4).trim();
                String v = System.getenv(name);
                return v != null ? v : System.getProperty(name);
            }
            if (value.startsWith("file:")) {
                Path p = Path.of(value.substring(5).trim());
                if (!Files.isReadable(p)) {
                    return null;
                }
                String content = Files.readString(p, StandardCharsets.UTF_8);
                int nl = content.indexOf('\n');
                return (nl >= 0 ? content.substring(0, nl) : content).trim();
            }
            if (value.startsWith("vault:")) {
                return resolveVault(value.substring(6).trim());
            }
        } catch (Exception e) {
            LOG.warn("Could not resolve secret reference {}: {}", describe(value), e.getMessage());
            return null;
        }
        return value;
    }

    public boolean canResolve(String value) {
        return resolve(value) != null;
    }

    /** Safe text for logs and screens: shows the reference, never the secret. */
    public static String describe(String value) {
        if (value == null || value.isBlank()) {
            return "(not set)";
        }
        return isReference(value) ? value : "(plain value hidden)";
    }

    private String resolveVault(String ref) throws Exception {
        Cached c = vaultCache.get(ref);
        if (c != null && System.currentTimeMillis() - c.at() < VAULT_CACHE.toMillis()) {
            return c.value();
        }
        String addr = System.getenv("VAULT_ADDR");
        String token = System.getenv("VAULT_TOKEN");
        if (addr == null || token == null) {
            LOG.warn("vault: reference used but VAULT_ADDR / VAULT_TOKEN are not set");
            return null;
        }
        String path = ref;
        String field = null;
        int hash = ref.indexOf('#');
        if (hash > 0) {
            path = ref.substring(0, hash);
            field = ref.substring(hash + 1);
        }
        // KV v2: secret/ebx/prod-obs -> /v1/secret/data/ebx/prod-obs
        int slash = path.indexOf('/');
        String apiPath = slash > 0 ? path.substring(0, slash) + "/data" + path.substring(slash) : path;
        HttpRequest req = HttpRequest.newBuilder(URI.create(stripSlash(addr) + "/v1/" + apiPath))
                .timeout(Duration.ofSeconds(5))
                .header("X-Vault-Token", token)
                .GET().build();
        HttpResponse<String> rsp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (rsp.statusCode() != 200) {
            LOG.warn("Vault returned HTTP {} for {}", rsp.statusCode(), path);
            return null;
        }
        JsonNode data = mapper.readTree(rsp.body()).path("data").path("data");
        String value = null;
        if (field != null) {
            value = data.path(field).asText(null);
        } else if (data.has("value")) {
            value = data.path("value").asText(null);
        } else {
            Iterator<JsonNode> it = data.elements();
            if (it.hasNext()) {
                value = it.next().asText(null);
            }
        }
        vaultCache.put(ref, new Cached(value, System.currentTimeMillis()));
        return value;
    }

    private static String stripSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
