package com.on.ebx.observability.api;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The Monitoring screen opens in the mode chosen, or, before one was chosen, in the one that hides nothing written. */
class MonitoringModeTest {

    @Test
    void theScreenOpensInTheModeThatShowsWhatIsWritten() {
        ObsConfig.Thresholds t = new ObsConfig.Thresholds();
        assertThat(ConfigView.thresholds(t).mode()).isEqualTo("standard");
        assertThat(ConfigView.thresholds(t).custom()).isFalse();
        t.setHeapWarningPercent(70);
        assertThat(ConfigView.thresholds(t).mode()).isEqualTo("advanced");
        assertThat(ConfigView.thresholds(t).custom()).isTrue();
        t.setMode("standard");
        assertThat(ConfigView.thresholds(t).mode()).isEqualTo("standard");
        assertThat(ConfigView.thresholds(t).heapWarningPercent()).isEqualTo(70);
    }
}
