package com.on.ebx.observability.access;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The built-in admin account of the settings file, seen as a person: its owner changes its password with the key next
 * to their name, following the password rules, and the new one is written back to the settings (encrypted like every
 * password). It is never forced to change: neither a password an administrator or the first-run setup chose, nor one
 * that a later change of the rules would refuse. Everyone else is a named user (Users and permissions).
 */
@Component
public class BuiltInAccounts {

    /** A built-in account: its user name, its role and the setting that holds its password. */
    public record Account(String name, Role role, String passwordKey) { }

    private final ConfigService config;
    private final SecretResolver secrets;

    public BuiltInAccounts(ConfigService config, SecretResolver secrets) {
        this.config = config;
        this.secrets = secrets;
    }

    /** The built-in accounts, with their user names as set: the admin account only. */
    public List<Account> all() {
        ObsConfig.Security s = config.get().getSecurity();
        return List.of(new Account(name(s.getAdmin(), "admin"), Role.ADMIN, "obs.security.admin.password"));
    }

    public Optional<Account> find(String name) {
        return all().stream().filter(a -> a.name().equals(name)).findFirst();
    }

    /** The owner of a built-in account replaces its password, giving the current one; the rules apply. */
    public synchronized void changePassword(String name, String current, String password) throws IOException {
        Account a = find(name).orElseThrow(() -> new IllegalArgumentException("No built-in account " + name + "."));
        String now = secrets.resolve(config.get().getSecurity().getAdmin().getPassword());
        if (current == null || now == null || !MessageDigest.isEqual(now.getBytes(StandardCharsets.UTF_8), current.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("The current password is not right.");
        }
        if (password != null && password.equals(current)) {
            throw new IllegalArgumentException("Choose a new password, different from the current one.");
        }
        PasswordRules.check(rulesFor(), a.name(), password);
        config.setValues(Map.of(a.passwordKey(), secrets.protect(password)));
    }

    /** The rules for the built-in account: as set, except single sign-on (it keeps its password), which is lite. */
    private String rulesFor() {
        String p = config.get().getSecurity().effectivePasswordPolicy();
        return PasswordRules.SSO.equals(p) ? PasswordRules.LITE : p;
    }

    private static String name(ObsConfig.Account a, String otherwise) {
        return a.getUser() == null || a.getUser().isBlank() ? otherwise : a.getUser();
    }
}
