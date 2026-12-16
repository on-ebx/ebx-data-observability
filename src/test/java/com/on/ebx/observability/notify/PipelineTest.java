package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.on.ebx.observability.notify.MessageTextTest.alert;
import static com.on.ebx.observability.notify.MessageTextTest.env;
import static org.assertj.core.api.Assertions.assertThat;

class PipelineTest {

    private final ObsConfig cfg = new ObsConfig();
    private final ObsConfig.Instance prod = env("prod-a", "prod");
    private final Instant t0 = Instant.parse("2026-12-01T10:00:00Z");

    @Test
    void anAlertThatClearsWithinItsWaitIsNeverSent() {
        Pipeline p = new Pipeline();
        Alert a = alert("a1", "prod-a", "disk-slow:logs", Alert.Severity.WARNING, "Slow disk");
        p.offer(Note.of(AlertEngine.Kind.OPENED, prod, a), Duration.ofMinutes(5), Duration.ofSeconds(30), t0);
        assertThat(p.due(cfg, t0.plusSeconds(60), in -> false)).isEmpty();
        a.setStatus(Alert.Status.RESOLVED);
        p.offer(Note.of(AlertEngine.Kind.RESOLVED, prod, a), Duration.ZERO, Duration.ZERO, t0.plusSeconds(120));
        assertThat(p.due(cfg, t0.plus(Duration.ofMinutes(10)), in -> false)).isEmpty();
        assertThat(p.idle()).isTrue();
    }

    @Test
    void whileEbxIsDownItsOtherAlertsAreToldInItsMessage() {
        Pipeline p = new Pipeline();
        Alert down = alert("a1", "prod-a", AlertEngine.EBX_DOWN, Alert.Severity.CRITICAL, "EBX is down");
        Alert db = alert("a2", "prod-a", "db-down", Alert.Severity.CRITICAL, "DB not answering");
        Alert disk = alert("a3", "prod-a", "disk-full:repository", Alert.Severity.CRITICAL, "Disk full");
        p.offer(Note.of(AlertEngine.Kind.OPENED, prod, down), null, Duration.ofSeconds(30), t0);
        p.offer(Note.of(AlertEngine.Kind.OPENED, prod, db), null, Duration.ofSeconds(30), t0);
        p.offer(Note.of(AlertEngine.Kind.OPENED, prod, disk), null, Duration.ofSeconds(30), t0);
        List<Note> out = p.due(cfg, t0.plusSeconds(31), in -> false);
        assertThat(out).extracting(n -> n.alert().getId()).containsExactlyInAnyOrder("a1", "a3");
        Note root = out.stream().filter(n -> n.alert() == down).findFirst().orElseThrow();
        assertThat(root.related()).containsExactly(db);
        // EBX answers again, the database is still down: its own message goes now
        down.setStatus(Alert.Status.RESOLVED);
        p.offer(Note.of(AlertEngine.Kind.RESOLVED, prod, down), null, null, t0.plusSeconds(60));
        assertThat(p.due(cfg, t0.plusSeconds(61), in -> false)).extracting(n -> n.alert().getId() + "/" + n.kind())
                .containsExactlyInAnyOrder("a1/RESOLVED", "a2/OPENED");
    }

    @Test
    void maintenanceHoldsTheFirstMessageUntilTheWindowEnds() {
        Pipeline p = new Pipeline();
        Alert a = alert("a1", "prod-a", "db-slow", Alert.Severity.WARNING, "Slow DB");
        p.offer(Note.of(AlertEngine.Kind.OPENED, prod, a), null, null, t0);
        assertThat(p.due(cfg, t0, in -> true)).isEmpty();
        assertThat(p.due(cfg, t0.plusSeconds(600), in -> true)).isEmpty();
        assertThat(p.due(cfg, t0.plusSeconds(900), in -> false)).extracting(n -> n.alert().getId()).containsExactly("a1");
    }

