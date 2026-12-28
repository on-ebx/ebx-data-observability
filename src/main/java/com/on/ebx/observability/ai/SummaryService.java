package com.on.ebx.observability.ai;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.collect.CollectorService;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import com.on.ebx.observability.store.StoredEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Plain-language incident summaries. Uses the configured AI provider
 * within a daily token budget, and a built-in summary otherwise, so the
 * feature always answers.
 */
@Service
public class SummaryService {

    private static final Logger LOG = LoggerFactory.getLogger(SummaryService.class);
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern SECRET = Pattern.compile("(?i)(password|passwd|pwd|token|secret|api[-_]?key)\\s*[=:]\\s*\\S+");
    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+");

    private static final String SYSTEM = "You are an operations assistant for ON EBX master data environments. "
            + "Write a short, plain-language status for an operations team: what is wrong, how serious it is, "
            + "the most likely cause given the facts, and the next 1-3 checks. Do not invent facts. "
            + "If everything is healthy, say so in one sentence.";

    /** For a tip of the screen: the facts behind it, explained for the administrator of this EBX and its database. */
    private static final String TIP_SYSTEM = "You are a database and operations assistant for ON EBX master data environments. "
            + "Explain the facts below to an EBX administrator in plain language: what they mean, whether to act now or plan it, "
            + "the safe steps for this database product with the exact commands, and the risks (locks, time, disk space). "
            + "Do not invent facts or tables. Keep it under 200 words.";

    /** The tips the AI may explain: their facts are read here, on the server, never taken from the request. */
    public static final List<String> TIPS = List.of("db-space");

    private final ConfigService config;
    private final CollectorService collector;
    private final AlertEngine alerts;
    private final ObsStore store;
    private final LlmClient llm;
    private final AtomicLong tokensToday = new AtomicLong();
    private volatile LocalDate budgetDay = LocalDate.now();
    /** the last answer of the AI provider, and the last error, for the status line of Configuration > AI */
    private volatile Instant lastAnswerAt;
    private volatile String lastError;
    private volatile String lastAnsweredBy;

    public SummaryService(ConfigService config, CollectorService collector, AlertEngine alerts, ObsStore store, LlmClient llm) {
        this.config = config;
        this.collector = collector;
        this.alerts = alerts;
        this.store = store;
        this.llm = llm;
    }

    public Map<String, Object> summarize(String instanceId) {
        String facts = facts(instanceId);
        return answer(facts, builtIn(instanceId));
    }

    /** Sends a one-line prompt to the configured provider (Configuration > AI > Test). */
    public Map<String, Object> test() {
        return test(config.get().getAi().getLlm());
    }

