package com.on.ebx.observability.config;

import java.text.Normalizer;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Environment names. People type a free label ("Sales EU", "Prod EU 6.3"); the service keeps a short id
 * made from it ("sales-eu", "prod-eu-6-3") as the key for history, alerts and addresses. The id is made once,
 * when the environment is added, and never changes, so renaming the label keeps all history.
 */
public final class InstanceIds {

    public static final int MAX_LABEL = 80;
    private static final int MAX_ID = 40;

    private InstanceIds() { }

    /** True for an id the service accepts: letters, digits, - and _, 1 to 40 characters. */
    public static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9_-]{1," + MAX_ID + "}");
    }

    /** Null when the label is fine; otherwise why not. Spaces, dots and accents are allowed. */
    public static String labelProblem(String label) {
        if (label == null || label.isBlank()) {
            return "Give the environment a name.";
        }
        if (label.trim().length() > MAX_LABEL) {
            return "The name is longer than " + MAX_LABEL + " characters.";
        }
        if (label.codePoints().anyMatch(Character::isISOControl)) {
            return "The name contains a line break or another control character.";
        }
        return null;
    }

    /** "Sales EU 6.3" -> "sales-eu-6-3"; accents are dropped, anything else becomes a dash. */
    public static String slug(String label) {
        String s = label == null ? "" : Normalizer.normalize(label, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        s = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        if (s.length() > MAX_ID) {
            s = s.substring(0, MAX_ID).replaceAll("-+$", "");
        }
        return s.isEmpty() ? "ebx" : s;
    }

    /** The slug of the label, with -2, -3 ... added when another environment already uses it (case ignored). */
    public static String newId(String label, Collection<String> taken) {
        Set<String> used = new HashSet<>();
        for (String t : taken) {
            if (t != null) {
                used.add(t.toLowerCase(Locale.ROOT));
            }
        }
        String base = slug(label);
        String id = base;
        for (int n = 2; used.contains(id); n++) {
            String suffix = "-" + n;
            id = (base.length() + suffix.length() > MAX_ID ? base.substring(0, MAX_ID - suffix.length()) : base) + suffix;
        }
        return id;
    }
}
