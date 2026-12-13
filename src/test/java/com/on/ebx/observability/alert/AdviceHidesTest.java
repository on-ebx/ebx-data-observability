package com.on.ebx.observability.alert;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Items of "What needs attention" hidden for a while, for everyone or for one user. */
class AdviceHidesTest {

    @TempDir
    Path dir;
    private TestEnv env;
    private AdviceHides hides;

    @BeforeEach
    void setUp() throws Exception {
        env = new TestEnv(dir, TestEnv.instance("prod", "production", "http://127.0.0.1:9", dir));
        hides = new AdviceHides(env.store, env.mapper);
    }

    @AfterEach
    void tearDown() throws Exception {
        env.close();
    }

    private static AdviceHides.Form form(String instance, int days) {
        return new AdviceHides.Form("license|Renew the EBX license", instance, "Renew the EBX license", "WARNING", null, days);
    }

    @Test
    void hidesAreKeptPerOwnerReplacedWhenHiddenAgainAndDroppedWhenTheirDatePasses() {
        hides.hide("admin", true, form("prod", 3), Set.of("prod"));
        hides.hide("admin", true, form("prod", 7), Set.of("prod"));
        assertThat(hides.list("admin", true)).singleElement().satisfies(h -> {
            assertThat(h.until()).isGreaterThan(System.currentTimeMillis() + 6L * 86_400_000L);
            assertThat(h.by()).isEqualTo("admin");
            assertThat(h.level()).isEqualTo("WARNING");
        });
        // for themselves only: another list
        hides.hide("joe", false, form("*", 0), Set.of("prod"));
        assertThat(hides.list("joe", false)).singleElement().satisfies(h -> {
            assertThat(h.until()).isNull();
            assertThat(h.instance()).isEqualTo("*");
        });
        assertThat(hides.list("ann", false)).isEmpty();
        // a date that has passed: the item shows again
        env.store.savePref(AdviceHides.TEAM, AdviceHides.NAME,
                "[{\"key\":\"k\",\"instance\":\"prod\",\"text\":\"t\",\"level\":\"INFO\",\"value\":null,\"until\":1000,\"by\":\"admin\",\"at\":1}]");
        assertThat(hides.list("admin", true)).isEmpty();
        assertThat(hides.show("joe", false, "license|Renew the EBX license", "*")).isTrue();
        assertThat(hides.list("joe", false)).isEmpty();
        assertThat(env.store.searchEvents("Hidden", null, null, 1, 10, true)).isNotEmpty();
    }

    @Test
    void onlyKnownDurationsAndEnvironmentsAreTaken() {
        assertThatThrownBy(() -> hides.hide("admin", true, form("prod", 2), Set.of("prod"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> hides.hide("admin", true, form("nowhere", 1), Set.of("prod"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> hides.hide(null, false, form("prod", 1), Set.of("prod"))).isInstanceOf(IllegalArgumentException.class);
    }
}
