package com.on.ebx.observability.failover;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Reading ?repositoryInformationRequest, checking the activation key, and never showing it. */
class StandbyClientTest {

    @Test
    void readsTheRepositoryStateInTheUsualFormats() {
        assertThat(StandbyClient.parse(200, "state=S\nheart_beat_count=0\ninfo=x", null).waiting()).isTrue();
        StandbyClient.Info o = StandbyClient.parse(200, "{\"state\":\"O\",\"heart_beat_count\":42}", null);
        assertThat(o.owner()).isTrue();
        assertThat(o.heartBeats()).isEqualTo(42L);
        assertThat(StandbyClient.parse(200, "state: N", null).state()).isEqualTo("N");
        assertThat(StandbyClient.parse(200, "<html>EBX</html>", null).state()).isNull();
        assertThat(StandbyClient.parse(0, null, "ConnectException: refused").describe()).startsWith("not answering");
    }

    @Test
    void theKeyMustBeWhatEbxAccepts() {
        assertThat(StandbyClient.keyProblem("Standby2026Key")).isNull();
        assertThat(StandbyClient.keyProblem("short1")).contains("longer than 8");
        assertThat(StandbyClient.keyProblem("with space 123")).contains("letters and digits");
        assertThat(StandbyClient.keyProblem(null)).contains("No activation key");
    }

    @Test
    void theKeyIsMaskedInEveryMessage() {
        assertThat(StandbyClient.mask("GET http://h/ebx?activationKeyFromStandbyMode=Secret12345&x=1 failed", "Secret12345"))
                .doesNotContain("Secret12345").contains("activationKeyFromStandbyMode=****");
        assertThat(StandbyClient.mask("echo Secret12345", "Secret12345")).isEqualTo("echo ****");
    }

    @Test
    void addressesDropATrailingEbx() {
        assertThat(StandbyClient.trimEbx("http://standby:8080/ebx/")).isEqualTo("http://standby:8080");
        assertThat(StandbyClient.trimEbx("http://standby:8080")).isEqualTo("http://standby:8080");
    }

    @Test
    void anActivationUrlPastedWholeKeepsOnlyTheAddress() {
        assertThat(FailoverPlan.toAddress("http://standby:8080/ebx?activationKeyFromStandbyMode=abc")).isEqualTo("http://standby:8080");
        assertThat(FailoverPlan.toAddress(" ")).isNull();
    }
}
