package com.on.ebx.observability.setup;

import com.on.ebx.observability.api.FoundSecrets;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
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
            // an admin password already set (settings file, environment variable): the setup keeps it and names the user
            when(setup.adminConfigured()).thenReturn(true);
            assertThat(c.status(from("127.0.0.1"))).containsEntry("adminConfigured", true).containsEntry("adminUser", "admin");
            // a proxy on this machine relays other people: not local
            MockHttpServletRequest relayed = from("127.0.0.1");
            relayed.addHeader("X-Forwarded-For", "203.0.113.9");
            assertThat(c.status(relayed)).containsEntry("allowed", false).containsOnlyKeys("needed", "allowed");
        }
    }
}
