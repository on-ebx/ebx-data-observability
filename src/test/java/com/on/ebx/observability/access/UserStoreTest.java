package com.on.ebx.observability.access;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Named users: stored hashed, never in plain text; nobody locks themselves out; a broken file is never overwritten. */
class UserStoreTest {

    private static final String PWD = "Correct-Horse-42";
    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();

    private UserStore store(TestEnv env) {
        return new UserStore(env.config, encoder);
    }

    @Test
    void aUserIsStoredWithAHashAndChangesTheFirstPassword(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore s = store(env);
            LocalUser.View v = s.create("jane", EnumSet.of(Role.OPERATOR), PWD);
            assertThat(v.mustChangePassword()).isTrue();
            String file = Files.readString(s.file());
            assertThat(file).contains("jane").doesNotContain(PWD).contains("{bcrypt}");
            // read again by another instance (a restart)
            LocalUser again = store(env).find("jane").orElseThrow();
            assertThat(encoder.matches(PWD, again.passwordHash())).isTrue();
            assertThat(again.roles()).containsExactly(Role.OPERATOR);

            s.changeOwnPassword("jane", PWD, "Battery-Staple-77");
            assertThat(s.find("jane").orElseThrow().mustChangePassword()).isFalse();
            assertThatThrownBy(() -> s.changeOwnPassword("jane", "wrong", "Another-Pass-99")).hasMessage("The current password is not right.");
        }
    }

    @Test
    void namesFollowTheRulesAndAnAdministratorMaySetASimpleFirstPassword(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "obs.security.password-policy=secure\n")) {
            UserStore s = store(env);
            assertThatThrownBy(() -> s.create("Admin", EnumSet.of(Role.VIEWER), PWD)).as("a built-in account").hasMessageContaining("already exists");
            assertThatThrownBy(() -> s.create("bad name", EnumSet.of(Role.VIEWER), PWD)).hasMessageContaining("no spaces");
            assertThatThrownBy(() -> s.create("ann", EnumSet.noneOf(Role.class), PWD)).hasMessageContaining("at least one role");
            assertThatThrownBy(() -> s.create("ann", EnumSet.of(Role.VIEWER), "")).hasMessageContaining("Choose a password");
            s.create("ann", EnumSet.of(Role.VIEWER), "welcome");
            assertThatThrownBy(() -> s.create("ANN", EnumSet.of(Role.VIEWER), PWD)).hasMessageContaining("already exists");
            // the first sign-in: the new password follows the rules (secure)
            assertThatThrownBy(() -> s.changeOwnPassword("ann", "welcome", "short")).hasMessageContaining("at least 12");
            assertThatThrownBy(() -> s.changeOwnPassword("ann", "welcome", "onlyletters-and-dashes")).hasMessageContaining("letters, digits and a special character");
            assertThatThrownBy(() -> s.changeOwnPassword("ann", "welcome", "Letters4nd0Digits")).hasMessageContaining("special character");
            assertThatThrownBy(() -> s.changeOwnPassword("ann", "welcome", "ann-is-my-pass-1")).hasMessageContaining("user name");
            s.changeOwnPassword("ann", "welcome", PWD);
            assertThat(s.find("ann").orElseThrow().mustChangePassword()).isFalse();
        }
    }

    @Test
    void nobodyLocksThemselvesOut(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore s = store(env);
            s.create("boss", EnumSet.of(Role.ADMIN), PWD);
            assertThatThrownBy(() -> s.setRoles("boss", EnumSet.of(Role.VIEWER), "boss")).hasMessageContaining("ask another administrator");
            assertThatThrownBy(() -> s.setEnabled("boss", false, "boss")).hasMessageContaining("ask another administrator");
            assertThatThrownBy(() -> s.delete("boss", "boss")).hasMessageContaining("ask another administrator");
            // another administrator may
            s.setRoles("boss", EnumSet.of(Role.VIEWER), "admin");
            s.delete("boss", "admin");
            assertThat(s.list()).isEmpty();
        }
    }

    @Test
    void anUnreadableFileIsNeverOverwritten(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore first = store(env);
            first.create("ann", EnumSet.of(Role.VIEWER), PWD);
            Files.writeString(first.file(), "{ not json");
            UserStore s = store(env);
            assertThat(s.find("ann")).isEmpty();
            assertThatThrownBy(() -> s.create("bob", EnumSet.of(Role.VIEWER), PWD)).hasMessageContaining("cannot be read");
            assertThat(Files.readString(first.file())).isEqualTo("{ not json");
        }
    }

    @Test
    void liteAcceptsAnyPasswordAndSingleSignOnNone(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore s = store(env);
            assertThat(s.policy()).as("the default").isEqualTo("lite");
            s.create("tess", EnumSet.of(Role.VIEWER), "x");
            s.changeOwnPassword("tess", "x", "y");
            env.rewrite("obs.security.password-policy=sso\n");
            assertThatThrownBy(() -> s.create("sam", EnumSet.of(Role.VIEWER), PWD)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("single sign-on");
            assertThatThrownBy(() -> s.resetPassword("tess", PWD)).hasMessageContaining("single sign-on");
        }
    }

    @Test
    void severalChangesAreSavedTogetherOrNotAtAll(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore s = store(env);
            s.create("boss", EnumSet.of(Role.ADMIN), PWD);
            s.create("ann", EnumSet.of(Role.VIEWER), PWD);
            assertThatThrownBy(() -> s.apply(List.of(new UserStore.Change("ann", EnumSet.of(Role.OPERATOR), null),
                    new UserStore.Change("boss", null, false)), "boss")).hasMessageContaining("your own account");
            assertThat(s.find("ann").orElseThrow().roles()).as("nothing saved when one change is refused").containsExactly(Role.VIEWER);
            s.apply(List.of(new UserStore.Change("ann", EnumSet.of(Role.OPERATOR, Role.VIEWER), null),
                    new UserStore.Change("boss", EnumSet.of(Role.ADMIN, Role.OPERATOR), null)), "boss");
            assertThat(store(env).find("ann").orElseThrow().roles()).containsExactlyInAnyOrder(Role.OPERATOR, Role.VIEWER);
        }
    }

    @Test
    void aFullNameAndAnEmailAddressAreOptionalAndChecked(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore s = store(env);
            s.create("boss", EnumSet.of(Role.ADMIN), PWD);
            assertThat(s.find("boss").orElseThrow().fullName()).as("not given").isNull();
            assertThatThrownBy(() -> s.create("ann", "Ann", "not-an-address", EnumSet.of(Role.VIEWER), PWD)).hasMessageContaining("Email");
            assertThatThrownBy(() -> s.create("ann", "Ann\nSmith", null, EnumSet.of(Role.VIEWER), PWD)).hasMessageContaining("one line");
            assertThatThrownBy(() -> s.create("ann", "x".repeat(101), null, EnumSet.of(Role.VIEWER), PWD)).hasMessageContaining("100 characters");
            assertThat(s.find("ann")).as("nothing added when refused").isEmpty();

            LocalUser.View v = s.create("ann", "  Ann Smith ", "ann.smith@example.com", EnumSet.of(Role.VIEWER), PWD);
            assertThat(v.fullName()).isEqualTo("Ann Smith");
            assertThat(v.email()).isEqualTo("ann.smith@example.com");
            // changed with the batch save; a blank value removes it; read again after a restart
            s.apply(List.of(new UserStore.Change("ann", null, null, "Ann Jones", "")), "boss");
            LocalUser again = store(env).find("ann").orElseThrow();
            assertThat(again.fullName()).isEqualTo("Ann Jones");
            assertThat(again.email()).isNull();
            assertThatThrownBy(() -> s.apply(List.of(new UserStore.Change("ann", null, null, null, "ann@"), new UserStore.Change("boss", null, null, "Boss", null)), "boss"))
                    .hasMessageContaining("Email");
            assertThat(s.find("boss").orElseThrow().fullName()).as("nothing saved when one change is refused").isNull();
        }
    }

    @Test
    void anOlderUsersFileWithoutNamesIsStillRead(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore s = store(env);
            Files.createDirectories(s.file().getParent());
            Files.writeString(s.file(), "{\"version\":1,\"users\":[{\"name\":\"old\",\"roles\":[\"VIEWER\"],\"passwordHash\":\"{bcrypt}x\",\"enabled\":true,"
                    + "\"mustChangePassword\":false,\"created\":\"2026-12-01T10:00:00Z\",\"changed\":\"2026-12-01T10:00:00Z\"}]}");
            LocalUser u = store(env).find("old").orElseThrow();
            assertThat(u.fullName()).isNull();
            assertThat(u.email()).isNull();
            assertThat(u.roles()).containsExactly(Role.VIEWER);
        }
    }
}
