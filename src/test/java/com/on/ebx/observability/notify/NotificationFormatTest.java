package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationFormatTest {

    @Test
    void subjectAndBodyNameTheEnvironmentAndAlert() {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("prod");
        in.setEnvironment("prod");
        in.setBaseUrl("https://ebx-prod:8443");
        Alert a = new Alert();
        a.setId("a1b2c3d4");
        a.setRuleKey("ebx-down");
        a.setSeverity(Alert.Severity.CRITICAL);
        a.setTitle("EBX prod is down");
        a.setDetail("Connection refused");
        a.setFirstSeen(Instant.now());
        a.setResolvedAt(Instant.now());
        a.setOccurrences(3);
        in.setLabel("Sales");
        MessageText en = new MessageText(Texts.of("en"), new Links(null));
        assertThat(en.subject(Note.of(AlertEngine.Kind.OPENED, in, a))).isEqualTo("[CRITICAL] PROD Sales: EBX prod is down");
        assertThat(en.subject(Note.of(AlertEngine.Kind.RESOLVED, in, a))).startsWith("[RESOLVED] PROD Sales:");
        assertThat(en.subject(Note.of(AlertEngine.Kind.REPEAT, in, a))).startsWith("[STILL CRITICAL]");
        MessageText.Rendered r = en.render(Note.of(AlertEngine.Kind.RESOLVED, in, a), null, false);
        assertThat(r.text()).contains("a1b2c3d4", "Connection refused", "Cleared after").doesNotContain("What to do");
        assertThat(en.render(Note.of(AlertEngine.Kind.OPENED, in, a), null, false).text())
                .contains("What to do:", "kernel.log", "Why it matters:", "Nobody can use EBX");
    }

    @Test
    void theServiceLogLineSaysWhatWhyAndWhere() {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("ft");
        in.setLabel("Sales EU");
        in.setEnvironment("prod");
        Alert a = new Alert();
        a.setRuleKey("ebx-down");
        a.setSeverity(Alert.Severity.CRITICAL);
        a.setTitle("EBX is not answering");
        a.setDetail("The health check timed out three times.\nThe repository database still answers.");
        a.setFirstSeen(Instant.parse("2026-11-30T10:00:00Z"));
        a.setOccurrences(3);
        String line = NotificationService.alertLine(in, a, AlertEngine.Kind.OPENED, "email to admin@company.com, webhook");
        assertThat(line).startsWith("ALERT CRITICAL [env=ft \"Sales EU\"] ebx-down: EBX is not answering | why: The health check timed out three times. / The repository")
                .contains("seen 3 times since").endsWith("| email to admin@company.com, webhook").doesNotContain("\n");
        assertThat(NotificationService.alertLine(in, a, AlertEngine.Kind.RESOLVED, "webhook")).startsWith("ALERT RESOLVED CRITICAL [env=ft");
    }
}
