package com.on.ebx.observability.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Line-preserving editor for the properties file. The screens use it so
 * that comments, ordering and keys the screens do not know about stay
 * exactly as the person wrote them.
 */
public final class PropertiesFileEditor {

    private PropertiesFileEditor() { }

    /** Key of a property line, or null for comments and blank lines. */
    public static String keyOf(String line) {
        String t = line.stripLeading();
        if (t.isEmpty() || t.startsWith("#") || t.startsWith("!")) {
            return null;
        }
        int eq = indexOfSeparator(t);
        return (eq < 0 ? t : t.substring(0, eq)).trim();
    }

    private static int indexOfSeparator(String t) {
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '=' || c == ':') {
                return i;
            }
        }
        return -1;
    }

    /**
     * Replaces every line whose key starts with {@code prefix} by
     * {@code newLines}. The new block goes where the first old key was;
     * if there was none, it is appended under {@code header}.
     */
    public static List<String> replaceKeys(List<String> lines, String prefix, List<String> newLines, String header) {
        List<String> out = new ArrayList<>(lines.size() + newLines.size());
        int insertAt = -1;
        for (String line : lines) {
            String key = keyOf(line);
            if (key != null && key.startsWith(prefix)) {
                if (insertAt < 0) {
                    insertAt = out.size();
                }
                continue;
            }
            out.add(line);
        }
        if (insertAt < 0) {
            if (newLines.isEmpty()) {
                return out;
            }
            if (!out.isEmpty() && !out.get(out.size() - 1).isBlank()) {
                out.add("");
            }
            if (header != null) {
                out.add("#--------------------------------------------------------------------");
                out.add("# " + header);
                out.add("#--------------------------------------------------------------------");
            }
            out.addAll(newLines);
        } else {
            out.addAll(insertAt, newLines);
        }
        return out;
    }

    /**
     * Sets one key, keeping the file readable:
     * <ol>
     *   <li>an existing line with the key is changed in place;</li>
     *   <li>otherwise a commented-out example of the key ({@code #key=...}) is turned into the live line,
     *       so the explanation written above it stays with it;</li>
     *   <li>otherwise the line goes after the last setting (or commented example) of the same group
     *       ({@code obs.server.https.port} after the other {@code obs.server.*} lines);</li>
     *   <li>otherwise it is added at the end.</li>
     * </ol>
     * A null value removes the key.
     */
    public static List<String> setValue(List<String> lines, String key, String value) {
        List<String> out = new ArrayList<>(lines);
        for (int i = 0; i < out.size(); i++) {
            if (key.equals(keyOf(out.get(i)))) {
                if (value == null) {
                    out.remove(i);
                } else {
                    out.set(i, line(key, value));
                }
                return out;
            }
        }
        if (value == null) {
            return out;
        }
        for (int i = 0; i < out.size(); i++) {
            if (key.equals(commentedKeyOf(out.get(i)))) {
                out.set(i, line(key, value));
                return out;
            }
        }
        int best = -1;
        int bestShared = 1;
        String[] parts = key.split("\\.");
        for (int i = 0; i < out.size(); i++) {
            String k = keyOf(out.get(i));
            if (k == null) {
                // commented examples count too, so a new setting joins its documented group
                k = commentedKeyOf(out.get(i));
            }
            if (k == null) {
                continue;
            }
            int shared = sharedSegments(parts, k.split("\\."));
            if (shared > bestShared || (shared == bestShared && best >= 0 && shared > 1)) {
                bestShared = shared;
                best = i;
            }
        }
        if (best >= 0) {
            out.add(best + 1, line(key, value));
        } else {
            out.add(line(key, value));
        }
        return out;
    }

    /** Key of a commented-out property line such as "#obs.server.https.port=8443", else null. */
    static String commentedKeyOf(String line) {
        String t = line.stripLeading();
        if (!t.startsWith("#")) {
            return null;
        }
        t = t.substring(1).stripLeading();
        if (!t.startsWith("obs.")) {
            return null;
        }
        int eq = indexOfSeparator(t);
        if (eq < 0) {
            return null;
        }
        String k = t.substring(0, eq).trim();
        return k.matches("[A-Za-z0-9.\\[\\]_-]+") ? k : null;
    }

    private static int sharedSegments(String[] a, String[] b) {
        int n = 0;
        while (n < a.length - 1 && n < b.length && a[n].equals(b[n])) {
            n++;
        }
        return n;
    }

    public static String line(String key, String value) {
        return key + "=" + escape(value);
    }

    /** Escapes a value the way java.util.Properties reads it back; non-ASCII becomes \\uXXXX. */
    public static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (i == 0 && c == ' ') {
                        sb.append("\\ ");
                    } else if (c < 0x20 || c > 0x7e) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
