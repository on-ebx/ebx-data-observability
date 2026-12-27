package com.on.ebx.observability.api;

import com.on.ebx.observability.access.Area;
import com.on.ebx.observability.access.Permissions;
import com.on.ebx.observability.access.Role;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ConfigValidator;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretKeys;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.SecretsGuard;
import com.on.ebx.observability.security.SsoState;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Duration;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.on.ebx.observability.api.Forms.blank;

/**
 * Configuration: the settings as the screens show them, the settings they change directly, the edition, and the raw
 * properties file (administrators). Every change is written to ebx-data-observability.properties and validated.
 */
@RestController
@RequestMapping("/api/v1")
public class ConfigController {

    private final ConfigService config;
    private final Permissions permissions;
    private final ConfigValidator validator;
    private final ConfigView view;
    private final SecretResolver secrets;
    private final SecretsGuard guard;

    public ConfigController(ConfigService config, ConfigValidator validator, ConfigView view, SecretResolver secrets, SecretsGuard guard,
                            Permissions permissions) {
        this.permissions = permissions;
        this.config = config;
        this.validator = validator;
        this.view = view;
        this.secrets = secrets;
        this.guard = guard;
    }

    /**
     * The settings; a viewer gets them without addresses, accounts, folders, secret references or recipients, and
     * nobody gets the parts of Configuration panes hidden for their roles (Users and permissions).
     */
    @GetMapping("/config")
    public ConfigView.Overview overview(Authentication who) {
        ConfigView.Overview out = view.overview();
        return (isAdmin(who) ? out : out.forViewer()).without(hiddenPanes(Role.of(who)));
    }

    /** The Configuration panes these roles may not see. */
    Set<Area> hiddenPanes(Set<Role> roles) {
        Set<Area> hidden = EnumSet.noneOf(Area.class);
        for (Area a : Area.values()) {
            if (a.configPane() && !permissions.level(roles, a).canRead()) {
                hidden.add(a);
            }
        }
        return hidden;
    }

    /** Each setting may be changed only in a screen area that is read-write for this person (Users and permissions). */
    private void writable(Collection<String> keys, Authentication who) {
        Set<Role> roles = Role.of(who);
        for (String k : keys) {
            Area area = Area.forSetting(k == null ? "" : k.trim());
            if (area != null && !permissions.level(roles, area).canChange()) {
                throw new SecurityException(area.title() + " is read-only for your role: " + k + " cannot be changed.");
            }
        }
    }

