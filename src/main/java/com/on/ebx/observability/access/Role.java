package com.on.ebx.observability.access;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The three roles of this service. A person may hold several.
 * <ul>
 *   <li>{@link #ADMIN}: changes the configuration, the users and their permissions.</li>
 *   <li>{@link #OPERATOR}: runs the actions of the control plane (start, stop, restart EBX, CI/CD pipelines).</li>
 *   <li>{@link #VIEWER}: looks at the dashboard, alerts and events.</li>
 * </ul>
 * A person has exactly the roles they were given, and may do what any of them allows (the union). Every role may view
 * by default; what each role sees is set per screen area ({@link Permissions}). ADMIN does not include OPERATOR, so
 * that changing the settings and running production stay separate duties unless both are given.
 */
public enum Role {
    ADMIN("administrator"),
    OPERATOR("operator"),
    VIEWER("viewer");

    private final String label;

    Role(String label) {
        this.label = label;
    }

    /** The Spring Security authority of this role: ROLE_ADMIN, ROLE_OPERATOR, ROLE_VIEWER. */
    public String authority() {
        return "ROLE_" + name();
    }

    /** The lower-case name used in settings and on screens: admin, operator, viewer. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** How people call it in sentences: administrator, operator, viewer. */
    public String label() {
        return label;
    }

    /** A role from its id (admin, operator, viewer; also administrator), or an error people can act on. */
    public static Role parse(String text) {
        String t = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
        for (Role r : values()) {
            if (r.id().equals(t) || r.label.equals(t)) {
                return r;
            }
        }
        throw new IllegalArgumentException("Unknown role '" + text + "': use admin, operator or viewer.");
    }

    /** The roles in a list of ids, comma or space separated; blank gives none. */
    public static Set<Role> parseAll(String text) {
        Set<Role> out = EnumSet.noneOf(Role.class);
        if (text != null) {
            for (String part : text.split("[,;\\s]+")) {
                if (!part.isBlank()) {
                    out.add(parse(part));
                }
            }
        }
        return out;
    }

    /** The authorities of a person holding exactly these roles. */
    public static List<GrantedAuthority> authorities(Collection<Role> roles) {
        Set<Role> all = roles.isEmpty() ? EnumSet.noneOf(Role.class) : EnumSet.copyOf(roles);
        List<GrantedAuthority> out = new ArrayList<>();
        all.forEach(r -> out.add(new SimpleGrantedAuthority(r.authority())));
        return out;
    }

    /** The role names (without ROLE_) that may view: all three. For hasAnyRole in the security rules. */
    public static String[] any() {
        return new String[] {ADMIN.name(), OPERATOR.name(), VIEWER.name()};
    }

    /** The roles of a signed-in person, from their authorities; none when not signed in. */
    public static Set<Role> of(Authentication auth) {
        Set<Role> out = EnumSet.noneOf(Role.class);
        if (auth == null || !auth.isAuthenticated()) {
            return out;
        }
        for (GrantedAuthority a : auth.getAuthorities()) {
            for (Role r : values()) {
                if (r.authority().equals(a.getAuthority())) {
                    out.add(r);
                }
            }
        }
        return out;
    }

    /** Whether a signed-in person holds this role. */
    public boolean heldBy(Authentication auth) {
        return of(auth).contains(this);
    }
}