    @Test
    void aFlappingAlertSaysSoOnceThenIsQuiet() {
        cfg.getNotify().setMode(ObsConfig.Notify.ADVANCED);
        cfg.getNotify().setFlapping(3);
        Pipeline p = new Pipeline();
        int sent = 0;
        int flapping = 0;
        for (int i = 0; i < 6; i++) {
            Alert a = alert("f" + i, "prod-a", "ebx-slow", Alert.Severity.WARNING, "Slow");
            Instant t = t0.plusSeconds(i * 300L);
            p.offer(Note.of(AlertEngine.Kind.OPENED, prod, a), null, null, t);
            for (Note n : p.due(cfg, t, in -> false)) {
                sent++;
                flapping += n.kind() == AlertEngine.Kind.FLAPPING ? 1 : 0;
            }
            a.setStatus(Alert.Status.RESOLVED);
            p.offer(Note.of(AlertEngine.Kind.RESOLVED, prod, a), null, null, t.plusSeconds(60));
            sent += p.due(cfg, t.plusSeconds(60), in -> false).size();
        }
        // opened twice and cleared twice, then the flapping message, then nothing
        assertThat(flapping).isEqualTo(1);
        assertThat(sent).isEqualTo(5);
    }

    @Test
    void theSameProblemInManyEnvironmentsIsOneMessage() {
        ObsConfig.Instance b = env("prod-b", "prod");
        Note n1 = Note.of(AlertEngine.Kind.OPENED, prod, alert("a1", "prod-a", "jvm-heap", Alert.Severity.WARNING, "Heap high on a"));
        Note n2 = Note.of(AlertEngine.Kind.OPENED, b, alert("b1", "prod-b", "jvm-heap", Alert.Severity.WARNING, "Heap high on b"));
        Note n3 = Note.of(AlertEngine.Kind.OPENED, b, alert("b2", "prod-b", "db-slow", Alert.Severity.WARNING, "Slow DB on b"));
        List<Note> out = Dispatch.fleet(List.of(n1, n2, n3));
        assertThat(out).hasSize(2);
        assertThat(out.get(0).fleet()).extracting(f -> f.alert().getId()).containsExactly("b1");
    }

    @Test
    void anAlertClosedWithoutAMessageIsForgottenAndADismissedOneIsNotSent() {
        Pipeline p = new Pipeline();
        Alert a = alert("c1", "prod-a", "db-slow", Alert.Severity.WARNING, "Slow DB");
        p.offer(Note.of(AlertEngine.Kind.OPENED, prod, a), Duration.ofMinutes(5), null, t0);
        a.setStatus(Alert.Status.SUPPRESSED);
        p.closed(a);
        assertThat(p.idle()).isTrue();
        Alert d = alert("c2", "prod-a", "db-slow", Alert.Severity.WARNING, "Slow DB");
        p.offer(Note.of(AlertEngine.Kind.OPENED, prod, d), Duration.ofMinutes(1), null, t0);
        d.setStatus(Alert.Status.DISMISSED);
        assertThat(p.due(cfg, t0.plusSeconds(120), in -> false)).isEmpty();
        d.setStatus(Alert.Status.RESOLVED);
        p.offer(Note.of(AlertEngine.Kind.RESOLVED, prod, d), null, null, t0.plusSeconds(180));
        assertThat(p.due(cfg, t0.plusSeconds(181), in -> false)).isEmpty();
    }

    @Test
    void anAcknowledgementBeforeTheFirstMessageIsNotSentAhead() {
        Pipeline p = new Pipeline();
        Alert a = alert("k1", "prod-a", "disk-full:logs", Alert.Severity.CRITICAL, "Disk full");
        p.offer(Note.of(AlertEngine.Kind.OPENED, prod, a), Duration.ofMinutes(5), null, t0);
        a.setAckBy("ann");
        p.offer(Note.of(AlertEngine.Kind.ACKNOWLEDGED, prod, a), null, null, t0.plusSeconds(10));
        assertThat(p.due(cfg, t0.plusSeconds(11), in -> false)).isEmpty();
        assertThat(p.due(cfg, t0.plusSeconds(301), in -> false)).extracting(n -> n.kind()).containsExactly(AlertEngine.Kind.OPENED);
    }

    @Test
    void eventsNeverCarryAddresses() {
        assertThat(Senders.hideAddresses("Connect to https://hooks.slack.com/services/T/B/secret failed for ann@x.co"))
                .isEqualTo("Connect to <address> failed for <email>");
        assertThat(Senders.recipients(1)).isEqualTo("1 recipient");
    }
}
