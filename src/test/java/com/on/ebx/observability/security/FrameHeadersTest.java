package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameHeadersTest {

    private static MockHttpServletResponse write(ObsConfig.Embed e, String path) {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        req.setServletPath(path);
        MockHttpServletResponse res = new MockHttpServletResponse();
        new FrameHeaders(() -> e).writeHeaders(req, res);
        return res;
    }

    @Test
    void noSitesOnlyThisSiteMayFrame() {
        MockHttpServletResponse res = write(new ObsConfig.Embed(), "/index.html");
        assertEquals("SAMEORIGIN", res.getHeader("X-Frame-Options"));
        assertTrue(res.getHeader("Content-Security-Policy").endsWith("frame-ancestors 'self'"));
        // features the pages never use stay off
        assertEquals(FrameHeaders.PERMISSIONS, res.getHeader("Permissions-Policy"));
        assertTrue(res.getHeader("Permissions-Policy").contains("camera=()"));
    }

    @Test
    void listedSitesMayFrame() {
        ObsConfig.Embed e = new ObsConfig.Embed();
        e.setAllowedSites("https://ebx.corp.com:8443/, https://*.corp.com  http://localhost:8080");
        MockHttpServletResponse res = write(e, "/index.html");
        assertNull(res.getHeader("X-Frame-Options"));
        assertTrue(res.getHeader("Content-Security-Policy")
                .endsWith("frame-ancestors 'self' https://ebx.corp.com:8443 https://*.corp.com http://localhost:8080"));
    }

    @Test
    void entriesCannotAddOtherRules() {
        ObsConfig.Embed e = new ObsConfig.Embed();
        e.setAllowedSites("https://ok.corp.com; script-src 'unsafe-inline' * data: javascript:x https://a.com/path");
        // separators split entries, and quotes, wildcards, schemes and paths are not sites: no other rule can be slipped in
        assertEquals(List.of("https://ok.corp.com", "script-src"), e.sites());
        assertEquals(List.of("'unsafe-inline'", "*", "data:", "javascript:x", "https://a.com/path"), e.invalidSites());
        String csp = write(e, "/").getHeader("Content-Security-Policy");
        assertTrue(csp.endsWith("frame-ancestors 'self' https://ok.corp.com script-src"));
        assertTrue(csp.contains("script-src 'self';"));
    }

    @Test
    void samlHandOverHasNoPolicy() {
        MockHttpServletResponse res = write(new ObsConfig.Embed(), "/saml2/authenticate/sso");
        assertNull(res.getHeader("Content-Security-Policy"));
        assertEquals("SAMEORIGIN", res.getHeader("X-Frame-Options"));
    }
}
