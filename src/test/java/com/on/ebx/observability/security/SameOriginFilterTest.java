package com.on.ebx.observability.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** Changing calls from another site's page are refused; the screens themselves, tools and reading are not. */
class SameOriginFilterTest {

    private static int status(String method, String path, String host, String origin, String fetchSite) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setServletPath(path);
        if (host != null) {
            req.addHeader("Host", host);
        }
        if (origin != null) {
            req.addHeader("Origin", origin);
        }
        if (fetchSite != null) {
            req.addHeader("Sec-Fetch-Site", fetchSite);
        }
        MockHttpServletResponse rsp = new MockHttpServletResponse();
        new SameOriginFilter().doFilter(req, rsp, new MockFilterChain());
        return rsp.getStatus();
    }

    @Test
    void anotherSitesPageCannotChangeSettings() throws Exception {
        assertThat(status("PUT", "/api/v1/config/values", "obs:48090", "https://evil.example", "cross-site")).isEqualTo(403);
        assertThat(status("POST", "/api/v1/config/failover/activate", "obs:48090", "https://evil.example", null)).isEqualTo(403);
        assertThat(status("DELETE", "/api/v1/config/instances/ft", "obs:48090", "null", null)).isEqualTo(403);
        assertThat(status("POST", "/api/v1/config/values", "obs:48090", null, "cross-site")).isEqualTo(403);
    }

    @Test
    void theScreensToolsAndReadingStillWork() throws Exception {
        assertThat(status("PUT", "/api/v1/config/values", "obs:48090", "http://obs:48090", "same-origin")).isEqualTo(200);
        assertThat(status("PUT", "/api/v1/config/values", "obs:48090", "http://obs:48090", null)).isEqualTo(200);      // older browser
        assertThat(status("PUT", "/api/v1/config/values", "obs", "http://obs:80", null)).isEqualTo(200);               // default port
        assertThat(status("PUT", "/api/v1/config/values", "obs:443", "https://obs", null)).isEqualTo(200);
        assertThat(status("PUT", "/api/v1/config/values", "obs:48090", null, null)).isEqualTo(200);                    // curl, scripts
        assertThat(status("GET", "/api/v1/fleet", "obs:48090", "https://evil.example", "cross-site")).isEqualTo(200);  // reading
        // the identity provider posts its answer back from its own site
        assertThat(status("POST", "/login/saml2/sso/sso", "obs:48090", "https://idp.example", "cross-site")).isEqualTo(200);
    }

    /** An old browser sends no Origin: the page it comes from (Referer) decides. */
    @Test
    void withoutOriginThePageItComesFromDecides() {
        MockHttpServletRequest other = new MockHttpServletRequest("POST", "/api/v1/collect");
        other.addHeader("Host", "obs:48090");
        other.addHeader("Referer", "https://evil.example/page");
        assertThat(SameOriginFilter.crossSite(other)).isTrue();
        MockHttpServletRequest own = new MockHttpServletRequest("POST", "/api/v1/collect");
        own.addHeader("Host", "obs:48090");
        own.addHeader("Referer", "http://obs:48090/index.html");
        assertThat(SameOriginFilter.crossSite(own)).isFalse();
    }

    @Test
    void behindAProxyTheForwardedHostCounts() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("PUT", "/api/v1/config/values");
        req.addHeader("Host", "10.0.0.5:48090");
        req.addHeader("X-Forwarded-Host", "obs.company.com");
        req.addHeader("Origin", "https://obs.company.com");
        assertThat(SameOriginFilter.crossSite(req)).isFalse();
    }
}
