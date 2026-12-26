package com.on.ebx.observability.setup;

import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** While the setup is needed, the dashboard's address opens the setup, at the root of the port or under its path. */
class SetupRedirectTest {

    private static MockHttpServletResponse open(boolean needed, String contextPath, String uri) throws Exception {
        SetupService setup = mock(SetupService.class);
        when(setup.needed()).thenReturn(needed);
        Filter f = SetupController.setupRedirect(setup).getFilter();
        String[] parts = uri.split("\\?", 2);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", parts[0]);
        if (parts.length > 1) {
            req.setQueryString(parts[1]);
        }
        req.setContextPath(contextPath);
        MockHttpServletResponse res = new MockHttpServletResponse();
        f.doFilter(req, res, new MockFilterChain());
        return res;
    }

    @Test
    void theDashboardOpensTheSetupUnderThePathOfTheService() throws Exception {
        assertThat(open(true, "", "/").getHeader("Location")).isEqualTo("/setup");
        assertThat(open(true, "", "/index.html").getHeader("Location")).isEqualTo("/setup");
        assertThat(open(true, "/ebx-observability", "/ebx-observability/").getHeader("Location")).isEqualTo("/ebx-observability/setup");
        assertThat(open(true, "/ebx-observability", "/ebx-observability/index.html").getHeader("Location"))
                .isEqualTo("/ebx-observability/setup");
        // other pages, and a service already set up, are left alone
        assertThat(open(true, "/ebx-observability", "/ebx-observability/signin.html").getHeader("Location")).isNull();
        assertThat(open(false, "/ebx-observability", "/ebx-observability/").getHeader("Location")).isNull();
            // the older addresses send people on to /setup, with the setup token, whether the setup is needed or not
        MockHttpServletResponse old = open(false, "/ebx-observability", "/ebx-observability/startup?token=abc");
        assertThat(old.getHeader("Location")).isEqualTo("/ebx-observability/setup?token=abc");
        assertThat(open(false, "", "/setup.html").getHeader("Location")).isEqualTo("/setup");
        assertThat(open(true, "", "/setup").getHeader("Location")).isNull();
    }
}
