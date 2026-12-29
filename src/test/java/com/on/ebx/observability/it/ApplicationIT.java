package com.on.ebx.observability.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.on.ebx.observability.harness.FakeEbx;
import com.on.ebx.observability.harness.TestUsers;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The whole service started on a random port against the fake EBX:
 * security roles, the dashboard API, configuration changes, Prometheus and MCP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationIT {

    static final String ADMIN_PWD = "admin-secret";
    static final String VIEWER_PWD = "viewer-secret";
    static final String MCP_TOKEN = "mcp-test-token-0123456789-abcdefghij";
    static final String METRICS_TOKEN = "metrics-test-token-0123456789-abcdefgh";

    static FakeEbx ebx;
    static Path dir;

    @LocalServerPort
    int port;

    /** No cookies kept between requests: each one signs in (or not) on its own, as a script would. */
    RestTestClient rest;

    final ObjectMapper mapper = new ObjectMapper();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) throws Exception {
        ebx = new FakeEbx();
        dir = Files.createTempDirectory("obs-it");
        Files.writeString(dir.resolve("ebx.txt"), FakeEbx.PASSWORD);
        Files.writeString(dir.resolve("admin.txt"), ADMIN_PWD);
        Files.writeString(dir.resolve("mcp.txt"), MCP_TOKEN);
        Files.writeString(dir.resolve("metrics.txt"), METRICS_TOKEN);
        String d = dir.toString().replace('\\', '/');
        // the viewer is a named user who already chose their password (there is no built-in viewer account)
        Path home = TestUsers.home(dir);
        TestUsers.write(home, new TestUsers.User("viewer", "viewer", VIEWER_PWD));
        Path file = dir.resolve("ebx-data-observability.properties");
        Files.writeString(file, String.join("\n",
                "# integration test configuration",
                "obs.edition=full",
                "obs.home=" + home.toString().replace('\\', '/'),
                "obs.interval=1h",
                // at the root of the port (the default is /ebx-observability: ContextPathIT)
                "obs.server.context-path=/",
                "obs.instances[0].id=it",
                "obs.instances[0].environment=test",
                "obs.instances[0].base-url=" + ebx.baseUrl(),
                "obs.instances[0].user=" + FakeEbx.USER,
                "obs.instances[0].password=file:" + d + "/ebx.txt",
                "obs.instances[0].database.enabled=false",
                "obs.checks[0].dataspace=CustomerMaster",
                "obs.checks[0].dataset=Customer",
                "obs.checks[0].table=/root/Customer",
                "obs.checks[0].freshness=24h",
                "obs.security.admin.user=admin",
                "obs.security.admin.password=file:" + d + "/admin.txt",
                "obs.ai.mcp.enabled=true",
                "obs.ai.mcp.tokens[0].client=it-client",
                "obs.ai.mcp.tokens[0].token=file:" + d + "/mcp.txt",
                "obs.ai.mcp.write-tools=true",
                "obs.metrics.prometheus.token=file:" + d + "/metrics.txt",
                ""));
        registry.add("OBS_CONFIG", file::toString);
    }

    @BeforeEach
    void client() {
        rest = RestTestClient.bindToServer(new JdkClientHttpRequestFactory()).baseUrl("http://localhost:" + port).build();
    }

    @AfterAll
    static void stop() {
        ebx.close();
    }

    /** A response: its status and its body as text. */
    record Res(HttpStatusCode status, String body) {
        HttpStatusCode getStatusCode() {
            return status;
        }

        String getBody() {
            return body;
        }
    }

    /** Sends a request as the given account (no sign-in when auth is null); a body is sent as JSON. */
    private Res send(Consumer<HttpHeaders> auth, HttpMethod method, String path, Object body) {
        RestTestClient.RequestBodySpec req = rest.method(method).uri(path).headers(h -> {
            if (auth != null) {
                auth.accept(h);
            }
        });
        RestTestClient.RequestHeadersSpec<?> ready = body == null ? req : req.contentType(MediaType.APPLICATION_JSON).body(body);
        EntityExchangeResult<String> r = ready.exchange().returnResult(String.class);
        return new Res(r.getStatus(), r.getResponseBody());
    }

    /** Requests as admin, as viewer, or without a sign-in. */
    private final class As {
        private final Consumer<HttpHeaders> auth;

        As(Consumer<HttpHeaders> auth) {
            this.auth = auth;
        }

        Res getForEntity(String path) {
            return send(auth, HttpMethod.GET, path, null);
        }

        String getForObject(String path) {
            return getForEntity(path).body();
        }

        Res postForEntity(String path, Object body) {
            return send(auth, HttpMethod.POST, path, body);
        }

        Res put(String path, Object body) {
            return send(auth, HttpMethod.PUT, path, body);
        }

        Res delete(String path) {
            return send(auth, HttpMethod.DELETE, path, null);
        }
    }

    private As anonymous() {
        return new As(null);
    }

    private As admin() {
        return new As(h -> h.setBasicAuth("admin", ADMIN_PWD));
    }

    private As viewer() {
        return new As(h -> h.setBasicAuth("viewer", VIEWER_PWD));
    }

    /**
     * People sign in on the sign-in page (not the browser's password box), so the sign-in is a session that Sign out
     * ends; scripts calling the API still use HTTP basic, and get no Sign out (the browser would send it again).
     */
    @Test
    void peopleSignInOnThePageAndCanSignOut() throws Exception {
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        String base = "http://localhost:" + port;
        // a browser opening the dashboard: the sign-in page, not a password box
        HttpResponse<String> page = http.send(HttpRequest.newBuilder(URI.create(base + "/")).header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(page.statusCode()).isEqualTo(302);
        assertThat(page.headers().firstValue("Location").orElse("")).endsWith("/signin");
        assertThat(page.headers().firstValue("WWW-Authenticate")).isEmpty();
        // what the sign-in and signed-out pages need loads without signing in
        for (String open : new String[] {"/signin", "/signin.css", "/signin.js", "/fields.js", "/fonts/work-sans.woff2", "/fonts/bitter.woff2",
                "/signed-out", "/signed-out.js", "/images/on-ebx-logo-white.svg", "/i18n/messages_fr.properties"}) {
            assertThat(http.send(HttpRequest.newBuilder(URI.create(base + open)).build(), HttpResponse.BodyHandlers.discarding()).statusCode())
                    .as(open).isEqualTo(200);
        }
        // a script calling the API: asked for HTTP basic as before
        HttpResponse<String> script = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/fleet")).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(script.statusCode()).isEqualTo(401);
        assertThat(script.headers().firstValue("WWW-Authenticate").orElse("")).startsWith("Basic");

        // the sign-in page's form: a session
        String form = "username=viewer&password=" + URLEncoder.encode(VIEWER_PWD, StandardCharsets.UTF_8);
        HttpResponse<String> in = http.send(HttpRequest.newBuilder(URI.create(base + "/login/direct"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(in.statusCode()).isEqualTo(302);
        assertThat(in.headers().firstValue("Location").orElse("")).doesNotContain("error");
        String cookie = in.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("JSESSIONID=")).findFirst().orElseThrow().split(";")[0];
        HttpRequest me = HttpRequest.newBuilder(URI.create(base + "/api/v1/me")).header("Cookie", cookie).header("X-Requested-With", "XMLHttpRequest").build();
        HttpResponse<String> signedIn = http.send(me, HttpResponse.BodyHandlers.ofString());
        assertThat(signedIn.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(signedIn.body()).path("signOut").asBoolean()).isTrue();

        // a GET of /logout (a link or an image on any site) does not sign out, nor does a POST sent from another site
        http.send(HttpRequest.newBuilder(URI.create(base + "/logout")).header("Cookie", cookie).header("Accept", "text/html").build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(http.send(me, HttpResponse.BodyHandlers.ofString()).statusCode()).as("GET /logout").isEqualTo(200);
        HttpResponse<String> forged = http.send(HttpRequest.newBuilder(URI.create(base + "/logout")).header("Cookie", cookie)
                .header("Origin", "https://evil.example").header("Sec-Fetch-Site", "cross-site").POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(forged.statusCode()).isEqualTo(403);
        assertThat(http.send(me, HttpResponse.BodyHandlers.ofString()).statusCode()).as("POST /logout from another site").isEqualTo(200);

        // Sign out (a POST from the page): the session ends
        HttpResponse<String> out = http.send(HttpRequest.newBuilder(URI.create(base + "/logout")).header("Cookie", cookie).header("Accept", "text/html")
                .header("Origin", base).header("Sec-Fetch-Site", "same-origin").POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(out.statusCode()).isEqualTo(302);
        assertThat(out.headers().firstValue("Location").orElse("")).endsWith("/signed-out");
        assertThat(http.send(me, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);

        // HTTP basic: no Sign out offered
        assertThat(mapper.readTree(viewer().getForObject("/api/v1/me")).path("signOut").asBoolean()).isFalse();
    }

    /**
     * A password the browser remembers from an earlier sign-in, for an account that no longer works, does not bring the
     * browser's password box back: open pages open, the dashboard goes to the sign-in page, a session wins, and scripts
     * still get 401 with HTTP basic.
     */
    @Test
    void aPasswordTheBrowserRemembersDoesNotBringThePasswordBoxBack() throws Exception {
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        String base = "http://localhost:" + port;
        String old = "Basic " + Base64.getEncoder().encodeToString("olduser:old-password".getBytes(StandardCharsets.UTF_8));
        for (String open : new String[] {"/signin", "/setup", "/setup.js", "/fields.js", "/i18n/messages.properties"}) {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + open)).header("Authorization", old).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).as(open).isEqualTo(200);
            assertThat(r.headers().firstValue("WWW-Authenticate")).as(open).isEmpty();
        }
        HttpResponse<String> page = http.send(HttpRequest.newBuilder(URI.create(base + "/")).header("Accept", "text/html").header("Authorization", old).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(page.statusCode()).isEqualTo(302);
        assertThat(page.headers().firstValue("Location").orElse("")).endsWith("/signin");
        assertThat(page.headers().firstValue("WWW-Authenticate")).isEmpty();
        HttpResponse<String> script = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/fleet")).header("Authorization", old).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(script.statusCode()).isEqualTo(401);
        assertThat(script.headers().firstValue("WWW-Authenticate").orElse("")).startsWith("Basic");

        // signed in on the sign-in page while the browser still sends the old password: the session wins
        String form = "username=viewer&password=" + URLEncoder.encode(VIEWER_PWD, StandardCharsets.UTF_8);
        HttpResponse<String> in = http.send(HttpRequest.newBuilder(URI.create(base + "/login/direct")).header("Authorization", old)
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(in.statusCode()).isEqualTo(302);
        assertThat(in.headers().firstValue("Location").orElse("")).doesNotContain("error");
        String cookie = in.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("JSESSIONID=")).findFirst().orElseThrow().split(";")[0];
        HttpResponse<String> me = http.send(HttpRequest.newBuilder(URI.create(base + "/api/v1/me")).header("Cookie", cookie).header("Authorization", old)
                .header("X-Requested-With", "XMLHttpRequest").build(), HttpResponse.BodyHandlers.ofString());
        assertThat(me.statusCode()).isEqualTo(200);
    }

    /**
     * Alerts and Notifications: viewers read the destinations without their addresses and cannot save or test; an
     * administrator tests a Slack destination (the message reaches the webhook in Slack's form), saves it, and the
     * webhook address is never sent back.
     */
    @Test
    void alertsAndNotificationsAreSavedAndTestedByAdministratorsOnly() throws Exception {
        AtomicReference<String> got = new AtomicReference<>();
        HttpServer hook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hook.createContext("/services/T000/B000/secret-part", ex -> {
            got.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] ok = "ok".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, ok.length);
            ex.getResponseBody().write(ok);
            ex.close();
        });
        hook.start();
        try {
            String url = "http://127.0.0.1:" + hook.getAddress().getPort() + "/services/T000/B000/secret-part";
            Map<String, Object> dest = Map.of("name", "Ops Slack", "type", "slack", "webhookUrl", url);
            Map<String, Object> form = Map.of("destinations", List.of(dest),
                    "routes", List.of(Map.of("environmentType", "*", "critical", List.of("Ops Slack"), "warning", List.of())));
            assertThat(viewer().postForEntity("/api/v1/admin/notify/test", dest).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(viewer().put("/api/v1/admin/notify", form).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(anonymous().getForEntity("/api/v1/notify").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

            Res test = admin().postForEntity("/api/v1/admin/notify/test", dest);
            assertThat(test.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(test.getBody()).path("ok").asBoolean()).isTrue();
            assertThat(mapper.readTree(got.get()).path("attachments").get(0).path("blocks").isArray()).isTrue();

            Res saved = admin().put("/api/v1/admin/notify", form);
            assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(saved.getBody()).doesNotContain("secret-part");
            JsonNode adminView = mapper.readTree(admin().getForObject("/api/v1/notify"));
            assertThat(adminView.path("destinations").get(0).path("name").asString()).isEqualTo("Ops Slack");
            assertThat(adminView.path("destinations").get(0).path("last").path("ok").asBoolean()).isTrue();
            assertThat(adminView.toString()).doesNotContain("secret-part");
            JsonNode viewerView = mapper.readTree(viewer().getForObject("/api/v1/notify"));
            assertThat(viewerView.path("destinations").get(0).path("webhook").isNull()).isTrue();
            assertThat(viewerView.path("mail").isNull()).isTrue();

            // a route naming a destination that does not exist is refused, with what to fix
            Res bad = admin().put("/api/v1/admin/notify", Map.of("destinations", List.of(Map.of("name", "Ops Slack", "type", "slack", "was", "Ops Slack")),
                    "routes", List.of(Map.of("environmentType", "*", "critical", List.of("Nobody")))));
            assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(bad.getBody()).contains("Nobody");
        } finally {
            // back to no destination, so the other tests send nothing
            admin().put("/api/v1/admin/notify", Map.of("destinations", List.of(), "routes", List.of()));
            hook.stop(0);
        }
    }

    /**
     * People, rotas and the checking tools are for administrators; My notifications and acknowledging are for every
     * signed-in person, each for themselves; viewers never see the people's addresses.
     */
    @Test
    void peopleAndToolsForAdministratorsMyNotificationsForEveryone() throws Exception {
        Map<String, Object> form = Map.of("destinations", List.of(), "routes", List.of(Map.of("environmentType", "*", "critical", List.of("Vic"), "warning", List.of())),
                "people", List.of(Map.of("name", "Vic", "email", "vic@example.com", "login", "viewer", "language", "fr")),
                "rotas", List.of(Map.of("name", "Night", "people", "Vic")), "mode", "advanced");
        try {
            assertThat(viewer().put("/api/v1/admin/notify", form).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(admin().put("/api/v1/admin/notify", form).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(admin().getForObject("/api/v1/notify")).path("people").get(0).path("email").asString()).isEqualTo("vic@example.com");
            String viewerView = viewer().getForObject("/api/v1/notify");
            assertThat(viewerView).doesNotContain("vic@example.com");
            assertThat(mapper.readTree(viewerView).path("rotas").get(0).path("onCallNow").asString()).isEqualTo("Vic");

            for (String path : List.of("/api/v1/admin/notify/log", "/api/v1/admin/notify/noise", "/api/v1/admin/notify/who?environment=it")) {
                assertThat(viewer().getForEntity(path).getStatusCode()).as(path).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(admin().getForEntity(path).getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
            }
            JsonNode who = mapper.readTree(admin().getForObject("/api/v1/admin/notify/who?environment=it&rule=ebx-down&severity=CRITICAL"));
            assertThat(who.get(0).path("recipient").asString()).isEqualTo("vic@example.com");
            JsonNode preview = mapper.readTree(admin().getForObject("/api/v1/admin/notify/preview?environment=it&language=fr&type=slack"));
            assertThat(preview.path("subject").asString()).startsWith("[CRITICAL] TEST");
            assertThat(preview.path("text").asString()).contains("Que faire");

            assertThat(anonymous().getForEntity("/api/v1/me/notifications").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            Res mine = viewer().put("/api/v1/me/notifications", Map.of("quietHours", "22:00-07:00"));
            assertThat(mine.getStatusCode()).isEqualTo(HttpStatus.OK);
            JsonNode me = mapper.readTree(mine.getBody());
            assertThat(me.path("person").path("name").asString()).isEqualTo("Vic");
            assertThat(me.path("prefs").path("quietHours").asString()).isEqualTo("22:00-07:00");
            assertThat(viewer().put("/api/v1/me/notifications", Map.of("quietHours", "late")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(viewer().postForEntity("/api/v1/me/mutes", Map.of("what", "env", "value", "it", "hours", 2)).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(viewer().getForObject("/api/v1/me/notifications")).path("prefs").path("mutes").get(0).path("value").asString()).isEqualTo("it");
            assertThat(viewer().postForEntity("/api/v1/me/alerts/nope/ack", Map.of()).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        } finally {
            admin().put("/api/v1/admin/notify", Map.of("destinations", List.of(), "routes", List.of(), "people", List.of(), "rotas", List.of(), "mode", "standard"));
        }
    }

    /** Configuration > AI: the status line for everyone, without addresses; listing models and testing for administrators. */
    @Test
    void aiStatusIsForEveryoneAndModelListsForAdministrators() throws Exception {
        JsonNode st = mapper.readTree(viewer().getForObject("/api/v1/ai/status"));
        assertThat(st.has("tokensUsedToday")).isTrue();
        assertThat(st.has("endpoint")).isFalse();
        assertThat(st.has("apiKey")).isFalse();
        Map<String, Object> form = Map.of("provider", "openai-compatible", "endpoint", "http://127.0.0.1:1/v1");
        assertThat(viewer().postForEntity("/api/v1/admin/ai/models", form).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(viewer().postForEntity("/api/v1/admin/ai/test", form).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        // nothing answers there: the administrator gets what to fix, not a stack trace
        Res down = admin().postForEntity("/api/v1/admin/ai/models", form);
        assertThat(down.getStatusCode().is4xxClientError()).isTrue();
        assertThat(down.getBody()).contains("127.0.0.1").doesNotContain("Exception");
        Res none = admin().postForEntity("/api/v1/admin/ai/models", Map.of("provider", "none"));
        assertThat(none.getBody()).contains("Choose a provider first.");
    }

    @Test
    void healthIsOpenAndApiNeedsALogin() {
        assertThat(anonymous().getForEntity("/actuator/health").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(anonymous().getForEntity("/api/v1/fleet").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(viewer().getForEntity("/api/v1/fleet").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(viewer().postForEntity("/api/v1/collect", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        // dismissing a warning: administrators only; an alert that is not open says so (409)
        assertThat(viewer().postForEntity("/api/v1/admin/alerts/nope/dismiss", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        Res gone = admin().postForEntity("/api/v1/admin/alerts/nope/dismiss", null);
        assertThat(gone.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(gone.getBody()).contains("no longer open");
    }

    @Test
    void eachPersonKeepsTheirOwnTheme() throws Exception {
        assertThat(mapper.readTree(viewer().getForObject("/api/v1/me")).path("theme").asString()).isEqualTo("system");
        assertThat(viewer().put("/api/v1/me/theme", Map.of("theme", "dark")).getStatusCode()).isEqualTo(HttpStatus.OK);
        try {
            assertThat(mapper.readTree(viewer().getForObject("/api/v1/me")).path("theme").asString()).isEqualTo("dark");
            // another person keeps theirs
            assertThat(mapper.readTree(admin().getForObject("/api/v1/me")).path("theme").asString()).isEqualTo("system");
            Res bad = viewer().put("/api/v1/me/theme", Map.of("theme", "purple"));
            assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(mapper.readTree(bad.getBody()).path("error").asString()).isEqualTo("Choose the theme system, light or dark.");
            assertThat(anonymous().put("/api/v1/me/theme", Map.of("theme", "dark")).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        } finally {
            viewer().put("/api/v1/me/theme", Map.of("theme", "system"));
        }
    }

    @Test
    void askingTheAiIsAPostThatViewersMayMake() throws Exception {
        Res summary = viewer().postForEntity("/api/v1/ai/summary", null);
        assertThat(summary.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(summary.getBody()).path("fallbackReason").asString()).isEqualTo("not-configured");
        // a link or an image on another site cannot ask any more
        assertThat(viewer().getForEntity("/api/v1/ai/summary").getStatusCode().is2xxSuccessful()).isFalse();
        assertThat(anonymous().postForEntity("/api/v1/ai/summary", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        // a tip: viewers may ask; only known tips, with figures (none on this Lite test service): 400 with a sentence
        Res tip = viewer().postForEntity("/api/v1/ai/explain/tip/db-space?instance=it", null);
        assertThat(tip.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(mapper.readTree(tip.getBody()).path("error").asString()).startsWith("No database space figures");
        assertThat(mapper.readTree(viewer().postForEntity("/api/v1/ai/explain/tip/other?instance=it", null).getBody()).path("error").asString())
                .startsWith("No tip named other");
        assertThat(anonymous().postForEntity("/api/v1/ai/explain/tip/db-space?instance=it", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void itemsOfWhatNeedsAttentionAreHiddenForEveryoneByAdminsOrByEachUserForThemselves() throws Exception {
        Map<String, Object> form = Map.of("key", "database.stale-connections",
                "instance", "it", "text", "6 connections of Repository database have been idle for more than 30 min.", "level", "INFO", "value", 6, "days", 3);
        // a viewer may hide for themselves, not for everyone
        assertThat(viewer().postForEntity("/api/v1/admin/hidden-advice", form).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(viewer().postForEntity("/api/v1/me/hidden-advice", form).getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode v = mapper.readTree(viewer().getForObject("/api/v1/hidden-advice"));
        assertThat(v.path("mine")).hasSize(1);
        assertThat(v.path("team")).isEmpty();
        // the admin hides it for everyone, for good, in all environments
        Map<String, Object> all = new java.util.HashMap<>(form);
        all.put("instance", "*");
        all.put("days", 0);
        assertThat(admin().postForEntity("/api/v1/admin/hidden-advice", all).getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode a = mapper.readTree(viewer().getForObject("/api/v1/hidden-advice"));
        assertThat(a.path("team").get(0).path("until").isNull()).isTrue();
        assertThat(a.path("team").get(0).path("by").asString()).isEqualTo("admin");
        // wrong days or an unknown environment are refused
        Map<String, Object> bad = new java.util.HashMap<>(form);
        bad.put("days", 2);
        assertThat(admin().postForEntity("/api/v1/admin/hidden-advice", bad).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        bad.put("days", 1);
        bad.put("instance", "nowhere");
        assertThat(admin().postForEntity("/api/v1/me/hidden-advice", bad).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        // shown again
        String key = (String) form.get("key");
        assertThat(admin().delete("/api/v1/admin/hidden-advice?key=" + key + "&instance=*").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(viewer().delete("/api/v1/me/hidden-advice?key=" + key + "&instance=it").getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode none = mapper.readTree(viewer().getForObject("/api/v1/hidden-advice"));
        assertThat(none.path("team")).isEmpty();
        assertThat(none.path("mine")).isEmpty();
        assertThat(viewer().getForObject("/api/v1/events?q=Hidden")).contains("Hidden");
    }

    /** Every change is in the audit trail with its account, refused ones too; the trail cannot be deleted from Events. */
    @Test
    void changesAreInTheAuditTrail() throws Exception {
        assertThat(admin().postForEntity("/api/v1/collect", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(viewer().postForEntity("/api/v1/collect", null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(anonymous().postForEntity("/api/v1/collect", null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        Thread.sleep(1500);   // events are written in batches
        String trail = viewer().getForObject("/api/v1/events?q=collect&hours=1");
        assertThat(trail).contains("admin: POST /api/v1/collect done").contains("viewer: POST /api/v1/collect refused (not allowed)")
                .contains("anonymous: POST /api/v1/collect refused (not signed in)").contains("\"source\":\"audit\"");
        Res del = admin().postForEntity("/api/v1/admin/events/delete", Map.of("matching", true, "q", "collect", "hours", 1));
        assertThat(del.getBody()).contains("\"deleted\":0");
    }

    @Test
    void checkNowFillsTheReportAndPrometheus() throws Exception {
        assertThat(admin().postForEntity("/api/v1/collect", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode fleet = mapper.readTree(viewer().getForObject("/api/v1/fleet"));
        JsonNode it = fleet.path("instances").get(0);
        assertThat(it.path("id").asString()).isEqualTo("it");
        assertThat(it.path("health").path("status").asString()).isEqualTo("UP");
        assertThat(it.path("checks").get(0).path("rows").asLong()).isEqualTo(1250L);
        assertThat(it.path("overall").asString()).isEqualTo("OK");
        // each check's time also in microseconds (the screens show 0.42 ms rather than 0 ms), matching the milliseconds
        JsonNode micros = it.path("timingsMicros");
        assertThat(micros.size()).isEqualTo(it.path("timings").size()).isPositive();
        it.path("timings").properties().forEach(e -> assertThat(micros.path(e.getKey()).asLong() / 1000).isEqualTo(e.getValue().asLong()));
        String prometheus = new As(h -> h.setBearerAuth(METRICS_TOKEN)).getForObject("/actuator/prometheus");
        assertThat(prometheus).contains("ebx_obs_up").contains("instance=\"it\"");
    }

    @Test
    void prometheusNeedsTheMetricsTokenOrAViewer() {
        assertThat(anonymous().getForEntity("/actuator/prometheus").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(new As(h -> h.setBearerAuth("not-the-metrics-token-0123456789-xyz")).getForEntity("/actuator/prometheus").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(viewer().getForEntity("/actuator/prometheus").getStatusCode()).isEqualTo(HttpStatus.OK);
        // the token opens the metrics only
        assertThat(new As(h -> h.setBearerAuth(METRICS_TOKEN)).getForEntity("/api/v1/fleet").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void viewersSeeTheSettingsWithoutAddressesOrAccounts() throws Exception {
        JsonNode admin = mapper.readTree(admin().getForObject("/api/v1/config"));
        JsonNode viewer = mapper.readTree(viewer().getForObject("/api/v1/config"));
        assertThat(admin.path("file").asString()).endsWith("ebx-data-observability.properties");
        assertThat(admin.path("instances").get(0).path("user").asString()).isEqualTo(FakeEbx.USER);
        assertThat(viewer.path("file").isNull()).isTrue();
        assertThat(viewer.path("instances").get(0).path("user").isNull()).isTrue();
        assertThat(viewer.path("instances").get(0).path("password").isNull()).isTrue();
        assertThat(viewer.path("instances").get(0).path("label").asString()).isEqualTo(admin.path("instances").get(0).path("label").asString());
        assertThat(viewer.path("ai").path("mcpClients")).isEmpty();
        assertThat(viewer.toString()).doesNotContain(FakeEbx.USER).doesNotContain(dir.toString().replace('\\', '/'));
        // listing the Java processes of this machine attaches to each one: administrators only
        assertThat(viewer().getForEntity("/api/v1/jmx/local").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    /** What viewers (and AI assistants over MCP) get of the environments carries no addresses or folders; admins get them. */
    @Test
    void viewersSeeNoAddressesOrFoldersOfTheEnvironments() throws Exception {
        assertThat(admin().postForEntity("/api/v1/collect", null).getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode admin = mapper.readTree(admin().getForObject("/api/v1/fleet")).path("instances").get(0);
        assertThat(admin.path("baseUrl").asString()).isEqualTo(ebx.baseUrl());
        assertThat(admin.path("ebxUrl").asString()).startsWith(ebx.baseUrl());
        assertThat(mapper.readTree(admin().getForObject("/api/v1/instances/it")).path("baseUrl").asString()).isEqualTo(ebx.baseUrl());

        String fleet = viewer().getForObject("/api/v1/fleet");
        String one = viewer().getForObject("/api/v1/instances/it");
        String config = viewer().getForObject("/api/v1/config");
        assertThat(mapper.readTree(fleet).path("instances").get(0).path("id").asString()).isEqualTo("it");
        for (String viewer : List.of(fleet, one, config)) {
            assertThat(viewer).doesNotContain("\"baseUrl\":\"", "\"ebxUrl\"", "\"ebxHome\"", "\"catalinaBase\"").doesNotContain(ebx.baseUrl());
        }
        String mcp = mcp(MCP_TOKEN, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"list_instances\",\"arguments\":{}}}").getBody()
                + mcp(MCP_TOKEN, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"get_instance_health\",\"arguments\":{\"instance\":\"it\"}}}").getBody();
        assertThat(mcp).contains("it").doesNotContain(ebx.baseUrl());
    }

    @Test
    void knownIssueRulesAddSearchRemove() throws Exception {
        Map<String, Object> rule = Map.of("text", "Benchmark properties file is not found", "owner", "it",
                "reason", "add-on not licensed in tests", "expires", LocalDate.now().plusDays(30).toString());
        Res added = admin().postForEntity("/api/v1/ignore-rules", rule);
        assertThat(added.getStatusCode()).isEqualTo(HttpStatus.OK);
        String id = mapper.readTree(added.getBody()).path("id").asString();
        JsonNode list = mapper.readTree(viewer().getForObject("/api/v1/ignore-rules?q=benchmark"));
        assertThat(list.path("rules").get(0).path("id").asString()).isEqualTo(id);

        Res bad = admin().postForEntity("/api/v1/ignore-rules",
                Map.of("text", ".*", "type", "regex", "owner", "it", "reason", "x", "expires", LocalDate.now().plusDays(1).toString()));
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(admin().delete("/api/v1/ignore-rules/" + id).getStatusCode().is2xxSuccessful()).isTrue();
        JsonNode after = mapper.readTree(viewer().getForObject("/api/v1/ignore-rules?q=benchmark"));
        assertThat(after.path("rules")).isEmpty();
        assertThat(Files.readString(dir.resolve("ebx-data-observability.properties"))).contains("# integration test configuration");
    }

    /** My views: each user saves their own (viewers too), and one request gives a measure for several environments. */
    @Test
    void viewsAreSavedPerUserAndChartsAskForSeveralEnvironmentsAtOnce() throws Exception {
        String views = "{\"v\":1,\"views\":[{\"id\":\"a\",\"name\":\"Heap\",\"range\":60,"
                + "\"panels\":[{\"id\":\"p1\",\"metric\":\"jvm_heap_percent\",\"envs\":[\"fake\"],\"mode\":\"lines\"}]}]}";
        assertThat(viewer().put("/api/v1/me/views", views).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(viewer().getForObject("/api/v1/me/views")).path("views").get(0).path("name").asString()).isEqualTo("Heap");
        // another user does not see them
        assertThat(admin().getForObject("/api/v1/me/views")).isEqualTo("{}");
        assertThat(viewer().put("/api/v1/me/views", "[1,2]").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(viewer().put("/api/v1/me/views", "not json").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(anonymous().getForEntity("/api/v1/me/views").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(viewer().delete("/api/v1/me/views").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(viewer().getForObject("/api/v1/me/views")).isEqualTo("{}");

        Res s = viewer().getForEntity("/api/v1/series?metric=health_latency_ms&instances=a,b,a&minutes=60");
        assertThat(s.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(s.getBody()).propertyNames()).containsExactly("a", "b");
        assertThat(viewer().getForEntity("/api/v1/series?metric=Bad-Metric&instances=a").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(viewer().getForEntity("/api/v1/series?metric=health_latency_ms&instances=").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // the charts of one environment in one request
        Res c = viewer().getForEntity("/api/v1/instances/a/charts?metrics=health_latency_ms,jvm_heap_percent,health_latency_ms&minutes=1440");
        assertThat(c.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mapper.readTree(c.getBody()).propertyNames()).containsExactly("health_latency_ms", "jvm_heap_percent");
        assertThat(viewer().getForEntity("/api/v1/instances/a/charts?metrics=Bad-Metric").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(viewer().getForEntity("/api/v1/instances/a/charts?metrics=" + String.join(",", IntStream.rangeClosed(0, 40).mapToObj(i -> "m" + i).toList())).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(anonymous().getForEntity("/api/v1/instances/a/charts?metrics=jvm_heap_percent").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /** About this service: the version for everyone, the folders and the machine for administrators only. */
    @Test
    void aboutGivesTheVersionToAllAndTheFoldersToAdministrators() throws Exception {
        JsonNode v = mapper.readTree(viewer().getForObject("/api/v1/about"));
        assertThat(v.path("version").asString()).isNotBlank();
        assertThat(v.path("product").asString()).contains("EBX");
        assertThat(v.has("settingsFile")).isFalse();
        assertThat(v.has("installedIn")).isFalse();
        assertThat(v.has("java")).isFalse();
        JsonNode a = mapper.readTree(admin().getForObject("/api/v1/about"));
        assertThat(a.path("settingsFile").asString()).endsWith(".properties");
        assertThat(a.path("installedIn").asString()).isNotBlank();
        assertThat(a.path("dataFolder").asString()).isNotBlank();
        assertThat(a.path("pid").asLong()).isPositive();
        assertThat(anonymous().getForEntity("/api/v1/about").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /** Fonts and images are kept by the browser for a week; pages and scripts are asked again each time. */
    @Test
    void fontsAndImagesAreKeptByTheBrowser() {
        for (String kept : new String[] {"/fonts/bitter.woff2", "/images/on-ebx-logo.svg", "/favicon.svg"}) {
            var r = rest.get().uri(kept).exchange().returnResult(byte[].class);
            assertThat(r.getStatus().value()).as(kept).isEqualTo(200);
            assertThat(r.getResponseHeaders().getCacheControl()).as(kept).contains("max-age=604800");
        }
        var page = rest.get().uri("/signin").exchange().returnResult(byte[].class);
        assertThat(page.getResponseHeaders().getCacheControl()).isEqualTo("no-cache");
        assertThat(page.getResponseHeaders().getFirst("Permissions-Policy")).contains("camera=()");
    }

    @Test
    void editionSwitchesBetweenLiteAndFull() throws Exception {
        Res r = admin().put("/api/v1/config/edition", Map.of("edition", "lite"));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode cfg = mapper.readTree(admin().getForObject("/api/v1/config"));
        assertThat(cfg.path("edition").asString()).isEqualTo("lite");
        assertThat(cfg.path("full").path("active").asBoolean()).isFalse();

        admin().put("/api/v1/config/edition", Map.of("edition", "full"));
        assertThat(mapper.readTree(admin().getForObject("/api/v1/config")).path("edition").asString()).isEqualTo("full");

        Res bad = admin().put("/api/v1/config/edition", Map.of("edition", "gold"));
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    /** A JSON-RPC message to the MCP endpoint, with a bearer token when one is given. */
    private Res mcp(String token, String body) {
        EntityExchangeResult<String> r = rest.post().uri("/mcp")
                .headers(h -> {
                    if (token != null) {
                        h.setBearerAuth(token);
                    }
                })
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .exchange().returnResult(String.class);
        return new Res(r.getStatus(), r.getResponseBody());
    }

    @Test
    void mcpServerNeedsATokenAndAnswersTools() throws Exception {
        assertThat(mcp(null, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(mcp("wrong", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        JsonNode init = mapper.readTree(mcp(MCP_TOKEN,
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}").getBody());
        assertThat(init.path("result").path("serverInfo").path("name").asString()).isEqualTo("ebx-data-observability");
        assertThat(mcp(MCP_TOKEN, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        JsonNode tools = mapper.readTree(mcp(MCP_TOKEN, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").getBody());
        assertThat(tools.path("result").path("tools").findValuesAsString("name"))
                .contains("list_instances", "get_fleet_status", "list_alerts", "explain_alert", "propose_ignore_rule");

        JsonNode call = mapper.readTree(mcp(MCP_TOKEN,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"list_instances\",\"arguments\":{}}}").getBody());
        assertThat(call.path("result").path("isError").asBoolean()).isFalse();
        assertThat(call.path("result").path("content").get(0).path("text").asString()).contains("\"id\" : \"it\"");

        JsonNode unknown = mapper.readTree(mcp(MCP_TOKEN, "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"nope\"}").getBody());
        assertThat(unknown.path("error").path("code").asInt()).isEqualTo(-32601);
    }

    @Test
    void anAdminSwitchesTheMcpServerOffAndOnWithoutARestart() throws Exception {
        String ping = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}";
        try {
            assertThat(viewer().put("/api/v1/config/values", Map.of("obs.ai.mcp.enabled", "false")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(admin().put("/api/v1/config/values", Map.of("obs.ai.mcp.enabled", "false")).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(mapper.readTree(admin().getForObject("/api/v1/config")).path("ai").path("mcpEnabled").asBoolean()).isFalse();
            assertThat(mcp(MCP_TOKEN, ping).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        } finally {
            assertThat(admin().put("/api/v1/config/values", Map.of("obs.ai.mcp.enabled", "true")).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(mcp(MCP_TOKEN, ping).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    /**
     * A database password found on this machine stays on the server: looking for EBX is for admins (or the setup on
     * this machine) only and its answer holds no password field, and a reference the session does not hold is refused
     * by Test and Save with a sentence saying what to do.
     */
    @Test
    void foundPasswordsStayOnTheServer() throws Exception {
        assertThat(viewer().getForEntity("/api/v1/setup/discover").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(anonymous().getForEntity("/api/v1/setup/discover").getStatusCode().value()).isIn(401, 403);
        assertThat(viewer().postForEntity("/api/v1/config/instances/forget-found", Map.of()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        Res found = admin().getForEntity("/api/v1/setup/discover");
        assertThat(found.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(found.getBody()).doesNotContain("\"databasePassword\"");
        assertThat(admin().postForEntity("/api/v1/config/instances/forget-found", Map.of()).getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Object> form = Map.of("label", "Found test", "environment", "dev", "baseUrl", ebx.baseUrl(),
                "databaseUrl", "jdbc:h2:mem:found", "databaseUser", "sa", "databasePassword", "found:" + "a".repeat(32));
        for (String path : new String[] {"/api/v1/config/instances/test", "/api/v1/config/instances"}) {
            Res r = admin().postForEntity(path, form);
            assertThat(r.getStatusCode()).as(path).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(r.getBody()).as(path).contains("Use this EBX again");
        }
        assertThat(mapper.readTree(admin().getForObject("/api/v1/config")).toString()).doesNotContain("Found test");
    }
}
