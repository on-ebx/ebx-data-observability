package com.on.ebx.observability.alert;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Known-issue rules: messages and alerts that match are recorded and
 * counted but do not alert (or alert at a lower severity). Rules live
 * in the properties file, so they can be reviewed like any other change.
 */
@Service
public class IgnoreRuleService {

    public record Match(String ruleId, String action) {
        public boolean ignore() {
            return "ignore".equalsIgnoreCase(action);
        }

        public boolean downgrade() {
            return "downgrade".equalsIgnoreCase(action);
        }

        public boolean countOnly() {
            return "count-only".equalsIgnoreCase(action);
        }
    }

    public record RuleView(String id, int index, String scope, String text, String type, String source, String action,
                           String owner, String reason, String expires, String state) { }

    private final ConfigService config;
    private final Map<String, Pattern> patterns = new ConcurrentHashMap<>();

    public IgnoreRuleService(ConfigService config) {
        this.config = config;
        config.onChange(c -> patterns.clear());
    }

    public static String idOf(ObsConfig.IgnoreRule r) {
        String key = (r.getScope() + "|" + r.getSource() + "|" + (r.getMatch() == null ? "" : r.getMatch().getType() + "|" + r.getMatch().getText()))
                .toLowerCase(Locale.ROOT);
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return "ig-" + HexFormat.of().formatHex(h, 0, 4);
        } catch (Exception e) {
            return "ig-" + Integer.toHexString(key.hashCode());
        }
    }

    /** First active rule matching the text, or null. */
    public Match match(String instanceId, String environment, String source, String category, String text) {
        if (text == null) {
            return null;
        }
        LocalDate today = LocalDate.now();
        for (ObsConfig.IgnoreRule r : config.get().getIgnore()) {
            if (!active(r, today)) {
                continue;
            }
            if (!scopeMatches(r.getScope(), instanceId, environment)) {
                continue;
            }
            if (!sourceMatches(r.getSource(), source, category)) {
                continue;
            }
            if (textMatches(r.getMatch(), text)) {
                return new Match(idOf(r), r.getAction() == null ? "ignore" : r.getAction());
            }
        }
        return null;
    }

    static boolean active(ObsConfig.IgnoreRule r, LocalDate today) {
        if (r.getMatch() == null || r.getMatch().getText() == null || r.getMatch().getText().isBlank()) {
            return false;
        }
        if (r.getExpires() == null || r.getExpires().isBlank()) {
            return false;
        }
        try {
            return !LocalDate.parse(r.getExpires().trim()).isBefore(today);
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    static boolean scopeMatches(String scope, String instanceId, String environment) {
        if (scope == null || scope.isBlank() || scope.trim().equals("*")) {
            return true;
        }
        for (String s : scope.split(",")) {
            String t = s.trim();
            if (t.equalsIgnoreCase(instanceId) || t.equalsIgnoreCase(environment)) {
                return true;
            }
        }
        return false;
    }

    static boolean sourceMatches(String ruleSource, String source, String category) {
        if (ruleSource == null || ruleSource.isBlank() || ruleSource.trim().equals("*")) {
            return true;
        }
        String rs = ruleSource.trim();
        if (source != null && (rs.equalsIgnoreCase(source) || (rs.startsWith("alert:") && source.toLowerCase(Locale.ROOT).startsWith(rs.toLowerCase(Locale.ROOT))))) {
            return true;
        }
        return category != null && rs.equalsIgnoreCase(category);
    }

    boolean textMatches(ObsConfig.Match m, String text) {
        String type = m.getType() == null ? "contains" : m.getType().toLowerCase(Locale.ROOT);
        String needle = m.getText();
        switch (type) {
            case "exact":
                return text.trim().equalsIgnoreCase(needle.trim());
            case "regex":
                try {
                    Pattern p = patterns.computeIfAbsent(needle, Pattern::compile);
                    return p.matcher(text).find();
                } catch (PatternSyntaxException e) {
                    return false;
                }
            default:
                return text.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
        }
    }

    // ---------------------------------------------------------------- screens and MCP
    public List<RuleView> list(String query) {
        List<RuleView> out = new ArrayList<>();
        LocalDate today = LocalDate.now();
        List<ObsConfig.IgnoreRule> rules = config.get().getIgnore();
        for (int i = 0; i < rules.size(); i++) {
            ObsConfig.IgnoreRule r = rules.get(i);
            String text = r.getMatch() == null ? null : r.getMatch().getText();
            String hay = (text + " " + r.getScope() + " " + r.getSource() + " " + r.getOwner() + " " + r.getReason()).toLowerCase(Locale.ROOT);
            if (query != null && !query.isBlank() && !hay.contains(query.toLowerCase(Locale.ROOT).trim())) {
                continue;
            }
            String state;
            if (r.getExpires() == null || r.getExpires().isBlank()) {
                state = "no-expiry";
            } else if (active(r, today)) {
                state = "active";
            } else {
                state = "expired";
            }
            out.add(new RuleView(idOf(r), i, r.getScope(), text, r.getMatch() == null ? null : r.getMatch().getType(), r.getSource(),
                    r.getAction(), r.getOwner(), r.getReason(), r.getExpires(), state));
        }
        return out;
    }

    /** Validates guardrails; returns the problems, empty when the rule is acceptable. */
    public List<String> check(ObsConfig.IgnoreRule r) {
        List<String> problems = new ArrayList<>();
        ObsConfig cfg = config.get();
        String text = r.getMatch() == null ? null : r.getMatch().getText();
        if (text == null || text.trim().length() < cfg.getIgnorePolicy().getMinTextLength()) {
            problems.add("Text to match must be at least " + cfg.getIgnorePolicy().getMinTextLength() + " characters, so a rule cannot hide everything.");
        }
        String type = r.getMatch() == null || r.getMatch().getType() == null ? "contains" : r.getMatch().getType().toLowerCase(Locale.ROOT);
        if (!List.of("contains", "exact", "regex").contains(type)) {
            problems.add("Match type must be contains, exact or regex.");
        }
        if ("regex".equals(type) && text != null) {
            try {
                if (Pattern.compile(text).matcher("").find()) {
                    problems.add("The regular expression matches empty text, so it would hide every message.");
                }
            } catch (PatternSyntaxException e) {
                problems.add("Invalid regular expression: " + e.getDescription());
            }
        }
        String action = r.getAction() == null ? "ignore" : r.getAction().toLowerCase(Locale.ROOT);
        if (!List.of("ignore", "downgrade", "count-only").contains(action)) {
            problems.add("Action must be ignore, downgrade or count-only.");
        }
        if (blank(r.getOwner())) {
            problems.add("Owner is required.");
        }
        if (blank(r.getReason())) {
            problems.add("Reason is required.");
        }
        if (blank(r.getExpires())) {
            problems.add("Expiry date is required.");
        } else {
            try {
                LocalDate exp = LocalDate.parse(r.getExpires().trim());
                if (!exp.isAfter(LocalDate.now())) {
                    problems.add("Expiry date must be in the future.");
                } else if (exp.isAfter(LocalDate.now().plusDays(cfg.getIgnorePolicy().getMaxDays()))) {
                    problems.add("Expiry date can be at most " + cfg.getIgnorePolicy().getMaxDays() + " days ahead.");
                }
            } catch (DateTimeParseException e) {
                problems.add("Expiry date must look like 2027-01-31.");
            }
        }
        String src = r.getSource() == null ? "" : r.getSource().toLowerCase(Locale.ROOT);
        if ((src.startsWith("alert:ebx-down") || src.startsWith("alert:db-down")) && touchesProd(r.getScope(), cfg)) {
            problems.add("'EBX down' and 'database down' alerts in production cannot be ignored or downgraded.");
        }
        String id = idOf(r);
        for (ObsConfig.IgnoreRule existing : cfg.getIgnore()) {
            if (idOf(existing).equals(id)) {
                problems.add("The same rule already exists (" + id + ").");
                break;
            }
        }
        return problems;
    }

    public synchronized String add(ObsConfig.IgnoreRule r) throws IOException {
        if (r.getMatch() != null && r.getMatch().getType() == null) {
            r.getMatch().setType("contains");
        }
        if (r.getAction() == null) {
            r.setAction("ignore");
        }
        if (blank(r.getScope())) {
            r.setScope("*");
        }
        List<String> problems = check(r);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join(" ", problems));
        }
        List<ObsConfig.IgnoreRule> rules = new ArrayList<>(config.get().getIgnore());
        rules.add(r);
        config.saveIgnoreRules(rules);
        return idOf(r);
    }

    public synchronized boolean remove(String id) throws IOException {
        List<ObsConfig.IgnoreRule> rules = new ArrayList<>(config.get().getIgnore());
        boolean removed = rules.removeIf(r -> idOf(r).equals(id));
        if (removed) {
            config.saveIgnoreRules(rules);
        }
        return removed;
    }

    private static boolean touchesProd(String scope, ObsConfig cfg) {
        if (scope == null || scope.isBlank() || scope.trim().equals("*")) {
            return cfg.getInstances().stream().anyMatch(i -> "prod".equalsIgnoreCase(i.getEnvironment()));
        }
        for (String s : scope.split(",")) {
            String t = s.trim();
            if (t.equalsIgnoreCase("prod")) {
                return true;
            }
            ObsConfig.Instance in = cfg.findInstance(t);
            if (in != null && "prod".equalsIgnoreCase(in.getEnvironment())) {
                return true;
            }
        }
        return false;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
