package com.on.ebx.observability.api;

import com.on.ebx.observability.ai.ModelCatalog;
import com.on.ebx.observability.ai.SummaryService;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Configuration > AI: the models a provider offers (read from the provider), a test of the settings as typed (before
 * they are saved), and where the AI summaries stand. Listing and testing are for administrators; the status line is
 * for everyone and carries no address or key.
 */
@RestController
@RequestMapping("/api/v1")
public class AiSetupController {

    private final ConfigService config;
    private final ModelCatalog catalog;
    private final SummaryService summary;
    private final SecretResolver secrets;

    public AiSetupController(ConfigService config, ModelCatalog catalog, SummaryService summary, SecretResolver secrets) {
        this.config = config;
        this.catalog = catalog;
        this.summary = summary;
        this.secrets = secrets;
    }

    /** The settings as typed on the screen; a blank key keeps the saved one. target: main (default) or backup. */
    public record AiForm(String provider, String model, String endpoint, String apiKey, String proxy, String apiVersion,
                         String reasoningEffort, String timeout, String target) {

        boolean backup() {
            return "backup".equalsIgnoreCase(target);
        }
    }

    /** The chat models of the provider as typed, newest first. */
    @PostMapping("/admin/ai/models")
    public Map<String, Object> models(@RequestBody AiForm form) throws Exception {
        List<ModelCatalog.Model> list = catalog.list(typed(form));
        return Map.of("models", list);
    }

    /** A one-line prompt with the settings as typed (or the saved ones when nothing is sent). */
    @PostMapping("/admin/ai/test")
    public Map<String, Object> test(@RequestBody(required = false) AiForm form) {
        return form == null ? summary.test() : summary.test(typed(form));
    }

    /** On or off, provider, model, tokens used today against the budget, the last answer and the last error. */
    @GetMapping("/ai/status")
    public Map<String, Object> status() {
        return new LinkedHashMap<>(summary.usage());
    }

    /** The saved AI settings with what is typed on top; a key typed in plain text is protected like a saved one. */
    ObsConfig.Llm typed(AiForm f) {
        ObsConfig.Llm main = config.get().getAi().getLlm();
        ObsConfig.Llm saved = f.backup() ? config.get().getAi().getBackup() : main;
        ObsConfig.Llm l = new ObsConfig.Llm();
        l.setProvider(pick(f.provider(), saved.getProvider()));
        l.setModel(pick(f.model(), saved.getModel()));
        l.setEndpoint(f.endpoint() == null ? saved.getEndpoint() : blankToNull(f.endpoint()));
        l.setApiKey(f.apiKey() == null || f.apiKey().isBlank() ? saved.getApiKey() : secrets.protect(f.apiKey().trim()));
        l.setProxy(f.proxy() == null ? saved.getProxy() : blankToNull(f.proxy()));
        if (f.backup() && l.getProxy() == null) {
            l.setProxy(main.getProxy());   // the backup goes out the same way as the main model unless it has its own proxy
        }
        l.setApiVersion(pick(f.apiVersion(), saved.getApiVersion()));
        l.setReasoningEffort(f.reasoningEffort() == null ? saved.getReasoningEffort() : blankToNull(f.reasoningEffort()));
        try {
            l.setTimeout(f.timeout() == null || f.timeout().isBlank() ? saved.getTimeout() : DurationStyle.detectAndParse(f.timeout().trim()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("'" + f.timeout() + "' is not a duration; examples: 30s, 1m.");
        }
        l.setMaxTokens(saved.getMaxTokens());
        l.setHeaders(saved.getHeaders());
        l.setAllowLogText(saved.isAllowLogText());
        return l;
    }

    private static String pick(String typed, String saved) {
        return typed == null || typed.isBlank() ? saved : typed.trim();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