    static boolean isAdmin(Authentication who) {
        return who != null && who.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    @GetMapping("/config/warnings")
    public List<ConfigValidator.Warning> warnings() {
        return view.warnings();
    }

    /** Switches between the Lite and Full edition (obs.edition) in the properties file. */
    @PutMapping("/config/edition")
    public Map<String, Object> setEdition(@RequestBody Map<String, String> body) throws IOException {
        String e = body.getOrDefault("edition", "").trim().toLowerCase();
        if (!e.equals("lite") && !e.equals("full")) {
            throw new IllegalArgumentException("Edition must be lite or full.");
        }
        config.setValue("obs.edition", e);
        return Map.of("edition", e, "warnings", view.warnings());
    }

    /** Keys the configuration screens may change directly. */
    private static final List<String> EDITABLE = List.of("obs.interval", "obs.data-interval", "obs.thresholds.", "obs.environments.",
            "obs.alerts.", "obs.mail.", "obs.ai.", "obs.failover.", "obs.full.", "obs.metrics.", "obs.store.", "obs.edition", "obs.secrets.", "obs.workers",
            "obs.server.", "obs.logging.", "obs.security.sso.", "obs.security.embed.", "obs.security.operator.", "obs.security.password-policy", "obs.control.");

    /** Changes several settings at once (Configuration screens); validated before the file is written. */
    @PutMapping("/config/values")
    public Map<String, Object> setValues(@RequestBody Map<String, String> values, Authentication who) throws IOException {
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("Nothing to change.");
        }
        writable(values.keySet(), who);
        Map<String, String> clean = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : values.entrySet()) {
            String k = e.getKey() == null ? "" : e.getKey().trim();
            if (EDITABLE.stream().noneMatch(k::startsWith) || !k.matches("[a-z0-9.\\[\\]_-]+")) {
                throw new IllegalArgumentException("This setting cannot be changed here: " + k);
            }
            String v = e.getValue();
            if (k.equals("obs.security.sso.enabled") && "true".equalsIgnoreCase(v == null ? "" : v.trim())) {
                throw new IllegalArgumentException("Single sign-on is switched on with Switch on (Configuration > Sign-in), after a test sign-in.");
            }
            if (k.equals("obs.data-interval")) {
                v = dataInterval(v);
            }
            if (k.equals("obs.secrets.master-key")) {
                requireReference("The master key", v);
            } else if (k.equals("obs.secrets.mode")) {
                if (v == null || !(v.trim().equalsIgnoreCase("plain") || v.trim().equalsIgnoreCase("encrypted"))) {
                    throw new IllegalArgumentException("obs.secrets.mode must be plain or encrypted.");
                }
                v = v.trim().toLowerCase(Locale.ROOT);
                String keyRef = values.getOrDefault("obs.secrets.master-key", config.get().getSecrets().getMasterKey());
                if (v.equals("encrypted") && secrets.masterKey(keyRef) == null && ObsConfig.Secrets.automaticKey(keyRef)) {
                    guard.ensureKey();   // the default key file, made now (owner-only)
                }
                if (v.equals("encrypted") && secrets.masterKey(config.get().getSecrets().getMasterKey()) == null) {
                    throw new IllegalArgumentException("Encrypted mode needs a master key on this server first: create a key file, or set OBS_MASTER_KEY and restart.");
                }
            } else if (SecretKeys.isSecret(k) && v != null && !v.isBlank()) {
                v = secrets.protect(v);
            }
            if (k.endsWith("-email") || k.endsWith(".email")) {
                for (String a : (v == null ? "" : v).split(",")) {
                    if (!a.isBlank() && !a.trim().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
                        throw new IllegalArgumentException("'" + a.trim() + "' is not an email address.");
                    }
                }
            }
            clean.put(k, v);
        }
        String ssoBefore = SsoState.fingerprint(config.get().getSecurity().getSso());
        try {
            config.setValues(clean);
            // new identity provider settings are not tested yet: single sign-on goes off until a test sign-in with them
            ObsConfig.Sso after = config.get().getSecurity().getSso();
            if (after.isEnabled() && !ssoBefore.equals(SsoState.fingerprint(after))) {
                config.setValues(Map.of("obs.security.sso.enabled", "false"));
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Not saved: " + e.getMessage());
        }
        // in encrypted mode (switched on now, or already), plain passwords in the file are encrypted at once, so nothing stops working
        int encrypted = guard.protect().encrypted();
        return Map.of("saved", clean.keySet(), "encrypted", encrypted, "warnings", view.warnings());
    }

    // ---------------------------------------------------------------- raw file (admin)
    @GetMapping("/admin/config-file")
    public Map<String, Object> rawFile() throws IOException {
        return Map.of("file", config.file().toString(), "text", config.readRaw());
    }

    @PutMapping("/admin/config-file")
    public Map<String, Object> writeRawFile(@RequestBody Map<String, String> body) throws IOException {
        String text = body.get("text");
        if (text == null) {
            throw new IllegalArgumentException("text is required");
        }
        ObsConfig candidate = ConfigService.bind(text);
        List<ConfigValidator.Warning> problems = validator.validate(candidate, null);
        boolean hasErrors = problems.stream().anyMatch(w -> w.level() == ConfigValidator.Level.ERROR);
        if (hasErrors && !"true".equalsIgnoreCase(body.get("force"))) {
            return Map.of("saved", false, "warnings", problems);
        }
        config.writeRaw(text);
        // a password typed in plain text in the file is encrypted at once (encrypted mode)
        int encrypted = guard.protect().encrypted();
        return Map.of("saved", true, "encrypted", encrypted, "warnings", view.warnings());
    }

    private static void requireReference(String what, String value) {
        if (!blank(value) && !SecretResolver.isReference(value)) {
            throw new IllegalArgumentException(what + " must be a reference (env:NAME, vault:path or file:/path), never the secret itself.");
        }
    }

    /** Data health runs every 1 min, 5 min, 30 min, 1 h, 6 h or 24 h; the value already set in the file is kept as it is. */
    private String dataInterval(String v) {
        Duration d;
        try {
            d = v == null || v.isBlank() ? null : DurationStyle.detectAndParse(v.trim());
        } catch (Exception e) {
            d = null;
        }
        if (d != null && ObsConfig.DATA_INTERVALS.contains(d)) {
            return ObsConfig.dataIntervalText(d);
        }
        if (d != null && d.equals(config.get().getDataInterval())) {
            return v.trim();
        }
        throw new IllegalArgumentException("Data health every: choose 1 min, 5 min, 30 min, 1 h, 6 h or 24 h.");
    }

}
