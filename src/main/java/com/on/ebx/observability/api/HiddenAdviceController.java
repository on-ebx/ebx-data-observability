package com.on.ebx.observability.api;

import com.on.ebx.observability.alert.AdviceHides;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Hiding items of "What needs attention": an administrator for everyone (/api/v1/admin/...), any signed-in user for
 * themselves (/api/v1/me/...). The screen filters the items with both lists; nothing changes in the alerts.
 */
@RestController
public class HiddenAdviceController {

    private final AdviceHides hides;
    private final ConfigService config;

    public HiddenAdviceController(AdviceHides hides, ConfigService config) {
        this.hides = hides;
        this.config = config;
    }

    /** The items hidden for everyone, and those the signed-in user hid for themselves. */
    @GetMapping("/api/v1/hidden-advice")
    public Map<String, Object> list(Authentication who) {
        String user = name(who);
        return Map.of("team", hides.list(user, true), "mine", user == null ? List.of() : hides.list(user, false));
    }

    @PostMapping("/api/v1/admin/hidden-advice")
    public AdviceHides.Hide hideForEveryone(@RequestBody AdviceHides.Form form, Authentication who) {
        return hides.hide(name(who), true, form, instances());
    }

    @DeleteMapping("/api/v1/admin/hidden-advice")
    public Map<String, Object> showForEveryone(@RequestParam String key, @RequestParam(required = false) String instance, Authentication who) {
        return Map.of("shown", hides.show(name(who), true, key, instance));
    }

    @PostMapping("/api/v1/me/hidden-advice")
    public AdviceHides.Hide hideForMe(@RequestBody AdviceHides.Form form, Authentication who) {
        return hides.hide(name(who), false, form, instances());
    }

    @DeleteMapping("/api/v1/me/hidden-advice")
    public Map<String, Object> showForMe(@RequestParam String key, @RequestParam(required = false) String instance, Authentication who) {
        return Map.of("shown", hides.show(name(who), false, key, instance));
    }

    private Set<String> instances() {
        return config.get().getInstances().stream().map(ObsConfig.Instance::getId).collect(Collectors.toSet());
    }

    private static String name(Authentication who) {
        return who == null ? null : who.getName();
    }
}
