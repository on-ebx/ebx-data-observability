package com.on.ebx.observability.full;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.store.ObsStore;
import com.on.ebx.observability.config.HttpCalls;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Full edition: on-call tools (PagerDuty, Opsgenie, ServiceNow) for critical
 * alerts, and companion events to Datadog and Splunk for every alert change.
 * Called from the notification thread; failures are recorded as events.
 */
@Component
public class FullNotifier {

    private final SecretResolver secrets;
    private final ObsStore store;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    /** alert key -> ServiceNow incident sys_id, to resolve the same incident later */
    private final Map<String, String> snowIncidents = new ConcurrentHashMap<>();

    public FullNotifier(SecretResolver secrets, ObsStore store, ObjectMapper mapper) {
        this.secrets = secrets;
        this.store = store;
        this.mapper = mapper;
    }

    public void send(ObsConfig cfg, ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String subject, String body) {
        ObsConfig.Oncall oc = cfg.getFull().getOncall();
        String provider = oc.getProvider() == null ? "none" : oc.getProvider().toLowerCase(Locale.ROOT);
        boolean page = a.getSeverity() == Alert.Severity.CRITICAL && oc.pages(in.getEnvironment())
                && (kind == AlertEngine.Kind.OPENED || kind == AlertEngine.Kind.ESCALATED || kind == AlertEngine.Kind.RESOLVED);
        if (page) {
            switch (provider) {
                case "pagerduty" -> run(in, "pagerduty", () -> pagerDuty(oc, in, a, kind, subject, body));
                case "opsgenie" -> run(in, "opsgenie", () -> opsgenie(oc, in, a, kind, subject, body));
                case "servicenow" -> run(in, "servicenow", () -> serviceNow(oc, in, a, kind, subject, body));
                default -> { }
            }
        }
        ObsConfig.Integrations ig = cfg.getFull().getIntegrations();
        if (ig.getDatadogApiKey() != null && !ig.getDatadogApiKey().isBlank()) {
            run(in, "datadog", () -> datadog(ig, in, a, kind, subject, body));
        }
        if (ig.getSplunkHecUrl() != null && !ig.getSplunkHecUrl().isBlank()) {
            run(in, "splunk", () -> splunk(ig, in, a, kind, subject, body));
        }
    }

    private interface Call {
        int send() throws Exception;
    }

    private void run(ObsConfig.Instance in, String tool, Call call) {
        try {
            int status = call.send();
            boolean ok = status >= 200 && status < 300;
            store.event(in.getId(), "notify", tool, ok ? "INFO" : "ERROR",
                    tool + (ok ? " notified" : " answered HTTP " + status), null, Instant.now());
        } catch (Exception e) {
            store.event(in.getId(), "notify", tool, "ERROR", tool + " failed: " + e.getMessage(), null, Instant.now());
        }
    }

