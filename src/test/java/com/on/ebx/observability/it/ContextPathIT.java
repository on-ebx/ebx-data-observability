package com.on.ebx.observability.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.on.ebx.observability.harness.FakeEbx;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The whole service under its default path, /ebx-observability (obs.server.context-path not set): pages, the setup,
 * the API, sign-in and sign-out, health, Prometheus and MCP all answer under that path. At the root of the port only
 * the dashboard's own pages answer, sending old bookmarks on to the path.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ContextPathIT {

    static final String CTX = "/ebx-observability";
    static final String ADMIN_PWD = "admin-secret";
    static final String MCP_TOKEN = "mcp-test-token-0123456789-abcdefghij";
    static final String METRICS_TOKEN = "metrics-test-token-0123456789-abcdefgh";

    static FakeEbx ebx;

    @LocalServerPort
    int port;

    final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    final ObjectMapper mapper = new ObjectMapper();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) throws Exception {
        ebx = new FakeEbx();
        Path dir = Files.createTempDirectory("obs-ctx-it");
        Files.writeString(dir.resolve("ebx.txt"), FakeEbx.PASSWORD);
        Files.writeString(dir.resolve("admin.txt"), ADMIN_PWD);
        Files.writeString(dir.resolve("mcp.txt"), MCP_TOKEN);
        Files.writeString(dir.resolve("metrics.txt"), METRICS_TOKEN);
        String d = dir.toString().replace('\\', '/');
        Path file = dir.resolve("ebx-data-observability.properties");
        Files.writeString(file, String.join("\n",
                "obs.home=" + d + "/home",
                "obs.interval=1h",
                "obs.server.port=0",
                "obs.instances[0].id=it",
                "obs.instances[0].environment=test",
                "obs.instances[0].base-url=" + ebx.baseUrl(),
                "obs.instances[0].user=" + FakeEbx.USER,
                "obs.instances[0].password=file:" + d + "/ebx.txt",
                "obs.instances[0].database.enabled=false",
                "obs.security.admin.user=admin",
                "obs.security.admin.password=file:" + d + "/admin.txt",
                "obs.ai.mcp.enabled=true",
                "obs.ai.mcp.tokens[0].client=it-client",
                "obs.ai.mcp.tokens[0].token=file:" + d + "/mcp.txt",
                "obs.metrics.prometheus.token=file:" + d + "/metrics.txt",
                ""));
        registry.add("OBS_CONFIG", file::toString);
    }

    @AfterAll
    static void stop() {
        ebx.close();
    }

    private HttpResponse<String> get(String path, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (headers.length > 0) {
            b.headers(headers);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String basic(String user, String pwd) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + pwd).getBytes(StandardCharsets.UTF_8));
    }

    private static String location(HttpResponse<?> r) {
        return r.headers().firstValue("Location").orElse("");
    }

    @Test
    void everythingAnswersUnderThePathAndNothingAtTheRoot() throws Exception {
        assertThat(get(CTX + "/actuator/health").statusCode()).isEqualTo(200);
        for (String open : new String[] {"/signin", "/signin.js", "/signin.css", "/fields.js", "/fonts/work-sans.woff2", "/favicon.svg",
                "/images/on-ebx-logo-white.svg", "/setup", "/setup.js", "/signed-out", "/i18n/messages_fr.properties"}) {
            assertThat(get(CTX + open).statusCode()).as(open).isEqualTo(200);
        }
        // the page and its script, for a signed-in admin
        String admin = basic("admin", ADMIN_PWD);
        HttpResponse<String> index = get(CTX + "/", "Authorization", admin);
        assertThat(index.statusCode()).isEqualTo(200);
        // every address in the page is relative, so it stays under the path
        assertThat(index.body()).contains("src=\"app.js\"").doesNotContain("src=\"/", "href=\"/");
        assertThat(get(CTX + "/app.js", "Authorization", admin).statusCode()).isEqualTo(200);
        assertThat(get(CTX + "/app.css", "Authorization", admin).statusCode()).isEqualTo(200);
        // the path without its last slash goes to the path with it
        HttpResponse<String> bare = get(CTX);
        assertThat(bare.statusCode()).isBetween(301, 308);
        assertThat(location(bare)).endsWith(CTX + "/");
        // at the root of the port: the dashboard's pages send old bookmarks on to the path, nothing else answers
        for (String[] page : new String[][] {{"/", CTX + "/"}, {"/index.html", CTX + "/"}, {"/setup?token=abc", CTX + "/setup?token=abc"},
                {"/startup", CTX + "/setup"}, {"/setup.html", CTX + "/setup"}}) {
            HttpResponse<String> r = get(page[0]);
            assertThat(r.statusCode()).as(page[0]).isEqualTo(302);
            assertThat(location(r)).as(page[0]).endsWith(page[1]);
        }
        for (String root : new String[] {"/actuator/health", "/signin", "/api/v1/fleet", "/mcp", "/app.js"}) {
            assertThat(get(root, "Authorization", admin).statusCode()).as(root).isEqualTo(404);
        }
        // the first-run setup is at /setup, showing the setup page (its files load next to it); the older addresses send
        // people on to it, with the setup token
        HttpResponse<String> setup = get(CTX + "/setup");
        assertThat(setup.statusCode()).isEqualTo(200);
        assertThat(setup.body()).contains("src=\"setup.js\"");
        // the pages have no ".html" in their address: asked for by their file name, they are sent on to it, query kept
        for (String[] page : new String[][] {{"/signin", "signin.js"}, {"/signed-out", "signed-out.js"}, {"/sso-test-done", "sso-test-done.js"}}) {
            HttpResponse<String> r = get(CTX + page[0]);
            assertThat(r.statusCode()).as(page[0]).isEqualTo(200);
            assertThat(r.body()).as(page[0]).contains("src=\"" + page[1] + "\"");
        }
        for (String[] old : new String[][] {{"/signin.html?error=direct", "/signin?error=direct"}, {"/signed-out.html", "/signed-out"},
                {"/sso-test-done.html", "/sso-test-done"}, {"/index.html?view=ops", "/?view=ops"}}) {
            HttpResponse<String> r = get(CTX + old[0]);
            assertThat(r.statusCode()).as(old[0]).isEqualTo(302);
            assertThat(location(r)).as(old[0]).endsWith(CTX + old[1]);
        }
        for (String old : new String[] {"/startup?token=abc", "/setup.html?token=abc"}) {
            HttpResponse<String> r = get(CTX + old);
            assertThat(r.statusCode()).as(old).isEqualTo(302);
            assertThat(location(r)).as(old).endsWith(CTX + "/setup?token=abc");
        }
    }

    /**
     * Pages and their files are told unchanged by their content, not by the file date (1980 in every build): a browser
     * that has the files of an older version gets the new ones.
     */
    @Test
    void aNewVersionOfThePagesReachesTheBrowser() throws Exception {
        // the setup page and the dashboard's address: no date, so sent each time
        assertThat(get(CTX + "/setup").headers().firstValue("Last-Modified")).isEmpty();
        assertThat(get(CTX + "/setup", "If-Modified-Since", "Fri, 01 Feb 1980 05:00:00 GMT").statusCode()).isEqualTo(200);
        for (String f : new String[] {"/setup.js", "/fields.js", "/signin.css", "/i18n/messages_fr.properties"}) {
            HttpResponse<String> r = get(CTX + f);
            String etag = r.headers().firstValue("ETag").orElse("");
            assertThat(etag).as(f).startsWith("W/\"");
            assertThat(r.headers().firstValue("Last-Modified")).as(f).isEmpty();
            assertThat(get(CTX + f, "If-None-Match", etag).statusCode()).as(f).isEqualTo(304);
            assertThat(get(CTX + f, "If-None-Match", "W/\"older\"").statusCode()).as(f).isEqualTo(200);
            assertThat(get(CTX + f, "If-Modified-Since", "Fri, 01 Feb 1980 05:00:00 GMT").statusCode()).as(f).isEqualTo(200);
        }
    }

    @Test
    void theApiAndTheServerScreenKnowThePath() throws Exception {
        String admin = basic("admin", ADMIN_PWD);
        HttpResponse<String> fleet = get(CTX + "/api/v1/fleet", "Authorization", admin);
        assertThat(fleet.statusCode()).isEqualTo(200);
        JsonNode server = mapper.readTree(get(CTX + "/api/v1/admin/server", "Authorization", admin).body());
        assertThat(server.path("runningContextPath").asString()).isEqualTo(CTX);
        assertThat(server.path("contextPath").asString()).isEqualTo(CTX);
        // a script without a sign-in: HTTP basic asked for, as at the root
        HttpResponse<String> script = get(CTX + "/api/v1/fleet");
        assertThat(script.statusCode()).isEqualTo(401);
        assertThat(script.headers().firstValue("WWW-Authenticate").orElse("")).startsWith("Basic");
    }

    @Test
    void signInAndSignOutStayUnderThePath() throws Exception {
        // a browser opening the dashboard: the sign-in page under the path
        HttpResponse<String> page = get(CTX + "/", "Accept", "text/html");
        assertThat(page.statusCode()).isEqualTo(302);
        assertThat(URI.create(location(page)).getPath()).isEqualTo(CTX + "/signin");
        // inside a frame (EBX): the sign-in page, told where to come back to, from the path of the service
        HttpResponse<String> framed = get(CTX + "/?view=ops", "Accept", "text/html", "Sec-Fetch-Dest", "iframe");
        assertThat(framed.statusCode()).isEqualTo(302);
        assertThat(location(framed)).startsWith(CTX + "/signin?then=").endsWith(URLEncoder.encode("/?view=ops", StandardCharsets.UTF_8));

        // the sign-in form: a session whose cookie belongs to the path
        String form = "username=admin&password=" + URLEncoder.encode(ADMIN_PWD, StandardCharsets.UTF_8);
        HttpResponse<String> in = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + CTX + "/login/direct"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(in.statusCode()).isEqualTo(302);
        assertThat(URI.create(location(in)).getPath()).startsWith(CTX + "/").doesNotContain("error");
        String setCookie = in.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("JSESSIONID=")).findFirst().orElseThrow();
        assertThat(setCookie).containsIgnoringCase("Path=" + CTX);
        String cookie = setCookie.split(";")[0];
        HttpResponse<String> me = get(CTX + "/api/v1/me", "Cookie", cookie, "X-Requested-With", "XMLHttpRequest");
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(me.body()).path("admin").asBoolean()).isTrue();

        // sign out: back to the signed-out page under the path
        HttpResponse<String> out = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + CTX + "/logout")).header("Cookie", cookie)
                .header("Accept", "text/html").POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(out.statusCode()).isEqualTo(302);
        assertThat(URI.create(location(out)).getPath()).isEqualTo(CTX + "/signed-out");
    }

    @Test
    void prometheusAndMcpAnswerUnderThePath() throws Exception {
        HttpResponse<String> metrics = get(CTX + "/actuator/prometheus", "Authorization", "Bearer " + METRICS_TOKEN);
        assertThat(metrics.statusCode()).isEqualTo(200);
        // the scrape answers under the path: JVM metrics are there from the start (ebx_obs_up only after the first
        // check, which may not have run yet)
        assertThat(metrics.body()).contains("# TYPE jvm_memory_used_bytes");
        HttpResponse<String> mcp = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + CTX + "/mcp"))
                .header("Authorization", "Bearer " + MCP_TOKEN).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(mcp.statusCode()).isEqualTo(200);
    }
}
