package com.on.ebx.observability.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The screens use relative addresses only (api/v1/..., app.css, ./), so they work at the root of the port and under
 * obs.server.context-path alike. An address starting with / would skip that path.
 */
class StaticPathsTest {

    private static final Path STATIC = Path.of("src", "main", "resources", "static");

    /** href="/x", src="/x", action="/x", url(/x), and calls or page changes to '/x' (not '//host', not a regex or comment). */
    private static final Pattern ABSOLUTE = Pattern.compile(
            "(?:\\b(?:href|src|action)\\s*=\\s*[\"']/(?![/*])"
            + "|url\\(\\s*[\"']?/(?!/)"
            + "|\\b(?:fetch|api|open)\\(\\s*(?:'[A-Z]+',\\s*)?[\"'`]/(?!/)"
            + "|location(?:\\.href)?\\s*=\\s*[\"'`]/(?!/))");

    @Test
    void theScreensUseRelativeAddresses() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(STATIC)) {
            for (Path f : files.filter(p -> p.toString().matches(".*\\.(html|js|css)$")).toList()) {
                List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    Matcher m = ABSOLUTE.matcher(lines.get(i));
                    if (m.find()) {
                        found.add(STATIC.relativize(f) + ":" + (i + 1) + " " + m.group());
                    }
                }
            }
        }
        assertThat(found).as("Addresses starting with / (use api/v1/..., app.css or ./ so obs.server.context-path works)").isEmpty();
    }

    @Test
    void theGuardFindsAnAbsoluteAddress() {
        for (String bad : new String[] {"<a href=\"/\">", "<script src=\"/app.js\">", "fetch('/api/v1/me')", "api('GET', '/api/v1/fleet')",
                "location.href = '/signin.html'", "background: url(/images/x.svg)"}) {
            assertThat(ABSOLUTE.matcher(bad).find()).as(bad).isTrue();
        }
        for (String ok : new String[] {"<a href=\"./\">", "<script src=\"app.js\">", "fetch('api/v1/me')", "api('GET', 'api/v1/fleet')",
                "href=\"https://onebx.com/\"", "url(fonts/x.woff2)", "<use href=\"#i-chev\"/>", "location.href = then"}) {
            assertThat(ABSOLUTE.matcher(ok).find()).as(ok).isFalse();
        }
    }
}
