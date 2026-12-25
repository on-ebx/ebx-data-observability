package com.on.ebx.observability.security;

import com.on.ebx.observability.config.UserAccount;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.util.List;

/**
 * The three roles and what each includes: an admin is also an operator and a viewer, an operator also a viewer.
 * Spring Security checks them as ROLE_ADMIN, ROLE_OPERATOR and ROLE_VIEWER ({@link SecurityConfig}).
 */
public final class Roles {

    public static final String ADMIN = "ADMIN";
    public static final String OPERATOR = "OPERATOR";
    public static final String VIEWER = "VIEWER";

    private Roles() {
    }

    /** The Spring roles of a role, with the ones it includes. */
    public static List<String> of(UserAccount.Role role) {
        return switch (role) {
            case ADMIN -> List.of(ADMIN, OPERATOR, VIEWER);
            case OPERATOR -> List.of(OPERATOR, VIEWER);
            case VIEWER -> List.of(VIEWER);
        };
    }

    /**
     * Whether someone signed in has a role (ADMIN, OPERATOR or VIEWER). The roles a role includes are always granted
     * with it ({@link #of}), so the check is on the role itself.
     */
    public static boolean has(Authentication who, String role) {
        if (who == null) {
            return false;
        }
        for (GrantedAuthority a : who.getAuthorities()) {
            if (a.getAuthority().equals("ROLE_" + role)) {
                return true;
            }
        }
        return false;
    }

    /** The highest role of someone signed in, in words: administrator, operator or viewer. */
    public static String describe(List<String> springRoles) {
        if (springRoles.contains(ADMIN) || springRoles.contains("ROLE_" + ADMIN)) {
            return "administrator";
        }
        return springRoles.contains(OPERATOR) || springRoles.contains("ROLE_" + OPERATOR) ? "operator" : "viewer";
    }
}
