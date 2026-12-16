package com.on.ebx.observability.notify;

import com.on.ebx.observability.alert.Alert;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.harness.TestEnv;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static com.on.ebx.observability.notify.MessageTextTest.alert;
import static org.assertj.core.api.Assertions.assertThat;

/** From an alert to the webhook: the message, the acknowledgement, and the delivery log. */
class DeliveryFlowTest {

    @TempDir
    Path dir;

    @Test
    void anAlertReachesTheWebhookWithWhatToDoAndTheAcknowledgementFollows() throws Exception {
        List<String> got = new CopyOnWriteArrayList<>();
        HttpServer hook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        hook.createContext("/hook", ex -> {
            got.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        hook.start();
        String props = String.join("\n", "obs.instances[0].id=prod-a", "obs.instances[0].environment=prod", "obs.instances[0].base-url=http://127.0.0.1:1",
                "obs.notify.mode=advanced", "obs.notify.group-window=0", "obs.server.public-url=https://obs.example.com",
                "obs.notify.destinations[0].name=Hook", "obs.notify.destinations[0].type=webhook",
                "obs.notify.destinations[0].webhook-url=http://127.0.0.1:" + hook.getAddress().getPort() + "/hook", "");
        try (TestEnv env = new TestEnv(dir, props)) {
            ObsConfig cfg = env.config.get();
            ObsConfig.Instance in = cfg.findInstance("prod-a");
            Alert a = alert("abcd1234", "prod-a", "ebx-down", Alert.Severity.CRITICAL, "EBX prod-a is down");
            env.store.saveAlert(a);
            env.notifier.send(cfg, in, a, AlertEngine.Kind.OPENED);
            waitFor(() -> got.size() >= 1);
            assertThat(got.get(0)).contains("[CRITICAL] PROD prod-a: EBX prod-a is down", "What to do", "https://obs.example.com/?alert=abcd1234");
            a.setAckBy("ann");
            env.notifier.send(cfg, in, a, AlertEngine.Kind.ACKNOWLEDGED);
            waitFor(() -> got.size() >= 2);
            assertThat(got.get(1)).contains("[ACKNOWLEDGED]", "Acknowledged by ann");
            waitFor(() -> env.store.deliveries(1, 10).size() >= 2);
            assertThat(env.store.deliveries(1, 10)).allMatch(d -> d.ok() && "Hook".equals(d.recipient()));
            assertThat(env.notifier.failures("Hook")).isZero();
        } finally {
            hook.stop(0);
        }
    }

    private static void waitFor(BooleanSupplier ok) throws InterruptedException {
        for (int i = 0; i < 100 && !ok.getAsBoolean(); i++) {
            Thread.sleep(50);
        }
        assertThat(ok.getAsBoolean()).isTrue();
    }
}
