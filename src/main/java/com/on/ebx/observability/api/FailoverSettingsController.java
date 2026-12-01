package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.ebx.EbxTls;
import com.on.ebx.observability.failover.FailoverPlan;
import com.on.ebx.observability.failover.FailoverService;
import com.on.ebx.observability.failover.StandbyClient;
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
import java.net.URI;
import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.on.ebx.observability.api.Forms.blank;

/** Configuration > Failover: the policy, one standby per environment, its certificate, a test and a manual activation. */
@RestController
@RequestMapping("/api/v1")
public class FailoverSettingsController {

    private final ConfigService config;
    private final ConfigView view;
    private final FailoverService failover;
    private final SecretResolver secrets;

    public FailoverSettingsController(ConfigService config, ConfigView view, FailoverService failover, SecretResolver secrets) {
        this.config = config;
        this.view = view;
        this.failover = failover;
        this.secrets = secrets;
    }

    /** trigger: manual (default) or automatic */
    public record StandbyForm(String id, String mode, String url, String activationKey, String trigger) { }

    public record FailoverForm(Boolean enabled, String afterFailures, String cooldown, String activationTimeout,
                               List<StandbyForm> standbys) { }

    /**
     * Saves the whole Failover tab at once: the policy (obs.failover.*) and each environment's standby
     * (obs.instances[n].standby.*). Older single-environment settings are moved to their environment.
     */
    @PutMapping("/config/failover")
    public Map<String, Object> saveFailover(@RequestBody FailoverForm form) throws IOException {
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        if (form.standbys() != null) {
            for (StandbyForm sf : form.standbys()) {
                ObsConfig.Instance in = sf.id() == null ? null : config.get().findInstance(sf.id());
                if (in == null) {
                    throw new IllegalArgumentException("Unknown environment '" + sf.id() + "'.");
                }
                FailoverPlan before = FailoverPlan.of(config.get(), in.getId());
                String mode = sf.mode() == null ? "none" : sf.mode().trim().toLowerCase(Locale.ROOT);
                if (!ObsConfig.Standby.MODES.contains(mode)) {
                    throw new IllegalArgumentException("Standby of " + in.displayName() + ": choose none or activate.");
                }
                ObsConfig.Standby sb = new ObsConfig.Standby();
                sb.setMode(mode);
                if (mode.equals("activate")) {
                    String url = FailoverPlan.toAddress(sf.url());
                    if (url == null || !url.matches("(?i)https?://\\S+")) {
                        throw new IllegalArgumentException("Standby of " + in.displayName() + ": the activation URL must start with http:// or https://.");
                    }
                    sb.setUrl(url);
                    // the certificate setting of the standby stays while its address keeps the same host and port
                    if (before != null && before.tlsCertificate() != null && sameHostPort(before.address(), url)) {
                        sb.setTlsCertificate(before.tlsCertificate());
                    }
                    String key = sf.activationKey();
                    if (blank(key)) {
                        key = before != null ? before.activationKey() : null;   // empty box: keep the saved key
                    } else {
                        String problem = SecretResolver.isReference(key.trim()) || SecretResolver.isEncrypted(key) ? null
                                : StandbyClient.keyProblem(key.trim());
                        if (problem != null) {
                            throw new IllegalArgumentException("Standby of " + in.displayName() + ": " + problem);
                        }
                        key = secrets.protect(key.trim());
                    }
                    if (blank(key)) {
                        throw new IllegalArgumentException("Standby of " + in.displayName() + ": enter the activation key.");
                    }
                    sb.setActivationKey(key);
                    String trigger = sf.trigger() == null ? "manual" : sf.trigger().trim().toLowerCase(Locale.ROOT);
                    if (!ObsConfig.Standby.TRIGGERS.contains(trigger)) {
                        throw new IllegalArgumentException("Standby of " + in.displayName() + ": choose manual or automatic.");
                    }
                    sb.setTrigger(trigger);
                }
                ObsConfig.Instance copy = list.get(list.indexOf(in));
                copy.setStandby(sb);
            }
        }
        config.saveInstances(list);
        Map<String, String> values = new LinkedHashMap<>();
        values.put("obs.failover.after-failures", form.afterFailures());
        values.put("obs.failover.cooldown", form.cooldown());
        values.put("obs.failover.activation-timeout", form.activationTimeout());
        config.setValues(values);
        return Map.of("saved", true, "warnings", view.warnings());
    }

    private static boolean sameHostPort(String a, String b) {
        try {
            URI x = URI.create(a), y = URI.create(b);
            return x.getScheme().equalsIgnoreCase(y.getScheme()) && x.getHost().equalsIgnoreCase(y.getHost()) && x.getPort() == y.getPort();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * The HTTPS certificate setting of an environment's standby, saved at once: {"fingerprint": "AB:CD:..."} trusts the
     * certificate it showed when tested, {"fingerprint": "any"} accepts any certificate (not checked), and an empty
     * value goes back to Java's own checks.
     */
    @PutMapping("/config/failover/certificate")
    public Map<String, Object> standbyCertificate(@RequestParam String id, @RequestBody Map<String, String> body) throws IOException {
        ObsConfig.Instance in = config.get().findInstance(id);
        if (in == null) {
            throw new IllegalArgumentException("Unknown environment '" + id + "'.");
        }
        FailoverPlan plan = FailoverPlan.of(config.get(), id);
        if (plan == null) {
            throw new IllegalArgumentException("This environment has no standby: choose Remote activation, then Save.");
        }
        if (plan.address() == null || !plan.address().toLowerCase(Locale.ROOT).startsWith("https:")) {
            throw new IllegalArgumentException("Only a standby on an https:// address has a certificate.");
        }
        String raw = body == null ? null : body.get("fingerprint");
        String fp = blank(raw) ? null : EbxTls.ANY.equalsIgnoreCase(raw.trim())
                ? EbxTls.ANY : EbxTls.normalise(raw);
        if (!blank(raw) && fp == null) {
            throw new IllegalArgumentException("The certificate must be a SHA-256 fingerprint (64 hexadecimal digits) or any.");
        }
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        list.get(list.indexOf(in)).getStandby().setTlsCertificate(fp);
        config.saveInstances(list);
        return Map.of("saved", true, "tlsCertificate", fp == null ? "" : fp);
    }

    /** Reads the standby's repository state (?repositoryInformationRequest) and checks the key; changes nothing. */
    @PostMapping("/config/failover/test")
    public Map<String, Object> testFailover(@RequestParam String id) {
        return failover.test(config.get(), id, secrets);
    }

    /** Sends the activation request to an environment's standby now. Its main EBX, if it runs, is shut down cleanly by EBX. */
    @PostMapping("/config/failover/activate")
    public Map<String, Object> activateStandby(@RequestParam String id, @RequestBody(required = false) Map<String, Object> body,
                                               Principal who) {
        if (body == null || !Boolean.TRUE.equals(body.get("confirm"))) {
            throw new IllegalArgumentException("Confirm the activation: the main EBX hands over the repository and stops.");
        }
        StandbyClient.Activation a = failover.activateNow(config.get(), id, who == null ? null : who.getName());
        if (!a.accepted()) {
            throw new IllegalArgumentException(a.message());
        }
        return Map.of("message", a.message(), "state", failover.state(id));
    }
}
