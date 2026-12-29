package com.on.ebx.observability.access;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecureFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The named users, besides the built-in admin, viewer and operator accounts of the settings file. Kept in
 * obs.home/secrets/users.json, readable by the service's account only, with bcrypt password hashes. Read once into
 * memory (and again when the file changed on disk), so a sign-in or a request check never waits for the disk; every
 * change is written through a temporary file and moved into place, so the file is never half written.
 * <p>
 * The built-in admin account always exists, so there is always at least one administrator. Nobody can take the
 * administrator role away from themselves, nor switch off or delete their own account: another administrator does.
 */
@Component
public class UserStore {

    /** Letters, digits and . _ - @ (an e-mail address works), as for the built-in accounts. */
    public static final String NAME = "[A-Za-z0-9._@-]{1,64}";

    private static final Logger LOG = LoggerFactory.getLogger(UserStore.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The file's content: a version number, for later changes of the format, and the users. */
    record Contents(int version, List<LocalUser> users) { }

    private final ConfigService config;
    private final PasswordEncoder encoder;
    private volatile Map<String, LocalUser> users = Map.of();
    private volatile long loadedStamp = -1;
    /** The file exists but cannot be read: nothing is written over it until it is fixed or restored. */
    private volatile String unreadable;

    public UserStore(ConfigService config, PasswordEncoder encoder) {
        this.config = config;
        this.encoder = encoder;
        refresh();
    }

    /** Full names: up to 100 characters on one line. */
    static final int FULL_NAME_MAX = 100;
    /** Email addresses: something@domain.tld, up to 254 characters. */
    static final String EMAIL = "[^\\s@]+@[^\\s@]+\\.[^\\s@]+";

    /** The users, by name. */
    public List<LocalUser.View> list() {
        return list(n -> null);
    }

    /** The users, by name, each with its last sign-in. */
    public List<LocalUser.View> list(Function<String, Instant> lastSignIn) {
        return users.values().stream().sorted(Comparator.comparing(u -> u.name().toLowerCase(Locale.ROOT)))
                .map(u -> u.view(lastSignIn.apply(u.name()))).toList();
    }

    /** A user by name (exact), reading the file again first when it changed on disk (used at sign-in). */
    public Optional<LocalUser> forSignIn(String name) {
        refresh();
        return find(name);
    }

    /** At least one named user who is on has the administrator role (from memory). */
    public boolean hasAdmin() {
        return users.values().stream().anyMatch(u -> u.enabled() && u.roles().contains(Role.ADMIN));
    }

    /** A user by name (exact), from memory. */
    public Optional<LocalUser> find(String name) {
        return Optional.ofNullable(name == null ? null : users.get(name));
    }

    /**
     * Adds a user. The password is chosen by the administrator (it may be simple), so it must be changed at the first
     * sign-in, then to one that follows the password rules.
     */
    public synchronized LocalUser.View create(String name, Set<Role> roles, String password) {
        return create(name, null, null, roles, password);
    }

    /** Adds a user with, optional, the person's full name and e-mail address (blank = not given). */
    public synchronized LocalUser.View create(String name, String fullName, String email, Set<Role> roles, String password) {
        String fn = fullName(fullName);
        String em = email(email);
        String n = name == null ? "" : name.trim();
        if (!n.matches(NAME)) {
            throw new IllegalArgumentException("User name: 1 to 64 letters, digits, . _ - or @ (no spaces).");
        }
        if (users.keySet().stream().anyMatch(n::equalsIgnoreCase) || builtIn(n)) {
            throw new IllegalStateException("A user named " + n + " already exists.");
        }
        checkRoles(roles);
        if (PasswordRules.SSO.equals(policy())) {
            PasswordRules.check(policy(), n, password);
        }
        PasswordRules.checkChosenForSomeone(password);
        Instant now = Instant.now();
        LocalUser u = new LocalUser(n, roles, encoder.encode(password), true, true, now, now, fn, em);
        save(put(u));
        return u.view();
    }

    /**
     * A change of one user from the Users screen: new roles, on or off, full name, e-mail address (null = unchanged;
     * a blank full name or e-mail address removes it).
     */
    public record Change(String name, Set<Role> roles, Boolean enabled, String fullName, String email) {

        public Change(String name, Set<Role> roles, Boolean enabled) {
            this(name, roles, enabled, null, null);
        }
    }

    /** Changes the roles of a user; not one's own administrator role. */
    public synchronized LocalUser.View setRoles(String name, Set<Role> roles, String byWhom) {
        apply(List.of(new Change(name, roles, null)), byWhom);
        return existing(name).view();
    }

    /** Switches a user on or off; not oneself. */
    public synchronized LocalUser.View setEnabled(String name, boolean enabled, String byWhom) {
        apply(List.of(new Change(name, null, enabled)), byWhom);
        return existing(name).view();
    }

    /**
     * Several changes at once, in one write: all are checked first, and none is saved when one is refused. Nobody
     * takes the administrator role away from themselves or switches off their own account.
     */
    public synchronized void apply(List<Change> changes, String byWhom) {
        Map<String, LocalUser> next = new LinkedHashMap<>(users);
        for (Change c : changes) {
            applyTo(next, c, byWhom);
        }
        if (!changes.isEmpty()) {
            save(next);
        }
    }

    /** A user to add by an import: roles, full name and email (null = none), on or off. */
    public record NewUser(String name, Set<Role> roles, String fullName, String email, boolean enabled) { }

    /**
     * An import: new users (all with the same first password, changed at their first sign-in) and changes, checked
     * together and saved in one write; none is saved when one is refused.
     */
    public synchronized void importAll(List<NewUser> adds, String password, List<Change> changes, String byWhom) {
        Map<String, LocalUser> next = new LinkedHashMap<>(users);
        if (!adds.isEmpty()) {
            if (PasswordRules.SSO.equals(policy())) {
                PasswordRules.check(policy(), null, password);
            }
            PasswordRules.checkChosenForSomeone(password);
            String hash = encoder.encode(password);
            Instant now = Instant.now();
            for (NewUser a : adds) {
                String n = a.name() == null ? "" : a.name().trim();
                if (!n.matches(NAME)) {
                    throw new IllegalArgumentException("User name: 1 to 64 letters, digits, . _ - or @ (no spaces).");
                }
                if (next.keySet().stream().anyMatch(n::equalsIgnoreCase) || builtIn(n)) {
                    throw new IllegalStateException("A user named " + n + " already exists.");
                }
                checkRoles(a.roles());
                next.put(n, new LocalUser(n, a.roles(), hash, a.enabled(), true, now, now, fullName(a.fullName()), email(a.email())));
            }
        }
        for (Change c : changes) {
            applyTo(next, c, byWhom);
        }
        if (!adds.isEmpty() || !changes.isEmpty()) {
            save(next);
        }
    }

    /** The password rules of the settings: lite, secure or sso. */
    public String policy() {
        return config.get().getSecurity().effectivePasswordPolicy();
    }

    /** An administrator chooses a new password for a user, to be changed at their next sign-in. */
    public synchronized LocalUser.View resetPassword(String name, String password) {
        LocalUser u = existing(name);
        if (PasswordRules.SSO.equals(policy())) {
            PasswordRules.check(policy(), u.name(), password);
        }
        PasswordRules.checkChosenForSomeone(password);
        return update(u.withPassword(encoder.encode(password), true));
    }

    /** A user changes their own password, giving the current one. */
    public synchronized void changeOwnPassword(String name, String current, String password) {
        LocalUser u = existing(name);
        if (current == null || !encoder.matches(current, u.passwordHash())) {
            throw new IllegalArgumentException("The current password is not right.");
        }
        if (password != null && password.equals(current)) {
            throw new IllegalArgumentException("Choose a new password, different from the current one.");
        }
        PasswordRules.check(policy(), u.name(), password);
        update(u.withPassword(encoder.encode(password), false));
    }

    /** Deletes a user; not oneself. */
    public synchronized void delete(String name, String byWhom) {
        LocalUser u = existing(name);
        if (u.name().equals(byWhom)) {
            throw new IllegalStateException("You cannot delete your own account: ask another administrator.");
        }
        Map<String, LocalUser> next = new LinkedHashMap<>(users);
        next.remove(u.name());
        save(next);
    }

    /** The name is one of the built-in accounts of the settings file (admin, viewer, operator by default). */
    public boolean builtIn(String name) {
        ObsConfig.Security s = config.get().getSecurity();
        return List.of(s.getAdmin(), s.getViewer(), s.getOperator()).stream()
                .map(ObsConfig.Account::getUser).anyMatch(u -> u != null && u.equalsIgnoreCase(name));
    }

    Path file() {
        return config.get().secretsDir().resolve("users.json");
    }

    private LocalUser existing(String name) {
        return find(name).orElseThrow(() -> new IllegalArgumentException("No user named " + name + "."));
    }

    /** One change checked and made in next (not saved). */
    private static void applyTo(Map<String, LocalUser> next, Change c, String byWhom) {
        LocalUser u = Optional.ofNullable(c.name() == null ? null : next.get(c.name()))
                .orElseThrow(() -> new IllegalArgumentException("No user named " + c.name() + "."));
        if (c.roles() != null) {
            checkRoles(c.roles());
            if (u.name().equals(byWhom) && u.roles().contains(Role.ADMIN) && !c.roles().contains(Role.ADMIN)) {
                throw new IllegalStateException("You cannot take the administrator role away from yourself: ask another administrator.");
            }
            u = u.withRoles(c.roles());
        }
        if (c.enabled() != null) {
            if (!c.enabled() && u.name().equals(byWhom)) {
                throw new IllegalStateException("You cannot switch off your own account: ask another administrator.");
            }
            u = u.withEnabled(c.enabled());
        }
        if (c.fullName() != null) {
            u = u.withFullName(fullName(c.fullName()));
        }
        if (c.email() != null) {
            u = u.withEmail(email(c.email()));
        }
        next.put(u.name(), u);
    }

    /** A full name as kept: trimmed, null when blank; refused when too long or on several lines. */
    static String fullName(String v) {
        String t = v == null ? "" : v.strip();
        if (t.isEmpty()) {
            return null;
        }
        if (t.length() > FULL_NAME_MAX || t.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Full name: up to " + FULL_NAME_MAX + " characters, on one line.");
        }
        return t;
    }

    /** An email address as kept: trimmed, null when blank; refused when it does not look like one. */
    static String email(String v) {
        String t = v == null ? "" : v.strip();
        if (t.isEmpty()) {
            return null;
        }
        if (t.length() > 254 || !t.matches(EMAIL)) {
            throw new IllegalArgumentException("Email: an address such as jane.doe@example.com.");
        }
        return t;
    }

    private static void checkRoles(Set<Role> roles) {
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("Give the user at least one role: admin, operator or viewer.");
        }
    }

