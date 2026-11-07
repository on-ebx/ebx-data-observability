package com.on.ebx.observability.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.web.authentication.WebAuthenticationDetails;

import static org.assertj.core.api.Assertions.assertThat;

class LoginThrottleTest {

    private static UsernamePasswordAuthenticationToken from(String ip) {
        UsernamePasswordAuthenticationToken t = UsernamePasswordAuthenticationToken.unauthenticated("admin", "x");
        t.setDetails(new WebAuthenticationDetails(ip, null));
        return t;
    }

    @Test
    void tenWrongPasswordsBlockTheAddressAndASuccessClearsIt() {
        LoginThrottle th = new LoginThrottle();
        for (int i = 0; i < LoginThrottle.MAX_FAILURES - 1; i++) {
            th.onFailure(new AuthenticationFailureBadCredentialsEvent(from("10.0.0.1"), new BadCredentialsException("bad")));
        }
        assertThat(th.blocked("10.0.0.1")).isFalse();
        th.onFailure(new AuthenticationFailureBadCredentialsEvent(from("10.0.0.1"), new BadCredentialsException("bad")));
        assertThat(th.blocked("10.0.0.1")).isTrue();
        assertThat(th.blocked("10.0.0.2")).isFalse();
        th.onSuccess(new AuthenticationSuccessEvent(from("10.0.0.1")));
        assertThat(th.blocked("10.0.0.1")).isFalse();
    }
}
