package com.on.ebx.observability.metrics;

import com.on.ebx.observability.store.ObsStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import org.springframework.stereotype.Component;

/**
 * Health of the monitor itself, for capacity planning under load:
 * rows waiting for the store writer and rows dropped because the buffer was full.
 */
@Component
public class SelfMetrics {

    public SelfMetrics(MeterRegistry registry, ObsStore store) {
        Gauge.builder("ebx.obs.self.store.buffered.rows", store, s -> s.buffered()).tags(Tags.empty()).register(registry);
        Gauge.builder("ebx.obs.self.store.dropped.rows", store, s -> s.droppedRows()).tags(Tags.empty()).register(registry);
    }
}
