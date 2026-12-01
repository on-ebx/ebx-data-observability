package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RecipientRoutingTest {

    private static final String CFG = String.join("\n",
            "obs.instances[0].id=sales",
            "obs.instances[0].environment=Sales",
            "obs.instances[0].base-url=http://localhost:9988",
            "obs.instances[1].id=fasttrack",
            "obs.instances[1].environment=FT",
            "obs.instances[1].base-url=http://localhost:8080",
            "obs.instances[2].id=other",
            "obs.instances[2].environment=dev",
            "obs.instances[2].base-url=http://localhost:7000",
            "obs.alerts.critical.email=ops@example.com",
            "obs.environments.sales.alerts.critical=email",
            "obs.environments.sales.alerts.warning=email",
            "obs.environments.sales.alerts.critical-email=platform-admin@company.com",
            "obs.environments.sales.alerts.warning-email=platform-ops@company.com",
            "obs.environments.ft.alerts.critical=email",
            "obs.environments.ft.alerts.warning=email",
            "obs.environments.ft.alerts.critical-email=platform-admin@onebx.com",
            "obs.environments.ft.alerts.warning-email=platform-ops@onebx.com",
            "");

    @Test
    void eachEnvironmentHasItsOwnRecipients() throws Exception {
        ObsConfig c = ConfigService.bind(CFG);
        assertThat(NotificationService.recipients(c, c.getInstances().get(0), Alert.Severity.CRITICAL)).isEqualTo("platform-admin@company.com");
        assertThat(NotificationService.recipients(c, c.getInstances().get(0), Alert.Severity.WARNING)).isEqualTo("platform-ops@company.com");
        assertThat(NotificationService.recipients(c, c.getInstances().get(1), Alert.Severity.CRITICAL)).isEqualTo("platform-admin@onebx.com");
        assertThat(NotificationService.recipients(c, c.getInstances().get(1), Alert.Severity.WARNING)).isEqualTo("platform-ops@onebx.com");
    }

    @Test
    void environmentsWithoutTheirOwnAddressesUseTheGlobalOnes() throws Exception {
        ObsConfig c = ConfigService.bind(CFG);
        assertThat(NotificationService.recipients(c, c.getInstances().get(2), Alert.Severity.CRITICAL)).isEqualTo("ops@example.com");
        assertThat(NotificationService.recipients(c, c.getInstances().get(2), Alert.Severity.WARNING)).isEqualTo("ops@example.com");
    }
}
