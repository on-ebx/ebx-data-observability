package com.on.ebx.observability.notify;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Each tool gets the form it expects: Adaptive Card (Teams Workflows), MessageCard, Slack Block Kit, plain JSON. */
class PayloadsTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private static final Payloads.Message CRIT = new Payloads.Message("[CRITICAL] [PROD] EBX is down", "EBX does not answer.\nSince 10:00",
            "CRITICAL", "OPENED", "Sales (prod)", "ebx-down", "a1b2");

    private JsonNode json(String type, Payloads.Message m) {
        return mapper.readTree(mapper.writeValueAsString(Payloads.build(type, m)));
    }

    @Test
    void teamsWorkflowsGetAnAdaptiveCard() {
        JsonNode j = json(NotifyPlan.TEAMS, CRIT);
        assertThat(j.path("type").asString()).isEqualTo("message");
        JsonNode att = j.path("attachments").get(0);
        assertThat(att.path("contentType").asString()).isEqualTo("application/vnd.microsoft.card.adaptive");
        JsonNode card = att.path("content");
        assertThat(card.path("type").asString()).isEqualTo("AdaptiveCard");
        assertThat(card.path("body").get(0).path("text").asString()).isEqualTo(CRIT.subject());
        assertThat(card.path("body").get(0).path("color").asString()).isEqualTo("Attention");
        assertThat(card.path("body").get(2).path("facts").get(0).path("value").asString()).isEqualTo("Sales (prod)");
    }

    @Test
    void slackGetsAColouredMessageWithItsCharactersEscaped() {
        Payloads.Message m = new Payloads.Message("[WARNING] <b> & co", "body", "WARNING", "OPENED", null, null, null);
        JsonNode j = json(NotifyPlan.SLACK, m);
        assertThat(j.path("text").asString()).isEqualTo("[WARNING] <b> & co");
        JsonNode att = j.path("attachments").get(0);
        assertThat(att.path("color").asString()).isEqualTo("#F2A900");
        assertThat(att.path("blocks").get(0).path("text").path("text").asString()).startsWith("*[WARNING] &lt;b&gt; &amp; co*");
        // no environment, rule or id: no context line
        assertThat(att.path("blocks").size()).isEqualTo(1);
    }

    @Test
    void theOlderTeamsConnectorsAndOtherWebhooksKeepTheirForm() {
        JsonNode legacy = json(NotifyPlan.TEAMS_LEGACY, CRIT);
        assertThat(legacy.path("@type").asString()).isEqualTo("MessageCard");
        assertThat(legacy.path("themeColor").asString()).isEqualTo("D7263D");
        assertThat(legacy.path("text").asString()).contains("<br>");
        JsonNode plain = json(NotifyPlan.WEBHOOK, CRIT);
        assertThat(plain.path("text").asString()).startsWith("*[CRITICAL] [PROD] EBX is down*\n");
        assertThat(plain.path("severity").asString()).isEqualTo("CRITICAL");
        assertThat(plain.path("rule").asString()).isEqualTo("ebx-down");
    }

    @Test
    void longTextIsShortenedAndResolvedIsGreen() {
        Payloads.Message m = new Payloads.Message("s", "x".repeat(5000), "CRITICAL", "RESOLVED", null, null, null);
        assertThat(Payloads.shorten(m.body())).hasSize(Payloads.MAX_TEXT + 1);
        assertThat(Payloads.color(m)).isEqualTo("2E9E5B");
    }
}
