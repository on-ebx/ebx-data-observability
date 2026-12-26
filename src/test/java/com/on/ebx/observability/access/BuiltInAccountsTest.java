package com.on.ebx.observability.access;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A built-in account set with a simple password chooses one that follows the rules at its next sign-in. */
class BuiltInAccountsTest {

    @Test
    void aSimplePasswordIsReplacedByOneThatFollowsTheRules(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "obs.secrets.mode=plain\nobs.security.admin.password=admin\nobs.security.viewer.password=viewer1\n")) {
            BuiltInAccounts b = new BuiltInAccounts(env.config, env.secrets);
            assertThat(b.mustChange("admin")).as("lite: any password").isFalse();
            env.rewrite("obs.secrets.mode=plain\nobs.security.admin.password=admin\nobs.security.viewer.password=viewer1\nobs.security.password-policy=secure\n");
            assertThat(b.mustChange("admin")).isTrue();
            assertThat(b.mustChange("operator")).as("no password: off").isFalse();
            assertThat(b.mustChange("jane")).as("not a built-in account").isFalse();
            assertThatThrownBy(() -> b.changePassword("admin", "wrong", "Strong-Pass-2026")).hasMessage("The current password is not right.");
            assertThatThrownBy(() -> b.changePassword("admin", "admin", "simple")).hasMessageContaining("at least 12");
            b.changePassword("admin", "admin", "Strong-Pass-2026");
            assertThat(env.config.get().getSecurity().getAdmin().getPassword()).isEqualTo("Strong-Pass-2026");
            assertThat(b.mustChange("admin")).isFalse();
            assertThat(b.mustChange("viewer")).isTrue();
        }
    }
}
