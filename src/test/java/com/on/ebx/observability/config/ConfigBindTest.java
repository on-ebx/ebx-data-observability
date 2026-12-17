package com.on.ebx.observability.config;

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
            "obs.instances[0].server.log-dir=C:/tomcat/logs",
            "obs.instances[0].jmx.enabled=true",
            "obs.instances[0].jmx.local=true",
            "obs.instances[0].jmx.local-match=C:/on/ebx/FT",
            "obs.instances[0].jmx.local-http-port=8080",
            "obs.instances[1].jmx.enabled=true",
            "obs.instances[1].jmx.host=ebx-prod-01",
            "obs.instances[1].jmx.port=9010",
            "obs.instances[1].database.enabled=false",
            "obs.full.oncall.provider=pagerduty",
            "obs.full.oncall.pagerduty-routing-key=env:PD",
            "obs.failover.after-failures=4",
            "obs.full.archive.interval=10m",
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
    void bindsTomcatJmxDatabaseToggleAndFullSection() throws Exception {
        ObsConfig c = ConfigService.bind(SAMPLE);
        assertThat(c.isFullEdition()).isFalse();
        assertThat(c.getInstances().get(0).getServer().getLogDir()).isEqualTo("C:/tomcat/logs");
        assertThat(c.getInstances().get(0).getServer().effectiveType()).isEqualTo("auto");
        assertThat(c.getInstances().get(0).getJmx().isLocal()).isTrue();
        assertThat(c.getInstances().get(0).getJmx().getLocalMatch()).isEqualTo("C:/on/ebx/FT");
        assertThat(c.getInstances().get(0).getJmx().getLocalHttpPort()).isEqualTo(8080);
        assertThat(c.getInstances().get(1).getJmx().serviceUrl()).isEqualTo("service:jmx:rmi:///jndi/rmi://ebx-prod-01:9010/jmxrmi");
        assertThat(ObsConfig.databaseMonitored(c.getInstances().get(0))).isTrue();
        assertThat(ObsConfig.databaseMonitored(c.getInstances().get(1))).isFalse();
        assertThat(c.getFull().getOncall().getProvider()).isEqualTo("pagerduty");
        assertThat(c.getFull().getOncall().getPagerdutyRoutingKey()).isEqualTo("env:PD");
        assertThat(c.getFailover().getAfterFailures()).isEqualTo(4);
        assertThat(c.getFull().getArchive().getInterval()).isEqualTo(Duration.ofMinutes(10));
        assertThat(ConfigService.bind(SAMPLE.replace("obs.edition=lite", "obs.edition=full")).isFullEdition()).isTrue();

        String lines = String.join("\n", ConfigService.instanceLines(0, c.getInstances().get(1)));
        assertThat(lines).contains("database.enabled=false").contains("jmx.port=9010");
        String local = String.join("\n", ConfigService.instanceLines(0, c.getInstances().get(0)));
        // written back with the new name
        assertThat(local).contains("jmx.local=true").contains("server.log-dir=C:/tomcat/logs").contains("jmx.local-http-port=8080")
                .doesNotContain("tomcat.").doesNotContain("server.type");
    }

    @Test
    void bindsTheApplicationServerTypeAndJbossClientJar() throws Exception {
        ObsConfig c = ConfigService.bind(String.join("\n",
                "obs.instances[0].id=eap",
                "obs.instances[0].base-url=http://eap:8080",
                "obs.instances[0].server.type=JBoss",
                "obs.instances[0].server.log-dir=/opt/eap/standalone/log",
                "obs.instances[0].server.access-log=false",
                "obs.instances[0].jmx.enabled=true",
                "obs.instances[0].jmx.url=service:jmx:remote+http://eap:9990",
                "obs.instances[0].jmx.client-jar=/opt/eap/bin/client/jboss-client.jar",
                "obs.instances[1].id=wlp",
                "obs.instances[1].base-url=http://wlp:9080",
                "obs.instances[1].server.type=liberty",
                ""));
        ObsConfig.Instance eap = c.getInstances().get(0);
        assertThat(eap.getServer().effectiveType()).isEqualTo("jboss");
        assertThat(eap.getServer().isAccessLog()).isFalse();
        assertThat(eap.getJmx().getClientJar()).isEqualTo("/opt/eap/bin/client/jboss-client.jar");
        assertThat(c.getInstances().get(1).getServer().effectiveType()).isEqualTo("liberty");
        String lines = String.join("\n", ConfigService.instanceLines(0, eap));
        assertThat(lines).contains("server.type=jboss").contains("server.log-dir=/opt/eap/standalone/log").contains("server.access-log=false")
                .contains("jmx.client-jar=/opt/eap/bin/client/jboss-client.jar");
        ObsConfig again = ConfigService.bind(lines);
        assertThat(again.getInstances().get(0).getServer().effectiveType()).isEqualTo("jboss");
    }

    @Test
    void serializedInstancesBindBack() throws Exception {
        ObsConfig c = ConfigService.bind(SAMPLE);
        String text = String.join("\n", ConfigService.instanceLines(0, c.getInstances().get(1)));
        ObsConfig again = ConfigService.bind(text);
        assertThat(again.getInstances().get(0).getId()).isEqualTo("prod");
        assertThat(again.getInstances().get(0).getBaseUrl()).isEqualTo("https://ebx-prod:8443");
    }

    @Test
    void licenseLimitsPerEnvironmentAreReadAndWrittenBack() throws Exception {
        ObsConfig c = ConfigService.bind(SAMPLE + "\nobs.instances[1].license.warning-days=120\nobs.instances[1].license.trial-critical-days=3\n");
        ObsConfig.Instance prod = c.getInstances().get(1);
        assertThat(prod.getLicense().effective(c.getThresholds(), false)).containsExactly(120, 60);
        assertThat(prod.getLicense().effective(c.getThresholds(), true)).containsExactly(15, 3);
        assertThat(c.getInstances().get(0).getLicense().effective(c.getThresholds(), false)).containsExactly(180, 60);
        assertThat(String.join("\n", ConfigService.instanceLines(1, prod)))
                .contains("obs.instances[1].license.warning-days=120", "obs.instances[1].license.trial-critical-days=3")
                .doesNotContain("license.critical-days");
        assertThat(String.join("\n", ConfigService.instanceLines(0, c.getInstances().get(0)))).doesNotContain("license.");
    }

    @Test
    void standardMonitoringUsesTheDefaultLimitsAndKeepsTheWrittenOnes() throws Exception {
        String custom = SAMPLE + "\nobs.thresholds.heap-warning-percent=70\nobs.thresholds.expected-long-work=com.acme.batch\n";
        ObsConfig written = ConfigService.bind(custom);
        assertThat(written.thresholdsInUse().getHeapWarningPercent()).isEqualTo(70);
        ObsConfig standard = ConfigService.bind(custom + "obs.thresholds.mode=standard\n");
        assertThat(standard.thresholdsInUse().getHeapWarningPercent()).isEqualTo(85);
        // not on the Monitoring screen: kept as written
        assertThat(standard.thresholdsInUse().getExpectedLongWork()).isEqualTo("com.acme.batch");
        // what the screen shows and saves stays as written
        assertThat(standard.getThresholds().getHeapWarningPercent()).isEqualTo(70);
        assertThat(ConfigService.bind(custom + "obs.thresholds.mode=advanced\n").thresholdsInUse().getHeapWarningPercent()).isEqualTo(70);
    }
}
