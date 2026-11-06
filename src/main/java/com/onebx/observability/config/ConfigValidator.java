package com.onebx.observability.config;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Checks the configuration and returns the warnings shown on every screen.
 * Nothing here stops the service; it tells people what will not work.
 */
@Component
public class ConfigValidator {

    public enum Level { ERROR, WARNING, INFO }

    public record Warning(Level level, String key, String message) { }

    private static final Set<String> ENVIRONMENTS = Set.of("dev", "test", "stage", "uat", "prod", "custom");

    private final SecretResolver secrets;

    public ConfigValidator(SecretResolver secrets) {
        this.secrets = secrets;
    }

    public List<Warning> validate(ObsConfig c, String loadError) {
        List<Warning> w = new ArrayList<>();
        if (loadError != null) {
            w.add(new Warning(Level.ERROR, "file", loadError));
        }
        if (!"lite".equalsIgnoreCase(c.getEdition()) && !"full".equalsIgnoreCase(c.getEdition())) {
            w.add(new Warning(Level.WARNING, "obs.edition", "Unknown edition '" + c.getEdition() + "'; use lite or full."));
        }
        if ("full".equalsIgnoreCase(c.getEdition())) {
            w.add(new Warning(Level.INFO, "obs.edition", "This build is the Lite edition; Full-edition keys are kept but not used."));
        }
        if (c.getInstances().isEmpty()) {
            w.add(new Warning(Level.ERROR, "obs.instances", "No EBX environment is configured. Add one on the Configuration screen."));
        }

        Set<String> ids = new HashSet<>();
        for (int i = 0; i < c.getInstances().size(); i++) {
            ObsConfig.Instance in = c.getInstances().get(i);
            String p = "obs.instances[" + i + "]";
            if (in.getId() == null || in.getId().isBlank()) {
                w.add(new Warning(Level.ERROR, p + ".id", "Environment " + i + " has no id."));
            } else if (!ids.add(in.getId().toLowerCase())) {
                w.add(new Warning(Level.ERROR, p + ".id", "Duplicate environment id '" + in.getId() + "'."));
            }
            if (in.getEnvironment() == null || !ENVIRONMENTS.contains(in.getEnvironment().toLowerCase())) {
                w.add(new Warning(Level.WARNING, p + ".environment", "Environment type should be one of " + ENVIRONMENTS + "."));
            }
            if (!validUrl(in.getBaseUrl())) {
                w.add(new Warning(Level.ERROR, p + ".base-url", "'" + in.getBaseUrl() + "' is not a valid http(s) URL."));
            }
            if (!in.isEnabled()) {
                w.add(new Warning(Level.INFO, p + ".enabled", "Environment '" + in.getId() + "' is disabled and not checked."));
                continue;
            }
            checkSecret(w, p + ".password", in.getPassword(), in.getUser() != null);
            if ("shared-folder".equalsIgnoreCase(in.getLogs())) {
                if (in.getLogDir() == null || !Files.isDirectory(Path.of(in.getLogDir()))) {
                    w.add(new Warning(Level.WARNING, p + ".log-dir", "Log folder not found: " + in.getLogDir() + ". Log checks are off for " + in.getId() + "."));
                }
            }
            ObsConfig.Database db = in.getDatabase();
            if (db != null && "auto".equalsIgnoreCase(db.getSource())) {
                if (in.getEbxProperties() == null && db.getUrl() == null) {
                    w.add(new Warning(Level.INFO, p + ".database", "No ebx-properties path or database.url; the repository database ping is off for " + in.getId() + "."));
                } else if (in.getEbxProperties() != null) {
                    if (!Files.isReadable(Path.of(in.getEbxProperties()))) {
                        w.add(new Warning(Level.WARNING, p + ".ebx-properties", "Cannot read " + in.getEbxProperties() + "."));
                    } else {
                        try {
                            EbxPropertiesReader.Repository r = EbxPropertiesReader.read(in.getEbxProperties());
                            if (r.unsupported()) {
                                w.add(new Warning(Level.ERROR, p + ".database", "SAP HANA is not supported by this module."));
                            }
                        } catch (Exception e) {
                            w.add(new Warning(Level.WARNING, p + ".ebx-properties", "Cannot parse ebx.properties: " + e.getMessage()));
                        }
                    }
                }
            }
            if (db != null && db.getPassword() != null) {
                checkSecret(w, p + ".database.password", db.getPassword(), false);
            }
            if ("prod".equalsIgnoreCase(in.getEnvironment()) && in.getBaseUrl() != null && in.getBaseUrl().startsWith("http://")
                    && !in.getBaseUrl().contains("localhost")) {
                w.add(new Warning(Level.WARNING, p + ".base-url", "Production environment '" + in.getId() + "' uses plain http; credentials travel unencrypted."));
            }
        }

        for (int i = 0; i < c.getChecks().size(); i++) {
            ObsConfig.Check ch = c.getChecks().get(i);
            String p = "obs.checks[" + i + "]";
            if (blank(ch.getDataspace()) || blank(ch.getDataset()) || blank(ch.getTable())) {
                w.add(new Warning(Level.ERROR, p, "Table check needs dataspace, dataset and table."));
            } else if (!ch.getTable().startsWith("/")) {
                w.add(new Warning(Level.WARNING, p + ".table", "Table path should start with /, for example /root/Customer."));
            }
            if (ch.getFreshness() == null && ch.getVolumeDeviation() == null && ch.getMaxRows() == null && ch.getMinRows() == null) {
                w.add(new Warning(Level.WARNING, p, "Table check has no freshness, volume-deviation, min-rows or max-rows; only the row count is recorded."));
            }
            if (ch.getInstances() != null && !ch.getInstances().trim().equals("*")) {
                for (String id : ch.getInstances().split(",")) {
                    if (!id.isBlank() && c.findInstance(id.trim()) == null) {
                        w.add(new Warning(Level.WARNING, p + ".instances", "Unknown environment '" + id.trim() + "'."));
                    }
                }
            }
        }

        boolean emailUsed = false;
        boolean webhookUsed = false;
        for (ObsConfig.Instance in : c.getInstances()) {
            ObsConfig.Channels ch = c.policyFor(in.getEnvironment()).getAlerts();
            String all = (ch.getCritical() + "," + ch.getWarning()).toLowerCase();
            emailUsed |= all.contains("email");
            webhookUsed |= all.contains("webhook");
        }
        if (emailUsed) {
            if (blank(c.getMail().getHost())) {
                w.add(new Warning(Level.WARNING, "obs.mail.host", "Email alerts are on but no SMTP host is set."));
            }
            if (blank(c.getAlerts().getCritical().getEmail())) {
                w.add(new Warning(Level.WARNING, "obs.alerts.critical.email", "No recipient for critical alerts."));
            }
            if (c.getMail().getPassword() != null) {
                checkSecret(w, "obs.mail.password", c.getMail().getPassword(), false);
            }
        }
        if (webhookUsed) {
            String url = c.getAlerts().getWebhook().getUrl();
            if (blank(url)) {
                w.add(new Warning(Level.WARNING, "obs.alerts.webhook.url", "Webhook alerts are on but no webhook URL is set."));
            } else if (SecretResolver.isReference(url) && !secrets.canResolve(url)) {
                w.add(new Warning(Level.WARNING, "obs.alerts.webhook.url", "Cannot resolve " + url + "."));
            }
        }

        LocalDate today = LocalDate.now();
        for (int i = 0; i < c.getIgnore().size(); i++) {
            ObsConfig.IgnoreRule r = c.getIgnore().get(i);
            String p = "obs.ignore[" + i + "]";
            if (r.getMatch() == null || blank(r.getMatch().getText())) {
                w.add(new Warning(Level.ERROR, p + ".match.text", "Ignore rule has no text to match."));
                continue;
            }
            if ("regex".equalsIgnoreCase(r.getMatch().getType())) {
                try {
                    Pattern.compile(r.getMatch().getText());
                } catch (PatternSyntaxException e) {
                    w.add(new Warning(Level.ERROR, p + ".match.text", "Invalid regular expression: " + e.getDescription()));
                }
            }
            if (blank(r.getOwner()) || blank(r.getReason())) {
                w.add(new Warning(Level.WARNING, p, "Ignore rule needs an owner and a reason."));
            }
            if (blank(r.getExpires())) {
                w.add(new Warning(Level.WARNING, p + ".expires", "Ignore rule has no expiry date; it is not applied."));
            } else {
                try {
                    LocalDate exp = LocalDate.parse(r.getExpires().trim());
                    if (exp.isBefore(today)) {
                        w.add(new Warning(Level.WARNING, p + ".expires", "Ignore rule '" + r.getMatch().getText() + "' expired on " + exp + "; matching messages alert again."));
                    } else if (!exp.isAfter(today.plusDays(7))) {
                        w.add(new Warning(Level.INFO, p + ".expires", "Ignore rule '" + r.getMatch().getText() + "' expires on " + exp + "."));
                    }
                } catch (DateTimeParseException e) {
                    w.add(new Warning(Level.ERROR, p + ".expires", "Expiry must be a date like 2027-01-31."));
                }
            }
        }

        ObsConfig.Mcp mcp = c.getAi().getMcp();
        if (mcp.isEnabled()) {
            if (mcp.getTokens().isEmpty()) {
                w.add(new Warning(Level.WARNING, "obs.ai.mcp.tokens", "MCP is on but no client token is configured; assistants cannot connect."));
            }
            for (int i = 0; i < mcp.getTokens().size(); i++) {
                String t = mcp.getTokens().get(i).getToken();
                if (!secrets.canResolve(t)) {
                    w.add(new Warning(Level.WARNING, "obs.ai.mcp.tokens[" + i + "].token", "Cannot resolve token " + SecretResolver.describe(t) + "."));
                } else if (!SecretResolver.isReference(t)) {
                    w.add(new Warning(Level.WARNING, "obs.ai.mcp.tokens[" + i + "].token", "Token is written in plain text; use env:, vault: or file:."));
                }
            }
        }
        ObsConfig.Llm llm = c.getAi().getLlm();
        String provider = llm.getProvider() == null ? "none" : llm.getProvider().toLowerCase();
        if (!Set.of("anthropic", "openai", "azure-openai", "ollama", "none").contains(provider)) {
            w.add(new Warning(Level.ERROR, "obs.ai.llm.provider", "Unknown AI provider '" + llm.getProvider() + "'."));
        } else if (!provider.equals("none")) {
            if (blank(llm.getModel())) {
                w.add(new Warning(Level.WARNING, "obs.ai.llm.model", "AI provider is set but no model is named."));
            }
            if (!provider.equals("ollama") && !secrets.canResolve(llm.getApiKey())) {
                w.add(new Warning(Level.WARNING, "obs.ai.llm.api-key", "Cannot resolve the AI API key; summaries fall back to the built-in text."));
            }
            if ((provider.equals("azure-openai")) && blank(llm.getEndpoint())) {
                w.add(new Warning(Level.WARNING, "obs.ai.llm.endpoint", "Azure OpenAI needs an endpoint."));
            }
        }
        if (c.getMetrics().getOtlp().isEnabled() && blank(c.getMetrics().getOtlp().getEndpoint())) {
            w.add(new Warning(Level.WARNING, "obs.metrics.otlp.endpoint", "OTLP export is on but no endpoint is set."));
        }
        String adminPwd = c.getSecurity().getAdmin().getPassword();
        if (adminPwd == null) {
            w.add(new Warning(Level.INFO, "obs.security.admin.password", "No admin password is configured; a one-time password was printed in the service log."));
        } else if (!SecretResolver.isReference(adminPwd)) {
            w.add(new Warning(Level.WARNING, "obs.security.admin.password", "Admin password is written in plain text; use env:, vault: or file:."));
        }
        return w;
    }

    private void checkSecret(List<Warning> w, String key, String value, boolean required) {
        if (value == null || value.isBlank()) {
            if (required) {
                w.add(new Warning(Level.WARNING, key, "No password is set; authenticated EBX checks (scheduler, workflow, tables) will fail."));
            }
            return;
        }
        if (!SecretResolver.isReference(value)) {
            w.add(new Warning(Level.WARNING, key, "Secret is written in plain text; use env:NAME, vault:path or file:/path."));
        } else if (!secrets.canResolve(value)) {
            w.add(new Warning(Level.WARNING, key, "Cannot resolve " + value + " on this host."));
        }
    }

    private static boolean validUrl(String s) {
        if (s == null) {
            return false;
        }
        try {
            URI u = URI.create(s);
            return ("http".equalsIgnoreCase(u.getScheme()) || "https".equalsIgnoreCase(u.getScheme())) && u.getHost() != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
