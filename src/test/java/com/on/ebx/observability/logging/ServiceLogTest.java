package com.on.ebx.observability.logging;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** The service log: its levels, the environment tag on its lines, and how long the service ran. */
class ServiceLogTest {

    @Test
    void levels() {
        assertThat(ServiceLog.logbackLevel(null)).isEqualTo("ERROR");      // off by default
        assertThat(ServiceLog.logbackLevel("off")).isEqualTo("ERROR");
        assertThat(ServiceLog.logbackLevel(" Info ")).isEqualTo("INFO");
        assertThat(ServiceLog.logbackLevel("DEBUG")).isEqualTo("DEBUG");
        assertThat(ServiceLog.logbackLevel("WARN")).isEqualTo("WARN");    // older settings
        assertThat(ServiceLog.logbackLevel("loud")).isEqualTo("ERROR");
        assertThat(ServiceLog.known("loud")).isFalse();
        assertThat(ServiceLog.known("debug")).isTrue();
        assertThat(new ObsConfig().getLogging().getLevel()).isEqualTo("off");
        assertThat(new ObsConfig().getLogging().getMaxFileSize()).isEqualTo("100MB");
    }

    @Test
    void everyLineAboutAnEnvironmentCanBeFoundByItsIdOrName() {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("sales-eu-6-3");
        in.setLabel("Sales EU 6.3");
        assertThat(in.logTag()).isEqualTo("[env=sales-eu-6-3 \"Sales EU 6.3\"]");
        in.setLabel(null);
        assertThat(in.logTag()).isEqualTo("[env=sales-eu-6-3]");
    }

    @Test
    void uptime() {
        assertThat(Lifecycle.human(Duration.ofSeconds(42))).isEqualTo("42 s");
        assertThat(Lifecycle.human(Duration.ofMinutes(75))).isEqualTo("75 min");
        assertThat(Lifecycle.human(Duration.ofMinutes(3 * 60 + 5))).isEqualTo("3 h 5 min");
        assertThat(Lifecycle.human(Duration.ofHours(50))).isEqualTo("2 days 2 h");
    }
}
