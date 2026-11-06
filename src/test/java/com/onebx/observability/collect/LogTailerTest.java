package com.onebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LogTailerTest {

    @Test
    void parsesEbxLinesStackTracesAndHeartbeats() {
        String text = String.join("\n",
                "2026-11-06 10:51:25,435 EST INFO   log.kernel 6.3.0-gp [main] **** Server Started (logVersion=1.4) ****",
                "2026-11-06 12:28:16,439 EST ERROR  log.assistant 6.3.0-gp [ebx-model-store-init] Background model re-ingestion failed: java.net.ConnectException",
                "\tat java.base/sun.nio.ch.Net.connect(Net.java:579)",
                "2026-11-06 10:54:05,448 EST WARN   log.persistence 6.3.0-gp [ebx-rro-303-unique] Long heartbeat update of 37 ms detected, period_statistics={count=59}",
                "");
        List<LogTailer.Entry> out = new ArrayList<>();
        Long[] hb = new Long[1];
        LogTailer.parse(text, "kernel.log", ZoneId.of("America/New_York"), out, hb);
        assertThat(out).hasSize(2);
        assertThat(out.get(0).level()).isEqualTo("ERROR");
        assertThat(out.get(0).category()).isEqualTo("log.assistant");
        assertThat(out.get(0).message()).contains("ConnectException").contains("Net.connect");
        assertThat(out.get(1).level()).isEqualTo("WARN");
        assertThat(hb[0]).isEqualTo(37L);
    }
}
