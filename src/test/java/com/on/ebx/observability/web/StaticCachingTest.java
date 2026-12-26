package com.on.ebx.observability.web;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Which answers get an ETag from their content (pages and the files of the screens), so a new version shows at once. */
class StaticCachingTest {

    @Test
    void pagesAndTheirFilesAreToldUnchangedByTheirContent() {
        for (String p : new String[] {"/setup.html", "/setup.js", "/fields.js", "/js/main.js", "/app.css", "/signin.html",
                "/i18n/messages_fr.properties"}) {
            assertThat(StaticCaching.byContent("GET", p)).as(p).isTrue();
        }
        assertThat(StaticCaching.byContent("HEAD", "/setup.js")).isTrue();
    }

    @Test
    void notTheScriptWithItsOwnTheApiNorChanges() {
        for (String p : new String[] {"/app.js", "/api/v1/fleet", "/api/v1/setup/discover", "/actuator/health", "/actuator/prometheus", "/mcp",
                "/", "/setup", "/fonts/work-sans.woff2", "/images/on-ebx-logo.svg", "/favicon.svg"}) {
            assertThat(StaticCaching.byContent("GET", p)).as(p).isFalse();
        }
        assertThat(StaticCaching.byContent("POST", "/setup")).isFalse();
        assertThat(StaticCaching.byContent("PUT", "/setup.js")).isFalse();
    }
}
