package com.on.ebx.observability.access;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The users as a CSV file, for Export and Import on the Users screen: one line per user with the columns
 * {@code user,full name,email,roles,on}, roles joined with "+" (admin+operator) and on as yes or no. Never a password.
 * A spreadsheet runs a cell that starts with = + - or @ as a formula, so such a value is written with a ' in front, and
 * the ' is taken off again when read.
 */
public final class UserCsv {

    public static final List<String> COLUMNS = List.of("user", "full name", "email", "roles", "on");

    private UserCsv() { }

    /** The CSV text of these users (CRLF line ends, as spreadsheets expect). */
    public static String write(List<LocalUser.View> users) {
        StringBuilder b = new StringBuilder(String.join(",", COLUMNS)).append("\r\n");
        for (LocalUser.View u : users) {
            b.append(cell(u.name())).append(',').append(cell(u.fullName())).append(',').append(cell(u.email())).append(',')
                    .append(cell(String.join("+", u.roles()))).append(',').append(u.enabled() ? "yes" : "no").append("\r\n");
        }
        return b.toString();
    }

    private static String cell(String v) {
        if (v == null || v.isEmpty()) {
            return "";
        }
        String s = "=+-@".indexOf(v.charAt(0)) >= 0 ? "'" + v : v;
        return s.matches(".*[\",\\r\\n].*") || s.startsWith(" ") || s.endsWith(" ") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    /** Reads CSV text into rows of cells (quotes, doubled quotes and line breaks inside quotes; , or ; between cells). */
    public static List<List<String>> read(String text) {
        List<List<String>> rows = new ArrayList<>();
        if (text == null) {
            return rows;
        }
        String t = text.startsWith("\uFEFF") ? text.substring(1) : text;
        char sep = separator(t);
        List<String> row = new ArrayList<>();
        StringBuilder c = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (quoted) {
                if (ch == '"' && i + 1 < t.length() && t.charAt(i + 1) == '"') {
                    c.append('"');
                    i++;
                } else if (ch == '"') {
                    quoted = false;
                } else {
                    c.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == sep) {
                row.add(unformula(c.toString()));
                c.setLength(0);
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < t.length() && t.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(unformula(c.toString()));
                c.setLength(0);
                addRow(rows, row);
                row = new ArrayList<>();
            } else {
                c.append(ch);
            }
        }
        row.add(unformula(c.toString()));
        addRow(rows, row);
        return rows;
    }

    private static void addRow(List<List<String>> rows, List<String> row) {
        if (row.stream().anyMatch(x -> !x.isBlank())) {
            rows.add(row);
        }
    }

    /** A spreadsheet saved with ; between cells (in French or Spanish) is read too. */
    private static char separator(String t) {
        int nl = t.indexOf('\n');
        String first = nl < 0 ? t : t.substring(0, nl);
        return first.indexOf(';') >= 0 && first.indexOf(',') < 0 ? ';' : ',';
    }

    private static String unformula(String v) {
        String s = v.strip();
        return s.length() > 1 && s.charAt(0) == '\'' && "=+-@".indexOf(s.charAt(1)) >= 0 ? s.substring(1) : s;
    }

    /** The column a header names (user, full name, email, roles, on; a few other spellings too), or -1. */
    static int column(String header) {
        String h = header.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s_-]", "");
        return switch (h) {
            case "user", "username", "name", "login" -> 0;
            case "fullname", "displayname" -> 1;
            case "email", "mail" -> 2;
            case "roles", "role" -> 3;
            case "on", "enabled", "active" -> 4;
            default -> -1;
        };
    }
}
