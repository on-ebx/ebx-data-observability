package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static com.on.ebx.observability.notify.MessageTextTest.alert;
import static org.assertj.core.api.Assertions.assertThat;

class AudienceTest {

    @TempDir
    Path dir;

    private static final String BASE = String.join("\n",
            "obs.instances[0].id=prod-a", "obs.instances[0].environment=prod", "obs.instances[0].base-url=http://127.0.0.1:1",
            "obs.instances[1].id=dev-a", "obs.instances[1].environment=dev", "obs.instances[1].base-url=http://127.0.0.1:1",
            "obs.mail.host=127.0.0.1", "obs.alerts.warning.digest=15m", "obs.notify.mode=advanced",
            "obs.notify.destinations[0].name=Ops", "obs.notify.destinations[0].type=email", "obs.notify.destinations[0].to=ops@x.co, ann@x.co",
            "obs.notify.destinations[1].name=Leads", "obs.notify.destinations[1].type=email", "obs.notify.destinations[1].to=ann@x.co",
            "obs.notify.destinations[2].name=Chat", "obs.notify.destinations[2].type=slack", "obs.notify.destinations[2].webhook-url=https://hooks.slack.com/services/x",
            "obs.people[0].name=Ann", "obs.people[0].email=ann@x.co", "obs.people[0].login=ann", "obs.people[0].language=fr", "obs.people[0].quiet-hours=22:00-07:00",
            "obs.people[1].name=Bob", "obs.people[1].email=bob@x.co", "obs.people[1].manager=Cat",
            "obs.people[2].name=Cat", "obs.people[2].email=cat@x.co",
            "obs.notify.rotas[0].name=Prod rota", "obs.notify.rotas[0].people=Bob, Ann", "obs.notify.rotas[0].rotate=weekly", "obs.notify.rotas[0].start=2026-01-05T09:00",
            "obs.notify.routes[0].environment-type=*", "obs.notify.routes[0].critical=Ops, Leads, Chat, Prod rota", "obs.notify.routes[0].warning=Ops, Chat",
            "obs.notify.routes[0].delivery.logs=dashboard", "");

    private static ZonedDateTime at(String t) {
        return LocalDateTime.parse(t).atZone(ZoneId.systemDefault());
    }

    private static List<String> keys(List<Audience.Planned> ps, Audience.Mode m) {
        return ps.stream().filter(p -> p.mode() == m).map(p -> p.recipient().key()).toList();
    }

    @Test
    void anAddressInTwoDestinationsGetsOneMessageInItsPersonsLanguage() throws Exception {
        try (TestEnv env = new TestEnv(dir, BASE)) {
            ObsConfig cfg = env.config.get();
            People people = new People(env.config, env.store, env.mapper);
            // Monday 2026-12-21, 10:00: Bob's week in the rota (50 weeks since 2026-01-05: even, the first person)
            Audience a = new Audience(cfg, people, at("2026-12-21T10:00"));
            List<Audience.Planned> ps = a.of(cfg.findInstance("prod-a"), alert("a1", "prod-a", "ebx-down", Alert.Severity.CRITICAL, "down"), AlertEngine.Kind.OPENED);
            assertThat(keys(ps, Audience.Mode.NOW)).containsExactlyInAnyOrder("mail:ops@x.co", "mail:ann@x.co", "dest:chat", "mail:bob@x.co");
            Audience.Recipient ann = ps.stream().map(Audience.Planned::recipient).filter(r -> r.key().equals("mail:ann@x.co")).findFirst().orElseThrow();
            assertThat(ann.language()).isEqualTo("fr");
            assertThat(ann.person().name()).isEqualTo("Ann");
        }
    }

    @Test
    void warningsGoToTheDigestByEmailAndAtOnceToChat() throws Exception {
        try (TestEnv env = new TestEnv(dir, BASE)) {
            ObsConfig cfg = env.config.get();
            Audience a = new Audience(cfg, new People(env.config, env.store, env.mapper), at("2026-12-14T10:00"));
            List<Audience.Planned> ps = a.of(cfg.findInstance("dev-a"), alert("a1", "dev-a", "db-slow", Alert.Severity.WARNING, "slow"), AlertEngine.Kind.OPENED);
            assertThat(keys(ps, Audience.Mode.DIGEST)).containsExactlyInAnyOrder("mail:ops@x.co", "mail:ann@x.co");
            assertThat(keys(ps, Audience.Mode.NOW)).containsExactly("dest:chat");
            List<Audience.Planned> logs = a.of(cfg.findInstance("dev-a"), alert("a2", "dev-a", "log-errors:k", Alert.Severity.WARNING, "errors"), AlertEngine.Kind.OPENED);
            assertThat(logs).allMatch(p -> p.mode() == Audience.Mode.SKIP);
        }
    }