    /** The same with these settings, saved or not yet (the screen tests what is typed before it is saved). */
    public Map<String, Object> test(ObsConfig.Llm llmCfg) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", llmCfg.getProvider());
        out.put("model", llmCfg.getModel());
        if (!llm.configured(llmCfg)) {
            out.put("ok", false);
            out.put("message", "The AI provider is not fully configured (provider, model and key or gateway headers).");
            return out;
        }
        long t0 = System.currentTimeMillis();
        try {
            LlmClient.Reply r = llm.chat(llmCfg, "Answer with the single word OK.", "Connection test from EBX Observability.");
            out.put("ok", true);
            out.put("message", "Answered in " + (System.currentTimeMillis() - t0) + " ms: " + r.text());
            out.put("ms", System.currentTimeMillis() - t0);
            out.put("tokens", r.tokens());
        } catch (Exception e) {
            out.put("ok", false);
            out.put("message", e.getMessage());
        }
        return out;
    }

    public Map<String, Object> explain(String alertId) {
        Alert a = store.alert(alertId);
        if (a == null) {
            return Map.of("error", "No alert with id " + alertId);
        }
        StringBuilder f = new StringBuilder();
        f.append("Alert ").append(a.getId()).append(" [").append(a.getSeverity()).append(", ").append(a.getStatus()).append("] on ")
                .append(a.getInstance()).append(" (").append(a.getEnvironment()).append(")\n");
        f.append("Rule: ").append(a.getRuleKey()).append('\n');
        f.append("Title: ").append(a.getTitle()).append('\n');
        f.append("Detail: ").append(a.getDetail()).append('\n');
        f.append("First seen: ").append(a.getFirstSeen()).append(", last seen: ").append(a.getLastSeen())
                .append(", occurrences: ").append(a.getOccurrences()).append('\n');
        // log lines only when allowed (obs.ai.llm.allow-log-text), as for the fleet summary
        if (config.get().getAi().getLlm().isAllowLogText()) {
            f.append("\nRecent errors on the same environment:\n");
            for (StoredEvent e : store.searchEvents(null, a.getInstance(), "ERROR", 2, 10, false)) {
                f.append("- ").append(e.ts()).append(' ').append(e.source()).append(": ").append(firstLine(e.message())).append('\n');
            }
        }
        Snapshot s = collector.latest(a.getInstance());
        if (s != null) {
            f.append("\nCurrent state: ").append(stateLine(s)).append('\n');
        }
        String fallback = "Alert " + a.getId() + ": " + a.getTitle() + ". " + (a.getDetail() == null ? "" : a.getDetail())
                + " Seen " + a.getOccurrences() + " times since " + a.getFirstSeen() + ".";
        return answer(redact(f.toString()), fallback);
    }

    /**
     * Explains a tip of an environment's details with the AI (the built-in tip when the AI is off, out of budget or
     * fails). Only the tips in TIPS: unknown ones, environments or tips without data are refused (400).
     */
    public Map<String, Object> explainTip(String tip, String instanceId) {
        if (!TIPS.contains(tip)) {
            throw new IllegalArgumentException("No tip named " + tip + ". Known tips: " + String.join(", ", TIPS) + ".");
        }
        Snapshot s = instanceId == null ? null : collector.latest(instanceId);
        if (s == null) {
            throw new IllegalArgumentException("No environment with id " + instanceId + ".");
        }
        Snapshot.Reclaim r = s.getReclaim();
        if (r == null || !"OK".equals(r.status())) {
            throw new IllegalArgumentException("No database space figures for " + s.getLabel() + " yet.");
        }
        StringBuilder f = new StringBuilder();
        f.append("Environment ").append(s.getLabel()).append(" (").append(s.getEnvironment()).append("), repository database ")
                .append(r.product()).append('\n');
        f.append("Space that could be given back, estimated from the database statistics: ").append(mb(r.reclaimableMb()))
                .append(" of ").append(mb(r.databaseMb())).append('\n');
        f.append("Tables (name, size, could give back, dead rows, last cleaned or analysed):\n");
        for (Snapshot.ReclaimTable t : r.tables()) {
            f.append("- ").append(t.table()).append(", ").append(mb(t.sizeMb())).append(", ").append(mb(t.reclaimableMb())).append(", ")
                    .append(t.deadRows() == null ? "-" : t.deadRows()).append(", ").append(t.lastCleaned() == null ? "never" : t.lastCleaned()).append('\n');
        }
        f.append("Built-in advice: ").append(r.how() == null ? "-" : r.how()).append('\n');
        f.append("This monitoring service only reads the statistics; it never cleans the database.\n");
        return answer(TIP_SYSTEM, redact(f.toString()), r.how() == null ? "" : r.how());
    }

    private static String mb(Double v) {
        return v == null ? "-" : Math.round(v) + " MB";
    }

    private Map<String, Object> answer(String facts, String fallback) {
        return answer(SYSTEM, facts, fallback);
    }

    private Map<String, Object> answer(String system, String facts, String fallback) {
        ObsConfig cfg = config.get();
        Map<String, Object> out = new LinkedHashMap<>();
        resetBudgetIfNewDay();
        long budget = cfg.getAi().getSummary().getDailyTokenBudget();
        // why the built-in summary is shown, for the screen: off, not-configured, budget or error (with aiError)
        String why = !cfg.getAi().getSummary().isEnabled() ? "off"
                : !llm.configured(cfg.getAi().getLlm()) ? "not-configured"
                : tokensToday.get() >= budget ? "budget" : null;
        if (why == null) {
            String error;
            try {
                return answered(out, "main", cfg.getAi().getLlm(), llm.chat(cfg.getAi().getLlm(), system, facts), budget);
            } catch (Exception e) {
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            // the main model failed (rate limit, quota, overloaded, unreachable): the backup model, when there is one
            ObsConfig.Llm backup = backup(cfg);
            if (backup != null) {
                try {
                    LOG.info("AI summary: the main model failed ({}); asking the backup model {}", error, backup.getModel());
                    return answered(out, "backup", backup, llm.chat(backup, system, facts), budget);
                } catch (Exception e) {
                    error = error + " / backup: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
            }
            LOG.warn("AI summary failed, using the built-in summary: {}", error);
            out.put("aiError", error);
            lastError = error;
            why = "error";
        }
        out.put("summary", fallback);
        out.put("source", "built-in");
        out.put("fallbackReason", why);
        out.put("facts", facts);
        return out;
    }

    /** Facts handed to the AI provider; secrets and email addresses are masked. */
    public String facts(String instanceId) {
        StringBuilder f = new StringBuilder();
        for (Snapshot s : collector.latest().values()) {
            if (instanceId != null && !instanceId.isBlank() && !s.getId().equalsIgnoreCase(instanceId)) {
                continue;
            }
            f.append("Environment ").append(s.getLabel()).append(" (").append(s.getEnvironment()).append("): ").append(stateLine(s)).append('\n');
        }
        f.append("\nOpen alerts:\n");
        int n = 0;
        for (Alert a : alerts.open()) {
            if (instanceId != null && !instanceId.isBlank() && !a.getInstance().equalsIgnoreCase(instanceId)) {
                continue;
            }
            f.append("- [").append(a.getSeverity()).append("] ").append(a.getInstance()).append(": ").append(a.getTitle());
            if (a.getDetail() != null) {
                f.append(" - ").append(a.getDetail());
            }
            f.append(" (since ").append(a.getFirstSeen()).append(", ").append(a.getOccurrences()).append(" checks)\n");
            n++;
        }
        if (n == 0) {
            f.append("- none\n");
        }
        if (!config.get().getAi().getLlm().isAllowLogText()) {
            return redact(f.toString());
        }
        f.append("\nRecent errors (last hour, known issues excluded):\n");
        List<StoredEvent> ev = store.searchEvents(null, instanceId, "ERROR", 1, 8, false);
        if (ev.isEmpty()) {
            f.append("- none\n");
        }
        for (StoredEvent e : ev) {
            f.append("- ").append(e.instance()).append(' ').append(e.source()).append(": ").append(firstLine(e.message())).append('\n');
        }
        return redact(f.toString());
    }

    private String builtIn(String instanceId) {
        int crit = 0;
        int warn = 0;
        StringBuilder top = new StringBuilder();
        for (Alert a : alerts.open()) {
            if (instanceId != null && !instanceId.isBlank() && !a.getInstance().equalsIgnoreCase(instanceId)) {
                continue;
            }
            if (a.getSeverity() == Alert.Severity.CRITICAL) {
                crit++;
                if (top.length() < 400) {
                    top.append(' ').append(a.getTitle()).append('.');
                }
            } else {
                warn++;
            }
        }
        String scope = instanceId == null || instanceId.isBlank() ? "All EBX environments" : "EBX " + instanceId;
        if (crit == 0 && warn == 0) {
            return scope + " look healthy: no open alerts.";
        }
        return scope + ": " + crit + " critical and " + warn + " warning alerts open." + top;
    }

    static String stateLine(Snapshot s) {
        StringBuilder b = new StringBuilder();
        b.append("overall ").append(s.getOverall());
        b.append(", EBX ").append(s.getHealth().status()).append(" (").append(s.getHealth().latencyMs()).append(" ms)");
        b.append(", database ").append(s.getDatabase().status());
        if ("UP".equals(s.getDatabase().status())) {
            b.append(" (").append(s.getDatabase().latencyMs()).append(" ms)");
        }
        if (s.getLogs().enabled()) {
            b.append(", log errors this cycle ").append(s.getLogs().errors());
        }
        Snapshot.Jvm j = s.getJvm();
        if (j != null && "OK".equals(j.status())) {
            b.append(String.format(", JVM heap %.0f%% of %.0f MB", j.heapPercent() == null ? 0 : j.heapPercent(), j.heapMaxMb() == null ? 0 : j.heapMaxMb()));
            if (j.oldGenAfterGcPercent() != null) {
                b.append(String.format(" (old gen after GC %.0f%%)", j.oldGenAfterGcPercent()));
            }
            if (j.gcTimePercent() != null) {
                b.append(String.format(", GC time %.0f%%", j.gcTimePercent()));
            }
            if (j.tomcatBusyThreads() != null) {
                b.append(", ").append(s.getAppServerName()).append(" threads busy ").append(j.tomcatBusyThreads())
                        .append(j.tomcatMaxThreads() == null ? "" : "/" + j.tomcatMaxThreads());
            }
        }
        if (s.getTomcat() != null && s.getTomcat().enabled()) {
            b.append(", ").append(s.getAppServerName()).append(" log errors ").append(s.getTomcat().errors()).append(", HTTP 5xx ").append(s.getTomcat().errors5xx())
                    .append(" of ").append(s.getTomcat().requests()).append(" requests");
        }
        for (Snapshot.TableCheck c : s.getChecks()) {
            b.append(", ").append(c.subject()).append(' ').append(c.status());
            if (c.rows() != null) {
                b.append(" (").append(c.rows()).append(" rows)");
            }
        }
        return b.toString();
    }

    static String redact(String s) {
        String r = SECRET.matcher(s).replaceAll("$1=***");
        r = BEARER.matcher(r).replaceAll("Bearer ***");
        return EMAIL.matcher(r).replaceAll("<email>");
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "";
        }
        int nl = s.indexOf('\n');
        String l = nl >= 0 ? s.substring(0, nl) : s;
        return l.length() > 240 ? l.substring(0, 240) + "..." : l;
    }

    /** An answer of the AI provider: counted against today's budget, and said which model gave it (main or backup). */
    private Map<String, Object> answered(Map<String, Object> out, String which, ObsConfig.Llm used, LlmClient.Reply r, long budget) {
        tokensToday.addAndGet(r.tokens());
        lastAnswerAt = Instant.now();
        lastAnsweredBy = which;
        lastError = null;
        out.put("summary", r.text());
        out.put("source", "ai:" + used.getProvider());
        out.put("model", used.getModel());
        out.put("answeredBy", which);
        out.put("tokensUsedToday", tokensToday.get());
        out.put("tokenBudget", budget);
        return out;
    }

    /** The backup model ready to use (its own settings, the main model's proxy when it has none), or null when there is none. */
    ObsConfig.Llm backup(ObsConfig cfg) {
        ObsConfig.Llm b = cfg.getAi().getBackup();
        if (b == null || !llm.configured(b)) {
            return null;
        }
        if ((b.getProxy() == null || b.getProxy().isBlank()) && cfg.getAi().getLlm().getProxy() != null) {
            ObsConfig.Llm copy = new ObsConfig.Llm();
            copy.setProvider(b.getProvider());
            copy.setModel(b.getModel());
            copy.setEndpoint(b.getEndpoint());
            copy.setApiKey(b.getApiKey());
            copy.setApiVersion(b.getApiVersion());
            copy.setReasoningEffort(b.getReasoningEffort());
            copy.setHeaders(b.getHeaders());
            copy.setTimeout(b.getTimeout());
            copy.setMaxTokens(b.getMaxTokens());
            copy.setProxy(cfg.getAi().getLlm().getProxy());
            return copy;
        }
        return b;
    }

    /**
     * Where the AI summaries stand, for everyone (no address or key): on or off, the provider and model, the tokens used
     * today against the daily budget, the last answer and the last error.
     */
    public Map<String, Object> usage() {
        resetBudgetIfNewDay();
        ObsConfig cfg = config.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", cfg.getAi().getSummary().isEnabled() && llm.configured(cfg.getAi().getLlm()));
        out.put("provider", cfg.getAi().getLlm().getProvider());
        out.put("model", cfg.getAi().getLlm().getModel());
        out.put("tokensUsedToday", tokensToday.get());
        out.put("tokenBudget", cfg.getAi().getSummary().getDailyTokenBudget());
        out.put("lastAnswerAt", lastAnswerAt == null ? null : lastAnswerAt.toString());
        out.put("lastAnsweredBy", lastAnsweredBy);
        ObsConfig.Llm b = cfg.getAi().getBackup();
        boolean hasBackup = b != null && b.getProvider() != null && !"none".equalsIgnoreCase(b.getProvider());
        out.put("backupProvider", hasBackup ? b.getProvider() : null);
        out.put("backupModel", hasBackup ? b.getModel() : null);
        out.put("backupReady", hasBackup && llm.configured(b));
        out.put("lastError", lastError);
        return out;
    }

    private void resetBudgetIfNewDay() {
        LocalDate today = LocalDate.now();
        if (!today.equals(budgetDay)) {
            budgetDay = today;
            tokensToday.set(0);
        }
    }
}
