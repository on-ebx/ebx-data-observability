package com.on.ebx.observability.failover;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Reading ?repositoryInformationRequest, checking the activation key, and never showing it. */
class StandbyClientTest {

    @Test
    void readsTheRepositoryStateInTheUsualFormats() {
        // ?repositoryInformationRequest=state answers the state alone
        assertThat(StandbyClient.parse(200, "S\n", null).waiting()).isTrue();
        assertThat(StandbyClient.parse(200, " o ", null).owner()).isTrue();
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

    @Test
    void infoBecomesOneShortReadableLine() {
        assert StandbyClient.details(null) == null;
        assertThat(StandbyClient.details("<html><body>Registered on host-b\r\nsince 10:25</body></html>"))
                .isEqualTo("Registered on host-b · since 10:25");
        assertThat(StandbyClient.details("x".repeat(500))).hasSize(403);
        assertThat(StandbyClient.details("  \n ")).isNull();
    }

    @Test
    void theAnswersOfARealStandbyAreRead() {
        // as EBX 6.2.3 answers on /ebx/?repositoryInformationRequest=...
        assertThat(StandbyClient.parse(200, "S", null).waiting()).isTrue();
        assertThat(StandbyClient.details("{id:28, mode:failoverstandby, state:S, stateLabel:Standby, heart beat count:0}"))
                .isEqualTo("{id:28, mode:failoverstandby, state:S, stateLabel:Standby, heart beat count:0}");
        assertThat(StandbyClient.parse(302, "", null).describe()).contains("redirected");
    }

    @Test
    void aSlowAnswerToTheActivationIsNotAFailure() {
        // EBX can hold the activation request open while it takes over the repository
        assertThat(StandbyClient.isTimeout("HttpTimeoutException: request timed out")).isTrue();
        assertThat(StandbyClient.isTimeout("ConnectException: Connection refused")).isFalse();
    }
}
