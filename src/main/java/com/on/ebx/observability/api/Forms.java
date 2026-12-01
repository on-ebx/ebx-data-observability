package com.on.ebx.observability.api;

/** Small helpers for the values the screens send. */
public final class Forms {

    private Forms() {
    }

    /** The text without surrounding spaces; null when nothing is left. */
    public static String trim(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    public static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
