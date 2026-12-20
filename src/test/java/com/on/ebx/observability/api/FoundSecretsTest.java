package com.on.ebx.observability.api;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;

import java.io.Serializable;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A password found on this machine never goes to the browser: a reference does, valid in its own session only. */
class FoundSecretsTest {

    /** A clock moved by the test. */
    private static final class Now extends Clock {
        Instant at = Instant.parse("2026-12-18T10:00:00Z");
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId z) { return this; }
        @Override public Instant instant() { return at; }
    }

    private static MockHttpServletRequest in(MockHttpSession s) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setSession(s);
        return r;
    }

    private static InstanceForm form(String dbPassword) {
        return new InstanceForm(null, "dev", "http://localhost:8080", null, null, null, null, null, null, true, null,
                "jdbc:postgresql://db/ebx", "ebx", dbPassword, null, null, null, null, null, null, null, null, null, null,
                "FT", null, null, null, null, null);
    }

    @Test
    void theBrowserGetsAReferenceAndOnlyItsSessionGetsThePasswordBack() {
        FoundSecrets f = new FoundSecrets(new Now());
        MockHttpSession mine = new MockHttpSession();
        String ref = f.hold(in(mine), "pw-secret-1");
        assertThat(ref).matches("found:[0-9a-f]{32}").doesNotContain("pw-secret-1");
        assertThat(FoundSecrets.isRef(ref)).isTrue();
        assertThat(f.resolve(in(mine), form(ref)).databasePassword()).isEqualTo("pw-secret-1");
        // another session, or no session: refused
        assertThatThrownBy(() -> f.resolve(in(new MockHttpSession()), form(ref))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Use this EBX again");
        assertThatThrownBy(() -> f.resolve(new MockHttpServletRequest(), form(ref))).isInstanceOf(IllegalArgumentException.class);
        // a typed password, and no password, are left as they are
        assertThat(f.resolve(in(mine), form("typed")).databasePassword()).isEqualTo("typed");
        assertThat(f.resolve(in(mine), form(null)).databasePassword()).isNull();
        assertThat(f.hold(in(mine), "")).isNull();
    }

    @Test
    void aFoundPasswordIsDroppedAfterTenMinutesAndWhenForgotten() {
        Now now = new Now();
        FoundSecrets f = new FoundSecrets(now);
        MockHttpSession s = new MockHttpSession();
        String ref = f.hold(in(s), "pw-secret-1");
        now.at = now.at.plus(FoundSecrets.KEEP).minusSeconds(1);
        assertThat(f.resolve(in(s), form(ref)).databasePassword()).isEqualTo("pw-secret-1");
        now.at = now.at.plusSeconds(1);
        assertThatThrownBy(() -> f.resolve(in(s), form(ref))).isInstanceOf(IllegalArgumentException.class);

        String again = f.hold(in(s), "pw-secret-2");
        f.forget(in(s));
        assertThatThrownBy(() -> f.resolve(in(s), form(again))).isInstanceOf(IllegalArgumentException.class);
        // sign-out ends the session, and the found passwords with it
        String third = f.hold(in(s), "pw-secret-3");
        s.invalidate();
        assertThatThrownBy(() -> f.resolve(in(new MockHttpSession()), form(third))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSessionKeepsFewFoundPasswordsAndNeverWritesThemToDisk() {
        FoundSecrets f = new FoundSecrets(new Now());
        MockHttpSession s = new MockHttpSession();
        String first = f.hold(in(s), "pw-0");
        for (int i = 1; i <= FoundSecrets.MAX; i++) {
            f.hold(in(s), "pw-" + i);
        }
        assertThatThrownBy(() -> f.resolve(in(s), form(first))).isInstanceOf(IllegalArgumentException.class);
        // what the session holds is not Serializable: a server that saves sessions to disk leaves it out
        for (String name : Collections.list(s.getAttributeNames())) {
            assertThat(s.getAttribute(name)).as(name).isNotInstanceOf(Serializable.class);
        }
        // only the exact reference form is a reference: a password that looks a bit like one is a password
        assertThat(FoundSecrets.isRef("found:abc")).isFalse();
        assertThat(FoundSecrets.isRef("found:" + "A".repeat(32))).isFalse();
    }
}
