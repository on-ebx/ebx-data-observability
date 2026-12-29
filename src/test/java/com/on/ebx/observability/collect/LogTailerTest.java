package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LogTailerTest {

    @TempDir
    Path dir;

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

    @Test
    void parsesJbossServerLog() {
        String text = String.join("\n",
                "2026-11-12 09:38:38,710 WARN  [org.jboss.as.txn] (ServerService Thread Pool -- 74) WFLYTX0013: The node-identifier attribute is set to the default value.",
                "2026-11-12 09:38:39,570 INFO  [org.jboss.as] (Controller Boot Thread) WFLYSRV0051: Admin console listening on http://127.0.0.1:9990",
                "2026-11-12 09:49:16,112 ERROR [io.undertow.request] (default task-2) UT005023: Exception handling request to /ebx/boom.jsp: java.lang.RuntimeException: boom",
                "\tat org.apache.jsp.boom_jsp._jspService(boom_jsp.java:12)",
                "");
        List<LogTailer.Entry> out = new ArrayList<>();
        LogTailer.parse(text, "jboss:server.log", ZoneId.of("UTC"), out, new Long[1]);
        assertThat(out).extracting(LogTailer.Entry::level).containsExactly("WARN", "ERROR");
        assertThat(out.get(1).category()).isEqualTo("io.undertow.request");
        assertThat(out.get(1).thread()).isEqualTo("default task-2");
        assertThat(out.get(1).message()).contains("boom").contains("boom_jsp.java");
        assertThat(out.get(1).ts()).isEqualTo(java.time.Instant.parse("2026-11-12T09:49:16.112Z"));
    }

    @Test
    void parsesLibertyMessagesLogInTextAndJson() {
        String text = String.join("\n",
                "[11/12/26, 9:38:38:710 EST] 00000025 com.ibm.ws.kernel.feature.internal.FeatureManager            A CWWKF0012I: The server installed the following features.",
                "[11/12/26, 9:40:01:002 EST] 0000003a com.ibm.ws.webcontainer.osgi.webapp.WebGroup                 E SRVE0777E: Exception thrown by application class 'x.y:12'",
                "java.lang.RuntimeException: boom",
                "\tat x.y(Y.java:12)",
                "[11/12/26, 9:40:02:000 EST] 0000003a com.ibm.ws.jdbc                                              W DSRA0174W: Warning: GSSCredential not supported",
                "[2026-11-12T09:41:00.500-0500] 0000003b com.ibm.ws.logging.internal.impl.IncidentImpl              I FFDC1015I: An FFDC Incident has been created",
                "{\"type\":\"liberty_message\",\"host\":\"h\",\"ibm_datetime\":\"2026-11-12T09:42:00.000-0500\",\"ibm_threadId\":\"0000003c\",\"module\":\"com.ibm.ws.app.manager\",\"loglevel\":\"ERROR\",\"message\":\"CWWKZ0002E: An exception occurred while starting \\\"ebx\\\".\"}",
                "{\"type\":\"liberty_message\",\"loglevel\":\"AUDIT\",\"message\":\"CWWKF0011I: ready\"}",
                "");
        List<LogTailer.Entry> out = new ArrayList<>();
        LogTailer.parse(text, "liberty:messages.log", ZoneId.of("America/New_York"), out, new Long[1]);
        assertThat(out).extracting(LogTailer.Entry::level).containsExactly("ERROR", "WARN", "ERROR");
        assertThat(out.get(0).category()).isEqualTo("com.ibm.ws.webcontainer.osgi.webapp.WebGroup");
        assertThat(out.get(0).thread()).isEqualTo("0000003a");
        assertThat(out.get(0).message()).contains("SRVE0777E").contains("Y.java");
        assertThat(out.get(0).ts()).isEqualTo(java.time.Instant.parse("2026-11-12T14:40:01.002Z"));
        assertThat(out.get(2).category()).isEqualTo("com.ibm.ws.app.manager");
        assertThat(out.get(2).message()).isEqualTo("CWWKZ0002E: An exception occurred while starting \"ebx\".");
        assertThat(out.get(2).ts()).isEqualTo(java.time.Instant.parse("2026-11-12T14:42:00Z"));
        assertThat(LogTailer.libertyTime("2026-11-12T09:41:00.500-0500", ZoneId.of("UTC"))).isEqualTo(java.time.Instant.parse("2026-11-12T14:41:00.500Z"));
    }

    @Test
    void libertyAccessTimesAreMicroseconds() {
        long[] acc = new long[4];
        double[] sum = new double[1];
        LogTailer.parseAccess("127.0.0.1 - [12/Nov/2026:09:40:01 -0500] \"GET /ebx/ HTTP/1.1\" 200 512 250000", acc, sum,
                AppServer.LIBERTY.accessTimeToMs(1));
        assertThat(sum[0]).isEqualTo(250.0);
    }

    @Test
    void rotatedFilesGoneFromTheFolderAreNotRememberedAndARemovedEnvironmentIsForgotten() throws Exception {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("prod");
        in.setLogs("shared-folder");
        in.setLogDir(dir.toString());
        LogTailer tailer = new LogTailer();
        for (int day = 1; day <= 5; day++) {
            // each day a new dated file, the one of the day before removed by the rotation
            Files.deleteIfExists(dir.resolve("kernel-2026-12-0" + (day - 1) + ".log"));
            Files.writeString(dir.resolve("kernel-2026-12-0" + day + ".log"), "2026-12-0" + day + " 10:00:00,000 UTC INFO   log.kernel 6.3.0 [main] x\n");
            tailer.tail(in);
        }
        assertThat(tailer.followed()).isEqualTo(1);

        tailer.forget("prod");
        assertThat(tailer.followed()).isZero();
    }

    @Test
    void followsTheRightFilesForEachServer() {
        assertThat(AppServer.TOMCAT.follows("catalina.2026-11-12.log", true)).isTrue();
        assertThat(AppServer.TOMCAT.follows("localhost_access_log.2026-11-12.txt", true)).isTrue();
        assertThat(AppServer.TOMCAT.follows("localhost_access_log.2026-11-12.txt", false)).isFalse();
        assertThat(AppServer.JBOSS.follows("server.log", true)).isTrue();
        assertThat(AppServer.JBOSS.follows("access_log.log", true)).isTrue();
        assertThat(AppServer.JBOSS.follows("access_log.2026-11-11.log", true)).isFalse();   // rotated copy: already read
        assertThat(AppServer.JBOSS.follows("audit.log", true)).isFalse();
        assertThat(AppServer.JBOSS.follows("gc.log", true)).isFalse();
        assertThat(AppServer.LIBERTY.follows("messages.log", true)).isTrue();
        assertThat(AppServer.LIBERTY.follows("http_access.log", true)).isTrue();
        assertThat(AppServer.LIBERTY.follows("messages_26.11.12_09.41.22.0.log", true)).isFalse();
        assertThat(AppServer.LIBERTY.follows("console.log", true)).isFalse();
        assertThat(AppServer.LIBERTY.follows("trace.log", true)).isFalse();
        assertThat(AppServer.TOMCAT.source("catalina.2026-11-12.log")).isEqualTo("tomcat:catalina.log");
        assertThat(AppServer.JBOSS.source("server.log")).isEqualTo("jboss:server.log");
    }
}
