package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MessageTextTest {

    static ObsConfig.Instance env(String id, String type) {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId(id);
        in.setEnvironment(type);
        in.setBaseUrl("https://" + id + ":8443/ebx");
        return in;
    }

    static Alert alert(String id, String env, String rule, Alert.Severity sev, String title) {
        Alert a = new Alert();
        a.setId(id);
        a.setInstance(env);
        a.setRuleKey(rule);
        a.setSeverity(sev);
        a.setStatus(Alert.Status.OPEN);
        a.setTitle(title);
        a.setDetail("detail <b>&</b>");
        a.setFirstSeen(Instant.now().minusSeconds(600));
        a.setOccurrences(1);
        return a;
    }

    @Test
    void linksAreAddedOnlyWithAPublicAddress() {
        ObsConfig.Instance in = env("prod-a", "prod");
        Alert a = alert("abc12345", "prod-a", "disk-full:logs", Alert.Severity.WARNING, "Disk almost full");
        ObsConfig cfg = new ObsConfig();
        MessageText.Rendered none = new MessageText(Texts.of("en"), Links.of(cfg)).render(Note.of(AlertEngine.Kind.OPENED, in, a), null, false);
        assertThat(none.text()).doesNotContain("http://obs");
        assertThat(none.message().actions()).isNull();
        cfg.getServer().setPublicUrl("https://obs.example.com");
        MessageText.Rendered with = new MessageText(Texts.of("en"), Links.of(cfg)).render(Note.of(AlertEngine.Kind.OPENED, in, a), null, false);
        assertThat(with.html()).contains("https://obs.example.com/?alert=abc12345&amp;action=ack", "Acknowledge", "Free space");
        assertThat(with.message().actions().openUrl()).isEqualTo("https://obs.example.com/?alert=abc12345");
    }

    @Test
    void theHtmlEscapesWhatTheChecksWrote() {
        ObsConfig.Instance in = env("prod-a", "prod");
        Alert a = alert("abc12345", "prod-a", "ebx-down", Alert.Severity.CRITICAL, "<script>x</script>");
        String html = new MessageText(Texts.of("en"), new Links(null)).render(Note.of(AlertEngine.Kind.OPENED, in, a), null, false).html();
        assertThat(html).contains("&lt;script&gt;", "detail &lt;b&gt;&amp;&lt;/b&gt;").doesNotContain("<script>");
    }

    @Test
    void frenchAndSpanishMessagesKeepTheEnglishTagForMailRules() {
        ObsConfig.Instance in = env("prod-a", "prod");
        Alert a = alert("abc12345", "prod-a", "db-down", Alert.Severity.CRITICAL, "DB down");
        MessageText fr = new MessageText(Texts.of("fr-FR"), new Links(null));
        assertThat(fr.subject(Note.of(AlertEngine.Kind.OPENED, in, a))).startsWith("[CRITICAL] PROD prod-a:");
        assertThat(fr.render(Note.of(AlertEngine.Kind.OPENED, in, a), null, false).text()).contains("Que faire", "Pourquoi c'est important");
        assertThat(new MessageText(Texts.of("es"), new Links(null)).render(Note.of(AlertEngine.Kind.OPENED, in, a), null, false).text()).contains("Qué hacer");
        assertThat(Texts.of("de").language()).isEqualTo("en");
    }

    @Test
    void aRuleWithoutItsOwnTextUsesTheTextOfItsKind() {
        Texts t = Texts.of("en");
        assertThat(t.whatToDo("log-errors:kernel")).isEqualTo(t.t("do.kind.logs"));
        assertThat(t.whatToDo("table-stale:Customer")).isEqualTo(t.t("do.table-stale"));
    }

    @Test
    void groupedMessagesListTheOtherAlerts() {
        ObsConfig.Instance a = env("prod-a", "prod");
        ObsConfig.Instance b = env("prod-b", "prod");
        Alert down = alert("a1", "prod-a", "ebx-down", Alert.Severity.CRITICAL, "EBX prod-a is down");
        Alert db = alert("a2", "prod-a", "db-down", Alert.Severity.CRITICAL, "DB of prod-a not answering");
        Alert other = alert("b1", "prod-b", "ebx-down", Alert.Severity.CRITICAL, "EBX prod-b is down");
        Note n = Note.of(AlertEngine.Kind.OPENED, a, down).withRelated(List.of(db)).withFleet(List.of(new Note.Fleet(b, other)));
        MessageText m = new MessageText(Texts.of("en"), new Links(null));
        assertThat(m.subject(n)).isEqualTo("[CRITICAL] PROD prod-a +1: EBX prod-a is down");
        assertThat(m.render(n, "Probably the database.", false).text()).contains("Also seen on this environment while EBX is down",
                "DB of prod-a not answering", "prod-b (prod): EBX prod-b is down", "AI summary", "Probably the database.");
    }
}
