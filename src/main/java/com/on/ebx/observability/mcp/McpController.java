package com.on.ebx.observability.mcp;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.security.LoginThrottle;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP server (Streamable HTTP transport, JSON responses) so Claude,
 * Copilot, ChatGPT or any MCP client can ask about EBX health.
 * Each client authenticates with its own bearer token.
 */
@RestController
@RequestMapping("${obs.ai.mcp.path:/mcp}")
public class McpController {

    private static final Logger LOG = LoggerFactory.getLogger(McpController.class);
    private static final List<String> VERSIONS = List.of("2025-06-18", "2025-03-26", "2024-11-05");

    private final ConfigService config;
    private final SecretResolver secrets;
    private final McpTools tools;
    private final ObjectMapper mapper;
    private final LoginThrottle throttle;

    public McpController(ConfigService config, SecretResolver secrets, McpTools tools, ObjectMapper mapper, LoginThrottle throttle) {
        this.config = config;
        this.secrets = secrets;
        this.tools = tools;
        this.mapper = mapper;
        this.throttle = throttle;
    }

    @GetMapping
    public ResponseEntity<String> get() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body("This MCP server answers POST requests with JSON.");
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> post(@RequestBody JsonNode body, HttpServletRequest request) {
        ObsConfig.Mcp mcp = config.get().getAi().getMcp();
        if (!mcp.isEnabled()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        // wrong tokens count like wrong passwords: after 10 from one address, it waits 15 minutes
        String ip = request.getRemoteAddr();
        if (throttle.blocked(ip)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "900")
                    .body(Map.of("error", "Too many wrong tokens from this address; try again in 15 minutes."));
        }
        String client = authenticate(request.getHeader("Authorization"), mcp);
        if (client == null) {
            throttle.recordFailure(ip);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header("WWW-Authenticate", "Bearer")
                    .body(Map.of("error", "A valid MCP client token is required"));
        }
        if (body.isArray()) {
            ArrayNode out = mapper.createArrayNode();
            for (JsonNode msg : body) {
                ObjectNode r = handle(msg, client);
                if (r != null) {
                    out.add(r);
                }
            }
            return out.isEmpty() ? ResponseEntity.accepted().build() : ResponseEntity.ok(out);
        }
        ObjectNode r = handle(body, client);
        return r == null ? ResponseEntity.accepted().build() : ResponseEntity.ok(r);
    }

    private ObjectNode handle(JsonNode msg, String client) {
        JsonNode id = msg.get("id");
        String method = msg.path("method").asString("");
        JsonNode params = msg.path("params");
        if (id == null || id.isNull()) {
            // notification (for example notifications/initialized) or a response; nothing to send back
            return null;
        }
        try {
            Object result = switch (method) {
                case "initialize" -> initialize(params);
                case "ping" -> Map.of();
                case "tools/list" -> Map.of("tools", tools.list());
                case "tools/call" -> callTool(params, client);
                case "resources/list" -> Map.of("resources", tools.resources());
                case "resources/templates/list" -> Map.of("resourceTemplates", tools.resourceTemplates());
                case "resources/read" -> {
                    String uri = params.path("uri").asString();
                    String json = mapper.writeValueAsString(tools.readResource(uri));
                    yield Map.of("contents", List.of(Map.of("uri", uri, "mimeType", "application/json", "text", json)));
                }
                case "prompts/list" -> Map.of("prompts", tools.prompts());
                case "prompts/get" -> tools.prompt(params.path("name").asString(), params.path("arguments"));
                default -> null;
            };
            if (result == null) {
                return error(id, -32601, "Method not found: " + method);
            }
            ObjectNode r = mapper.createObjectNode();
            r.put("jsonrpc", "2.0");
            r.set("id", id);
            r.set("result", mapper.valueToTree(result));
            return r;
        } catch (IllegalArgumentException e) {
            return error(id, -32602, e.getMessage());
        } catch (Exception e) {
            LOG.warn("MCP {} failed: {}", method, e.getMessage());
            return error(id, -32603, "Internal error: " + e.getMessage());
        }
    }

    private Map<String, Object> initialize(JsonNode params) {
        String requested = params.path("protocolVersion").asString("");
        Map<String, Object> caps = new LinkedHashMap<>();
        caps.put("tools", Map.of("listChanged", false));
        caps.put("resources", Map.of("listChanged", false, "subscribe", false));
        caps.put("prompts", Map.of("listChanged", false));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("protocolVersion", VERSIONS.contains(requested) ? requested : VERSIONS.get(0));
        out.put("capabilities", caps);
        // the version from the jar's manifest (pom.xml); "development" when run from the IDE
        String version = McpController.class.getPackage().getImplementationVersion();
        out.put("serverInfo", Map.of("name", "ebx-data-observability", "version", version == null ? "development" : version));
        out.put("instructions", "Read-only observability for ON EBX environments. Start with get_fleet_status, "
                + "then list_alerts and explain_alert. Known issues are excluded from alerts; list_ignore_rules shows them.");
        return out;
    }

    private Map<String, Object> callTool(JsonNode params, String client) {
        String name = params.path("name").asString();
        JsonNode args = params.path("arguments");
        try {
            Object value = tools.call(name, args, client);
            String text = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(value);
            LOG.info("MCP tool {} called by {}", name, client);
            return Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", false);
        } catch (Exception e) {
            return Map.of("content", List.of(Map.of("type", "text", "text", "Error: " + e.getMessage())), "isError", true);
        }
    }

    private String authenticate(String header, ObsConfig.Mcp mcp) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        byte[] presented = header.substring(7).trim().getBytes(StandardCharsets.UTF_8);
        for (ObsConfig.McpToken t : mcp.getTokens()) {
            String expected = secrets.resolve(t.getToken());
            // a token shorter than the minimum is never accepted (Configuration shows it as an error)
            if (expected != null && expected.trim().length() >= ObsConfig.MIN_TOKEN_LENGTH
                    && MessageDigest.isEqual(presented, expected.trim().getBytes(StandardCharsets.UTF_8))) {
                return t.getClient() == null ? "mcp-client" : t.getClient();
            }
        }
        return null;
    }

    private ObjectNode error(JsonNode id, int code, String message) {
        ObjectNode r = mapper.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", id);
        ObjectNode e = r.putObject("error");
        e.put("code", code);
        e.put("message", message == null ? "error" : message);
        return r;
    }
}
