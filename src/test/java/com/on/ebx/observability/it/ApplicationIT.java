package com.on.ebx.observability.it;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.harness.FakeEbx;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The whole service started on a random port against the fake EBX:
 * security roles, the report API, configuration changes, Prometheus and MCP.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
class ApplicationIT {

    static final String ADMIN_PWD = "admin-secret";
    static final String VIEWER_PWD = "viewer-secret";
    static final String MCP_TOKEN = "mcp-test-token-0123456789";

    static FakeEbx ebx;
    static Path dir;

    @Autowired
    TestRestTemplate rest;

    final ObjectMapper mapper = new ObjectMapper();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) throws Exception {
        ebx = new FakeEbx();
        dir = Files.createTempDirectory("obs-it");
        Files.writeString(dir.resolve("ebx.txt"), FakeEbx.PASSWORD);
        Files.writeString(dir.resolve("admin.txt"), ADMIN_PWD);
        Files.writeString(dir.resolve("viewer.txt"), VIEWER_PWD);
        Files.writeString(dir.resolve("mcp.txt"), MCP_TOKEN);
        String d = dir.toString().replace('\\', '/');
        Path file = dir.resolve("ebx-data-observability.properties");
        Files.writeString(file, String.join("\n",
                "# integration test configuration",
                "obs.edition=full",
                "obs.home=" + d + "/home",
                "obs.interval=1h",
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
                "obs.security.viewer.user=viewer",
                "obs.security.viewer.password=file:" + d + "/viewer.txt",
                "obs.ai.mcp.enabled=true",
                "obs.ai.mcp.tokens[0].client=it-client",
                "obs.ai.mcp.tokens[0].token=file:" + d + "/mcp.txt",
                "obs.ai.mcp.write-tools=true",
                ""));
        registry.add("OBS_CONFIG", file::toString);
    }

    @AfterAll
    static void stop() {
        ebx.close();
    }

    private TestRestTemplate admin() {
        return rest.withBasicAuth("admin", ADMIN_PWD);
    }

    private TestRestTemplate viewer() {
        return rest.withBasicAuth("viewer", VIEWER_PWD);
    }

    @Test
    void healthIsOpenAndApiNeedsALogin() {
        assertThat(rest.getForEntity("/actuator/health", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/api/v1/fleet", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(viewer().getForEntity("/api/v1/fleet", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(viewer().postForEntity("/api/v1/collect", null, String.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void checkNowFillsTheReportAndPrometheus() throws Exception {
        assertThat(admin().postForEntity("/api/v1/collect", null, String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode fleet = mapper.readTree(viewer().getForObject("/api/v1/fleet", String.class));
        JsonNode it = fleet.path("instances").get(0);
        assertThat(it.path("id").asString()).isEqualTo("it");
        assertThat(it.path("health").path("status").asString()).isEqualTo("UP");
        assertThat(it.path("checks").get(0).path("rows").asLong()).isEqualTo(1250L);
        assertThat(it.path("overall").asString()).isEqualTo("OK");
        String prometheus = rest.getForObject("/actuator/prometheus", String.class);
        assertThat(prometheus).contains("ebx_obs_up").contains("instance=\"it\"");
    }

    @Test
    void knownIssueRulesAddSearchRemove() throws Exception {
        Map<String, Object> rule = Map.of("text", "Benchmark properties file is not found", "owner", "it",
                "reason", "add-on not licensed in tests", "expires", LocalDate.now().plusDays(30).toString());
        ResponseEntity<String> added = admin().postForEntity("/api/v1/ignore-rules", rule, String.class);
        assertThat(added.getStatusCode()).isEqualTo(HttpStatus.OK);
        String id = mapper.readTree(added.getBody()).path("id").asString();
        JsonNode list = mapper.readTree(viewer().getForObject("/api/v1/ignore-rules?q=benchmark", String.class));
        assertThat(list.path("rules").get(0).path("id").asString()).isEqualTo(id);

        ResponseEntity<String> bad = admin().postForEntity("/api/v1/ignore-rules",
                Map.of("text", ".*", "type", "regex", "owner", "it", "reason", "x", "expires", LocalDate.now().plusDays(1).toString()), String.class);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        admin().delete("/api/v1/ignore-rules/" + id);
        JsonNode after = mapper.readTree(viewer().getForObject("/api/v1/ignore-rules?q=benchmark", String.class));
        assertThat(after.path("rules")).isEmpty();
        assertThat(Files.readString(dir.resolve("ebx-data-observability.properties"))).contains("# integration test configuration");
    }

    @Test
    void editionSwitchesBetweenLiteAndFull() throws Exception {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> r = admin().exchange("/api/v1/config/edition", HttpMethod.PUT,
                new HttpEntity<>("{\"edition\":\"lite\"}", h), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode cfg = mapper.readTree(admin().getForObject("/api/v1/config", String.class));
        assertThat(cfg.path("edition").asString()).isEqualTo("lite");
        assertThat(cfg.path("full").path("active").asBoolean()).isFalse();

        admin().exchange("/api/v1/config/edition", HttpMethod.PUT, new HttpEntity<>("{\"edition\":\"full\"}", h), String.class);
        assertThat(mapper.readTree(admin().getForObject("/api/v1/config", String.class)).path("edition").asString()).isEqualTo("full");

        ResponseEntity<String> bad = admin().exchange("/api/v1/config/edition", HttpMethod.PUT,
                new HttpEntity<>("{\"edition\":\"gold\"}", h), String.class);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private ResponseEntity<String> mcp(String token, String body) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            h.setBearerAuth(token);
        }
        return rest.postForEntity("/mcp", new HttpEntity<>(body, h), String.class);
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
}
