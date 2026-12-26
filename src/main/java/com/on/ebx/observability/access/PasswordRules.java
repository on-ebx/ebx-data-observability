package com.on.ebx.observability.access;

import java.util.Locale;

/**
 * The rules a password of a named user follows, set by an administrator (obs.security.password-policy), each refusal
 * with a sentence people can act on:
 * <ul>
 *   <li>lite (default): any password (not empty, at most 128 characters);</li>
 *   <li>secure: at least 12 characters, with letters, digits and a special character, without the user name;</li>
 *   <li>sso: named users sign in with single sign-on only, so they have no password here.</li>
 * </ul>
 * A password an administrator sets for someone (a new user, a reset, a built-in account) only has to be there
 * ({@link #checkChosenForSomeone}): the person replaces it at their next sign-in when it does not follow the rules.
 */
public final class PasswordRules {

    public static final String LITE = "lite";
    public static final String SECURE = "secure";
    public static final String SSO = "sso";
    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 128;

    private PasswordRules() {
    }

    /** Refuses a password the policy does not accept. */
    public static void check(String policy, String user, String password) {
        if (SSO.equals(policy)) {
            throw new IllegalStateException("Named users sign in with single sign-on (Password rules: Single sign-on), so they have no password here.");
        }
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Choose a password.");
        }
        if (password.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Choose a password of at most " + MAX_LENGTH + " characters.");
        }
        if (LITE.equals(policy)) {
            return;
        }
        if (password.length() < MIN_LENGTH) {
            throw new IllegalArgumentException("Choose a password of at least " + MIN_LENGTH + " characters.");
        }
        if (password.chars().noneMatch(Character::isLetter) || password.chars().noneMatch(Character::isDigit)
                || password.chars().allMatch(Character::isLetterOrDigit)) {
            throw new IllegalArgumentException("Choose a password with letters, digits and a special character (such as - ! # or @).");
        }
        if (user != null && !user.isBlank() && password.toLowerCase(Locale.ROOT).contains(user.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Choose a password that does not contain the user name.");
        }
    }

    /** Whether a password follows the rules (sso: there is no rule for the built-in accounts' passwords). */
    public static boolean accepts(String policy, String user, String password) {
        try {
            check(SSO.equals(policy) ? LITE : policy, user, password);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** A password an administrator chooses for someone else: present and not too long; the rules apply when they change it. */
    public static void checkChosenForSomeone(String password) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Choose a password.");
        }
        if (password.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Choose a password of at most " + MAX_LENGTH + " characters.");
        }
    }

    /** The rule in one sentence, for the screens. */
    public static String describe(String policy) {
        return switch (policy) {
            case SECURE -> "At least 12 characters, with letters, digits and a special character, without the user name.";
            case SSO -> "Named users sign in with single sign-on.";
            default -> "Any password.";
        };
    }
}
