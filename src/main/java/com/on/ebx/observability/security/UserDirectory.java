package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.UserAccount;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The users of this service (obs.security.users[n]): list, add, change, reset a password, remove, and a user's own
 * password change. Passwords are kept as hashes only; an admin never chooses one: adding a user or resetting gives a
 * one-time password, shown once, that the user replaces at the next sign-in. An admin cannot remove, switch off or
 * lower their own account, so nobody locks themselves out. Every change is written to the settings file at once.
 */
@Service
public class UserDirectory {

    /** A user name: letters, digits and . _ - @, 2 to 64 characters, so it is also a safe e-mail or login id. */
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9._@-]{2,64}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

    private final ConfigService config;
    private final PasswordEncoder encoder;

    /** What the screens show of a user: never the password hash. */
    public record UserView(String name, String displayName, String email, String role, boolean enabled, boolean mustChangePassword) {
        static UserView of(UserAccount u) {
            return new UserView(u.getName(), u.getDisplayName(), u.getEmail(), u.roleOrViewer().name().toLowerCase(Locale.ROOT),
                    u.isEnabled(), u.isMustChangePassword());
        }
    }

    /** A user added, or a password reset: the one-time password is in this answer only. */
    public record Created(UserView user, String oneTimePassword) { }

    /** A user's details as sent by the screens (enabled is left as it is when null). */
    public record UserForm(String name, String displayName, String email, String role, Boolean enabled) { }

    public UserDirectory(ConfigService config, PasswordEncoder encoder) {
        this.config = config;
        this.encoder = encoder;
    }

    /** The users, in the order of the file. */
    public List<UserView> list() {
        return config.get().getSecurity().getUsers().stream().map(UserView::of).toList();
    }

    /** A user by name, whatever the case. */
    public Optional<UserAccount> find(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return config.get().getSecurity().getUsers().stream().filter(u -> name.equalsIgnoreCase(u.getName())).findFirst();
    }

    /** Adds a user with a one-time password. */
    public synchronized Created create(UserForm f) {
        String name = f.name() == null ? "" : f.name().trim();
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Choose a user name of 2 to 64 letters, digits or . _ - @ (no spaces).");
        }
        if (builtIn(name)) {
            throw new IllegalArgumentException("'" + name + "' is the name of a built-in account: choose another name.");
        }
        if (find(name).isPresent()) {
            throw new IllegalArgumentException("There is already a user '" + name + "'.");
        }
        UserAccount u = new UserAccount();
        u.setName(name);
        details(u, f);
        String once = PasswordRules.oneTime();
        u.setPasswordHash(encoder.encode(once));
        u.setMustChangePassword(true);
        List<UserAccount> all = copies();
        all.add(u);
        save(all);
        return new Created(UserView.of(u), once);
    }

    /** Changes a user's name shown, e-mail, role or on/off; {@code by} is the admin making the change. */
    public synchronized UserView update(String name, UserForm f, String by) {
        List<UserAccount> all = copies();
        UserAccount u = in(all, name);
        UserAccount.Role before = u.roleOrViewer();
        details(u, f);
        boolean lowered = before == UserAccount.Role.ADMIN && u.roleOrViewer() != UserAccount.Role.ADMIN;
        if (u.getName().equalsIgnoreCase(by) && (lowered || !u.isEnabled())) {
            throw new IllegalArgumentException("You cannot lower or switch off your own account: ask another administrator.");
        }
        save(all);
        return UserView.of(u);
    }

    /** A new one-time password for a user, who chooses their own at the next sign-in. */
    public synchronized Created resetPassword(String name) {
        List<UserAccount> all = copies();
        UserAccount u = in(all, name);
        String once = PasswordRules.oneTime();
        u.setPasswordHash(encoder.encode(once));
        u.setMustChangePassword(true);
        save(all);
        return new Created(UserView.of(u), once);
    }

    /** Removes a user; an admin cannot remove themselves. */
    public synchronized void delete(String name, String by) {
        if (name.equalsIgnoreCase(by)) {
            throw new IllegalArgumentException("You cannot remove your own account: ask another administrator.");
        }
        List<UserAccount> all = copies();
        all.remove(in(all, name));
        save(all);
    }

    /** A user changes their own password: the current one is checked, the new one follows {@link PasswordRules}. */
    public synchronized void changeOwnPassword(String name, String current, String next) {
        List<UserAccount> all = copies();
        UserAccount u = all.stream().filter(x -> x.getName().equalsIgnoreCase(name)).findFirst().orElseThrow(() ->
                new IllegalStateException("This account's password is set by an administrator (Configuration → Passwords) "
                        + "or by your identity provider."));
        if (current == null || u.getPasswordHash() == null || !encoder.matches(current, u.getPasswordHash())) {
            throw new SecurityException("The current password is not right.");
        }
        PasswordRules.check(u.getName(), next);
        if (encoder.matches(next, u.getPasswordHash())) {
            throw new IllegalArgumentException("Choose a password other than the current one.");
        }
        u.setPasswordHash(encoder.encode(next));
        u.setMustChangePassword(false);
        save(all);
    }

    /** Whether a name is one of the two built-in accounts. */
    public boolean builtIn(String name) {
        ObsConfig.Security sec = config.get().getSecurity();
        String admin = sec.getAdmin().getUser() == null ? "admin" : sec.getAdmin().getUser();
        String viewer = sec.getViewer().getUser() == null ? "viewer" : sec.getViewer().getUser();
        return name.equalsIgnoreCase(admin) || name.equalsIgnoreCase(viewer);
    }

    private static void details(UserAccount u, UserForm f) {
        String display = f.displayName() == null ? "" : f.displayName().trim();
        if (display.length() > 80) {
            throw new IllegalArgumentException("Keep the name under 80 characters.");
        }
        String email = f.email() == null ? "" : f.email().trim();
        if (!email.isEmpty() && !EMAIL.matcher(email).matches()) {
            throw new IllegalArgumentException("'" + email + "' is not an e-mail address.");
        }
        UserAccount.Role role = UserAccount.Role.of(f.role() == null ? "viewer" : f.role());
        if (role == null) {
            throw new IllegalArgumentException("The role is admin, operator or viewer.");
        }
        u.setDisplayName(display.isEmpty() ? null : display);
        u.setEmail(email.isEmpty() ? null : email);
        u.setRole(role.name().toLowerCase(Locale.ROOT));
        if (f.enabled() != null) {
            u.setEnabled(f.enabled());
        }
    }

    private List<UserAccount> copies() {
        List<UserAccount> all = new ArrayList<>();
        for (UserAccount u : config.get().getSecurity().getUsers()) {
            all.add(u.copy());
        }
        return all;
    }

    private static UserAccount in(List<UserAccount> all, String name) {
        return all.stream().filter(u -> u.getName() != null && u.getName().equalsIgnoreCase(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("There is no user '" + name + "'."));
    }

    private void save(List<UserAccount> all) {
        try {
            config.saveUsers(all);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write the settings file: " + e.getMessage(), e);
        }
    }
}
