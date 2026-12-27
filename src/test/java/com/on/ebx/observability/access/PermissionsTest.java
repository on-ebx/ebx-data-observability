package com.on.ebx.observability.access;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The defaults of each role, the limits an administrator cannot go past, and a person with several roles. */
class PermissionsTest {

    @Test
    void downloadingLogsIsAllowedOrNotForEachRole() {
        Map<String, Map<String, String>> s = Map.of("viewer", Map.of("log-download", "rw", "logs", "ro"), "admin", Map.of("log-download", "hidden"));
        assertThat(level(s, Area.LOG_DOWNLOAD, Role.VIEWER)).isEqualTo(Access.RW);
        assertThat(level(s, Area.LOGS, Role.VIEWER)).isEqualTo(Access.RO);
        assertThat(level(s, Area.LOG_DOWNLOAD, Role.ADMIN)).isEqualTo(Access.HIDDEN);
        assertThat(level(Map.of("operator", Map.of("logs", "rw")), Area.LOGS, Role.OPERATOR)).as("logs are read-only at most").isEqualTo(Access.RO);
        assertThatThrownBy(() -> new Permissions(null).settingsFor(Map.of("operator", Map.of("log-download", "ro"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("allowed (rw) or not (hidden)");
        assertThat(new Permissions(null).settingsFor(Map.of("operator", Map.of("log-download", "rw"))))
                .containsEntry(Permissions.PREFIX + "operator.log-download", "rw");
    }

    private static Access level(Map<String, Map<String, String>> settings, Area a, Role... roles) {
        Access best = Access.HIDDEN;
        for (Role r : roles) {
            best = best.or(Permissions.build(settings).get(r).get(a));
        }
        return best;
    }

    @Test
    void theDefaultsKeepWhatEachRoleHadBefore() {
        Map<String, Map<String, String>> none = Map.of();
        assertThat(level(none, Area.EVENTS, Role.VIEWER)).isEqualTo(Access.RO);
        assertThat(level(none, Area.CONFIG_ENVS, Role.VIEWER)).isEqualTo(Access.RO);
        assertThat(level(none, Area.CONFIG_SECRETS, Role.VIEWER)).isEqualTo(Access.HIDDEN);
        assertThat(level(none, Area.CONFIG_SECRETS, Role.ADMIN)).isEqualTo(Access.RW);
        assertThat(level(none, Area.CONTROL, Role.OPERATOR)).isEqualTo(Access.RW);
        assertThat(level(none, Area.CONTROL, Role.ADMIN)).isEqualTo(Access.HIDDEN);
        assertThat(level(none, Area.LOGS, Role.ADMIN)).as("EBX logs").isEqualTo(Access.RO);
        assertThat(level(none, Area.LOGS, Role.OPERATOR)).isEqualTo(Access.RO);
        assertThat(level(none, Area.LOGS, Role.VIEWER)).isEqualTo(Access.HIDDEN);
        assertThat(level(none, Area.LOG_DOWNLOAD, Role.ADMIN)).as("download logs").isEqualTo(Access.RW);
        assertThat(level(none, Area.LOG_DOWNLOAD, Role.OPERATOR)).isEqualTo(Access.HIDDEN);
        assertThat(level(none, Area.LOG_DOWNLOAD, Role.VIEWER)).isEqualTo(Access.HIDDEN);
        assertThat(level(none, Area.CONFIG_USERS, Role.OPERATOR)).isEqualTo(Access.HIDDEN);
    }

    @Test
    void settingsLowerALevelButNeverRaiseItPastTheRole() {
        Map<String, Map<String, String>> s = Map.of(
                "viewer", Map.of("events", "hidden", "alerts", "rw", "config-secrets", "ro"),
                "admin", Map.of("config-ai", "ro", "config-users", "hidden", "control", "rw"));
        assertThat(level(s, Area.EVENTS, Role.VIEWER)).isEqualTo(Access.HIDDEN);
        assertThat(level(s, Area.ALERTS, Role.VIEWER)).as("viewers never change").isEqualTo(Access.RO);
        assertThat(level(s, Area.CONFIG_SECRETS, Role.VIEWER)).as("admin-only stays hidden").isEqualTo(Access.HIDDEN);
        assertThat(level(s, Area.CONFIG_AI, Role.ADMIN)).isEqualTo(Access.RO);
        assertThat(level(s, Area.CONFIG_USERS, Role.ADMIN)).as("nobody locks the administrators out").isEqualTo(Access.RW);
        assertThat(level(s, Area.CONTROL, Role.ADMIN)).as("the control plane is the operators'").isEqualTo(Access.HIDDEN);
        assertThat(level(s, Area.EVENTS, Role.VIEWER, Role.ADMIN)).as("several roles: the most of them").isEqualTo(Access.RW);
    }

    @Test
    void aChangeOutsideTheLimitsIsRefusedWithASentence() {
        Permissions p = new Permissions(null);
        assertThatThrownBy(() -> p.settingsFor(Map.of("viewer", Map.of("events", "rw"))))
                .hasMessage("Events: the viewer role can be at most read-only.");
        assertThatThrownBy(() -> p.settingsFor(Map.of("admin", Map.of("config-users", "ro"))))
                .hasMessageContaining("always read-write for the administrator role");
        assertThatThrownBy(() -> p.settingsFor(Map.of("guest", Map.of("events", "ro")))).hasMessageContaining("Unknown role");
        assertThatThrownBy(() -> p.settingsFor(Map.of("viewer", Map.of("nowhere", "ro")))).hasMessageContaining("Unknown screen area");
        assertThat(p.settingsFor(Map.of("viewer", Map.of("events", "hidden", "alerts", "ro"))))
                .as("the default is written as a removal, so the file keeps only what differs")
                .containsEntry("obs.security.permissions.viewer.events", "hidden")
                .containsEntry("obs.security.permissions.viewer.alerts", "");
    }

    @Test
    void unusedLinesAreReported() {
        Map<String, String> problems = Permissions.problems(Map.of("viewer", Map.of("events", "rw", "nowhere", "ro"), "admin", Map.of("events", "ro")));
        assertThat(problems).containsOnlyKeys("obs.security.permissions.viewer.events", "obs.security.permissions.viewer.nowhere");
    }

    @Test
    void aPersonHasExactlyTheRolesGivenAndTheUnionOfWhatTheyAllow() {
        assertThat(Role.authorities(EnumSet.of(Role.OPERATOR))).extracting(Object::toString).containsExactly("ROLE_OPERATOR");
        assertThat(Role.parseAll("admin, Operator")).containsExactlyInAnyOrder(Role.ADMIN, Role.OPERATOR);
        assertThatThrownBy(() -> Role.parse("root")).hasMessageContaining("use admin, operator or viewer");
        // hiding an area from operators is not undone by what viewers may see: operators are not viewers too
        Map<String, Map<String, String>> s = Map.of("operator", Map.of("events", "hidden"), "admin", Map.of("events", "hidden"));
        assertThat(level(s, Area.EVENTS, Role.OPERATOR)).isEqualTo(Access.HIDDEN);
        assertThat(level(s, Area.EVENTS, Role.ADMIN)).isEqualTo(Access.HIDDEN);
        assertThat(level(s, Area.EVENTS, Role.OPERATOR, Role.VIEWER)).as("given both: the union").isEqualTo(Access.RO);
        assertThat(level(s, Area.CONTROL, Role.ADMIN, Role.OPERATOR)).isEqualTo(Access.RW);
        assertThat(level(s, Area.CONFIG_SECRETS, Role.ADMIN, Role.OPERATOR)).isEqualTo(Access.RW);
    }
}
