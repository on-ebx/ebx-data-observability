package com.on.ebx.observability.access;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The built-in admin account is the only built-in account: it changes its own password following the rules in force,
 * and a change of the rules never makes it change the one it has.
 */
class BuiltInAccountsTest {

    @Test
    void theAdminIsTheOnlyBuiltInAccountAndChangesItsPasswordFollowingTheRules(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "obs.security.admin.password=admin\nobs.security.viewer.password=viewer1\nobs.security.password-policy=secure\n")) {
            env.protect();
            BuiltInAccounts b = new BuiltInAccounts(env.config, env.secrets);
            assertThat(b.all()).extracting(BuiltInAccounts.Account::name).containsExactly("admin");
            assertThat(b.find("viewer")).as("no built-in viewer account any more").isEmpty();
            assertThat(b.find("operator")).isEmpty();

            assertThatThrownBy(() -> b.changePassword("admin", "wrong", "Strong-Pass-2026")).hasMessage("The current password is not right.");
            assertThatThrownBy(() -> b.changePassword("admin", "admin", "simple")).hasMessageContaining("at least 12");
            b.changePassword("admin", "admin", "Strong-Pass-2026");
            String stored = env.config.get().getSecurity().getAdmin().getPassword();
            assertThat(stored).as("kept encrypted").startsWith("ENC(");
            assertThat(env.secrets.resolve(stored)).isEqualTo("Strong-Pass-2026");
        }
    }
}
