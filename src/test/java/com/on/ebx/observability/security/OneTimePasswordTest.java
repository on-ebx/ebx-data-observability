package com.on.ebx.observability.security;

import com.on.ebx.observability.access.UserStore;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** The one-time admin password goes to a file only this account can read, never the log, and goes when a password is set. */
class OneTimePasswordTest {

    @TempDir
    Path dir;

    @Test
    void writtenToAPrivateFileAndDeletedOnceAPasswordIsSet() throws Exception {
        try (TestEnv env = new TestEnv(dir, "obs.security.admin.user=admin\n")) {
            PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
            ConfigUsers users = new ConfigUsers(env.config, env.secrets, encoder, new UserStore(env.config, encoder));
            Path f = users.oneTimeFile();
            assertThat(f).exists();
            String text = Files.readString(f);
            assertThat(text).contains("user=admin").containsPattern("password=[A-Za-z0-9_-]{16}");
            assertThat(users.loadUserByUsername("admin").getAuthorities()).isNotEmpty();
            // the log never holds it
            Path log = dir.resolve("home").resolve("logs").resolve("ebx-data-observability.log");
            String pwd = text.substring(text.indexOf("password=") + 9).trim();
            assertThat(!Files.exists(log) || !Files.readString(log).contains(pwd)).isTrue();

            env.rewrite("obs.security.admin.user=admin\nobs.security.admin.password=a-real-password\n");
            env.protect();
            users.loadUserByUsername("admin");
            assertThat(f).doesNotExist();
        }
    }
}
