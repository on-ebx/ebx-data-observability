package com.onebx.observability.ebx;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class EbxJsonTest {

    @Test
    void countInAnyShape() {
        assertThat(EbxJson.parseCount("1234")).isEqualTo(1234L);
        assertThat(EbxJson.parseCount("{\"content\":42}")).isEqualTo(42L);
        assertThat(EbxJson.parseCount("{\"count\":{\"content\":7}}")).isEqualTo(7L);
        assertThat(EbxJson.parseCount("{\"nothing\":true}")).isNull();
    }

    @Test
    void updateTimeExtendedAndCompact() {
        String extended = "{\"rows\":[{\"ebx-metadata\":{\"content\":{\"system\":{\"content\":{\"update_time\":{\"content\":\"2022-11-29T17:46:55.686\"}}}}}},"
                + "{\"ebx-metadata\":{\"content\":{\"system\":{\"content\":{\"update_time\":{\"content\":\"2023-01-02T08:00:00.000\"}}}}}}]}";
        Instant t = EbxJson.maxTimestamp(EbxJson.parse(extended), "update_time", ZoneOffset.UTC);
        assertThat(t).isEqualTo(Instant.parse("2023-01-02T08:00:00Z"));
        String compact = "{\"rows\":[{\"ebx-metadata\":{\"system\":{\"update_time\":\"2024-05-01T10:00:00.000\"}}}]}";
        assertThat(EbxJson.maxTimestamp(EbxJson.parse(compact), "update_time", ZoneOffset.UTC)).isEqualTo(Instant.parse("2024-05-01T10:00:00Z"));
    }

    @Test
    void schedulerState() {
        assertThat(EbxJson.schedulerState("{\"state\":\"STARTED\"}")).isEqualTo("STARTED");
        assertThat(EbxJson.schedulerState("{\"content\":{\"state\":{\"content\":\"STANDBY\"}}}")).isEqualTo("STANDBY");
        assertThat(EbxJson.schedulerState("{}")).isNull();
    }

    @Test
    void tablePathUsesDataspacePrefix() {
        assertThat(EbxClient.tablePath("CustomerMaster", "Customer", "/root/Customer"))
                .isEqualTo("/ebx-dataservices/rest/data/v1/BCustomerMaster/Customer/root/Customer");
    }
}
