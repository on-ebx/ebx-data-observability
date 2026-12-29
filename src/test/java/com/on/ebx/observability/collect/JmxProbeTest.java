package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import javax.management.MBeanServerConnection;
import javax.management.NotificationFilter;
import javax.management.NotificationListener;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXServiceURL;
import javax.security.auth.Subject;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** JMX connections are never left open: a late connect, two callers at once, a changed address or JMX switched off. */
class JmxProbeTest {

    private static final String URL = "service:jmx:rmi:///jndi/rmi://127.0.0.1:1/jmxrmi";

    /** A connection that answers the platform MBeans and records its closing. */
    static final class FakeConnector implements JMXConnector {
        final AtomicBoolean closed = new AtomicBoolean();

        @Override
        public void connect() { }

        @Override
        public void connect(Map<String, ?> env) { }

        @Override
        public MBeanServerConnection getMBeanServerConnection() { return ManagementFactory.getPlatformMBeanServer(); }

        @Override
        public MBeanServerConnection getMBeanServerConnection(Subject delegationSubject) { return ManagementFactory.getPlatformMBeanServer(); }

        @Override
        public void close() { closed.set(true); }

        @Override
        public void addConnectionNotificationListener(NotificationListener listener, NotificationFilter filter, Object handback) { }

        @Override
        public void removeConnectionNotificationListener(NotificationListener listener) { }

        @Override
        public void removeConnectionNotificationListener(NotificationListener l, NotificationFilter f, Object handback) { }

        @Override
        public String getConnectionId() { return "fake"; }
    }

    /** A probe whose connects take the given time (ignoring interrupts, like JMXConnectorFactory) and are recorded. */
    private static JmxProbe probe(long connectMs, List<FakeConnector> opened) {
        return new JmxProbe(new SecretResolver(new ObjectMapper()), new LocalJvmLocator()) {
            @Override
            JMXConnector open(JMXServiceURL url, Map<String, ?> env) {
                long end = System.nanoTime() + connectMs * 1_000_000L;
                while (System.nanoTime() < end) {
                    try {
                        Thread.sleep(10);
                    } catch (InterruptedException ignored) {
                        // a real connect does not stop either
                    }
                }
                FakeConnector c = new FakeConnector();
                opened.add(c);
                return c;
            }
        };
    }

    private static ObsConfig.Instance instance(int port) {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("prod");
        in.setTimeout(Duration.ofSeconds(5));
        ObsConfig.Jmx j = new ObsConfig.Jmx();
        j.setEnabled(true);
        j.setHost("127.0.0.1");
        j.setPort(port);
        in.setJmx(j);
        return in;
    }

    private static void awaitClosed(FakeConnector c) throws InterruptedException {
        for (int i = 0; i < 300 && !c.closed.get(); i++) {
            Thread.sleep(10);
        }
    }

    @Test
    void aConnectThatAnswersAfterTheTimeoutIsClosed() throws Exception {
        List<FakeConnector> opened = new CopyOnWriteArrayList<>();
        JmxProbe probe = probe(400, opened);

        assertThatThrownBy(() -> probe.connect(() -> URL, Map.of(), Duration.ofMillis(100)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("no answer");
        for (int i = 0; i < 300 && opened.isEmpty(); i++) {
            Thread.sleep(10);
        }
        assertThat(opened).hasSize(1);
        awaitClosed(opened.get(0));
        assertThat(opened.get(0).closed).as("nobody waits for it any more: closed").isTrue();
    }

    @Test
    void aConnectWithinTheTimeoutIsKeptOpen() throws Exception {
        List<FakeConnector> opened = new CopyOnWriteArrayList<>();
        JMXConnector c = probe(0, opened).connect(() -> URL, Map.of(), Duration.ofSeconds(5));
        assertThat(c).isSameAs(opened.get(0));
        assertThat(opened.get(0).closed).isFalse();
    }

    @Test
    void twoCallersAtOnceOpenOneConnection() throws Exception {
        List<FakeConnector> opened = new CopyOnWriteArrayList<>();
        JmxProbe probe = probe(200, opened);
        ObsConfig.Instance in = instance(9999);
        ExecutorService two = Executors.newFixedThreadPool(2);
        try {
            Future<MBeanServerConnection> a = two.submit(() -> probe.mbeanServer(in));
            Future<MBeanServerConnection> b = two.submit(() -> probe.mbeanServer(in));
            assertThat(a.get()).isNotNull();
            assertThat(b.get()).isNotNull();
        } finally {
            two.shutdownNow();
        }
        assertThat(opened).hasSize(1);
        assertThat(opened.get(0).closed).isFalse();
    }

    @Test
    void aChangedAddressOrJmxSwitchedOffClosesTheConnection() throws Exception {
        List<FakeConnector> opened = new CopyOnWriteArrayList<>();
        JmxProbe probe = probe(0, opened);
        ObsConfig.Instance in = instance(9999);

        probe.mbeanServer(in);
        probe.mbeanServer(in);
        assertThat(opened).hasSize(1);

        in.getJmx().setPort(9998);
        probe.mbeanServer(in);
        assertThat(opened).hasSize(2);
        assertThat(opened.get(0).closed).as("the connection to the old address").isTrue();
        assertThat(opened.get(1).closed).isFalse();

        in.getJmx().setEnabled(false);
        assertThat(probe.read(in).status()).isEqualTo("OFF");
        assertThat(opened.get(1).closed).as("JMX switched off").isTrue();
    }
}
