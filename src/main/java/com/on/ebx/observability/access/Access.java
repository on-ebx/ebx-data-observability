package com.on.ebx.observability.access;

import java.util.Locale;

/**
 * What a role may do in one area of the screens: change it ({@link #RW}), only look at it ({@link #RO}), or not see
 * it at all ({@link #HIDDEN}). Ordered from most to least: a person with several roles gets the most of them.
 */
public enum Access {
    RW, RO, HIDDEN;

    /** rw, ro or hidden (also read-write, read-only), or an error people can act on. */
    public static Access parse(String text) {
        String t = text == null ? "" : text.trim().toLowerCase(Locale.ROOT).replace("_", "-");
        return switch (t) {
            case "rw", "read-write", "write" -> RW;
            case "ro", "read-only", "read" -> RO;
            case "hidden", "none", "off" -> HIDDEN;
            default -> throw new IllegalArgumentException("Unknown permission '" + text + "': use rw, ro or hidden.");
        };
    }

    /** rw, ro or hidden: the value written in the settings and sent to the screen. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The larger of the two: RW over RO over HIDDEN. */
    public Access or(Access other) {
        return other == null || ordinal() <= other.ordinal() ? this : other;
    }

    /** This one, lowered to the ceiling when it is above it. */
    public Access atMost(Access ceiling) {
        return ordinal() < ceiling.ordinal() ? ceiling : this;
    }

    public boolean canRead() {
        return this != HIDDEN;
    }

    public boolean canChange() {
        return this == RW;
    }
}
