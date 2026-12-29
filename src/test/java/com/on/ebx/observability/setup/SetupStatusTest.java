package com.on.ebx.observability.setup;

import com.on.ebx.observability.api.FoundSecrets;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The open setup status tells someone who may not use the setup nothing but that. */
class SetupStatusTest {

    @TempDir
    Path dir;

    private static MockHttpServletRequest from(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", "/api/v1/setup/status");
        r.setRemoteAddr(ip);
        return r;
    }

    @Test
    void onlyThoseAllowedLearnTheFileAndTheEnvironments() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            SetupService setup = mock(SetupService.class);
            SetupController c = new SetupController(setup, null, null, env.config, mock(LocalJvmLocator.class), null, new FoundSecrets());

            when(setup.needed()).thenReturn(false);
            assertThat(c.status(from("10.0.0.9"))).containsOnlyKeys("needed", "allowed").containsEntry("allowed", false);

            when(setup.needed()).thenReturn(true);
            assertThat(c.status(from("10.0.0.9"))).containsOnlyKeys("needed", "allowed");
            Map<String, Object> local = c.status(from("127.0.0.1"));
            assertThat(local).containsEntry("allowed", true).containsKeys("configFile", "environments", "adminConfigured");
            assertThat(local).doesNotContainKey("adminUser");
            // an admin account already exists (admin password, named administrator): sign in first, even from this machine
            when(setup.locked()).thenReturn(true);
            assertThat(c.status(from("127.0.0.1"))).containsOnlyKeys("needed", "allowed", "signIn").containsEntry("allowed", false);
            when(setup.locked()).thenReturn(false);
            // a proxy on this machine relays other people: not local
            MockHttpServletRequest relayed = from("127.0.0.1");
            relayed.addHeader("X-Forwarded-For", "203.0.113.9");
            assertThat(c.status(relayed)).containsEntry("allowed", false).containsOnlyKeys("needed", "allowed");
        }
    }

    private static MockHttpServletRequest complete(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/v1/setup/complete");
        r.setRemoteAddr(ip);
        r.addHeader("X-Obs-Setup", "1");
        return r;
    }

    private static SetupService.Form form() {
        return new SetupService.Form("new-admin-pass", null, null, List.of(), null, null, null, null, null, null, null, false, null);
    }

    /**
     * Deleting every environment makes the setup needed again, but once an admin account exists it is not open again:
     * only a signed-in admin may complete it. The very first run (no admin yet) stays open from this machine.
     */
    @Test
    void onceAnAdminExistsOnlyASignedInAdminCompletesTheSetup() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            SetupService setup = mock(SetupService.class);
            SetupController c = new SetupController(setup, null, null, env.config, mock(LocalJvmLocator.class), null, new FoundSecrets());
            when(setup.needed()).thenReturn(true);

            // first run: from this machine, without signing in
            c.complete(complete("127.0.0.1"), form());
            verify(setup).complete(any());

            SetupService locked = mock(SetupService.class);
            SetupController after = new SetupController(locked, null, null, env.config, mock(LocalJvmLocator.class), null, new FoundSecrets());
            when(locked.needed()).thenReturn(true);
            when(locked.locked()).thenReturn(true);
            assertThatThrownBy(() -> after.complete(complete("127.0.0.1"), form()))
                    .isInstanceOf(SecurityException.class).hasMessageContaining("sign in as admin");
            assertThatThrownBy(() -> after.test(complete("127.0.0.1"), null)).isInstanceOf(SecurityException.class);
            verify(locked, never()).complete(any());

            // a signed-in admin still may (to add environments)
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("admin", null,
                    List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
            try {
                after.complete(complete("10.0.0.9"), form());
                verify(locked).complete(any());
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }
}
