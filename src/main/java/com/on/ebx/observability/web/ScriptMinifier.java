package com.on.ebx.observability.web;

import java.util.ArrayDeque;
import java.util.Set;

/**
 * Makes the page script smaller without changing what it does: comments, indentation and blank lines go; strings,
 * template literals and regular expressions are copied as they are. Line breaks between statements are kept (one
 * per run of lines), so automatic semicolon insertion works as in the source; only a break after {@code { ( [ , ;}
 * or before {@code ) ] } , ;} is dropped, where it can never end a statement. A space is kept only where the two
 * sides would otherwise read as one token ({@code var x}, {@code a - -b}, {@code a / /re/}).
 * <p>
 * No library and no build step: the script is joined at start (see {@link AppScript}) and made smaller there. The
 * check in tools/js-check compares the tokens of the joined and of the smaller script.
 */
final class ScriptMinifier {

    /** Keywords after which a {@code /} starts a regular expression, not a division. */
    private static final Set<String> REGEX_AFTER = Set.of("return", "typeof", "instanceof", "in", "of", "new",
            "delete", "void", "throw", "case", "do", "else", "yield", "await");

    private final String src;
    private final StringBuilder out;
    private int i;
    /** Whitespace (or a comment) was skipped since the last character written, and whether it held a line break. */
    private boolean space;
    private boolean newline;
    /** The last word written (identifier, keyword or number), when the last token was one; else null. */
    private String lastWord;
    /** The last character of the last token written, 0 at the start. */
    private char last;
    /** Brace depth of each template literal whose ${ } is open, innermost last. */
    private final ArrayDeque<Integer> templates = new ArrayDeque<>();
    private int braces;

    private ScriptMinifier(String src) {
        this.src = src;
        this.out = new StringBuilder(src.length() * 3 / 4);
    }

    /** The smaller script. */
    static String minify(String src) {
        ScriptMinifier m = new ScriptMinifier(src.replace("\r\n", "\n"));
        m.run();
        return m.out.append('\n').toString();
    }

    private void run() {
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == ' ' || c == '\t' || c == '\f' || c == ' ' || c == '﻿') {
                space = true;
                i++;
            } else if (c == '\n' || c == '\r' || c == ' ' || c == ' ') {
                newline = true;
                i++;
            } else if (c == '/' && at(1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && at(1) == '*') {
                int end = src.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                if (src.substring(i, end).indexOf('\n') >= 0) {
                    newline = true;
                } else {
                    space = true;
                }
                i = end;
            } else if (c == '\'' || c == '"') {
                token(c);
                copyString(c);
            } else if (c == '`') {
                token(c);
                out.append(c);
                i++;
                copyTemplate();
            } else if (c == '/' && regexAllowed()) {
                token(c);
                copyRegex();
            } else if (isWordPart(c)) {
                int start = i;
                while (i < n && (isWordPart(src.charAt(i)) || numberGoesOn(start))) {
                    i++;
                }
                String word = src.substring(start, i);
                token(c);
                out.append(word);
                lastWord = word;
                last = word.charAt(word.length() - 1);
            } else if (c == '}' && !templates.isEmpty() && templates.peekLast() == braces) {
                // the end of a ${ } of a template literal: the template goes on
                templates.pollLast();
                token(c);
                out.append(c);
                i++;
                copyTemplate();
            } else {
                if (c == '{') {
                    braces++;
                } else if (c == '}') {
                    braces--;
                }
                token(c);
                out.append(c);
                lastWord = null;
                last = c;
                i++;
            }
        }
    }

    /** Writes the separator the skipped whitespace needs before a token starting with {@code next}. */
    private void token(char next) {
        if (out.length() > 0) {
            if (newline && "{([,;".indexOf(last) < 0 && ")]},;".indexOf(next) < 0) {
                out.append('\n');
            } else if ((space || newline) && joins(last, next)) {
                out.append(' ');
            }
        }
        space = false;
        newline = false;
    }

    /** The two characters would read as one token without a space between them. */
    private static boolean joins(char a, char b) {
        return (isWordPart(a) && isWordPart(b))
                || (a == '+' && b == '+') || (a == '-' && b == '-')
                || (a == '/' && (b == '/' || b == '*'))
                || (Character.isDigit(a) && b == '.');
    }

    private static boolean isWordPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '\\';
    }

    /** Inside a number, a dot or an exponent sign is part of it (1.5, 2e-3). */
    private boolean numberGoesOn(int start) {
        if (!Character.isDigit(src.charAt(start))) {
            return false;
        }
        char c = src.charAt(i);
        char before = src.charAt(i - 1);
        return c == '.' || ((c == '-' || c == '+') && (before == 'e' || before == 'E') && !src.substring(start, i).startsWith("0x"));
    }

    /** A / here starts a regular expression (after an operator, an opening bracket or a keyword like return). */
    private boolean regexAllowed() {
        if (lastWord != null) {
            return REGEX_AFTER.contains(lastWord);
        }
        return last == 0 || "(,=:[!&|?{};+-*%<>~^".indexOf(last) >= 0;
    }

    private void copyString(char quote) {
        int n = src.length();
        out.append(quote);
        i++;
        while (i < n) {
            char c = src.charAt(i++);
            out.append(c);
            if (c == '\\' && i < n) {
                out.append(src.charAt(i++));
            } else if (c == quote || c == '\n') {
                break;
            }
        }
        lastWord = null;
        last = quote;
    }

    /** Copies template text up to its closing backtick, or up to a ${ (then the code inside it is read normally). */
    private void copyTemplate() {
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i++);
            out.append(c);
            if (c == '\\' && i < n) {
                out.append(src.charAt(i++));
            } else if (c == '`') {
                lastWord = null;
                last = '`';
                return;
            } else if (c == '$' && i < n && src.charAt(i) == '{') {
                out.append('{');
                i++;
                // the } at this depth closes the ${
                templates.addLast(braces);
                lastWord = null;
                last = '{';
                return;
            }
        }
    }

    private void copyRegex() {
        int n = src.length();
        boolean inClass = false;
        out.append('/');
        i++;
        while (i < n) {
            char c = src.charAt(i++);
            out.append(c);
            if (c == '\\' && i < n) {
                out.append(src.charAt(i++));
            } else if (c == '[') {
                inClass = true;
            } else if (c == ']') {
                inClass = false;
            } else if (c == '/' && !inClass) {
                break;
            } else if (c == '\n') {
                break;
            }
        }
        while (i < n && Character.isLetter(src.charAt(i))) {
            out.append(src.charAt(i++));
        }
        lastWord = null;
        last = '/';
    }

    private char at(int k) {
        int j = i + k;
        return j < src.length() ? src.charAt(j) : 0;
    }
}
