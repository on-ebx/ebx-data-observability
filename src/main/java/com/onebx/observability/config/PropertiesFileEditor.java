package com.onebx.observability.config;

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

    /** Sets one key in place, or appends it at the end. A null value removes the key. */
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
        if (value != null) {
            out.add(line(key, value));
        }
        return out;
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
