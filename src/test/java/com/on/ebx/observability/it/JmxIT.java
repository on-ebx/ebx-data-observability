package com.on.ebx.observability.it;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.observability.collect.JmxProbe;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.management.remote.JMXConnectorServer;
import javax.management.remote.JMXConnectorServerFactory;
import javax.management.remote.JMXServiceURL;
import java.lang.management.ManagementFactory;
import java.net.ServerSocket;
import java.rmi.registry.LocateRegistry;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Remote JMX against a connector opened in this test JVM; local attach discovery runs without errors. */
class JmxIT {

    static JMXConnectorServer server;
    static int port;

    @BeforeAll
    static void openJmxPort() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        LocateRegistry.createRegistry(port);
        server = JMXConnectorServerFactory.newJMXConnectorServer(
                new JMXServiceURL("service:jmx:rmi:///jndi/rmi://127.0.0.1:" + port + "/jmxrmi"), null,
                ManagementFactory.getPlatformMBeanServer());
        server.start();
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
