package com.on.ebx.observability.web;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The pages' addresses have no ".html"; a page asked for by its file name is sent on to its address. */
class PageAddressesTest {

    @Test
    void eachPageHasAnAddressWithoutHtml() {
        assertThat(PageAddresses.PAGES).containsEntry("/signin", "/signin.html").containsEntry("/signed-out", "/signed-out.html")
                .containsEntry("/sso-test-done", "/sso-test-done.html").containsEntry("/setup", "/setup.html");
        assertThat(PageAddresses.PAGES.keySet()).noneMatch(a -> a.endsWith(".html"));
    }

    @Test
    void aFileNameIsSentOnToItsAddress() {
        assertThat(PageAddresses.cleanAddress("GET", "/signin.html")).isEqualTo("/signin");
        assertThat(PageAddresses.cleanAddress("GET", "/signed-out.html")).isEqualTo("/signed-out");
        assertThat(PageAddresses.cleanAddress("GET", "/sso-test-done.html")).isEqualTo("/sso-test-done");
        assertThat(PageAddresses.cleanAddress("HEAD", "/index.html")).isEqualTo("/");
    }

    @Test
    void notTheAddressesThemselvesNorTheSetupNorAPost() {
        for (String p : new String[] {"/", "/signin", "/signed-out", "/setup", "/signin.js", "/app.css", "/api/v1/fleet"}) {
            assertThat(PageAddresses.cleanAddress("GET", p)).as(p).isNull();
        }
        // setup.html is sent on by the setup itself, which knows whether the setup is needed
        assertThat(PageAddresses.cleanAddress("GET", "/setup.html")).isNull();
        assertThat(PageAddresses.cleanAddress("POST", "/signin.html")).isNull();
    }
}
