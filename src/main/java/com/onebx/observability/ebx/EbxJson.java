package com.onebx.observability.ebx;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.Instant;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

/**
 * Defensive readers for EBX REST responses. EBX wraps values in
 * {"content": ...} in the extended format and not in the compact one,
 * so every reader accepts both.
 */
public final class EbxJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private EbxJson() { }

    public static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readTree(body);
        } catch (Exception e) {
            return null;
        }
    }

    /** Unwraps {"content": x} as many times as needed. */
    public static JsonNode unwrap(JsonNode n) {
        while (n != null && n.isObject() && n.size() == 1 && n.has("content")) {
            n = n.get("content");
        }
        return n;
    }

    /** Count from ":count": a bare number, {"content": n}, or {"count": n}. */
    public static Long parseCount(String body) {
        if (body == null) {
            return null;
        }
        String t = body.trim();
        if (t.matches("-?\\d+")) {
            return Long.parseLong(t);
        }
        JsonNode n = unwrap(parse(t));
        if (n == null) {
            return null;
        }
        if (n.isNumber() || (n.isTextual() && n.asText().matches("-?\\d+"))) {
            return n.asLong();
        }
        for (String f : new String[] {"count", "total", "value"}) {
            JsonNode c = unwrap(n.get(f));
            if (c != null && (c.isNumber() || (c.isTextual() && c.asText().matches("-?\\d+")))) {
                return c.asLong();
            }
        }
        return null;
    }

    /**
     * Latest timestamp of a field anywhere in the response. Used with
     * "update_time" (technical metadata) or a configured business date field.
     */
    public static Instant maxTimestamp(JsonNode root, String fieldName, ZoneId zone) {
        if (root == null) {
            return null;
        }
        Instant[] best = new Instant[1];
        walk(root, fieldName, zone, best, 0);
        return best[0];
    }

    private static void walk(JsonNode n, String field, ZoneId zone, Instant[] best, int depth) {
        if (n == null || depth > 40) {
            return;
        }
        if (n.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = n.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                if (e.getKey().equals(field)) {
                    JsonNode v = unwrap(e.getValue());
                    if (v != null && v.isTextual()) {
                        Instant ts = parseTime(v.asText(), zone);
                        if (ts != null && (best[0] == null || ts.isAfter(best[0]))) {
                            best[0] = ts;
                        }
                    }
                }
                walk(e.getValue(), field, zone, best, depth + 1);
            }
        } else if (n.isArray()) {
            for (JsonNode c : n) {
                walk(c, field, zone, best, depth + 1);
            }
        }
    }

    public static Instant parseTime(String s, ZoneId zone) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.trim();
        try {
            return OffsetDateTime.parse(t).toInstant();
        } catch (Exception ignored) {
            // try local forms
        }
        try {
            return LocalDateTime.parse(t.replace(' ', 'T')).atZone(zone).toInstant();
        } catch (Exception ignored) {
            // try date only
        }
        try {
            return LocalDate.parse(t).atStartOfDay(zone).toInstant();
        } catch (Exception e) {
            return null;
        }
    }

    /** Finds the EBX scheduler state word in any response shape. */
    public static String schedulerState(String body) {
        if (body == null) {
            return null;
        }
        String up = body.toUpperCase(Locale.ROOT);
        for (String s : new String[] {"STANDBY", "SHUTDOWN", "STARTED", "NONE"}) {
            if (up.contains("\"" + s + "\"") || up.trim().equals(s)) {
                return s;
            }
        }
        return null;
    }

    /** Counts scheduler executions whose report or details mention a failure. */
    public static int failedExecutions(String body) {
        JsonNode root = parse(body);
        if (root == null) {
            return 0;
        }
        int[] count = new int[1];
        countFailures(root, count, 0);
        return count[0];
    }

    private static void countFailures(JsonNode n, int[] count, int depth) {
        if (n == null || depth > 20) {
            return;
        }
        if (n.isArray()) {
            for (JsonNode c : n) {
                if (c.isObject() && (c.has("report") || c.has("details") || c.has("identifier"))) {
                    String text = (c.path("report").toString() + " " + c.path("details").toString() + " " + c.path("status").toString())
                            .toLowerCase(Locale.ROOT);
                    if (text.contains("fail") || text.contains("error") || text.contains("exception")) {
                        count[0]++;
                    }
                } else {
                    countFailures(c, count, depth + 1);
                }
            }
        } else if (n.isObject()) {
            Iterator<JsonNode> it = n.elements();
            while (it.hasNext()) {
                countFailures(it.next(), count, depth + 1);
            }
        }
    }
}
