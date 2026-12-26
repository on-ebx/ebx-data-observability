package com.on.ebx.observability.control;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ControlChecks;
import com.on.ebx.observability.config.ControlOptions;
import com.on.ebx.observability.config.SecretResolver;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Configuration > Control plane (administrators): switching it on or off, its time limits, and the actions (added,
 * changed, duplicated, removed). A token is never sent back (only how it is stored), and is kept when left empty in a
 * change (a duplicate keeps the original's); a typed one is stored encrypted. An action that could not run is refused with what to fix.
 */
@RestController
@RequestMapping("/api/v1/admin/control")
public class ControlSettingsController {

    /** The settings of the control plane (null = unchanged). */
    public record Settings(Boolean enabled, String timeout, String healthWait) { }

    private final ConfigService config;
    private final SecretResolver secrets;

    public ControlSettingsController(ConfigService config, SecretResolver secrets) {
        this.config = config;
        this.secrets = secrets;
    }

    @GetMapping
    public Map<String, Object> get() {
        ControlOptions c = config.get().getControl();
        List<Map<String, Object>> envs = new ArrayList<>();
        config.get().getInstances().forEach(i -> envs.add(Map.of("id", i.getId(), "name", i.displayName(),
                "environment", i.getEnvironment() == null ? "" : i.getEnvironment())));
        Set<String> ids = new HashSet<>();
        envs.forEach(e -> ids.add((String) e.get("id")));
        List<Map<String, Object>> actions = new ArrayList<>();
        for (ControlOptions.Action a : c.getActions()) {
            Map<String, Object> m = ControlForms.toMap(a);
            m.put("token", a.getToken() == null || a.getToken().isBlank() ? null : SecretResolver.describe(a.getToken()));
            m.put("problems", ControlChecks.problems(a, ids));
            actions.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", c.isEnabled());
        out.put("timeout", ConfigService.duration(c.getTimeout()));
        out.put("healthWait", ConfigService.duration(c.getHealthWait()));
        out.put("actions", actions);
        out.put("environments", envs);
        out.put("kinds", ControlOptions.KINDS);
        out.put("types", ControlOptions.TYPES);
        return out;
    }

    @PutMapping
    public Map<String, Object> settings(@RequestBody Settings body) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        if (body.enabled() != null) {
            values.put("obs.control.enabled", body.enabled().toString());
        }
        if (body.timeout() != null) {
            values.put("obs.control.timeout", duration(body.timeout(), "The time limit"));
        }
        if (body.healthWait() != null) {
            values.put("obs.control.health-wait", duration(body.healthWait(), "The wait for EBX"));
        }
        if (values.isEmpty()) {
            throw new IllegalArgumentException("Nothing to change.");
        }
        config.setValues(values);
        return get();
    }

    /** Adds the action with this id, or replaces it. */
    @PutMapping("/actions/{id}")
    public Map<String, Object> save(@PathVariable String id, @RequestBody Map<String, Object> body) throws IOException {
        if (!id.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("Action id: 1 to 64 letters, digits, . _ or -.");
        }
        List<ControlOptions.Action> list = new ArrayList<>(config.get().getControl().getActions());
        ControlOptions.Action before = config.get().getControl().action(id);
        ControlOptions.Action a = ControlForms.fromMap(id, body);
        String token = body.get("token") == null ? "" : body.get("token").toString().trim();
        a.setToken(token.isEmpty() ? kept(before, body.get("copyOf")) : secrets.protect(token));
        Set<String> envs = new HashSet<>();
        config.get().getInstances().forEach(i -> envs.add(i.getId()));
        List<String> problems = ControlChecks.problems(a, envs);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join(" ", problems));
        }
        if (before == null) {
            list.add(a);
        } else {
            list.set(list.indexOf(before), a);
        }
        config.saveControlActions(list);
        return get();
    }

    /**
     * The token an empty token field keeps: the action's own, or, for a duplicate (copyOf), the one of the action it
     * was copied from, so a token never has to travel to the browser to be copied.
     */
    private String kept(ControlOptions.Action before, Object copyOf) {
        if (before != null) {
            return before.getToken();
        }
        ControlOptions.Action source = copyOf == null ? null : config.get().getControl().action(copyOf.toString());
        return source == null ? null : source.getToken();
    }

    @DeleteMapping("/actions/{id}")
    public Map<String, Object> delete(@PathVariable String id) throws IOException {
        List<ControlOptions.Action> list = new ArrayList<>(config.get().getControl().getActions());
        if (!list.removeIf(a -> id.equals(a.getId()))) {
            throw new IllegalArgumentException("No action " + id + ".");
        }
        config.saveControlActions(list);
        return get();
    }

    private static String duration(String text, String what) {
        Duration d;
        try {
            d = DurationStyle.detectAndParse(text.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(what + ": write it as 30s, 10m or 1h.", e);
        }
        if (d.isNegative() || d.isZero() || d.compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException(what + " must be between 1 s and 24 h.");
        }
        return ConfigService.duration(d);
    }
}
