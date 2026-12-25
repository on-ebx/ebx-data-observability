package com.on.ebx.observability.config;

import java.util.Locale;

/**
 * A person who signs in with a user name and password of this service (obs.security.users[n].*), next to the two
 * built-in accounts and single sign-on. Admins manage them on Configuration → Users; the file holds the password
 * only as a hash (BCrypt, written {bcrypt}...), never the password itself.
 */
public class UserAccount {

    /** What a user may do: view everything; also handle alerts and run checks (operator); also change settings (admin). */
    public enum Role {
        VIEWER, OPERATOR, ADMIN;

        /** The role written in the file (admin, operator or viewer, any case); null when it is none of them. */
        public static Role of(String text) {
            if (text == null) {
                return null;
            }
            try {
                return valueOf(text.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** the name to sign in with: letters, digits and . _ - @, 2 to 64 characters */
    private String name;
    /** the person's name, as shown in the top bar and the audit trail */
    private String displayName;
    private String email;
    /** admin, operator or viewer (default viewer) */
    private String role = "viewer";
    /** the password as a hash ({bcrypt}$2a$...), set by the screens; never the password itself */
    private String passwordHash;
    /** false: the user cannot sign in (kept, so it can be switched on again) */
    private boolean enabled = true;
    /** true after an admin set a one-time password: the user chooses their own at the next sign-in */
    private boolean mustChangePassword;

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isMustChangePassword() { return mustChangePassword; }
    public void setMustChangePassword(boolean mustChangePassword) { this.mustChangePassword = mustChangePassword; }

    /** The role, viewer when it is missing or not one of the three. */
    public Role roleOrViewer() {
        Role r = Role.of(role);
        return r == null ? Role.VIEWER : r;
    }

    /** A copy, so a change is made on a copy and saved, never on the live settings. */
    public UserAccount copy() {
        UserAccount u = new UserAccount();
        u.name = name;
        u.displayName = displayName;
        u.email = email;
        u.role = role;
        u.passwordHash = passwordHash;
        u.enabled = enabled;
        u.mustChangePassword = mustChangePassword;
        return u;
    }
}
