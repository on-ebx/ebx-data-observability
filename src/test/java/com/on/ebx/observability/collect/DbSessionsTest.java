package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The sessions of a database user, as the database lists them: active, idle, stale and idle in a transaction. */
class DbSessionsTest {

    private static final Duration HALF_HOUR = Duration.ofMinutes(30);

    @Test
    void sessionsAreCountedByKindWithTheOldestOfEach() {
        Snapshot.Sessions s = DbSessions.classify(List.of(
                new DbSessions.Row("active", 0L, 0L, "ebx-01"),
                new DbSessions.Row("idle", 60L, null, "ebx-01"),
                new DbSessions.Row("idle", 3_600L, null, "ebx-01"),
                new DbSessions.Row("idle", 7_200L, null, "ebx-02"),
                new DbSessions.Row("tx", 30L, 1_500L, "ebx-02"),
                new DbSessions.Row("tx", 900L, null, "ebx-01"),
                new DbSessions.Row("other", 5L, null, "ebx-01")), 120, 200, HALF_HOUR);
        assertThat(s.status()).isEqualTo("OK");
        assertThat(s.active()).isEqualTo(1);
        assertThat(s.idle()).isEqualTo(3);
        assertThat(s.stale()).isEqualTo(2);
        assertThat(s.idleInTransaction()).isEqualTo(2);
        assertThat(s.total()).isEqualTo(6);
        assertThat(s.oldestIdleSeconds()).isEqualTo(7_200L);
        // the transaction's age when the database says it, not how long the session has waited
        assertThat(s.oldestIdleInTransactionSeconds()).isEqualTo(1_500L);
        assertThat(s.idleInTransactionHost()).isEqualTo("ebx-02");
        assertThat(s.databaseTotal()).isEqualTo(120);
        assertThat(s.databaseMax()).isEqualTo(200);
        assertThat(s.byHost()).containsEntry("ebx-01", 5).containsEntry("ebx-02", 2);
        // one machine only: no breakdown
        assertThat(DbSessions.classify(List.of(new DbSessions.Row("idle", 1L, null, "a")), null, null, HALF_HOUR).byHost()).isEmpty();
    }

    @Test
    void connectionsFromOneMachineAreOneMachineWhateverTheirPort() {
        assertThat(DbSessions.machine("127.0.0.1:51604")).isEqualTo("127.0.0.1");
        assertThat(DbSessions.machine("[::1]:51604")).isEqualTo("::1");
        assertThat(DbSessions.machine("fe80::1")).isEqualTo("fe80::1");
        assertThat(DbSessions.machine(" ebx-01 ")).isEqualTo("ebx-01");
        assertThat(DbSessions.machine(null)).isEqualTo("?");
        // seven connections of one EBX through H2's client addresses: no breakdown per machine
        List<DbSessions.Row> rows = IntStream.range(0, 7)
                .mapToObj(i -> new DbSessions.Row("idle", 60L, null, "127.0.0.1:5160" + i)).toList();
        assertThat(DbSessions.classify(rows, null, null, HALF_HOUR).byHost()).isEmpty();
        List<DbSessions.Row> two = List.of(new DbSessions.Row("idle", 1L, null, "10.0.0.1:1"), new DbSessions.Row("idle", 1L, null, "10.0.0.1:2"),
                new DbSessions.Row("tx", 1L, 5L, "10.0.0.2:3"));
        Snapshot.Sessions s = DbSessions.classify(two, null, null, HALF_HOUR);
        assertThat(s.byHost()).isEqualTo(Map.of("10.0.0.1", 2, "10.0.0.2", 1));
        assertThat(s.idleInTransactionHost()).isEqualTo("10.0.0.2");
    }

    @Test
    void aTransactionLeftOpenIsSeenInARealDatabaseAndThisServiceIsLeftOut() throws Exception {
        String url = "jdbc:h2:mem:sessions;DB_CLOSE_DELAY=-1";
        try (Connection mine = DriverManager.getConnection(url, "sa", "");
             Connection open = DriverManager.getConnection(url, "sa", "");
             Connection idle = DriverManager.getConnection(url, "sa", "")) {
            open.setAutoCommit(false);
            open.createStatement().execute("CREATE TABLE IF NOT EXISTS T (I INT)");
            open.createStatement().execute("INSERT INTO T VALUES (1)");
            idle.createStatement().execute("SELECT 1");
            Snapshot.Sessions s = DbSessions.read(mine, url, "sa", HALF_HOUR, 5);
            assertThat(s.status()).isEqualTo("OK");
            assertThat(s.idleInTransaction()).isEqualTo(1);
            assertThat(s.idle()).isEqualTo(1);
            assertThat(s.active()).isZero();   // the session reading is not counted
            assertThat(s.databaseTotal()).isEqualTo(3);
            open.rollback();
        }
    }

    @Test
    void unknownTypesAndMissingRightsSayWhy() {
        assertThat(DbSessions.read(null, "jdbc:mysql://db/ebx", "ebx", HALF_HOUR, 5).status()).isEqualTo("UNSUPPORTED");
        assertThat(DbSessions.grant("jdbc:postgresql://db/ebx")).contains("pg_read_all_stats");
        assertThat(DbSessions.grant("jdbc:oracle:thin:@db:1521/ebx")).contains("SELECT_CATALOG_ROLE");
        assertThat(DbSessions.grant("jdbc:sqlserver://db")).contains("VIEW SERVER STATE");
        assertThat(DbSessions.POSTGRESQL.sessions()).contains("EBX Observability").doesNotContain("query,");
    }
}
