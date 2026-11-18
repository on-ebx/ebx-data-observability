package com.on.ebx.observability.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.observability.ai.SummaryService;
import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.alert.IgnoreRuleService;
import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The tools, resources and prompt offered to AI assistants over MCP.
 * All tools are read-only except propose_ignore_rule, which only records
 * a proposal that an admin approves on the Known issues screen.
 */
@Component
public class McpTools {

    private final ConfigService config;
    private final CollectorService collector;
    private final AlertEngine alerts;
    private final ObsStore store;
    private final IgnoreRuleService ignore;
    private final SummaryService summary;
    private final ObjectMapper mapper;

    public McpTools(ConfigService config, CollectorService collector, AlertEngine alerts, ObsStore store,
                    IgnoreRuleService ignore, SummaryService summary, ObjectMapper mapper) {
        this.config = config;
        this.collector = collector;
        this.alerts = alerts;
        this.store = store;
        this.ignore = ignore;
        this.summary = summary;
        this.mapper = mapper;
    }

    // ---------------------------------------------------------------- tool catalogue
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> t = new ArrayList<>();
        t.add(tool("list_instances", "List the monitored EBX environments (dev, test, stage, uat, prod...) with their overall status.",
                schema(Map.of(), List.of())));
        t.add(tool("get_fleet_status", "Current status of every EBX environment: platform health, repository database, JVM memory and GC (JMX), the application server (Tomcat, JBoss or Liberty), open alerts.",
                schema(Map.of(), List.of())));
        t.add(tool("get_instance_health", "Full latest health snapshot of one EBX environment, including table checks and log counts.",
                schema(Map.of("instance", prop("string", "Environment id, for example prod")), List.of("instance"))));
        t.add(tool("list_alerts", "List alerts. Defaults to open alerts across all environments.",
                schema(Map.of(
                        "status", prop("string", "open | resolved | suppressed | all"),
                        "instance", prop("string", "Optional environment id"),
                        "limit", prop("integer", "Maximum alerts to return (default 50)")), List.of())));
        t.add(tool("explain_alert", "Explain one alert in plain language with related recent errors and the likely next checks.",
                schema(Map.of("alert_id", prop("string", "Alert id from list_alerts")), List.of("alert_id"))));
        t.add(tool("search_events", "Search EBX log events and service events collected by the module.",
                schema(Map.of(
                        "query", prop("string", "Text to search for (case-insensitive)"),
                        "instance", prop("string", "Optional environment id"),
                        "level", prop("string", "Optional: ERROR, WARN, FATAL, INFO"),
                        "hours", prop("integer", "Look-back window in hours (default 24)"),
                        "limit", prop("integer", "Maximum events (default 50)"),
                        "include_ignored", prop("boolean", "Include events matched by known-issue rules")), List.of())));
        t.add(tool("get_table_checks", "Freshness and volume results for the business-critical EBX tables.",
                schema(Map.of("instance", prop("string", "Optional environment id")), List.of())));
        t.add(tool("list_ignore_rules", "List known-issue rules (messages that are recorded but do not alert), with state and expiry.",
                schema(Map.of("query", prop("string", "Optional search text")), List.of())));
        t.add(tool("summarize_status", "Plain-language status summary of one environment or the whole EBX platform.",
                schema(Map.of("instance", prop("string", "Optional environment id")), List.of())));
        if (config.get().getAi().getMcp().isWriteTools()) {
            t.add(tool("propose_ignore_rule", "Propose a known-issue rule. It is NOT applied until an administrator approves it.",
                    schema(Map.of(
                            "text", prop("string", "Text that identifies the known message"),
                            "match_type", prop("string", "contains | exact | regex (default contains)"),
                            "scope", prop("string", "Environment id(s), environment type, or * (default *)"),
                            "source", prop("string", "Optional log file (kernel.log), category, or alert:<rule>"),
                            "action", prop("string", "ignore | downgrade | count-only (default ignore)"),
                            "reason", prop("string", "Why this is a known issue"),
                            "expires", prop("string", "Expiry date yyyy-MM-dd")), List.of("text", "reason", "expires"))));
        }
        return t;
    }

    public Object call(String name, JsonNode a, String client) throws Exception {
        return switch (name) {
            case "list_instances" -> listInstances();
            case "get_fleet_status" -> fleet();
            case "get_instance_health" -> {
                Snapshot s = collector.latest(req(a, "instance"));
                yield s != null ? s : Map.of("error", "No data yet for environment " + req(a, "instance"));
            }
            case "list_alerts" -> {
                String status = opt(a, "status", "open");
                int limit = a.path("limit").asInt(50);
                yield store.alerts("all".equalsIgnoreCase(status) ? null : status, opt(a, "instance", null), limit);
            }
            case "explain_alert" -> summary.explain(req(a, "alert_id"));
            case "search_events" -> store.searchEvents(opt(a, "query", null), opt(a, "instance", null), opt(a, "level", null),
                    a.path("hours").asInt(24), a.path("limit").asInt(50), a.path("include_ignored").asBoolean(false));
            case "get_table_checks" -> tableChecks(opt(a, "instance", null));
            case "list_ignore_rules" -> ignore.list(opt(a, "query", null));
            case "summarize_status" -> summary.summarize(opt(a, "instance", null));
            case "propose_ignore_rule" -> propose(a, client);
            default -> throw new IllegalArgumentException("Unknown tool: " + name);
        };
    }

    private Object listInstances() {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Snapshot> latest = collector.latest();
        for (ObsConfig.Instance in : config.get().getInstances()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", in.getId());
            m.put("environment", in.getEnvironment());
            m.put("baseUrl", in.getBaseUrl());
            m.put("enabled", in.isEnabled());
            Snapshot s = latest.get(in.getId());
            m.put("overall", s == null ? "UNKNOWN" : s.getOverall());
            out.add(m);
        }
        return out;
    }

    public Object fleet() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Snapshot s : collector.latest().values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.getId());
            m.put("environment", s.getEnvironment());
            m.put("overall", s.getOverall());
            m.put("ebx", s.getHealth());
            m.put("database", s.getDatabase());
            m.put("jvm", s.getJvm());
            m.put("appServer", s.getAppServerName());
            m.put("tomcat", s.getTomcat());
            if (s.getDeepDatabase() != null) {
                m.put("databaseDetails", s.getDeepDatabase());
            }
            m.put("edition", s.getEdition());
            m.put("openCritical", s.getOpenCritical());
            if (s.getAlertsOff() != null) {
                m.put("alertsOff", s.getAlertsOff());   // switched off by an administrator: nothing is raised or sent
            }
            m.put("openWarning", s.getOpenWarning());
            m.put("collectedAt", s.getCollectedAt());
            out.add(m);
        }
        return out;
    }

    private Object tableChecks(String instance) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Snapshot s : collector.latest().values()) {
            if (instance == null || s.getId().equalsIgnoreCase(instance)) {
                out.put(s.getId(), s.getChecks());
            }
        }
        return out;
    }

    private Object propose(JsonNode a, String client) throws Exception {
        if (!config.get().getAi().getMcp().isWriteTools()) {
            throw new IllegalStateException("Write tools are turned off (obs.ai.mcp.write-tools=false)");
        }
        ObsConfig.IgnoreRule r = new ObsConfig.IgnoreRule();
        r.getMatch().setText(req(a, "text"));
        r.getMatch().setType(opt(a, "match_type", "contains"));
        r.setScope(opt(a, "scope", "*"));
        r.setSource(opt(a, "source", null));
        r.setAction(opt(a, "action", "ignore"));
        r.setReason(req(a, "reason"));
        r.setExpires(req(a, "expires"));
        r.setOwner("AI proposal (" + client + ")");
        List<String> problems = ignore.check(r);
        if (!problems.isEmpty()) {
            return Map.of("accepted", false, "problems", problems);
        }
        String id = "p-" + UUID.randomUUID().toString().substring(0, 8);
        store.saveProposal(id, client, mapper.writeValueAsString(r));
        return Map.of("accepted", true, "proposalId", id,
                "note", "Recorded as a proposal. An administrator must approve it on the Known issues screen before it takes effect.");
    }

    // ---------------------------------------------------------------- resources and prompts
    public List<Map<String, Object>> resources() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ObsConfig.Instance in : config.get().getInstances()) {
            out.add(Map.of("uri", "ebx-observability://instances/" + in.getId() + "/status",
                    "name", in.getId() + " status",
                    "description", "Latest health snapshot of EBX " + in.getId() + " (" + in.getEnvironment() + ")",
                    "mimeType", "application/json"));
        }
        return out;
    }

    public List<Map<String, Object>> resourceTemplates() {
        return List.of(Map.of("uriTemplate", "ebx-observability://instances/{id}/status",
                "name", "Environment status", "mimeType", "application/json",
                "description", "Latest health snapshot of one EBX environment"));
    }

    public Object readResource(String uri) {
        String prefix = "ebx-observability://instances/";
        if (uri == null || !uri.startsWith(prefix) || !uri.endsWith("/status")) {
            throw new IllegalArgumentException("Unknown resource: " + uri);
        }
        String id = uri.substring(prefix.length(), uri.length() - "/status".length());
        Snapshot s = collector.latest(id);
        if (s == null) {
            throw new IllegalArgumentException("No data for environment " + id);
        }
        return s;
    }

    public List<Map<String, Object>> prompts() {
        return List.of(Map.of("name", "daily-health-brief",
                "description", "A short morning brief on every EBX environment: what is wrong, since when, and what to check first.",
                "arguments", List.of(Map.of("name", "environment", "description", "Optional environment id", "required", false))));
    }

    public Map<String, Object> prompt(String name, JsonNode args) {
        if (!"daily-health-brief".equals(name)) {
            throw new IllegalArgumentException("Unknown prompt: " + name);
        }
        String env = args == null ? null : opt(args, "environment", null);
        String text = "Give me a daily health brief for " + (env == null ? "all EBX environments" : "EBX environment " + env)
                + ". Use get_fleet_status and list_alerts first, then explain_alert for anything critical. "
                + "Group by environment, put production first, and end with the top three actions.";
        return Map.of("description", "Daily EBX health brief",
                "messages", List.of(Map.of("role", "user", "content", Map.of("type", "text", "text", text))));
    }

    public int openAlertCount() {
        return (int) alerts.open().stream().filter(x -> x.getStatus() == Alert.Status.OPEN).count();
    }

    // ---------------------------------------------------------------- helpers
    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("description", description);
        m.put("inputSchema", schema);
        return m;
    }

    private static Map<String, Object> schema(Map<String, Object> props, List<String> required) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("properties", props);
        if (!required.isEmpty()) {
            m.put("required", required);
        }
        return m;
    }

    private static Map<String, Object> prop(String type, String description) {
        return Map.of("type", type, "description", description);
    }

    private static String req(JsonNode a, String field) {
        String v = a == null ? null : a.path(field).asText(null);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing argument: " + field);
        }
        return v;
    }

    private static String opt(JsonNode a, String field, String def) {
        if (a == null || !a.hasNonNull(field)) {
            return def;
        }
        String v = a.get(field).asText();
        return v.isBlank() ? def : v;
    }
}
