package com.on.ebx.observability.security;

import java.security.SecureRandom;
import java.util.Locale;

/**
 * What a password of a user of this service must be, said in one sentence the screens show as it is: at least
 * {@link #MIN_LENGTH} characters, at most {@link #MAX_LENGTH}, not the user name or containing it, not one
 * character repeated. Long passphrases beat forced symbols, so length is the rule. Also makes one-time passwords.
 */
public final class PasswordRules {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 128;
    /** One-time passwords: no characters that look alike (0 O, 1 l I). */
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordRules() {
    }

    /** Throws IllegalArgumentException with what to change when the password does not follow the rules. */
    public static void check(String user, String password) {
        if (password == null || password.length() < MIN_LENGTH) {
            throw new IllegalArgumentException("Choose a password of at least " + MIN_LENGTH + " characters (a few words make a good one).");
        }
        if (password.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("Choose a password of at most " + MAX_LENGTH + " characters.");
        }
        if (user != null && !user.isBlank() && password.toLowerCase(Locale.ROOT).contains(user.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("The password must not contain the user name.");
        }
        if (password.chars().distinct().count() < 4) {
            throw new IllegalArgumentException("Choose a password with more different characters.");
        }
    }

    /** A one-time password of 16 characters (about 94 bits), shown once to the admin who set it. */
    public static String oneTime() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
