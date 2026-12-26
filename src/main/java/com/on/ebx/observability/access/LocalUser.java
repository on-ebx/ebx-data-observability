package com.on.ebx.observability.access;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * A named user of this service, kept in obs.home/secrets/users.json: name, roles, the password hash (bcrypt, never
 * the password itself), whether the account is on, and whether the password has to be changed at the next sign-in
 * (true after an administrator chose it).
 */
public record LocalUser(String name, Set<Role> roles, String passwordHash, boolean enabled, boolean mustChangePassword,
                        Instant created, Instant changed) {

    public LocalUser {
        roles = roles == null || roles.isEmpty() ? EnumSet.noneOf(Role.class) : EnumSet.copyOf(roles);
    }

    LocalUser withRoles(Set<Role> r) {
        return new LocalUser(name, r, passwordHash, enabled, mustChangePassword, created, Instant.now());
    }

    LocalUser withEnabled(boolean on) {
        return new LocalUser(name, roles, passwordHash, on, mustChangePassword, created, Instant.now());
    }

    LocalUser withPassword(String hash, boolean mustChange) {
        return new LocalUser(name, roles, hash, enabled, mustChange, created, Instant.now());
    }

    /** What the screens get: everything but the password hash. */
    public View view() {
        return new View(name, roles.stream().map(Role::id).toList(), enabled, mustChangePassword, created, changed);
    }

    public record View(String name, List<String> roles, boolean enabled, boolean mustChangePassword, Instant created, Instant changed) { }
}
