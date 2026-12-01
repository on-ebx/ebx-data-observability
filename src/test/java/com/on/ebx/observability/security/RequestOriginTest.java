package com.on.ebx.observability.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/** Where a request comes from: this machine, a proxy, a password attempt, a metrics token. */
class RequestOriginTest {

    private static MockHttpServletRequest from(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/v1/setup/status");
        r.setRemoteAddr(ip);
        return r;
    }

    @Test
    void onlyADirectConnectionFromThisMachineIsLocal() {
        assertThat(ClientAddress.fromThisMachine(from("127.0.0.1"))).isTrue();
        assertThat(ClientAddress.fromThisMachine(from("::1"))).isTrue();
        assertThat(ClientAddress.fromThisMachine(from("10.0.0.7"))).isFalse();
        // a reverse proxy on this machine relays everyone from 127.0.0.1: never local
        for (String h : ClientAddress.FORWARDING) {
            MockHttpServletRequest r = from("127.0.0.1");
            r.addHeader(h, "203.0.113.9");
            assertThat(ClientAddress.fromThisMachine(r)).as(h).isFalse();
        }
    }

    @Test
    void onlyPasswordAttemptsAreStoppedByTheThrottle() {
        MockHttpServletRequest basic = from("10.0.0.1");
        basic.addHeader("Authorization", "Basic YWRtaW46eA==");
        assertThat(LoginThrottle.passwordAttempt(basic)).isTrue();
        MockHttpServletRequest form = new MockHttpServletRequest("POST", "/login/direct");
        form.setServletPath("/login/direct");
        assertThat(LoginThrottle.passwordAttempt(form)).isTrue();
        // a signed-in session (cookie) or a single sign-on user from the same address keeps working
        assertThat(LoginThrottle.passwordAttempt(from("10.0.0.1"))).isFalse();
    }

    @Test
    void aMetricsTokenMustBeLongAndExact() {
        String token = "0123456789abcdefghijklmnopqrstuvwxyz";
        assertThat(MetricsTokenFilter.matches(token, token)).isTrue();
        assertThat(MetricsTokenFilter.matches(token + "x", token)).isFalse();
        assertThat(MetricsTokenFilter.matches("short", "short")).isFalse();
        assertThat(MetricsTokenFilter.matches(token, null)).isFalse();
    }
}
