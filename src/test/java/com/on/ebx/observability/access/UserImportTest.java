package com.on.ebx.observability.access;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Export and import of users: the CSV goes both ways, a simulation changes nothing, an import with an error imports nothing. */
class UserImportTest {

    private static final String PWD = "Correct-Horse-42";
    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();

    @Test
    void anExportReadsBackAndNeverHoldsAPasswordOrAFormula() {
        LocalUser.View a = new LocalUser("ann", EnumSet.of(Role.ADMIN, Role.OPERATOR), "{bcrypt}x", true, false, null, null, "Smith, Ann", "=cmd@example.com").view();
        String csv = UserCsv.write(List.of(a));
        assertThat(csv).doesNotContain("bcrypt").contains("\"Smith, Ann\"").contains("'=cmd").contains("admin+operator");
        List<List<String>> rows = UserCsv.read(csv);
        assertThat(rows.get(1)).containsExactly("ann", "Smith, Ann", "=cmd@example.com", "admin+operator", "yes");
        assertThat(UserCsv.read("user;roles\r\nbob;viewer\r\n").get(1)).as("a spreadsheet saved with ;").containsExactly("bob", "viewer");
    }

    @Test
    void theSimulationSaysWhatWouldHappenAndChangesNothing(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore s = new UserStore(env.config, encoder);
            s.create("boss", EnumSet.of(Role.ADMIN), PWD);
            s.create("ann", "Ann", null, EnumSet.of(Role.VIEWER), PWD);
            s.create("kept", EnumSet.of(Role.VIEWER), PWD);
            String csv = """
                    user,full name,email,roles,on
                    ann,Ann Smith,ann@example.com,viewer+operator,yes
                    boss,,,admin,
                    new.one,New One,,operator,no
                    admin,,,admin,yes
                    bad,,,boss,yes
                    ann,,,viewer,yes
                    """;
            UserImport.Plan p = UserImport.simulate(csv, PWD, "boss", s);
            assertThat(p.lines()).extracting(UserImport.Line::action).containsExactly(UserImport.Action.CHANGE, UserImport.Action.SAME,
                    UserImport.Action.ADD, UserImport.Action.SKIP, UserImport.Action.ERROR, UserImport.Action.ERROR);
            assertThat(p.lines().get(0).was()).containsKeys("roles", "fullName", "email");
            assertThat(p.lines().get(4).message()).contains("Unknown role");
            assertThat(p.lines().get(5).message()).contains("already on line 2");
            assertThat(p.notInFile()).containsExactly("kept");
            assertThat(p.canApply()).isFalse();
            assertThat(s.find("ann").orElseThrow().roles()).as("a simulation changes nothing").containsExactly(Role.VIEWER);
            assertThatThrownBy(() -> UserImport.apply(csv, PWD, "boss", s)).hasMessageContaining("nothing was imported");
            assertThat(s.find("new.one")).isEmpty();
        }
    }

    @Test
    void aCleanFileIsImportedInOneGo(@TempDir Path dir) throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            UserStore s = new UserStore(env.config, encoder);
            s.create("boss", EnumSet.of(Role.ADMIN), PWD);
            s.create("ann", EnumSet.of(Role.VIEWER), PWD);
            String csv = "user,roles,on\nann,operator,no\nnew.one,viewer,\n";
            assertThat(UserImport.simulate(csv, "", "boss", s).problem()).as("new users need a first password").contains("first password");
            assertThat(UserImport.simulate("user,roles\nboss,viewer\n", PWD, "boss", s).lines().get(0).message())
                    .as("nobody takes the administrator role away from themselves").contains("yourself");
            UserImport.apply(csv, PWD, "boss", s);
            UserStore again = new UserStore(env.config, encoder);
            LocalUser ann = again.find("ann").orElseThrow();
            assertThat(ann.roles()).containsExactly(Role.OPERATOR);
            assertThat(ann.enabled()).isFalse();
            LocalUser n = again.find("new.one").orElseThrow();
            assertThat(n.mustChangePassword()).isTrue();
            assertThat(encoder.matches(PWD, n.passwordHash())).isTrue();
            assertThat(UserImport.simulate(csv, PWD, "boss", s).canApply()).as("a second import has nothing left to do").isFalse();
            assertThat(UserImport.simulate("name,full name\nx,y\n", PWD, "boss", s).problem()).as("no roles column").contains("columns");
        }
    }
}
