package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.ebx.EbxClient;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An EBX that is starting accepts the connection (its server is up) but does not answer until deployed: the health
 * request then gives up after the short limit, not after the environment's (long) timeout, and its wait is not
 * reported as a slow check.
 */
class StartingHealthTest {

    @TempDir
    Path dir;

    @Test
    @Timeout(30)
    void aShortLimitIsUsedForAnEbxThatAcceptsButDoesNotAnswer() throws Exception {
        List<Socket> held = new ArrayList<>();
        try (ServerSocket silent = new ServerSocket(0)) {
            Thread accept = new Thread(() -> {
                try {
                    while (!silent.isClosed()) {
                        held.add(silent.accept());   // connection accepted, nothing ever written back
                    }
                } catch (Exception e) {
                    // closed at the end of the test
                }
            });
            accept.setDaemon(true);
            accept.start();
            String url = "http://127.0.0.1:" + silent.getLocalPort();
            // the environment allows two minutes: only the short limit can end this test within its 30 s
            try (TestEnv env = new TestEnv(dir, TestEnv.instance("starting", "dev", url, dir).replace("timeout=5s", "timeout=120s"))) {
                ObsConfig.Instance in = env.config.get().findInstance("starting");
                Probes probes = new Probes(new EbxClient(env.secrets), env.secrets, env.store);
                Snapshot.Health h = probes.health(in, Duration.ofSeconds(1));
                assertThat(h.status()).isEqualTo("UNREACHABLE");
            }
        } finally {
            for (Socket s : held) {
                s.close();
            }
        }
    }

    @Test
    void aStartingEbxIsNotASlowCheck() {
        Map<String, Long> timings = new LinkedHashMap<>();
        timings.put(CollectorService.HEALTH_CHECK, 10_367L);
        timings.put("JMX", 12_000L);
        timings.put("EBX logs", 40L);
        assertThat(CollectorService.slowChecks(timings, Duration.ofSeconds(10), true)).containsOnlyKeys("JMX");
        assertThat(CollectorService.slowChecks(timings, Duration.ofSeconds(10), false)).containsOnlyKeys(CollectorService.HEALTH_CHECK, "JMX");
    }
}
