package com.onebx.observability.config;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigBindTest {

    static final String SAMPLE = String.join("\n",
            "obs.edition=lite",
            "obs.home=./target/obs-test",
            "obs.instances[0].id=dev",
            "obs.instances[0].environment=dev",
            "obs.instances[0].base-url=http://localhost:8080",
            "obs.instances[0].password=env:EBX_DEV_OBS_PASSWORD",
            "obs.instances[0].database.source=auto",
            "obs.instances[1].id=prod",
            "obs.instances[1].environment=prod",
            "obs.instances[1].base-url=https://ebx-prod:8443",
            "obs.checks[0].dataspace=CustomerMaster",
            "obs.checks[0].dataset=Customer",
            "obs.checks[0].table=/root/Customer",
            "obs.checks[0].freshness=24h",
            "obs.checks[0].volume-deviation=0.20",
            "obs.environments.prod.alerts.critical=email,webhook",
            "obs.alerts.warning.digest=15m",
            "obs.ignore[0].match.text=Perspective action is badly configured",
            "obs.ignore[0].expires=2099-01-01",
            "obs.ai.mcp.tokens[0].client=claude-desktop",
            "obs.ai.mcp.tokens[0].token=env:OBS_MCP_TOKEN",
            "");

    @Test
    void bindsTheLitePropertiesFormat() throws Exception {
        ObsConfig c = ConfigService.bind(SAMPLE);
        assertThat(c.getInstances()).hasSize(2);
        assertThat(c.getInstances().get(0).getBaseUrl()).isEqualTo("http://localhost:8080");
        assertThat(c.getInstances().get(0).getDatabase().getSource()).isEqualTo("auto");
        assertThat(c.getChecks().get(0).getFreshness()).isEqualTo(Duration.ofHours(24));
        assertThat(c.getChecks().get(0).getVolumeDeviation()).isEqualTo(0.20);
        assertThat(c.policyFor("prod").getAlerts().getCritical()).isEqualTo("email,webhook");
        assertThat(c.policyFor("dev").getAlerts().getCritical()).isEqualTo("email");
        assertThat(c.getAlerts().getWarning().getDigest()).isEqualTo(Duration.ofMinutes(15));
        assertThat(c.getIgnore().get(0).getMatch().getType()).isEqualTo("contains");
        assertThat(c.getAi().getMcp().getTokens().get(0).getClient()).isEqualTo("claude-desktop");
        assertThat(c.getMetrics().getPrometheus().isEnabled()).isTrue();
    }

    @Test
    void serializedInstancesBindBack() throws Exception {
        ObsConfig c = ConfigService.bind(SAMPLE);
        String text = String.join("\n", ConfigService.instanceLines(0, c.getInstances().get(1)));
        ObsConfig again = ConfigService.bind(text);
        assertThat(again.getInstances().get(0).getId()).isEqualTo("prod");
        assertThat(again.getInstances().get(0).getBaseUrl()).isEqualTo("https://ebx-prod:8443");
    }
}
