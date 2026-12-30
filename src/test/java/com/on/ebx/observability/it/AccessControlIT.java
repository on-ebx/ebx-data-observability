package com.on.ebx.observability.it;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.harness.FakeEbx;
import com.on.ebx.observability.harness.TestUsers;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The three roles, named users and the permissions of the screen areas, through the running service: what each role
 * may call, what is refused (and how), the password a named user changes first, and the control plane end to end.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AccessControlIT {

    static final String ADMIN_PWD = "admin-secret";
    static final String VIEWER_PWD = "viewer-secret";
    static final String OPERATOR_PWD = "operator-secret";
    /** The java of the tests: a program the control action can run on every machine. */
    static final String JAVA = ProcessHandle.current().info().command().orElse("java").replace('\\', '/');

    static FakeEbx ebx;
    static Path dir;

    @LocalServerPort
    int port;
    /** The running service's settings: where its folders are (obs.home is set for the tests by the build). */
    @Autowired
    ConfigService config;
    RestTestClient rest;
    final ObjectMapper mapper = new ObjectMapper();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) throws Exception {
        ebx = new FakeEbx();
        dir = Files.createTempDirectory("obs-access-it");
        Files.writeString(dir.resolve("ebx.txt"), FakeEbx.PASSWORD);
        Files.createDirectories(dir.resolve("ebxLog"));
        Files.writeString(dir.resolve("ebxLog/kernel.log"), "kernel line 1\nkernel line 2\n");
        String d = dir.toString().replace('\\', '/');
        // the viewer and operator are named users who already chose their password (no built-in accounts for these roles)
        Path home = TestUsers.home(dir);
        TestUsers.write(home, new TestUsers.User("viewer", "viewer", VIEWER_PWD), new TestUsers.User("operator", "operator", OPERATOR_PWD));
        Path file = dir.resolve("ebx-data-observability.properties");
        Files.writeString(file, String.join("\n",
                "obs.interval=1h",
                "obs.server.context-path=/",
                // its own port: the contexts of the other tests may still hold the default one
                "obs.server.port=0",
                "obs.home=" + home.toString().replace('\\', '/'),
                "obs.instances[0].id=it",
                "obs.instances[0].environment=test",
                "obs.instances[0].base-url=" + ebx.baseUrl(),
                "obs.instances[0].user=" + FakeEbx.USER,
                "obs.instances[0].password=file:" + d + "/ebx.txt",
                "obs.instances[0].database.enabled=false",
                "obs.instances[0].log-dir=" + d + "/ebxLog",
                "obs.security.admin.password=" + ADMIN_PWD,
                "obs.control.actions[0].id=build",
                "obs.control.actions[0].label=Build the test environment",
                "obs.control.actions[0].environment=it",
                "obs.control.actions[0].kind=pipeline",
                "obs.control.actions[0].type=command",
                "obs.control.actions[0].command=\"" + JAVA + "\" -version",
                ""));
        registry.add("OBS_CONFIG", file::toString);
    }

    @AfterAll
    static void stop() {
        ebx.close();
    }

    @BeforeEach
    void client() {
        rest = RestTestClient.bindToServer(new JdkClientHttpRequestFactory()).baseUrl("http://localhost:" + port).build();
    }

    record Res(int status, JsonNode body) { }

    private Res call(String user, String pwd, HttpMethod method, String path, Object body) {
        RestTestClient.RequestBodySpec req = rest.method(method).uri(path).headers(h -> {
            if (user != null) {
                h.setBasicAuth(user, pwd);
            }
        });
        RestTestClient.RequestHeadersSpec<?> ready = body == null ? req : req.contentType(MediaType.APPLICATION_JSON).body(body);
        EntityExchangeResult<String> r = ready.exchange().returnResult(String.class);
        String text = r.getResponseBody();
        return new Res(r.getStatus().value(), text == null || text.isBlank() || !text.trim().startsWith("{") && !text.trim().startsWith("[")
                ? mapper.createObjectNode() : mapper.readTree(text));
    }

    private Res admin(HttpMethod m, String path, Object body) {
        return call("admin", ADMIN_PWD, m, path, body);
    }

    private Res viewer(HttpMethod m, String path) {
        return call("viewer", VIEWER_PWD, m, path, null);
    }

    private Res operator(HttpMethod m, String path, Object body) {
        return call("operator", OPERATOR_PWD, m, path, body);
    }

    private String auditFiles() throws Exception {
        StringBuilder out = new StringBuilder();
        Path logs = config.get().logsDir();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(logs, "obs-audit-*.log")) {
            for (Path f : files) {
                out.append(Files.readString(f));
            }
        }
        return out.toString();
    }

    @Test
    void onlyOperatorsUseTheControlPlaneAndEachRunIsRecorded() throws Exception {
        JsonNode me = operator(HttpMethod.GET, "/api/v1/me", null).body();
        assertThat(me.path("operator").asBoolean()).isTrue();
        assertThat(me.path("control").asBoolean()).isTrue();
        assertThat(me.path("admin").asBoolean()).isFalse();
        assertThat(me.path("areas").path("control").asString()).isEqualTo("rw");
        assertThat(me.path("areas").path("config-secrets").asString()).isEqualTo("hidden");

        assertThat(viewer(HttpMethod.GET, "/api/v1/control").status()).isEqualTo(403);
        assertThat(admin(HttpMethod.GET, "/api/v1/control", null).status()).as("administrators are not operators").isEqualTo(403);
        assertThat(call(null, null, HttpMethod.GET, "/api/v1/control", null).status()).isEqualTo(401);
        assertThat(operator(HttpMethod.GET, "/api/v1/admin/users", null).status()).isEqualTo(403);
        assertThat(operator(HttpMethod.PUT, "/api/v1/config/values", Map.of("obs.interval", "10s")).status()).isEqualTo(403);

        Res noReason = operator(HttpMethod.POST, "/api/v1/control/actions/build/run", Map.of("confirm", "yes"));
        assertThat(noReason.status()).isEqualTo(400);
        assertThat(noReason.body().path("error").asString()).contains("Say why");

        Res started = operator(HttpMethod.POST, "/api/v1/control/actions/build/run", Map.of("reason", "integration test", "confirm", "yes"));
        assertThat(started.status()).isEqualTo(200);
        String id = started.body().path("id").asString();
        JsonNode run = null;
        for (int i = 0; i < 200; i++) {
            run = operator(HttpMethod.GET, "/api/v1/control/runs/" + id, null).body();
            if (!List.of("RUNNING", "WAITING").contains(run.path("state").asString())) {
                break;
            }
            Thread.sleep(100);
        }
        assertThat(run.path("state").asString()).isEqualTo("DONE");
        assertThat(run.path("by").asString()).isEqualTo("operator");
        assertThat(auditFiles()).contains("operator started Build the test environment").contains("integration test");
    }

    @Test
    void aUserMayHaveAFullNameAndAnEmailAddressAndTheLastSignInIsShown() throws Exception {
        admin(HttpMethod.DELETE, "/api/v1/admin/users/lena", null);   // left by an earlier run of the tests
        assertThat(admin(HttpMethod.POST, "/api/v1/admin/users", Map.of("name", "lena", "roles", List.of("viewer"), "password", "First-Pass-1234",
                "email", "not-an-address")).status()).isEqualTo(400);
        assertThat(admin(HttpMethod.POST, "/api/v1/admin/users", Map.of("name", "lena", "roles", List.of("viewer"), "password", "First-Pass-1234",
                "fullName", "Lena Park", "email", "lena.park@example.com")).status()).isEqualTo(200);
        try {
            assertThat(admin(HttpMethod.PUT, "/api/v1/admin/access", Map.of("users", List.of(Map.of("name", "lena", "email", "lena@example.org"))))
                    .status()).isEqualTo(200);
            assertThat(viewer(HttpMethod.PUT, "/api/v1/admin/access").status()).isEqualTo(403);
            assertThat(call("lena", "First-Pass-1234", HttpMethod.GET, "/api/v1/me", null).body().path("fullName").asString())
                    .as("the top bar shows the full name").isEqualTo("Lena Park");
            Res list = admin(HttpMethod.GET, "/api/v1/admin/users", null);
            var lena = list.body().path("users").valueStream().filter(u -> "lena".equals(u.path("name").asString())).findFirst().orElseThrow();
            assertThat(lena.path("fullName").asString()).isEqualTo("Lena Park");
            assertThat(lena.path("email").asString()).isEqualTo("lena@example.org");
            assertThat(lena.path("lastSignIn").isNull()).as("signed in once").isFalse();
            assertThat(list.body().path("builtIn").get(0).path("lastSignIn").isNull()).as("the built-in admin signed in").isFalse();
            assertThat(auditFiles()).contains("user lena email").doesNotContain("lena@example.org");
        } finally {
            admin(HttpMethod.DELETE, "/api/v1/admin/users/lena", null);
        }
    }

    @Test
    void administratorsExportAndImportUsersWithASimulationFirst() throws Exception {
        admin(HttpMethod.DELETE, "/api/v1/admin/users/imp.one", null);   // left by an earlier run of the tests
        assertThat(viewer(HttpMethod.GET, "/api/v1/admin/users/export").status()).isEqualTo(403);
        EntityExchangeResult<String> csv = rest.get().uri("/api/v1/admin/users/export").headers(h -> h.setBasicAuth("admin", ADMIN_PWD))
                .exchange().returnResult(String.class);
        assertThat(csv.getStatus().value()).isEqualTo(200);
        assertThat(csv.getResponseHeaders().getFirst("Content-Disposition")).contains("attachment").contains(".csv");
        assertThat(csv.getResponseBody()).contains("user,full name,email,roles,on").doesNotContain("bcrypt");

        String file = "user,full name,roles\nimp.one,Imported One,operator\n";
        assertThat(viewer(HttpMethod.POST, "/api/v1/admin/users/import").status()).isEqualTo(403);
        Res sim = admin(HttpMethod.POST, "/api/v1/admin/users/import", Map.of("csv", file, "password", "First-Pass-1234", "apply", false));
        assertThat(sim.status()).isEqualTo(200);
        assertThat(sim.body().path("lines").get(0).path("action").asString()).isEqualTo("ADD");
        assertThat(sim.body().path("canApply").asBoolean()).isTrue();
        assertThat(admin(HttpMethod.GET, "/api/v1/admin/users", null).body().toString()).as("a simulation adds nobody").doesNotContain("imp.one");
        try {
            Res done = admin(HttpMethod.POST, "/api/v1/admin/users/import", Map.of("csv", file, "password", "First-Pass-1234", "apply", true));
            assertThat(done.status()).isEqualTo(200);
            assertThat(admin(HttpMethod.GET, "/api/v1/admin/users", null).body().toString()).contains("imp.one").contains("Imported One");
            assertThat(admin(HttpMethod.POST, "/api/v1/admin/users/import", Map.of("csv", file, "password", "x", "apply", true)).status())
                    .as("nothing left to import").isEqualTo(400);
            assertThat(auditFiles()).contains("admin exported the users").contains("admin imported users: added imp.one");
        } finally {
            admin(HttpMethod.DELETE, "/api/v1/admin/users/imp.one", null);
        }
    }

    /** Signs in on the sign-in page's form: the session cookie (JSESSIONID=...). */
    private String signIn(HttpClient http, String user, String pwd) throws Exception {
        String form = "username=" + URLEncoder.encode(user, StandardCharsets.UTF_8) + "&password=" + URLEncoder.encode(pwd, StandardCharsets.UTF_8);
        HttpResponse<String> in = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/login/direct"))
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(in.headers().firstValue("Location").orElse("")).doesNotContain("error");
        return in.headers().allValues("Set-Cookie").stream().filter(c -> c.startsWith("JSESSIONID=")).findFirst().orElseThrow().split(";")[0];
    }

    /** The status of a GET made by the page with the session cookie. */
    private int withSession(HttpClient http, String cookie, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Cookie", cookie)
                .header("X-Requested-With", "XMLHttpRequest").build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    /**
     * Changes to a named user apply to a session already open, at its next call: a role taken away is refused at once
     * (the other role still works), and a new password chosen by an administrator or deleting the user signs them out.
     */
    @Test
    void changesToAUserApplyToTheirOpenSessionAtOnce() throws Exception {
        admin(HttpMethod.DELETE, "/api/v1/admin/users/sam", null);
        admin(HttpMethod.POST, "/api/v1/admin/users", Map.of("name", "sam", "roles", List.of("admin", "operator"), "password", "first"));
        call("sam", "first", HttpMethod.POST, "/api/v1/me/password", Map.of("current", "first", "password", "Second-Pass-5678"));
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        try {
            String cookie = signIn(http, "sam", "Second-Pass-5678");
            assertThat(withSession(http, cookie, "/api/v1/admin/users")).isEqualTo(200);
            assertThat(withSession(http, cookie, "/api/v1/control")).isEqualTo(200);

            assertThat(admin(HttpMethod.PUT, "/api/v1/admin/users/sam", Map.of("roles", List.of("operator"))).status()).isEqualTo(200);
            assertThat(withSession(http, cookie, "/api/v1/admin/users")).as("role taken away").isEqualTo(403);
            assertThat(withSession(http, cookie, "/api/v1/control")).as("role kept").isEqualTo(200);

            assertThat(admin(HttpMethod.POST, "/api/v1/admin/users/sam/password", Map.of("password", "Reset-Pass-9012")).status()).isEqualTo(200);
            assertThat(withSession(http, cookie, "/api/v1/me")).as("password reset").isEqualTo(401);

            String again = signIn(http, "sam", "Reset-Pass-9012");
            assertThat(withSession(http, again, "/api/v1/me")).isEqualTo(200);
            assertThat(admin(HttpMethod.DELETE, "/api/v1/admin/users/sam", null).status()).isEqualTo(200);
            assertThat(withSession(http, again, "/api/v1/me")).as("user deleted").isEqualTo(401);
        } finally {
            admin(HttpMethod.DELETE, "/api/v1/admin/users/sam", null);
        }
    }

    @Test
    void aNamedUserChangesThePasswordAnAdministratorChose() throws Exception {
        admin(HttpMethod.DELETE, "/api/v1/admin/users/jane", null);   // left by an earlier run of the tests (the home folder is kept)
        Res added = admin(HttpMethod.POST, "/api/v1/admin/users", Map.of("name", "jane", "roles", List.of("viewer"), "password", "First-Pass-1234"));
        assertThat(added.status()).isEqualTo(200);
        assertThat(added.body().has("passwordHash")).isFalse();
        assertThat(viewer(HttpMethod.POST, "/api/v1/admin/users").status()).isEqualTo(403);

        Res blocked = call("jane", "First-Pass-1234", HttpMethod.GET, "/api/v1/fleet", null);
        assertThat(blocked.status()).isEqualTo(403);
        assertThat(blocked.body().path("passwordChange").asBoolean()).isTrue();
        assertThat(call("jane", "First-Pass-1234", HttpMethod.GET, "/api/v1/me", null).body().path("mustChangePassword").asBoolean()).isTrue();

        Res changed = call("jane", "First-Pass-1234", HttpMethod.POST, "/api/v1/me/password",
                Map.of("current", "First-Pass-1234", "password", "Second-Pass-5678"));
        assertThat(changed.status()).isEqualTo(200);
        assertThat(call("jane", "Second-Pass-5678", HttpMethod.GET, "/api/v1/fleet", null).status()).isEqualTo(200);
        assertThat(call("jane", "First-Pass-1234", HttpMethod.GET, "/api/v1/fleet", null).status()).isEqualTo(401);
        assertThat(Files.readString(config.get().secretsDir().resolve("users.json"))).doesNotContain("Second-Pass-5678");

        assertThat(admin(HttpMethod.DELETE, "/api/v1/admin/users/jane", null).status()).isEqualTo(200);
        assertThat(auditFiles()).contains("admin added user jane").contains("jane changed their own password").contains("admin deleted user jane");
    }

    @Test
    void permissionsHideOrLockAreasOnTheServerToo() throws Exception {
        Res set = admin(HttpMethod.PUT, "/api/v1/admin/permissions", Map.of("roles", Map.of("viewer", Map.of("events", "hidden"), "admin", Map.of("config-ai", "ro"))));
        assertThat(set.status()).isEqualTo(200);
        try {
            assertThat(viewer(HttpMethod.GET, "/api/v1/events").status()).isEqualTo(403);
            assertThat(viewer(HttpMethod.GET, "/api/v1/events").body().path("error").asString()).contains("Events is not available for your role");
            assertThat(viewer(HttpMethod.GET, "/api/v1/fleet").status()).isEqualTo(200);
            assertThat(viewer(HttpMethod.GET, "/api/v1/me").body().path("areas").path("events").asString()).isEqualTo("hidden");
            Res locked = admin(HttpMethod.PUT, "/api/v1/config/values", Map.of("obs.ai.llm.model", "other"));
            assertThat(locked.status()).isEqualTo(403);
            assertThat(locked.body().path("error").asString()).contains("read-only for your role");
            Res tooMuch = admin(HttpMethod.PUT, "/api/v1/admin/permissions", Map.of("roles", Map.of("viewer", Map.of("events", "rw"))));
            assertThat(tooMuch.status()).isEqualTo(400);
            assertThat(tooMuch.body().path("error").asString()).contains("at most read-only");
        } finally {
            assertThat(admin(HttpMethod.POST, "/api/v1/admin/permissions/reset", null).status()).isEqualTo(200);
        }
        assertThat(viewer(HttpMethod.GET, "/api/v1/events").status()).isEqualTo(200);
        assertThat(auditFiles()).contains("admin changed permissions");
    }

    @Test
    void administratorsSeeTheLogsAndDownloadingThemIsAPermission() throws Exception {
        // the EBX logs: administrators and operators by default, not viewers; the control plane stays the operators'
        assertThat(admin(HttpMethod.GET, "/api/v1/control/logs/it?lines=100", null).status()).isEqualTo(200);
        assertThat(admin(HttpMethod.GET, "/api/v1/control", null).status()).isEqualTo(403);
        assertThat(viewer(HttpMethod.GET, "/api/v1/control/logs/it").status()).isEqualTo(403);
        assertThat(admin(HttpMethod.GET, "/api/v1/me", null).body().path("areas").path("logs").asString()).isEqualTo("ro");
        Res one = admin(HttpMethod.GET, "/api/v1/control/logs/it?only=kernel", null);
        assertThat(one.body().has("server")).isFalse();
        assertThat(one.body().path("kernel").path("lines").toString()).contains("kernel line 2");
        Res found = admin(HttpMethod.GET, "/api/v1/control/logs/it/search?which=kernel&q=KERNEL", null);
        assertThat(found.status()).isEqualTo(200);
        assertThat(found.body().path("lines").toString()).contains("kernel line 1", "kernel line 2");
        assertThat(found.body().path("total").asInt()).isEqualTo(2);
        assertThat(found.body().toString()).doesNotContain(dir.toString().replace('\\', '/'));
        assertThat(viewer(HttpMethod.GET, "/api/v1/control/logs/it/search?which=kernel&q=line").status()).isEqualTo(403);
        // downloading logs: administrators only by default, for the EBX logs and this service's logs alike
        Res refused = operator(HttpMethod.POST, "/api/v1/control/logs/it/archive?logs=critical", null);
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.body().path("error").asString()).contains("Downloading logs is not allowed for your role");
        assertThat(operator(HttpMethod.GET, "/api/v1/service/logs/info?days=0", null).status()).isEqualTo(403);
        assertThat(admin(HttpMethod.PUT, "/api/v1/admin/permissions", Map.of("roles", Map.of("operator", Map.of("log-download", "ro")))).status())
                .as("allowed or not, nothing in between").isEqualTo(400);
        assertThat(admin(HttpMethod.PUT, "/api/v1/admin/permissions", Map.of("roles", Map.of("operator", Map.of("log-download", "rw")))).status()).isEqualTo(200);
        try {
            assertThat(operator(HttpMethod.GET, "/api/v1/service/logs/info?days=0", null).status()).isEqualTo(200);
            zipAsOperator();
        } finally {
            assertThat(admin(HttpMethod.POST, "/api/v1/admin/permissions/reset", null).status()).isEqualTo(200);
        }
    }

    private void zipAsOperator() throws Exception {
        Res made = operator(HttpMethod.POST, "/api/v1/control/logs/it/archive?logs=critical", null);
        assertThat(made.status()).isEqualTo(200);
        assertThat(made.body().toString()).doesNotContain(dir.toString().replace('\\', '/')).doesNotContain(dir.toString());
        String job = made.body().path("id").asString();
        JsonNode ready = made.body();
        for (int i = 0; i < 100 && !"ready".equals(ready.path("state").asString()); i++) {
            Thread.sleep(100);
            ready = operator(HttpMethod.GET, "/api/v1/control/logs/it/archive/" + job, null).body();
        }
        assertThat(ready.path("state").asString()).isEqualTo("ready");
        assertThat(ready.path("download").asString()).isEqualTo("api/v1/control/logs/it/archive/" + job + "/download");
        EntityExchangeResult<byte[]> zip = rest.get().uri("/" + ready.path("download").asString())
                .headers(h -> h.setBasicAuth("operator", OPERATOR_PWD)).exchange().returnResult(byte[].class);
        assertThat(zip.getStatus().value()).isEqualTo(200);
        assertThat(zip.getResponseBody()).startsWith((byte) 'P', (byte) 'K');
    }

    /** Before single sign-on is switched off, an administrator tests a built-in sign-in; it is checked without signing in. */
    @Test
    void aBuiltInSignInIsTestedWithoutSigningIn() {
        String path = "/api/v1/admin/sso/test-direct";
        assertThat(viewer(HttpMethod.POST, path).status()).isEqualTo(403);
        Res wrong = admin(HttpMethod.POST, path, Map.of("user", "admin", "password", "not-it"));
        assertThat(wrong.status()).isEqualTo(200);
        assertThat(wrong.body().path("directTested").asBoolean()).isFalse();
        assertThat(wrong.body().path("directTest").path("reason").asText()).isEqualTo("wrong user name or password");
        Res notAdmin = admin(HttpMethod.POST, path, Map.of("user", "viewer", "password", VIEWER_PWD));
        assertThat(notAdmin.body().path("directTested").asBoolean()).isFalse();
        assertThat(notAdmin.body().path("directTest").path("reason").asText()).contains("not an administrator");
        Res ok = admin(HttpMethod.POST, path, Map.of("user", "admin", "password", ADMIN_PWD));
        assertThat(ok.body().path("directTested").asBoolean()).isTrue();
        assertThat(ok.body().path("builtIn").asBoolean()).isTrue();
        assertThat(ok.body().toString()).doesNotContain(ADMIN_PWD);
        assertThat(admin(HttpMethod.POST, path, Map.of("user", "admin")).status()).isEqualTo(400);
    }

    @Test
    void theServiceStatusBarIsForAdministratorsAndOperatorsOnly() {
        assertThat(viewer(HttpMethod.GET, "/api/v1/service/status").status()).isEqualTo(403);
        assertThat(viewer(HttpMethod.GET, "/api/v1/service/logs/info?days=1").status()).isEqualTo(403);
        Res op = operator(HttpMethod.GET, "/api/v1/service/status", null);
        assertThat(op.status()).isEqualTo(200);
        assertThat(op.body().path("heapUsedMb").asLong()).isPositive();
        assertThat(op.body().path("threads").asInt()).isPositive();
        assertThat(op.body().has("diskFreeMb")).isTrue();
        assertThat(op.body().toString()).doesNotContain(dir.toString().replace('\\', '/')).doesNotContain(dir.toString());
        assertThat(admin(HttpMethod.GET, "/api/v1/service/logs/info?days=0", null).status()).isEqualTo(200);
        assertThat(operator(HttpMethod.GET, "/api/v1/service/logs/info?days=0", null).status()).as("downloading logs: administrators by default").isEqualTo(403);
        assertThat(admin(HttpMethod.GET, "/api/v1/admin/service/status", null).status()).isNotEqualTo(200);
    }

    @Test
    void aHiddenConfigurationPaneIsLeftOutOfTheSettingsSummary() {
        assertThat(viewer(HttpMethod.GET, "/api/v1/config").body().path("instances").path(0).path("serverType").asString()).isNotBlank();
        Res set = admin(HttpMethod.PUT, "/api/v1/admin/permissions", Map.of("roles", Map.of("viewer", Map.of("config-envs", "hidden", "config-ai", "hidden"))));
        assertThat(set.status()).isEqualTo(200);
        try {
            JsonNode cfg = viewer(HttpMethod.GET, "/api/v1/config").body();
            assertThat(cfg.path("instances").path(0).path("id").asString()).isEqualTo("it");
            assertThat(cfg.path("instances").path(0).path("serverType").isNull()).isTrue();
            assertThat(cfg.path("ai").path("provider").isNull()).isTrue();
            assertThat(cfg.path("thresholds").isObject()).isTrue();
            JsonNode full = admin(HttpMethod.GET, "/api/v1/config", null).body();
            assertThat(full.path("instances").path(0).path("baseUrl").asString()).isNotBlank();
        } finally {
            assertThat(admin(HttpMethod.POST, "/api/v1/admin/permissions/reset", null).status()).isEqualTo(200);
        }
    }

    @Test
    void severalChangesAreSavedAtOnceOrNoneWhenOneIsRefused() throws Exception {
        admin(HttpMethod.DELETE, "/api/v1/admin/users/omar", null);
        assertThat(admin(HttpMethod.POST, "/api/v1/admin/users", Map.of("name", "omar", "roles", List.of("viewer"), "password", "welcome")).status())
                .as("an administrator may set a simple first password").isEqualTo(200);
        Res refused = admin(HttpMethod.PUT, "/api/v1/admin/access", Map.of(
                "users", List.of(Map.of("name", "omar", "roles", List.of("operator"))),
                "permissions", Map.of("viewer", Map.of("events", "rw"))));
        assertThat(refused.status()).isEqualTo(400);
        JsonNode omar = admin(HttpMethod.GET, "/api/v1/admin/users", null).body().path("users").valueStream()
                .filter(u -> "omar".equals(u.path("name").asString())).findFirst().orElseThrow();
        assertThat(omar.path("roles").toString()).as("nothing saved").isEqualTo("[\"viewer\"]");
        try {
            Res saved = admin(HttpMethod.PUT, "/api/v1/admin/access", Map.of(
                    "users", List.of(Map.of("name", "omar", "roles", List.of("operator", "viewer"))),
                    "permissions", Map.of("viewer", Map.of("events", "hidden"))));
            assertThat(saved.status()).isEqualTo(200);
            assertThat(viewer(HttpMethod.GET, "/api/v1/events").status()).isEqualTo(403);
        } finally {
            admin(HttpMethod.POST, "/api/v1/admin/permissions/reset", null);
            admin(HttpMethod.DELETE, "/api/v1/admin/users/omar", null);
        }
    }

    @Test
    void aPersonWithSeveralRolesMayDoWhatEachAllows() throws Exception {
        admin(HttpMethod.DELETE, "/api/v1/admin/users/dana", null);
        admin(HttpMethod.DELETE, "/api/v1/admin/users/vic", null);
        admin(HttpMethod.POST, "/api/v1/admin/users", Map.of("name", "dana", "roles", List.of("admin", "operator"), "password", "first"));
        admin(HttpMethod.POST, "/api/v1/admin/users", Map.of("name", "vic", "roles", List.of("operator"), "password", "first"));
        call("dana", "first", HttpMethod.POST, "/api/v1/me/password", Map.of("current", "first", "password", "Second-Pass-5678"));
        call("vic", "first", HttpMethod.POST, "/api/v1/me/password", Map.of("current", "first", "password", "Third-Pass-9012"));
        try {
            assertThat(call("dana", "Second-Pass-5678", HttpMethod.GET, "/api/v1/control", null).status()).as("operator part").isEqualTo(200);
            assertThat(call("dana", "Second-Pass-5678", HttpMethod.GET, "/api/v1/admin/users", null).status()).as("administrator part").isEqualTo(200);
            assertThat(call("vic", "Third-Pass-9012", HttpMethod.GET, "/api/v1/admin/users", null).status()).isEqualTo(403);
            // hidden from operators, still shown to viewers: an operator is not also a viewer
            admin(HttpMethod.PUT, "/api/v1/admin/permissions", Map.of("roles", Map.of("operator", Map.of("events", "hidden"))));
            assertThat(call("vic", "Third-Pass-9012", HttpMethod.GET, "/api/v1/events", null).status()).isEqualTo(403);
            assertThat(viewer(HttpMethod.GET, "/api/v1/events").status()).isEqualTo(200);
            JsonNode roles = call("vic", "Third-Pass-9012", HttpMethod.GET, "/api/v1/me", null).body().path("roles");
            assertThat(roles.toString()).contains("ROLE_OPERATOR").doesNotContain("ROLE_VIEWER");

            // secure rules: nobody is asked to change the password they have (a named user, the built-in admin), but a new one follows them
            assertThat(call("dana", "Second-Pass-5678", HttpMethod.PUT, "/api/v1/config/values", Map.of("obs.security.password-policy", "secure")).status()).isEqualTo(200);
            assertThat(viewer(HttpMethod.GET, "/api/v1/fleet").status()).isEqualTo(200);
            assertThat(viewer(HttpMethod.GET, "/api/v1/me").body().path("mustChangePassword").asBoolean()).isFalse();
            assertThat(admin(HttpMethod.GET, "/api/v1/fleet", null).status()).isEqualTo(200);
            assertThat(admin(HttpMethod.GET, "/api/v1/me", null).body().path("mustChangePassword").asBoolean()).isFalse();
            assertThat(call("viewer", VIEWER_PWD, HttpMethod.POST, "/api/v1/me/password", Map.of("current", VIEWER_PWD, "password", "simple")).status()).isEqualTo(400);
        } finally {
            call("dana", "Second-Pass-5678", HttpMethod.PUT, "/api/v1/config/values", Map.of("obs.security.password-policy", "lite"));
            admin(HttpMethod.POST, "/api/v1/admin/permissions/reset", null);
            admin(HttpMethod.DELETE, "/api/v1/admin/users/dana", null);
            admin(HttpMethod.DELETE, "/api/v1/admin/users/vic", null);
        }
        assertThat(viewer(HttpMethod.GET, "/api/v1/fleet").status()).isEqualTo(200);
    }

    @Test
    void anActionIsDuplicatedWithItsTokenAndItsRunIsFollowedLineByLine() throws Exception {
        Map<String, Object> ci = Map.of("label", "CI", "environment", "it", "kind", "pipeline", "type", "jenkins",
                "url", "https://jenkins.company.com", "pipeline", "ebx/deploy", "user", "ci", "token", "abc-token-123");
        try {
            assertThat(admin(HttpMethod.PUT, "/api/v1/admin/control/actions/ci", ci).status()).isEqualTo(200);
            Map<String, Object> copy = new HashMap<>(ci);
            copy.put("token", "");
            copy.put("copyOf", "ci");
            JsonNode after = admin(HttpMethod.PUT, "/api/v1/admin/control/actions/ci-copy", copy).body();
            JsonNode dup = null;
            for (JsonNode a : after.path("actions")) {
                if ("ci-copy".equals(a.path("id").asString())) {
                    dup = a;
                }
            }
            assertThat(dup).isNotNull();
            assertThat(dup.path("token").isNull()).as("the token was copied, and is not shown").isFalse();
            assertThat(dup.path("problems").size()).isZero();
            assertThat(after.toString()).doesNotContain("abc-token-123");

            String id = operator(HttpMethod.POST, "/api/v1/control/actions/build/run", Map.of("reason", "terminal test", "confirm", "yes")).body().path("id").asString();
            long since = 0;
            StringBuilder seen = new StringBuilder();
            String state = "RUNNING";
            for (int i = 0; i < 200 && List.of("RUNNING", "WAITING").contains(state); i++) {
                JsonNode o = operator(HttpMethod.GET, "/api/v1/control/runs/" + id + "/output?since=" + since, null).body();
                o.path("lines").forEach(l -> seen.append(l.asString()).append('\n'));
                since = o.path("total").asLong();
                state = o.path("state").asString();
                Thread.sleep(100);
            }
            assertThat(seen.toString()).contains("$ ").containsIgnoringCase("version");
            assertThat(operator(HttpMethod.GET, "/api/v1/control/runs/" + id + "/output?since=" + since, null).body().path("lines").size()).isZero();
            assertThat(operator(HttpMethod.GET, "/api/v1/control", null).body().path("runs").get(0).path("output").size())
                    .as("the list of runs does not carry the output").isZero();
            Res both = operator(HttpMethod.GET, "/api/v1/control/logs/it", null);
            assertThat(both.status()).isEqualTo(200);
            assertThat(both.body().path("kernel").path("lines").toString()).as("the EBX log folder of these settings").contains("kernel line 2");
            assertThat(both.body().path("server").path("missing").asString()).contains("application-server log folder");
            assertThat(viewer(HttpMethod.GET, "/api/v1/control/logs/it").status()).isEqualTo(403);
            assertThat(operator(HttpMethod.GET, "/api/v1/control/logs/nowhere", null).status()).isEqualTo(404);
        } finally {
            admin(HttpMethod.DELETE, "/api/v1/admin/control/actions/ci-copy", null);
            admin(HttpMethod.DELETE, "/api/v1/admin/control/actions/ci", null);
        }
    }

    @Test
    void diagnosticsRunInTheBackgroundForAdministratorsOnly() {
        String jobs = "/api/v1/admin/diagnostics/it/jobs";
        assertThat(viewer(HttpMethod.POST, jobs + "?kind=thread-analysis").status()).isEqualTo(403);
        assertThat(operator(HttpMethod.POST, jobs + "?kind=thread-analysis", null).status()).isEqualTo(403);
        assertThat(call(null, null, HttpMethod.GET, jobs, null).status()).isEqualTo(401);
        assertThat(admin(HttpMethod.POST, jobs + "?kind=kill-thread", null).status()).isEqualTo(400);
        Res noJmx = admin(HttpMethod.POST, jobs + "?kind=thread-analysis", null);
        assertThat(noJmx.status()).as("JMX is off for this environment: refused at once, nothing queued").isEqualTo(409);
        assertThat(noJmx.body().path("error").asString()).contains("JMX");
        Res list = admin(HttpMethod.GET, jobs, null);
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.body().size()).isZero();
    }
}
