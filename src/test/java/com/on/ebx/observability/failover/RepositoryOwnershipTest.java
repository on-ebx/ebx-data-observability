package com.on.ebx.observability.failover;

import com.on.ebx.observability.config.EbxPropertiesReader;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/** Finding EBX's registration table (<prefix>RRO) when it is not where the settings say. */
class RepositoryOwnershipTest {

    @Test
    void anEmptyTablePrefixMeansTheEbxDefault() throws Exception {
        // EBX's own sample ebx.properties has "ebx.persistence.table.prefix=" with no value: EBX then uses EBX_
        Path dir = Files.createTempDirectory("ebxp");
        Path f = dir.resolve("ebx.properties");
        Files.writeString(f, "ebx.persistence.factory=postgresql\r\nebx.persistence.table.prefix=\r\n");
        assertThat(EbxPropertiesReader.read(f.toString()).tablePrefix()).isNull();
        Files.writeString(f, "ebx.persistence.table.prefix=REPO1_\n");
        assertThat(EbxPropertiesReader.read(f.toString()).tablePrefix()).isEqualTo("REPO1_");
    }

    @Test
    void theTableIsLookedUpInTheCatalogue() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:rro" + System.nanoTime(), "sa", "");
             Statement s = c.createStatement()) {
            // lower case, as PostgreSQL keeps it: the plain name EBX_RRO does not find it in H2
            s.execute("CREATE SCHEMA \"ebx\"");
            s.execute("CREATE TABLE \"ebx\".\"ebx_rro\" (id INT, host_name VARCHAR(80), host_address VARCHAR(80), heart_beat_count BIGINT,"
                    + " heart_beat_interval BIGINT, heart_beat_time TIMESTAMP, state CHAR(1))");
            s.execute("CREATE TABLE OTHER_RRO (x INT)");   // ends in RRO, but not EBX's (no heart_beat_count)
            assertThat(RepositoryOwnership.locate(c, "EBX_")).isEqualTo("\"ebx\".\"ebx_rro\"");
            // a wrong prefix: the one table with EBX's columns is still found
            assertThat(RepositoryOwnership.locate(c, "")).isEqualTo("\"ebx\".\"ebx_rro\"");
            s.execute("INSERT INTO \"ebx\".\"ebx_rro\" VALUES (1, 'srv1', '10.0.0.1', 42, 1000, CURRENT_TIMESTAMP, 'O')");
            try (var rs = s.executeQuery("SELECT heart_beat_count FROM " + RepositoryOwnership.locate(c, "EBX_") + " WHERE state = 'O'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong(1)).isEqualTo(42L);
            }
        }
    }
}
