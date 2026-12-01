package com.on.ebx.observability.api;

import com.on.ebx.observability.collect.EnvironmentCheck;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.ebx.EbxTls;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.on.ebx.observability.api.Forms.blank;

/** Configuration > Environments: the environment wizard (test, save, remove) and what it finds on this machine. */
@RestController
@RequestMapping("/api/v1")
public class EnvironmentsController {

    private final ConfigService config;
    private final ConfigView view;
    private final EnvironmentForms forms;
    private final EnvironmentCheck check;
    private final LocalJvmLocator locator;

    public EnvironmentsController(ConfigService config, ConfigView view, EnvironmentForms forms, EnvironmentCheck check,
                                  LocalJvmLocator locator) {
        this.config = config;
        this.view = view;
        this.forms = forms;
        this.check = check;
        this.locator = locator;
    }

    /** Java processes on this machine (like VisualVM's Local node); EBX ones are flagged. Administrators only. */
    @GetMapping("/jmx/local")
    public List<LocalJvmLocator.LocalJvm> localJvms() {
        return locator.list();
    }

    /**
     * The HTTPS certificate an EBX address shows (subject, issuer, expiry, SHA-256 fingerprint, trusted by Java or not),
     * so an administrator can choose to trust it for that environment. Only the TLS handshake is made.
     */
    @PostMapping("/admin/certificate")
    public Map<String, Object> certificate(@RequestBody Map<String, String> body) {
        return peekCertificate(body);
    }

    /** Shared with the first-run setup. */
    public static Map<String, Object> peekCertificate(Map<String, String> body) {
        String url = body == null ? null : body.get("url");
        if (blank(url)) {
            throw new IllegalArgumentException("Give the https:// address of EBX.");
        }
        return EbxTls.peek(url, 8000);
    }

    @PostMapping("/config/instances/test")
    public EnvironmentCheck.Result testInstance(@RequestBody InstanceForm form) {
        return check.run(forms.forTest(form));
    }

    @PostMapping("/config/instances")
    public Map<String, Object> saveInstance(@RequestBody InstanceForm form) throws IOException {
        ObsConfig.Instance in = forms.forSave(form);
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        ObsConfig.Instance existing = config.get().findInstance(in.getId());
        if (existing != null) {
            list.set(list.indexOf(existing), in);
        } else {
            list.add(in);
        }
        config.saveInstances(list);
        return Map.of("saved", in.displayName(), "id", in.getId(), "warnings", view.warnings());
    }

    @DeleteMapping("/config/instances/{id}")
    public Map<String, Object> deleteInstance(@PathVariable String id) throws IOException {
        List<ObsConfig.Instance> list = new ArrayList<>(config.get().getInstances());
        boolean removed = list.removeIf(i -> id.equalsIgnoreCase(i.getId()));
        if (removed) {
            config.saveInstances(list);
        }
        return Map.of("removed", removed);
    }
}
