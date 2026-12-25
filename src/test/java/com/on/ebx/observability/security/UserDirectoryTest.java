package com.on.ebx.observability.security;

import com.on.ebx.observability.config.UserAccount;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The users of Configuration → Users: added with a one-time password kept as a hash only, a password the user then
 * chooses under the rules, their role, and the protections (no built-in name, no lowering or removing oneself).
 */
class UserDirectoryTest {

    @TempDir
    Path dir;

    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();

    @Test
    void aNewUserHasAOneTimePasswordKeptAsAHashOnly() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserDirectory users = new UserDirectory(env.config, encoder);
            UserDirectory.Created c = users.create(new UserDirectory.UserForm("night.shift", "Night shift", "ns@company.com", "operator", null));
            assertThat(c.oneTimePassword()).hasSize(16);
            assertThat(c.user().role()).isEqualTo("operator");
            assertThat(c.user().mustChangePassword()).isTrue();
            String file = Files.readString(env.file);
            assertThat(file).contains("obs.security.users[0].name=night.shift").contains("obs.security.users[0].role=operator")
                    .contains("obs.security.users[0].password-hash={bcrypt}").doesNotContain(c.oneTimePassword());
            UserAccount saved = users.find("NIGHT.SHIFT").orElseThrow();
            assertThat(encoder.matches(c.oneTimePassword(), saved.getPasswordHash())).isTrue();
        }
    }

    @Test
    void theUserChoosesTheirOwnPasswordUnderTheRules() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserDirectory users = new UserDirectory(env.config, encoder);
            String once = users.create(new UserDirectory.UserForm("ann", null, null, "viewer", null)).oneTimePassword();
            assertThatThrownBy(() -> users.changeOwnPassword("ann", "wrong", "correct horse battery"))
                    .isInstanceOf(SecurityException.class);
            assertThatThrownBy(() -> users.changeOwnPassword("ann", once, "short")).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("at least 12");
            assertThatThrownBy(() -> users.changeOwnPassword("ann", once, "my name is ann, ok?")).hasMessageContaining("user name");
            assertThatThrownBy(() -> users.changeOwnPassword("ann", once, "aaaaaaaaaaaaaaab")).hasMessageContaining("different characters");
            users.changeOwnPassword("ann", once, "correct horse battery");
            UserAccount a = users.find("ann").orElseThrow();
            assertThat(a.isMustChangePassword()).isFalse();
            assertThat(encoder.matches("correct horse battery", a.getPasswordHash())).isTrue();
            // a built-in account changes its password elsewhere
            assertThatThrownBy(() -> users.changeOwnPassword("admin", "x", "correct horse battery")).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void namesAreCheckedAndBuiltInNamesRefused() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserDirectory users = new UserDirectory(env.config, encoder);
            assertThatThrownBy(() -> users.create(new UserDirectory.UserForm("Admin", null, null, "viewer", null))).hasMessageContaining("built-in");
            assertThatThrownBy(() -> users.create(new UserDirectory.UserForm("two words", null, null, "viewer", null))).hasMessageContaining("no spaces");
            assertThatThrownBy(() -> users.create(new UserDirectory.UserForm("bob", null, "not-an-email", "viewer", null))).hasMessageContaining("e-mail");
            assertThatThrownBy(() -> users.create(new UserDirectory.UserForm("bob", null, null, "root", null))).hasMessageContaining("admin, operator or viewer");
            users.create(new UserDirectory.UserForm("bob", null, null, "viewer", null));
            assertThatThrownBy(() -> users.create(new UserDirectory.UserForm("BOB", null, null, "viewer", null))).hasMessageContaining("already");
        }
    }

    @Test
    void anAdminCannotLockThemselvesOut() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserDirectory users = new UserDirectory(env.config, encoder);
            users.create(new UserDirectory.UserForm("lead", null, null, "admin", null));
            users.create(new UserDirectory.UserForm("tom", null, null, "viewer", null));
            assertThatThrownBy(() -> users.update("lead", new UserDirectory.UserForm(null, null, null, "viewer", null), "lead"))
                    .hasMessageContaining("own account");
            assertThatThrownBy(() -> users.update("lead", new UserDirectory.UserForm(null, null, null, "admin", false), "lead"))
                    .hasMessageContaining("own account");
            assertThatThrownBy(() -> users.delete("lead", "lead")).hasMessageContaining("own account");
            // another admin may
            users.update("tom", new UserDirectory.UserForm(null, "Tom", null, "operator", false), "lead");
            assertThat(users.find("tom").orElseThrow().isEnabled()).isFalse();
            users.delete("tom", "lead");
            assertThat(users.find("tom")).isEmpty();
        }
    }

    @Test
    void usersSignInWithTheirRoleAndASwitchedOffUserIsRefused() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserDirectory users = new UserDirectory(env.config, encoder);
            users.create(new UserDirectory.UserForm("ops", null, null, "operator", null));
            users.create(new UserDirectory.UserForm("away", null, null, "viewer", null));
            users.update("away", new UserDirectory.UserForm(null, null, null, "viewer", false), "someone");
            ConfigUsers signIn = new ConfigUsers(env.config, env.secrets, encoder);
            UserDetails ops = signIn.loadUserByUsername("ops");
            assertThat(ops.getAuthorities()).extracting(Object::toString).containsExactlyInAnyOrder("ROLE_OPERATOR", "ROLE_VIEWER");
            assertThat(ops.getPassword()).startsWith("{bcrypt}");
            assertThat(signIn.loadUserByUsername("away").isEnabled()).isFalse();
        }
    }

    @Test
    void aOneTimePasswordIsLongAndHasNoLookAlikes() {
        for (int i = 0; i < 50; i++) {
            assertThat(PasswordRules.oneTime()).hasSize(16).doesNotContainPattern("[0O1lI]");
        }
    }
}
