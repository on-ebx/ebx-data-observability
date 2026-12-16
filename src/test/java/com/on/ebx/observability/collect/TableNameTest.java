package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A watched table is named by its label (kept when it was picked), else by the last part of its path, in the advice too. */
class TableNameTest {

    @Test
    void aTableIsNamedByItsLabelElseTheLastPartOfItsPath() {
        ObsConfig.Check c = new ObsConfig.Check();
        c.setTable("/root/Personne");
        assertThat(c.displayName()).isEqualTo("Personne");
        c.setLabel("Persons");
        assertThat(c.displayName()).isEqualTo("Persons");
        assertThat(new Snapshot.TableCheck("s", "ds", "d", "/root/Adresse", 1L, null, false, null, null, "OK", null).label()).isEqualTo("Adresse");
        assertThat(new Snapshot.TableCheck("s", "ds", "d", "/root/Adresse", 1L, null, false, null, null, "OK", null, " ").label()).isEqualTo("Adresse");
    }

    @Test
    void theAdviceNamesTheTableNotItsPath() {
        Snapshot s = new Snapshot();
        s.setHealth(new Snapshot.Health("UP", 200, 20, null));
        s.setChecks(List.of(new Snapshot.TableCheck("ds/d/root/Personne", "Vol1mF_Master", "d", "/root/Personne", 10L, 6_220_800L, false,
                604_800L, null, "STALE", null, "Persons")));
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("ft");
        in.setEnvironment("dev");
        assertThat(Advisor.advise(new ObsConfig(), in, s)).extracting(Snapshot.Advice::reason)
                .anySatisfy(r -> assertThat(r).startsWith("Persons in Vol1mF_Master has not changed for").doesNotContain("/root/"));
    }
}
