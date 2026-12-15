package com.on.ebx.observability.it;

import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.collect.JmxProbe;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import javax.management.remote.JMXConnectorServer;
import javax.management.remote.JMXConnectorServerFactory;
import javax.management.remote.JMXServiceURL;
import java.lang.management.ManagementFactory;
import javax.management.remote.rmi.RMIConnectorServer;
import java.io.IOException;
import java.io.Serializable;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.rmi.server.RMIClientSocketFactory;
import java.rmi.server.RMIServerSocketFactory;
import java.util.Map;
import java.rmi.registry.LocateRegistry;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Remote JMX against a connector opened in this test JVM; local attach discovery runs without errors. */
class JmxIT {

    static JMXConnectorServer server;
    static int port;

    @BeforeAll
    static void openJmxPort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            port = s.getLocalPort();
        }
        // everything on 127.0.0.1: by default RMI puts the machine's network address (for example 192.168.1.5) in
        // the connector it hands out, and a firewall or endpoint security product may refuse a connection to it
        LoopbackSockets sockets = new LoopbackSockets();
        LocateRegistry.createRegistry(port, sockets, sockets);
        server = JMXConnectorServerFactory.newJMXConnectorServer(
                new JMXServiceURL("service:jmx:rmi:///jndi/rmi://127.0.0.1:" + port + "/jmxrmi"),
                Map.of(RMIConnectorServer.RMI_CLIENT_SOCKET_FACTORY_ATTRIBUTE, sockets,
                        RMIConnectorServer.RMI_SERVER_SOCKET_FACTORY_ATTRIBUTE, sockets),
                ManagementFactory.getPlatformMBeanServer());
        server.start();
    }

    /** Listens on 127.0.0.1 only, and connects to 127.0.0.1 whatever address the connector names. */
    static final class LoopbackSockets implements RMIClientSocketFactory, RMIServerSocketFactory, Serializable {
        private static final long serialVersionUID = 1L;

        @Override
        public Socket createSocket(String host, int p) throws IOException {
            return new Socket(InetAddress.getLoopbackAddress(), p);
        }

        @Override
        public ServerSocket createServerSocket(int p) throws IOException {
            return new ServerSocket(p, 50, InetAddress.getLoopbackAddress());
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof LoopbackSockets;
        }

        @Override
        public int hashCode() {
            return LoopbackSockets.class.hashCode();
        }
    }

    @AfterAll
    static void close() throws Exception {
        server.stop();
    }

    @Test
    void remotePortReadsHeapGcAndThreads() {
        JmxProbe probe = new JmxProbe(new SecretResolver(new ObjectMapper()), new LocalJvmLocator());
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("jmx-test");
        in.setTimeout(Duration.ofSeconds(10));
        in.getJmx().setEnabled(true);
        in.getJmx().setHost("127.0.0.1");
        in.getJmx().setPort(port);
        Snapshot.Jvm first = probe.read(in);
        assertThat(first.status()).as("JMX error: %s", first.error()).isEqualTo("OK");
        assertThat(first.heapUsedMb()).isPositive();
        assertThat(first.heapPercent()).isBetween(0d, 100d);
        assertThat(first.threads()).isPositive();
        Snapshot.Jvm second = probe.read(in);
        assertThat(second.gcTimePercent()).isNotNull();
        assertThat(second.restarted()).isFalse();
    }

    /** Sleeps in project code, as an EBX task would work: its outermost frame is not the JDK's. */
    static void longTask() {
        try {
            Thread.sleep(60_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void threadsBlockedOnALockAreStuckAndTheOwnerIsNamed() throws Exception {
        Object lock = new Object();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread owner = new Thread(() -> {
            synchronized (lock) {
                held.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "ebx-holder-1");
        // a web request (through the servlet API, as in Tomcat) that waits for the lock
        HttpServlet servlet = new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) {
                synchronized (lock) {
                    lock.hashCode();
                }
            }
        };
        HttpServletRequest get = mock(HttpServletRequest.class);
        when(get.getMethod()).thenReturn("GET");
        HttpServletResponse response = mock(HttpServletResponse.class);
        Thread waiter = new Thread(() -> {
            try {
                servlet.service(get, response);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }, "http-nio-8080-exec-77");
        ExecutorService pool = Executors.newSingleThreadExecutor(r -> new Thread(r, "http-nio-8080-exec-78"));
        // an EBX thread resting between rounds, and one working (using the processor)
        Thread task = new Thread(JmxIT::longTask, "ebx-watchdog-1");
        AtomicBoolean spin = new AtomicBoolean(true);
        Thread busy = new Thread(() -> {
            long x = 0;
            while (spin.get()) {
                x += System.nanoTime() % 7;
            }
            if (x == 42) {
                lock.hashCode();
            }
        }, "ebx-import-1");
        busy.setDaemon(true);
        owner.setDaemon(true);
        waiter.setDaemon(true);
        task.setDaemon(true);
        owner.start();
        held.await();
        waiter.start();
        pool.submit(() -> { }).get();
        task.start();
        busy.start();
        try {
            for (int i = 0; i < 50 && waiter.getState() != Thread.State.BLOCKED; i++) {
                Thread.sleep(20);
            }
            JmxProbe probe = new JmxProbe(new SecretResolver(new ObjectMapper()), new LocalJvmLocator());
            probe.threadScanEvery(Duration.ZERO);
            ObsConfig.Instance in = new ObsConfig.Instance();
            in.setId("jmx-threads");
            in.setTimeout(Duration.ofSeconds(10));
            in.getJmx().setEnabled(true);
            in.getJmx().setHost("127.0.0.1");
            in.getJmx().setPort(port);
            assertThat(probe.read(in).deadlocked()).isZero();
            probe.threads(in, Duration.ZERO, "", false);
            Thread.sleep(300);
            Snapshot.Threads t = probe.threads(in, Duration.ZERO, "", false);
            assertThat(t.checked()).isTrue();
            assertThat(t.blocked()).isPositive();
            // the same lock and holder in both looks: named
            assertThat(t.busiestLockOwner()).isEqualTo("ebx-holder-1");
            assertThat(t.stuck()).extracting(Snapshot.Stuck::thread).contains("http-nio-8080-exec-77").doesNotContain("http-nio-8080-exec-78");
            assertThat(t.stuck()).filteredOn(s -> s.thread().equals("http-nio-8080-exec-77")).singleElement().satisfies(s -> {
                assertThat(s.cause()).isEqualTo("lock");
                assertThat(s.detail()).isEqualTo("ebx-holder-1");
                assertThat(s.where()).contains("JmxIT");
            });
            assertThat(t.longTasks()).extracting(Snapshot.Stuck::thread).contains("ebx-import-1").doesNotContain("ebx-watchdog-1", "ebx-holder-1");
        } finally {
            release.countDown();
            spin.set(false);
            task.interrupt();
            pool.shutdownNow();
        }
    }

    @Test
    void unreachablePortIsAnError() {
        JmxProbe probe = new JmxProbe(new SecretResolver(new ObjectMapper()), new LocalJvmLocator());
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("nowhere");
        in.setTimeout(Duration.ofSeconds(3));
        in.getJmx().setEnabled(true);
        in.getJmx().setHost("127.0.0.1");
        in.getJmx().setPort(1);
        assertThat(probe.read(in).status()).isEqualTo("ERROR");
    }

    @Test
    void localDiscoveryNeverThrows() {
        LocalJvmLocator locator = new LocalJvmLocator();
        assertThat(locator.list()).allSatisfy(j -> assertThat(j.pid() == null ? j.error() : j.pid()).isNotNull());
    }
}