    private int pagerDuty(ObsConfig.Oncall oc, ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String subject, String body) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("routing_key", secrets.resolve(oc.getPagerdutyRoutingKey()));
        m.put("event_action", kind == AlertEngine.Kind.RESOLVED ? "resolve" : "trigger");
        m.put("dedup_key", a.key());
        if (kind != AlertEngine.Kind.RESOLVED) {
            m.put("payload", Map.of("summary", subject, "source", in.getBaseUrl(), "severity", "critical",
                    "component", "ebx:" + in.getId(), "class", a.getRuleKey(), "custom_details", Map.of("detail", body)));
        }
        return post("https://events.pagerduty.com/v2/enqueue", m, Map.of());
    }

    private int opsgenie(ObsConfig.Oncall oc, ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String subject, String body) throws Exception {
        String base = "eu".equalsIgnoreCase(oc.getOpsgenieRegion()) ? "https://api.eu.opsgenie.com" : "https://api.opsgenie.com";
        Map<String, String> h = Map.of("Authorization", "GenieKey " + secrets.resolve(oc.getOpsgenieApiKey()));
        String alias = a.key();
        if (kind == AlertEngine.Kind.RESOLVED) {
            return post(base + "/v2/alerts/" + URLEncoder.encode(alias, StandardCharsets.UTF_8) + "/close?identifierType=alias",
                    Map.of("note", "Resolved by ebx-data-observability"), h);
        }
        return post(base + "/v2/alerts", Map.of("message", trim(subject, 130), "alias", alias, "description", body,
                "priority", "P1", "tags", List.of("ebx", in.getEnvironment(), in.getId())), h);
    }

    private int serviceNow(ObsConfig.Oncall oc, ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String subject, String body) throws Exception {
        String base = oc.getServicenowUrl().endsWith("/") ? oc.getServicenowUrl().substring(0, oc.getServicenowUrl().length() - 1) : oc.getServicenowUrl();
        String auth = Base64.getEncoder().encodeToString((oc.getServicenowUser() + ":" + secrets.resolve(oc.getServicenowPassword()))
                .getBytes(StandardCharsets.UTF_8));
        Map<String, String> h = Map.of("Authorization", "Basic " + auth, "Accept", "application/json");
        if (kind == AlertEngine.Kind.RESOLVED) {
            String sysId = snowIncidents.remove(a.key());
            if (sysId == null) {
                return 204;
            }
            return send("PATCH", base + "/api/now/table/incident/" + sysId,
                    Map.of("state", "6", "close_code", "Resolved by caller", "close_notes", "Resolved: " + subject), h).statusCode();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("short_description", trim(subject, 160));
        m.put("description", body);
        m.put("urgency", "1");
        m.put("impact", "1");
        m.put("correlation_id", a.key());
        if (oc.getServicenowAssignmentGroup() != null) {
            m.put("assignment_group", oc.getServicenowAssignmentGroup());
        }
        HttpResponse<String> rsp = send("POST", base + "/api/now/table/incident", m, h);
        if (rsp.statusCode() / 100 == 2) {
            JsonNode n = mapper.readTree(rsp.body());
            String sysId = n.path("result").path("sys_id").asString(null);
            if (sysId != null) {
                snowIncidents.put(a.key(), sysId);
            }
        }
        return rsp.statusCode();
    }

    private int datadog(ObsConfig.Integrations ig, ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String subject, String body) throws Exception {
        String type = kind == AlertEngine.Kind.RESOLVED ? "success" : a.getSeverity() == Alert.Severity.CRITICAL ? "error" : "warning";
        return post("https://api." + ig.getDatadogSite() + "/api/v1/events",
                Map.of("title", subject, "text", body, "alert_type", type, "aggregation_key", a.key(), "source_type_name", "ebx-data-observability",
                        "tags", List.of("env:" + in.getEnvironment(), "ebx_instance:" + in.getId(), "rule:" + a.getRuleKey())),
                Map.of("DD-API-KEY", secrets.resolve(ig.getDatadogApiKey())));
    }

    private int splunk(ObsConfig.Integrations ig, ObsConfig.Instance in, Alert a, AlertEngine.Kind kind, String subject, String body) throws Exception {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("kind", kind.name());
        event.put("severity", a.getSeverity().name());
        event.put("instance", in.getId());
        event.put("environment", in.getEnvironment());
        event.put("rule", a.getRuleKey());
        event.put("alertId", a.getId());
        event.put("title", subject);
        event.put("detail", body);
        return post(ig.getSplunkHecUrl(), Map.of("sourcetype", "ebx:observability", "event", event),
                Map.of("Authorization", "Splunk " + secrets.resolve(ig.getSplunkHecToken())));
    }

    private int post(String url, Object body, Map<String, String> headers) throws Exception {
        return send("POST", url, body, headers).statusCode();
    }

    private HttpResponse<String> send(String method, String url, Object body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        headers.forEach(b::header);
        return HttpCalls.send(http, b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String trim(String s, int max) {
        return s.length() > max ? s.substring(0, max - 3) + "..." : s;
    }
}
