package com.on.ebx.observability.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Free environment names and the ids made from them. */
class InstanceIdsTest {

    @Test
    void slugKeepsLettersAndDigits() {
        assertThat(InstanceIds.slug("Sales EU 6.3")).isEqualTo("sales-eu-6-3");
        assertThat(InstanceIds.slug("  Prod  (EU) ")).isEqualTo("prod-eu");
        assertThat(InstanceIds.slug("Recette Économie")).isEqualTo("recette-economie");
        assertThat(InstanceIds.slug("...")).isEqualTo("ebx");
        assertThat(InstanceIds.slug("x".repeat(60))).hasSize(40);
    }

    @Test
    void newIdAvoidsTakenIds() {
        assertThat(InstanceIds.newId("Prod", List.of("PROD", "prod-2"))).isEqualTo("prod-3");
        assertThat(InstanceIds.newId("UAT 1.0", List.of())).isEqualTo("uat-1-0");
    }

    @Test
    void labelsAllowSpacesAndDotsButNotLineBreaks() {
        assertThat(InstanceIds.labelProblem("Prod EU 6.3")).isNull();
        assertThat(InstanceIds.labelProblem(" ")).isNotNull();
        assertThat(InstanceIds.labelProblem("a\nb")).contains("line break");
        assertThat(InstanceIds.labelProblem("x".repeat(81))).contains("80");
    }
}
