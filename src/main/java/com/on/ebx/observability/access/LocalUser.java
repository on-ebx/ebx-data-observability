package com.on.ebx.observability.access;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * A named user of this service, kept in obs.home/secrets/users.json: name, roles, the password hash (bcrypt, never
 * the password itself), whether the account is on, and whether the password has to be changed at the next sign-in
 * (true after an administrator chose it); and, optional, the person's full name and e-mail address (null when not given).
 */
public record LocalUser(String name, Set<Role> roles, String passwordHash, boolean enabled, boolean mustChangePassword,
                        Instant created, Instant changed, String fullName, String email) {

    public LocalUser {
        roles = roles == null || roles.isEmpty() ? EnumSet.noneOf(Role.class) : EnumSet.copyOf(roles);
    }

    LocalUser withRoles(Set<Role> r) {
        return new LocalUser(name, r, passwordHash, enabled, mustChangePassword, created, Instant.now(), fullName, email);
    }

    LocalUser withEnabled(boolean on) {
        return new LocalUser(name, roles, passwordHash, on, mustChangePassword, created, Instant.now(), fullName, email);
    }

    LocalUser withPassword(String hash, boolean mustChange) {
        return new LocalUser(name, roles, hash, enabled, mustChange, created, Instant.now(), fullName, email);
    }

    LocalUser withFullName(String n) {
        return new LocalUser(name, roles, passwordHash, enabled, mustChangePassword, created, Instant.now(), n, email);
    }

    LocalUser withEmail(String e) {
        return new LocalUser(name, roles, passwordHash, enabled, mustChangePassword, created, Instant.now(), fullName, e);
    }

    /** What the screens get: everything but the password hash. */
    public View view() {
        return view(null);
    }

    /** What the screens get, with the time of the last sign-in (null when not known). */
    public View view(Instant lastSignIn) {
        return new View(name, fullName, email, roles.stream().map(Role::id).toList(), enabled, mustChangePassword, created, changed, lastSignIn);
    }

    public record View(String name, String fullName, String email, List<String> roles, boolean enabled, boolean mustChangePassword,
                       Instant created, Instant changed, Instant lastSignIn) { }
}