    @Test
    void quietHoursAndMutesFollowThePerson() throws Exception {
        try (TestEnv env = new TestEnv(dir, BASE)) {
            ObsConfig cfg = env.config.get();
            People people = new People(env.config, env.store, env.mapper);
            Alert crit = alert("a1", "prod-a", "ebx-down", Alert.Severity.CRITICAL, "down");
            // 23:00, Ann's quiet hours: critical alerts still reach her
            assertThat(keys(new Audience(cfg, people, at("2026-12-14T23:00")).of(cfg.findInstance("prod-a"), crit, AlertEngine.Kind.OPENED), Audience.Mode.NOW))
                    .contains("mail:ann@x.co");
            people.save("ann", new People.Prefs(null, null, true, null, List.of(new People.Mute("env", "prod-a", System.currentTimeMillis() + 3_600_000))));
            List<Audience.Planned> ps = new Audience(cfg, people, ZonedDateTime.now(ZoneId.systemDefault()))
                    .of(cfg.findInstance("prod-a"), crit, AlertEngine.Kind.OPENED);
            assertThat(ps.stream().filter(p -> p.recipient().key().equals("mail:ann@x.co")).findFirst().orElseThrow().reason()).isEqualTo("muted by Ann");
        }
    }

    @Test
    void standardModeUsesOnlyTheDestinations() throws Exception {
        try (TestEnv env = new TestEnv(dir, BASE.replace("obs.notify.mode=advanced", "obs.notify.mode=standard")
                + "obs.notify.maintenance[0].environments=prod\nobs.notify.maintenance[0].weekly=MON 09:00-11:00\n")) {
            ObsConfig cfg = env.config.get();
            Audience a = new Audience(cfg, new People(env.config, env.store, env.mapper), at("2026-12-21T10:00"));
            List<Audience.Planned> ps = a.of(cfg.findInstance("prod-a"), alert("a1", "prod-a", "ebx-down", Alert.Severity.CRITICAL, "down"), AlertEngine.Kind.OPENED);
            // no rota, no person's language, no maintenance window: the destinations, at once
            assertThat(keys(ps, Audience.Mode.NOW)).containsExactlyInAnyOrder("mail:ops@x.co", "mail:ann@x.co", "dest:chat");
            assertThat(ps.stream().allMatch(p -> p.recipient().person() == null && "en".equals(p.recipient().language()))).isTrue();
            List<Audience.Planned> logs = a.of(cfg.findInstance("dev-a"), alert("a2", "dev-a", "log-errors:k", Alert.Severity.WARNING, "errors"), AlertEngine.Kind.OPENED);
            assertThat(logs).noneMatch(p -> p.mode() == Audience.Mode.SKIP);
            assertThat(cfg.getNotify().inUse().getGroupWindow()).hasSeconds(30);
        }
    }

    @Test
    void maintenanceSendsNothing() throws Exception {
        try (TestEnv env = new TestEnv(dir, BASE + "obs.notify.maintenance[0].environments=prod\nobs.notify.maintenance[0].weekly=MON 09:00-11:00\n")) {
            ObsConfig cfg = env.config.get();
            Audience a = new Audience(cfg, new People(env.config, env.store, env.mapper), at("2026-12-14T10:00"));
            assertThat(a.of(cfg.findInstance("prod-a"), alert("a1", "prod-a", "ebx-down", Alert.Severity.CRITICAL, "down"), AlertEngine.Kind.OPENED))
                    .allMatch(p -> p.mode() == Audience.Mode.SKIP && p.reason().startsWith("maintenance"));
            assertThat(keys(a.of(cfg.findInstance("dev-a"), alert("a2", "dev-a", "ebx-down", Alert.Severity.CRITICAL, "down"), AlertEngine.Kind.OPENED),
                    Audience.Mode.NOW)).isNotEmpty();
        }
    }

    @Test
    void theRotaTurnsAndEscalatesToTheNextPersonThenTheManager() throws Exception {
        try (TestEnv env = new TestEnv(dir, BASE)) {
            ObsConfig cfg = env.config.get();
            People people = new People(env.config, env.store, env.mapper);
            var rota = Oncall.find(cfg, "prod rota");
            assertThat(Oncall.at(cfg, rota, people, 0, at("2026-12-21T10:00")).name()).isEqualTo("Bob");
            assertThat(Oncall.at(cfg, rota, people, 0, at("2026-12-14T10:00")).name()).isEqualTo("Ann");
            assertThat(Oncall.at(cfg, rota, people, 0, at("2026-12-21T08:00")).name()).isEqualTo("Ann");
            assertThat(Oncall.at(cfg, rota, people, 1, at("2026-12-21T10:00")).name()).isEqualTo("Ann");
            assertThat(Oncall.at(cfg, rota, people, 2, at("2026-12-21T10:00")).name()).isEqualTo("Cat");
        }
    }
}