    private LocalUser.View update(LocalUser u) {
        save(put(u));
        return u.view();
    }

    private Map<String, LocalUser> put(LocalUser u) {
        Map<String, LocalUser> next = new LinkedHashMap<>(users);
        next.put(u.name(), u);
        return next;
    }

    /** Writes the users (temporary file, then moved into place), then uses them. */
    private void save(Map<String, LocalUser> next) {
        Path f = file();
        if (unreadable != null) {
            throw new IllegalStateException("The users file " + f + " cannot be read (" + unreadable + "): fix or restore it, then try again.");
        }
        Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
        try {
            Files.createDirectories(f.getParent());
            SecureFiles.writeTemporary(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(new Contents(1, new ArrayList<>(next.values()))));
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            users = Map.copyOf(next);
            loadedStamp = stamp(f);
        } catch (IOException e) {
            throw new UncheckedIOException("The users cannot be saved in " + f + ": " + e.getMessage(), e);
        }
    }

    /** Reads the file when it changed since it was last read; a file that cannot be read signs nobody in and is never written over. */
    private synchronized void refresh() {
        Path f = file();
        long s = stamp(f);
        if (s == loadedStamp) {
            return;
        }
        unreadable = null;
        if (s == 0) {
            users = Map.of();
            loadedStamp = 0;
            return;
        }
        try {
            Contents c = JSON.readValue(Files.readString(f), Contents.class);
            List<LocalUser> list = c.users() == null ? List.of() : c.users();
            users = list.stream().filter(u -> u.name() != null).collect(Collectors.toUnmodifiableMap(LocalUser::name, Function.identity(), (a, b) -> a));
            loadedStamp = s;
        } catch (IOException | RuntimeException e) {
            LOG.error("The users file {} cannot be read ({}); named users cannot sign in until it is fixed or restored.", f, e.getMessage());
            unreadable = e.getMessage();
            users = Map.of();
            loadedStamp = s;
        }
    }

    /** The file's last change time; 0 when it does not exist. */
    private static long stamp(Path f) {
        try {
            return Files.exists(f) ? Files.getLastModifiedTime(f).toMillis() : 0;
        } catch (IOException e) {
            return 0;
        }
    }
}
