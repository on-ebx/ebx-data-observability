package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.NotifyOptions;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static com.on.ebx.observability.notify.MessageTextTest.alert;
import static com.on.ebx.observability.notify.MessageTextTest.env;
import static org.assertj.core.api.Assertions.assertThat;

class NotifyRulesTest {

    @Test
    void weeklyWindowsRunPastMidnight() {
        Maintenance.Weekly w = Maintenance.weekly("SAT,SUN 23:00-02:00");
        assertThat(w).isNotNull();
        assertThat(w.covers(LocalDateTime.parse("2026-12-19T23:30"))).isTrue();   // Saturday night
        assertThat(w.covers(LocalDateTime.parse("2026-12-21T01:00"))).isTrue();   // Monday early, after Sunday night
        assertThat(w.covers(LocalDateTime.parse("2026-12-21T03:00"))).isFalse();
        assertThat(Maintenance.weekly("MON-FRI 12:00-13:00").days()).hasSize(5);
        assertThat(Maintenance.weekly("someday 1-2")).isNull();
    }

    @Test
    void quietHoursMayRunPastMidnight() {
        assertThat(People.hours("22:00-07:00")).containsExactly(LocalTime.of(22, 0), LocalTime.of(7, 0));
        assertThat(People.quiet("22:00-07:00", LocalDateTime.parse("2026-12-14T23:00").atZone(ZoneId.systemDefault()))).isTrue();
        assertThat(People.quiet("22:00-07:00", LocalDateTime.parse("2026-12-14T08:00").atZone(ZoneId.systemDefault()))).isFalse();
        assertThat(People.quiet("nonsense", LocalDateTime.parse("2026-12-14T23:00").atZone(ZoneId.systemDefault()))).isFalse();
    }

    @Test
    void overTheHourlyLimitMessagesWaitForOneSummary() {
        Throttle t = new Throttle();
        Instant now = Instant.parse("2026-12-01T10:00:00Z");
        Audience.Recipient r = new Audience.Recipient("mail:a@x.co", "a@x.co", "email", null, "a@x.co", "en", null, "Ops");
        int allowed = 0;
        for (int i = 0; i < 5; i++) {
            if (t.allow(r.key(), 3, now)) {
                allowed++;
            } else {
                t.keep(r, "line " + i, now);
            }
        }
        assertThat(allowed).isEqualTo(3);
        assertThat(t.due(now.plusSeconds(60))).isEmpty();
        List<Throttle.Storm> due = t.due(now.plus(Throttle.STORM_EVERY));
        assertThat(due).hasSize(1);
        assertThat(due.get(0).count).isEqualTo(2);
        assertThat(t.allow(r.key(), 3, now.plus(Duration.ofHours(2)))).isTrue();
    }

    @Test
    void theNoiseReportSuggestsTheDigestThenTheDashboard() {
        ObsConfig cfg = new ObsConfig();
        ObsConfig.Instance dev = env("dev-a", "dev");
        cfg.getInstances().add(dev);
        List<ObsStore.Delivery> sent = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            sent.add(new ObsStore.Delivery(0, "dev-a", "ebx-slow", "id" + (i % 5), "OPENED", "ops@x.co", "email", true, "ok"));
        }
        sent.add(new ObsStore.Delivery(0, "dev-a", "disk-full:logs", "d1", "OPENED", "ops@x.co", "email", true, "ok"));
        List<NoiseReport.Item> items = NoiseReport.of(cfg, sent);
        assertThat(items).hasSize(1);
        assertThat(items.get(0)).extracting(NoiseReport.Item::environmentType, NoiseReport.Item::kind, NoiseReport.Item::messages,
                NoiseReport.Item::alerts, NoiseReport.Item::fix, NoiseReport.Item::topRule).containsExactly("dev", "ebx", 25, 5, "digest", "ebx-slow");
    }

    @Test
    void escalationGoesToTheNextPersonWhenNobodyAcknowledges() {
        Escalator e = new Escalator();
        ObsConfig cfg = new ObsConfig();
        cfg.getNotify().setMode(ObsConfig.Notify.ADVANCED);
        NotifyOptions.Rota r = new NotifyOptions.Rota();
        r.setName("R");
        r.setPeople("A, B");
        cfg.getNotify().getRotas().add(r);
        for (String n : List.of("A", "B")) {
            NotifyOptions.Person p = new NotifyOptions.Person();
            p.setName(n);
            p.setEmail(n.toLowerCase() + "@x.co");
            cfg.getPeople().add(p);
        }
        People people = new People(null, null, null) {
            @Override
            public Prefs prefs(String login) {
                return Prefs.none();
            }
        };
        Alert a = alert("a1", "prod-a", "ebx-down", Alert.Severity.CRITICAL, "down");
        Instant t0 = Instant.now();
        e.track(a, env("prod-a", "prod"), "R", t0);
        assertThat(e.due(cfg, people, t0.plusSeconds(60))).isEmpty();
        List<Escalator.Call> calls = e.due(cfg, people, t0.plus(Duration.ofMinutes(16)));
        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).note().kind()).isEqualTo(AlertEngine.Kind.ESCALATION);
        a.setAckBy("A");
        assertThat(e.due(cfg, people, t0.plus(Duration.ofMinutes(40)))).isEmpty();
        assertThat(e.size()).isZero();
    }
}
