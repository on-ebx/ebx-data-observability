package com.on.ebx.observability.control;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits the command of an action into the program and its arguments, as people write it: spaces separate, double
 * or single quotes keep spaces in one argument ("C:/Program Files/Tomcat/bin/shutdown.bat"). The result is given to
 * the program directly, never to a shell, so characters such as ; | &amp; $ have no special meaning.
 */
public final class CommandLine {

    private CommandLine() {
    }

    public static List<String> split(String command) {
        List<String> out = new ArrayList<>();
        if (command == null) {
            return out;
        }
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean inArg = false;
        for (char ch : command.trim().toCharArray()) {
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                } else {
                    cur.append(ch);
                }
            } else if (ch == '"' || ch == '\'') {
                quote = ch;
                inArg = true;
            } else if (Character.isWhitespace(ch)) {
                if (inArg) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    inArg = false;
                }
            } else {
                cur.append(ch);
                inArg = true;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("The command has a quote that is not closed: " + command);
        }
        if (inArg) {
            out.add(cur.toString());
        }
        return out;
    }
}
