package com.on.ebx.observability.security;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A password the browser remembers from an earlier sign-in is dropped where no sign-in is needed (open pages, the
 * first-run setup while it is needed, a session), and kept everywhere else, so scripts using HTTP basic still work.
 */
class RememberedPasswordFilterTest {

    private static final String OLD = "Basic b2xkOnBhc3N3b3Jk";

    private final AtomicBoolean setupNeeded = new AtomicBoolean(true);

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    /** The Authorization header the rest of the chain sees for this request. */
    private String passedOn(MockHttpServletRequest req) throws Exception {
        AtomicReference<String> seen = new AtomicReference<>("(not called)");
        new RememberedPasswordFilter(setupNeeded::get).doFilter(req, new MockHttpServletResponse(),
                (r, s) -> seen.set(((HttpServletRequest) r).getHeader("Authorization")));
        return seen.get();
    }

    private static MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.addHeader("Authorization", OLD);
        return req;
    }

    @Test
    void openPagesAndFilesNeverSeeARememberedPassword() throws Exception {
        for (String open : new String[] {"/setup.html", "/setup.js", "/fields.js", "/app.css", "/signin", "/signed-out", "/signin.html", "/signin.js",
                "/i18n/messages_fr.properties", "/fonts/work-sans.woff2", "/images/on-ebx-logo-white.svg", "/api/v1/signin-info", "/api/v1/theme"}) {
            MockHttpServletRequest req = request("GET", open);
            assertThat(passedOn(req)).as(open).isNull();
        }
        MockHttpServletRequest page = request("GET", "/setup.html");
        new RememberedPasswordFilter(setupNeeded::get).doFilter(page, new MockHttpServletResponse(), (r, s) -> {
            HttpServletRequest h = (HttpServletRequest) r;
            assertThat(h.getHeaders("Authorization").hasMoreElements()).isFalse();
            assertThat(Collections.list(h.getHeaderNames())).noneMatch("Authorization"::equalsIgnoreCase);
        });
    }

    @Test
    void theSetupPagesCallsDropItOnlyWhileTheSetupIsNeeded() throws Exception {
        MockHttpServletRequest call = request("GET", "/api/v1/setup/status");
        call.addHeader("X-Obs-Setup", "1");
        assertThat(passedOn(call)).isNull();
        setupNeeded.set(false);
        // after the setup, an admin may still use it: the password is checked
        assertThat(passedOn(call)).isEqualTo(OLD);
        setupNeeded.set(true);
        // a script without the setup page's header: checked as before
        assertThat(passedOn(request("POST", "/api/v1/setup/complete"))).isEqualTo(OLD);
    }

    @Test
    void scriptsAndProtectedPagesStillSendIt() throws Exception {
        assertThat(passedOn(request("GET", "/api/v1/fleet"))).isEqualTo(OLD);
        assertThat(passedOn(request("GET", "/"))).isEqualTo(OLD);
        assertThat(passedOn(request("GET", "/index.html"))).isEqualTo(OLD);
        assertThat(passedOn(request("GET", "/actuator/prometheus"))).isEqualTo(OLD);
        // only reading opens a file: a POST to an open name is not open
        assertThat(passedOn(request("POST", "/setup.html"))).isEqualTo(OLD);
        // a name that only starts like an open folder is not inside it
        assertThat(passedOn(request("GET", "/imagesX/a.svg"))).isEqualTo(OLD);
    }

    @Test
    void aSessionWinsOverARememberedPassword() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("viewer", null,
                List.of(new SimpleGrantedAuthority("ROLE_VIEWER"))));
        assertThat(passedOn(request("GET", "/api/v1/fleet"))).isNull();
    }

    @Test
    void requestsWithoutAPasswordPassUnchanged() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/setup.html");
        req.addHeader("Authorization", "Bearer some-token-value");
        assertThat(passedOn(req)).isEqualTo("Bearer some-token-value");
    }
}
