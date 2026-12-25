package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.security.PasswordRules;
import com.on.ebx.observability.security.UserDirectory;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Configuration → Users (admins only, under /api/v1/admin): the users of this service, and the two built-in accounts
 * for reference. A user's own password change is under /api/v1/me, for everyone signed in with a user of the list.
 * Answers never hold a password hash; a one-time password is in the answer that made it, once.
 */
@RestController
public class UsersController {

    private final UserDirectory users;
    private final ConfigService config;

    /** A user's own password change: the current one, then the new one. */
    public record PasswordForm(String current, String next) { }

    public UsersController(UserDirectory users, ConfigService config) {
        this.users = users;
        this.config = config;
    }

    @GetMapping("/api/v1/admin/users")
    public Map<String, Object> list() {
        ObsConfig.Security sec = config.get().getSecurity();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("users", users.list());
        out.put("builtIn", List.of(
                Map.of("name", sec.getAdmin().getUser() == null ? "admin" : sec.getAdmin().getUser(), "role", "admin"),
                Map.of("name", sec.getViewer().getUser() == null ? "viewer" : sec.getViewer().getUser(), "role", "viewer")));
        out.put("minLength", PasswordRules.MIN_LENGTH);
        return out;
    }

    @PostMapping("/api/v1/admin/users")
    public UserDirectory.Created create(@RequestBody UserDirectory.UserForm form) {
        return users.create(form);
    }

    @PutMapping("/api/v1/admin/users/{name}")
    public UserDirectory.UserView update(@PathVariable String name, @RequestBody UserDirectory.UserForm form, Authentication who) {
        return users.update(name, form, who.getName());
    }

    @PostMapping("/api/v1/admin/users/{name}/reset-password")
    public UserDirectory.Created reset(@PathVariable String name) {
        return users.resetPassword(name);
    }

    @DeleteMapping("/api/v1/admin/users/{name}")
    public Map<String, Object> delete(@PathVariable String name, Authentication who) {
        users.delete(name, who.getName());
        return Map.of("removed", name);
    }

    @PostMapping("/api/v1/me/password")
    public Map<String, Object> changeOwn(@RequestBody PasswordForm form, Authentication who) {
        users.changeOwnPassword(who.getName(), form.current(), form.next());
        return Map.of("changed", true);
    }
}
