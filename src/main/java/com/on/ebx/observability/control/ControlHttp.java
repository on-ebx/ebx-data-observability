package com.on.ebx.observability.control;

import com.on.ebx.observability.config.HttpCalls;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.MissingNode;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

/**
 * The HTTP calls of the CI/CD and Kubernetes runners: JSON in and out, every call within the run's deadline (and at
 * most 30 s), errors turned into sentences people can act on. Tokens go in headers only, never in a log line.
 */
final class ControlHttp {

    /** How long between two looks at a running pipeline; tests shorten it. */
    static volatile long pollMs = 10_000;

    static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    /** An answer: its status, its JSON body (MissingNode when none) and its headers. */
    record Reply(int status, JsonNode body, HttpHeaders headers) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private ControlHttp() {
    }

    static Reply get(String url, Map<String, String> headers, Instant deadline) throws Exception {
        return send("GET", url, headers, null, null, deadline);
    }

    static Reply postJson(String url, Map<String, String> headers, Object body, Instant deadline) throws Exception {
        return send("POST", url, headers, body == null ? null : JSON.writeValueAsString(body), "application/json", deadline);
    }

    static Reply send(String method, String url, Map<String, String> headers, String body, String contentType, Instant deadline) throws Exception {
        Duration left = Duration.between(Instant.now(), deadline);
        if (left.isNegative() || left.isZero()) {
            throw new Runner.TimedOut("The time limit passed while waiting for " + host(url) + ".");
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(left.compareTo(Duration.ofSeconds(30)) < 0 ? left : Duration.ofSeconds(30))
                .header("Accept", "application/json");
        headers.forEach(b::header);
        if (contentType != null) {
            b.header("Content-Type", contentType);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<String> r = HttpCalls.send(CLIENT, b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return new Reply(r.statusCode(), parse(r.body()), r.headers());
    }

    /** Refuses an answer that is not 2xx, saying what to check. */
    static Reply expectOk(Reply r, String what) throws Runner.Failed {
        if (r.ok()) {
            return r;
        }
        String detail = text(r.body(), "message", "error", "errorMessage");
        String hint = r.status() == 401 || r.status() == 403 ? ": the token was refused; check it and what it is allowed to do"
                : r.status() == 404 ? ": not found; check the address, project and pipeline" : "";
        throw new Runner.Failed(what + " answered HTTP " + r.status() + hint + (detail.isEmpty() ? "." : " (" + detail + ")."));
    }

    /** Waits before the next look at a running pipeline, or stops at the deadline. */
    static void pause(Instant deadline, String what) throws Runner.TimedOut, InterruptedException {
        long left = Duration.between(Instant.now(), deadline).toMillis();
        if (left <= 0) {
            throw new Runner.TimedOut(what + " was still running at the time limit; it may still run: open it to follow it.");
        }
        Thread.sleep(Math.min(pollMs, left));
    }

    static String basic(String user, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString(((user == null ? "" : user) + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    static String enc(String part) {
        return URLEncoder.encode(part.trim(), StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String base(String url, String fallback) {
        String u = url == null || url.isBlank() ? fallback : url.trim();
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    /** The first of these fields that has text, or "". */
    static String text(JsonNode n, String... fields) {
        for (String f : fields) {
            JsonNode v = n.path(f);
            if (v.isString() && !v.asString().isBlank()) {
                String t = v.asString().trim();
                return t.length() > 300 ? t.substring(0, 300) + "..." : t;
            }
        }
        return "";
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank() || !(body.trim().startsWith("{") || body.trim().startsWith("["))) {
            return MissingNode.getInstance();
        }
        try {
            return JSON.readTree(body);
        } catch (RuntimeException e) {
            return MissingNode.getInstance();
        }
    }

    private static String host(String url) {
        try {
            return URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return "the server";
        }
    }
}
