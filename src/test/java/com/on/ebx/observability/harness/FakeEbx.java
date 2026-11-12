package com.on.ebx.observability.harness;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Test harness: a fake EBX on a random local port that answers the REST calls
 * the module makes (health, data :count and rows, workflow).
 * Routes match the start of "path?query"; the longest matching prefix wins.
 */
public final class FakeEbx implements AutoCloseable {

    public static final String USER = "obs-reader";
    public static final String PASSWORD = "reader-secret";

    public record Response(int status, String body) { }

    private final HttpServer server;
    private final Map<String, Response> routes = new LinkedHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile boolean requireLogin = true;

    public FakeEbx() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        defaults();
        server.start();
    }

    /** A healthy EBX with one CustomerMaster table and an empty work item list. */
    public void defaults() {
        routes.clear();
        String now = LocalDateTime.now().minusMinutes(5).toString();
        route("/ebx-dataservices/rest/health/v1/check", 200, "OK");
        route("/ebx-dataservices/rest/data/v1/BCustomerMaster/Customer/root/Customer:count", 200, "{\"content\":1250}");
        route("/ebx-dataservices/rest/data/v1/BCustomerMaster/Customer/root/Customer?", 200,
                "{\"rows\":[{\"content\":{\"id\":{\"content\":1}},\"ebx-metadata\":{\"content\":{\"system\":{\"content\":"
                        + "{\"update_time\":{\"content\":\"" + now + "\"}}}}}}]}");
        route("/ebx-dataservices/rest/workflow/v1/workitems", 200, "{\"rows\":[]}");
    }

    public FakeEbx route(String prefix, int status, String body) {
        routes.put(prefix, new Response(status, body));
        return this;
    }

    public FakeEbx requireLogin(boolean required) {
        this.requireLogin = required;
        return this;
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public List<String> requests() {
        return new ArrayList<>(requests);
    }

    private void handle(HttpExchange ex) throws IOException {
        String target = ex.getRequestURI().getRawPath() + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
        requests.add(ex.getRequestMethod() + " " + target);
        Response r = null;
        int best = -1;
        for (Map.Entry<String, Response> e : routes.entrySet()) {
            if (target.startsWith(e.getKey()) && e.getKey().length() > best) {
                r = e.getValue();
                best = e.getKey().length();
            }
        }
        // the health service and the repository information requests (/ebx/?repositoryInformationRequest=...) need no login
        boolean health = target.startsWith("/ebx-dataservices/rest/health/") || target.startsWith("/ebx/?");
        if (r == null) {
            r = new Response(404, "{\"message\":\"not found\"}");
        } else if (!health && requireLogin && !authorized(ex)) {
            r = new Response(401, "{\"message\":\"unauthorized\"}");
        }
        byte[] b = r.body().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", r.body().startsWith("{") ? "application/json" : "text/plain");
        ex.sendResponseHeaders(r.status(), b.length == 0 ? -1 : b.length);
        if (b.length > 0) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        }
        ex.close();
    }

    private static boolean authorized(HttpExchange ex) {
        String h = ex.getRequestHeaders().getFirst("Authorization");
        if (h == null || !h.startsWith("Basic ")) {
            return false;
        }
        String decoded = new String(Base64.getDecoder().decode(h.substring(6)), StandardCharsets.UTF_8);
        return decoded.equals(USER + ":" + PASSWORD);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
