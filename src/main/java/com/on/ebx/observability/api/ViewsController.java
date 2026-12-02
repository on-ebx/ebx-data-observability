package com.on.ebx.observability.api;

import com.on.ebx.observability.store.ObsStore;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

/**
 * My views: the signed-in user's own screens of charts, each comparing environments on chosen measures. Saved with the
 * user's preferences (viewers too: a view only changes their own screen); they hold environment ids and measure names,
 * nothing secret. The data itself comes from GET /api/v1/series.
 */
@RestController
@RequestMapping("/api/v1/me")
public class ViewsController {

    static final String VIEWS = "views";
    static final int MAX_VIEWS = 64 * 1024;

    private final ObsStore store;
    private final ObjectMapper mapper;

    public ViewsController(ObsStore store, ObjectMapper mapper) {
        this.store = store;
        this.mapper = mapper;
    }

    /** The saved views ({} when none yet). */
    @GetMapping(value = "/views", produces = "application/json")
    public String views(Authentication auth) {
        String v = auth == null ? null : store.pref(auth.getName(), VIEWS);
        return v == null || v.isBlank() ? "{}" : v;
    }

    /** Saves all the views of the signed-in user at once. */
    @PutMapping(value = "/views", consumes = "application/json")
    public Map<String, Object> saveViews(@RequestBody String json, Authentication auth) {
        if (auth == null) {
            throw new IllegalArgumentException("Sign in first.");
        }
        if (json == null || json.length() > MAX_VIEWS) {
            throw new IllegalArgumentException("The views must be under 64 KB: remove a view or some charts.");
        }
        JsonNode n;
        try {
            n = mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("The views are not valid JSON.");
        }
        if (n == null || !n.isObject()) {
            throw new IllegalArgumentException("The views must be a JSON object.");
        }
        store.savePref(auth.getName(), VIEWS, json.trim());
        return Map.of("saved", true);
    }

    /** Removes every view of the signed-in user. */
    @DeleteMapping("/views")
    public Map<String, Object> deleteViews(Authentication auth) {
        if (auth != null) {
            store.deletePref(auth.getName(), VIEWS);
        }
        return Map.of("deleted", true);
    }
}
