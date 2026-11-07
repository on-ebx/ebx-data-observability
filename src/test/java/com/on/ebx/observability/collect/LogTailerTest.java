package com.on.ebx.observability.collect;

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

    @Test
    void parsesTomcatJuliLinesAndAccessLog() {
        String text = String.join("\n",
                "07-Nov-2026 10:51:25.435 INFO [main] org.apache.catalina.startup.Catalina.start Server startup",
                "07-Nov-2026 10:51:26.000 SEVERE [main] org.apache.catalina.core.StandardContext.startInternal One or more listeners failed",
                "\tat x.y(Z.java:1)",
                "07-Nov-2026 10:51:27.000 WARNING [main] org.apache.tomcat.util.scan.StandardJarScanner.processURLs Failed to scan",
                "");
        List<LogTailer.Entry> out = new ArrayList<>();
        LogTailer.parse(text, "tomcat:catalina.log", ZoneId.of("UTC"), out, new Long[1]);
        assertThat(out).extracting(LogTailer.Entry::level).containsExactly("ERROR", "WARN");
        assertThat(out.get(0).message()).contains("listeners failed").contains("Z.java");

        long[] acc = new long[4];
        double[] sum = new double[1];
        LogTailer.parseAccess(String.join("\n",
                "127.0.0.1 - - [06/Nov/2026:20:43:44 -0500] \"GET /a HTTP/1.1\" 401 64",
                "127.0.0.1 - - [06/Nov/2026:20:43:44 -0500] \"GET /b HTTP/1.1\" 500 64 120",
                "127.0.0.1 - - [06/Nov/2026:20:43:44 -0500] \"GET /c HTTP/1.1\" 200 - 80"), acc, sum);
        assertThat(acc).containsExactly(3, 1, 1, 2);
        assertThat(sum[0] / acc[3]).isEqualTo(100.0);
    }
}
