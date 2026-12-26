package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ControlOptions;
import org.springframework.boot.convert.DurationStyle;

import java.util.LinkedHashMap;
import java.util.Map;

/** An action to and from the form of Configuration > Control plane (camelCase names, text values). */
final class ControlForms {

    private ControlForms() {
    }

    static Map<String, Object> toMap(ControlOptions.Action a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("label", a.getLabel());
        m.put("environment", a.getEnvironment());
        m.put("kind", a.effectiveKind());
        m.put("type", a.effectiveType());
        m.put("confirm", a.getConfirm());
        m.put("timeout", ConfigService.duration(a.getTimeout()));
        m.put("command", a.getCommand());
        m.put("workingDir", a.getWorkingDir());
        m.put("host", a.getHost());
        m.put("port", a.getPort());
        m.put("user", a.getUser());
        m.put("keyFile", a.getKeyFile());
        m.put("knownHostsFile", a.getKnownHostsFile());
        m.put("service", a.getService());
        m.put("url", a.getUrl());
        m.put("namespace", a.getNamespace());
        m.put("deployment", a.getDeployment());
        m.put("replicas", a.getReplicas());
        m.put("project", a.getProject());
        m.put("pipeline", a.getPipeline());
        m.put("ref", a.getRef());
        m.put("parameters", a.getParameters());
        return m;
    }

    /** An action from the form; the token is set by the caller (kept, or protected). */
    static ControlOptions.Action fromMap(String id, Map<String, Object> m) {
        ControlOptions.Action a = new ControlOptions.Action();
        a.setId(id);
        a.setLabel(text(m, "label"));
        a.setEnvironment(text(m, "environment"));
        a.setKind(text(m, "kind"));
        a.setType(text(m, "type"));
        a.setConfirm(text(m, "confirm"));
        String timeout = text(m, "timeout");
        if (timeout != null) {
            try {
                a.setTimeout(DurationStyle.detectAndParse(timeout));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Time limit: write it as 30s, 10m or 1h.", e);
            }
        }
        a.setCommand(text(m, "command"));
        a.setWorkingDir(text(m, "workingDir"));
        a.setHost(text(m, "host"));
        a.setPort(number(m, "port", 22));
        a.setUser(text(m, "user"));
        a.setKeyFile(text(m, "keyFile"));
        a.setKnownHostsFile(text(m, "knownHostsFile"));
        a.setService(text(m, "service"));
        a.setUrl(text(m, "url"));
        a.setNamespace(text(m, "namespace") == null ? "default" : text(m, "namespace"));
        a.setDeployment(text(m, "deployment"));
        a.setReplicas(number(m, "replicas", 1));
        a.setProject(text(m, "project"));
        a.setPipeline(text(m, "pipeline"));
        a.setRef(text(m, "ref") == null ? "main" : text(m, "ref"));
        if (m.get("parameters") instanceof Map<?, ?> p) {
            p.forEach((k, v) -> {
                String key = k == null ? "" : k.toString().trim();
                if (!key.matches("[A-Za-z0-9_-]{1,64}")) {
                    throw new IllegalArgumentException("Parameter name '" + key + "': letters, digits, _ or - only.");
                }
                a.getParameters().put(key, v == null ? "" : v.toString());
            });
        }
        return a;
    }

    private static String text(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null || v.toString().isBlank() ? null : v.toString().trim();
    }

    private static int number(Map<String, Object> m, String key, int otherwise) {
        Object v = m.get(key);
        if (v == null || v.toString().isBlank()) {
            return otherwise;
        }
        try {
            return Integer.parseInt(v.toString().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a number.", e);
        }
    }
}
