package com.on.ebx.observability.api;

import com.on.ebx.observability.alert.IgnoreRuleService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.ObjectMapper;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static com.on.ebx.observability.api.Forms.blank;

/** Known issues: the rules that keep expected log lines out of alerts, and the rules AI assistants propose. */
@RestController
@RequestMapping("/api/v1")
public class KnownIssuesController {

    private final IgnoreRuleService ignore;
    private final ObsStore store;
    private final ObjectMapper mapper;

    public KnownIssuesController(IgnoreRuleService ignore, ObsStore store, ObjectMapper mapper) {
        this.ignore = ignore;
        this.store = store;
        this.mapper = mapper;
    }

    // ---------------------------------------------------------------- known issues
    @GetMapping("/ignore-rules")
    public Map<String, Object> ignoreRules(@RequestParam(required = false) String q) {
        return Map.of("rules", ignore.list(q), "absorbed24h", store.ignoredCounts(24));
    }

    @PostMapping("/ignore-rules/test")
    public Map<String, Object> testRule(@RequestBody Map<String, String> body) {
        IgnoreRuleService.Match m = ignore.match(body.get("instance"), body.get("environment"), body.get("source"),
                body.get("category"), body.getOrDefault("text", ""));
        return m == null ? Map.of("matched", false) : Map.of("matched", true, "rule", m.ruleId(), "action", m.action());
    }

    @PostMapping("/ignore-rules")
    public Map<String, Object> addRule(@RequestBody IgnoreForm form, Authentication auth) throws IOException {
        ObsConfig.IgnoreRule r = form.toRule();
        if (blank(r.getOwner())) {
            r.setOwner(auth.getName());
        }
        return Map.of("id", ignore.add(r));
    }

    @DeleteMapping("/ignore-rules/{id}")
    public Map<String, Object> removeRule(@PathVariable String id) throws IOException {
        return Map.of("removed", ignore.remove(id));
    }

    // ---------------------------------------------------------------- AI proposals
    @GetMapping("/proposals")
    public List<Map<String, Object>> proposals(@RequestParam(required = false, defaultValue = "PENDING") String status) {
        return store.proposals("ALL".equalsIgnoreCase(status) ? null : status.toUpperCase());
    }

    @PostMapping("/proposals/{id}/approve")
    public Map<String, Object> approve(@PathVariable String id, Authentication auth) throws IOException {
        String payload = store.proposalPayload(id);
        if (payload == null) {
            throw new IllegalArgumentException("No pending proposal " + id);
        }
        ObsConfig.IgnoreRule r = mapper.readValue(payload, ObsConfig.IgnoreRule.class);
        r.setOwner(auth.getName() + " (approved " + r.getOwner() + ")");
        String ruleId = ignore.add(r);
        store.decideProposal(id, "APPROVED", auth.getName());
        return Map.of("approved", id, "rule", ruleId);
    }

    @PostMapping("/proposals/{id}/reject")
    public Map<String, Object> reject(@PathVariable String id, Authentication auth) {
        store.decideProposal(id, "REJECTED", auth.getName());
        return Map.of("rejected", id);
    }
}
