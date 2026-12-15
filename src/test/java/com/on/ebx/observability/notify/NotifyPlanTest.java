package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Destinations and routes: the new settings, the older ones read the same way, and the type told from the address. */
class NotifyPlanTest {

    private static ObsConfig cfg(String... lines) throws Exception {
        return ConfigService.bind(String.join("\n", lines) + "\n");
    }

    private static List<String> names(NotifyPlan p, String type, Alert.Severity s) {
        return p.targets(type, s).stream().map(NotifyPlan.Target::name).toList();
    }

    @Test
    void eachEnvironmentTypeGetsItsOwnDestinationsAndTheOthersTheRouteForAll() throws Exception {
        NotifyPlan p = NotifyPlan.of(cfg(
                "obs.notify.destinations[0].name=Ops email",
                "obs.notify.destinations[0].type=email",
                "obs.notify.destinations[0].to=ops@company.com",
                "obs.notify.destinations[1].name=Prod Slack",
                "obs.notify.destinations[1].type=slack",
                "obs.notify.destinations[1].webhook-url=https://hooks.slack.com/services/T/B/x",
                "obs.notify.routes[0].environment-type=prod",
                "obs.notify.routes[0].critical=Ops email, Prod Slack",
                "obs.notify.routes[0].warning=Prod Slack",
                "obs.notify.routes[1].environment-type=*",
                "obs.notify.routes[1].critical=ops email"));
        assertThat(p.legacy()).isFalse();
        assertThat(names(p, "PROD", Alert.Severity.CRITICAL)).containsExactly("Ops email", "Prod Slack");
        assertThat(names(p, "prod", Alert.Severity.WARNING)).containsExactly("Prod Slack");
        assertThat(names(p, "dev", Alert.Severity.CRITICAL)).containsExactly("Ops email");
        // nothing named for warnings of other types: the dashboard only
        assertThat(names(p, "dev", Alert.Severity.WARNING)).isEmpty();
    }

    @Test
    void withoutAnyRouteEveryDestinationGetsEverything() throws Exception {
        NotifyPlan p = NotifyPlan.of(cfg(
                "obs.notify.destinations[0].name=Team",
                "obs.notify.destinations[0].webhook-url=https://prod-01.westeurope.logic.azure.com/workflows/x"));
        assertThat(p.destinations().get(0).type()).isEqualTo(NotifyPlan.TEAMS);
        assertThat(names(p, "uat", Alert.Severity.WARNING)).containsExactly("Team");
    }

    @Test
    void theOlderSettingsSendExactlyAsBefore() throws Exception {
        NotifyPlan p = NotifyPlan.of(cfg(
                "obs.instances[0].id=ft",
                "obs.instances[0].environment=FT",
                "obs.instances[0].base-url=http://localhost:8080",
                "obs.alerts.critical.email=ops@example.com",
                "obs.alerts.webhook.url=https://company.webhook.office.com/x",
                "obs.alerts.webhook.format=teams",
                "obs.environments.ft.alerts.critical=email,webhook",
                "obs.environments.ft.alerts.warning=webhook",
                "obs.environments.ft.alerts.critical-email=platform@company.com"));
        assertThat(p.legacy()).isTrue();
        assertThat(p.find("Webhook").type()).isEqualTo(NotifyPlan.TEAMS_LEGACY);
        List<NotifyPlan.Target> critical = p.targets("FT", Alert.Severity.CRITICAL);
        assertThat(critical).extracting(NotifyPlan.Target::to).containsExactly("platform@company.com", null);
        assertThat(names(p, "ft", Alert.Severity.WARNING)).containsExactly("Webhook");
        // other types: email to the global address, as the defaults always did
        assertThat(p.targets("dev", Alert.Severity.CRITICAL)).extracting(NotifyPlan.Target::to).containsExactly("ops@example.com");
        // one row per type, whatever its case, and the row for all types
        assertThat(p.routes()).extracting(NotifyPlan.Rule::environmentType).containsExactly("ft", NotifyPlan.ALL);
    }

    @Test
    void nothingSetMeansTheDashboardOnly() throws Exception {
        NotifyPlan p = NotifyPlan.of(cfg("obs.interval=5m"));
        assertThat(p.destinations()).isEmpty();
        assertThat(p.targets("prod", Alert.Severity.CRITICAL)).isEmpty();
    }

    @Test
    void theTypeIsToldFromTheAddress() {
        assertThat(NotifyPlan.guessType("https://hooks.slack.com/services/T0/B0/abc")).isEqualTo(NotifyPlan.SLACK);
        assertThat(NotifyPlan.guessType("https://prod-12.westus.logic.azure.com:443/workflows/abc/triggers/manual")).isEqualTo(NotifyPlan.TEAMS);
        assertThat(NotifyPlan.guessType("https://default123.environment.api.powerplatform.com/powerautomate/x")).isEqualTo(NotifyPlan.TEAMS);
        assertThat(NotifyPlan.guessType("https://company.webhook.office.com/webhookb2/x")).isEqualTo(NotifyPlan.TEAMS_LEGACY);
        assertThat(NotifyPlan.guessType("https://chat.googleapis.com/v1/spaces/x")).isEqualTo(NotifyPlan.WEBHOOK);
        assertThat(NotifyPlan.guessType("env:SLACK_HOOK")).isEqualTo(NotifyPlan.WEBHOOK);
        assertThat(NotifyPlan.guessType("not a url")).isEqualTo(NotifyPlan.WEBHOOK);
    }
}
