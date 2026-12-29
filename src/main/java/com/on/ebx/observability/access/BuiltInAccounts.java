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
import java.util.concurrent.ConcurrentHashMap;

/**
 * The built-in admin, operator and viewer accounts of the settings file, seen as people: their password may be simple
 * when an administrator (or the first-run setup) set it; when it does not follow the password rules, its owner chooses
 * a new one at their next sign-in, written back to the settings (encrypted like every password). Whether a password
 * follows the rules is worked out once per stored value and rule, so a request check never decrypts.
 */
@Component
public class BuiltInAccounts {

    /** A built-in account: its user name, its role and the setting that holds its password. */
    public record Account(String name, Role role, String passwordKey) { }

    private final ConfigService config;
    private final SecretResolver secrets;
    private final Map<String, Boolean> following = new ConcurrentHashMap<>();

    public BuiltInAccounts(ConfigService config, SecretResolver secrets) {
        this.config = config;
        this.secrets = secrets;
    }

    /** The three accounts, with their user names as set. */
    public List<Account> all() {
        ObsConfig.Security s = config.get().getSecurity();
        return List.of(new Account(name(s.getAdmin(), "admin"), Role.ADMIN, "obs.security.admin.password"),
                new Account(name(s.getOperator(), "operator"), Role.OPERATOR, "obs.security.operator.password"),
                new Account(name(s.getViewer(), "viewer"), Role.VIEWER, "obs.security.viewer.password"));
    }

    public Optional<Account> find(String name) {
        return all().stream().filter(a -> a.name().equals(name)).findFirst();
    }

    /** The account has a password in the settings (the viewer and operator accounts are off without one). One look in memory. */
    public boolean hasPassword(Account a) {
        String stored = stored(a);
        return stored != null && !stored.isBlank();
    }

    /** The account has a password that does not follow the password rules: its owner changes it first. */
    public boolean mustChange(String name) {
        Optional<Account> a = find(name);
        if (a.isEmpty()) {
            return false;
        }
        String stored = stored(a.get());
        if (stored == null || stored.isBlank()) {
            return false;   // no password: the one-time admin password, or an account that is off
        }
        String policy = rulesFor();
        if (following.size() > 50) {
            following.clear();
        }
        return !following.computeIfAbsent(policy + "|" + a.get().name() + "|" + stored, k -> {
            String pwd = secrets.resolve(stored);
            return pwd == null || PasswordRules.accepts(policy, a.get().name(), pwd);
        });
    }

    /** The owner of a built-in account replaces its password, giving the current one; the rules apply. */
    public synchronized void changePassword(String name, String current, String password) throws IOException {
        Account a = find(name).orElseThrow(() -> new IllegalArgumentException("No built-in account " + name + "."));
        String now = secrets.resolve(stored(a));
        if (current == null || now == null || !MessageDigest.isEqual(now.getBytes(StandardCharsets.UTF_8), current.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("The current password is not right.");
        }
        if (password != null && password.equals(current)) {
            throw new IllegalArgumentException("Choose a new password, different from the current one.");
        }
        PasswordRules.check(rulesFor(), a.name(), password);
        config.setValues(Map.of(a.passwordKey(), secrets.protect(password)));
    }

    /** The rules for the built-in accounts: as set, except single sign-on (they keep their passwords), which is lite. */
    private String rulesFor() {
        String p = config.get().getSecurity().effectivePasswordPolicy();
        return PasswordRules.SSO.equals(p) ? PasswordRules.LITE : p;
    }

    private String stored(Account a) {
        ObsConfig.Security s = config.get().getSecurity();
        return switch (a.role()) {
            case ADMIN -> s.getAdmin().getPassword();
            case OPERATOR -> s.getOperator().getPassword();
            case VIEWER -> s.getViewer().getPassword();
        };
    }

    private static String name(ObsConfig.Account a, String otherwise) {
        return a.getUser() == null || a.getUser().isBlank() ? otherwise : a.getUser();
    }
}
