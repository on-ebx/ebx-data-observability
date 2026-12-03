package com.on.ebx.observability.full;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Space the repository database could give back: which statistics are read, for the EBX tables only. */
class DeepDatabaseProbeTest {

    @Test
    void theEbxTablesAreMatchedByTheirPrefixTakenLiterally() {
        assertThat(DeepDatabaseProbe.likePrefix("EBX_", false)).isEqualTo("ebx\\_%");
        assertThat(DeepDatabaseProbe.likePrefix("EBX_", true)).isEqualTo("EBX\\_%");
        assertThat(DeepDatabaseProbe.likePrefix("", true)).isEqualTo("%");
        assertThat(DeepDatabaseProbe.likePrefix("A%B", false)).isEqualTo("a\\%b%");
    }

    @Test
    void eachDatabaseHasItsOwnWayAndAdvice() {
        assertThat(DeepDatabaseProbe.reclaimSql("jdbc:postgresql://db/ebx").how()).contains("VACUUM");
        assertThat(DeepDatabaseProbe.reclaimSql("jdbc:sqlserver://db;databaseName=ebx").how()).contains("REBUILD");
        assertThat(DeepDatabaseProbe.reclaimSql("jdbc:oracle:thin:@db:1521/ebx").how()).contains("SHRINK SPACE");
        assertThat(DeepDatabaseProbe.reclaimSql("jdbc:h2:tcp://localhost/ebx")).isNull();
        // read-only statistics: no statement changes anything
        for (String url : new String[] {"jdbc:postgresql://x/y", "jdbc:sqlserver://x", "jdbc:oracle:thin:@x:1/y"}) {
            DeepDatabaseProbe.ReclaimSql q = DeepDatabaseProbe.reclaimSql(url);
            for (String sql : new String[] {q.tables(), q.total()}) {
                assertThat(sql).startsWith("SELECT").doesNotContain(";").doesNotContainIgnoringCase("ALTER ").doesNotContainIgnoringCase("DBCC");
            }
        }
    }

    @Test
    void tablesWithLessThanOneMegabyteToGiveBackAreLeftOut() {
        assertThat(DeepDatabaseProbe.worthListing(0)).isFalse();
        assertThat(DeepDatabaseProbe.worthListing(0.4)).isFalse();
        assertThat(DeepDatabaseProbe.worthListing(1)).isTrue();
        assertThat(DeepDatabaseProbe.worthListing(24.5)).isTrue();
    }
}
