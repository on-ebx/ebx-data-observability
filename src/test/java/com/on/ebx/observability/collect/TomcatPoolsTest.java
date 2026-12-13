package com.on.ebx.observability.collect;

import com.on.ebx.observability.collect.fake.dbcp.DbcpSource;
import com.on.ebx.observability.collect.fake.jdbc.pool.RunningPool;
import com.on.ebx.observability.collect.fake.jdbc.pool.TomcatJdbcSource;
import org.junit.jupiter.api.Test;

import javax.management.MBeanServer;
import javax.management.MBeanServerFactory;
import javax.management.ObjectName;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** Tomcat's pools are read without ever starting one: a pool not yet in use must stay so. */
class TomcatPoolsTest {

    @Test
    void poolsAreReadWithoutStartingATomcatJdbcPool() throws Exception {
        MBeanServer m = MBeanServerFactory.newMBeanServer();
        m.registerMBean(new DbcpSource(), new ObjectName("Catalina:type=DataSource,host=localhost,context=/ebx,class=javax.sql.DataSource,name=\"jdbc/EBX_REPOSITORY\""));
        m.registerMBean(new TomcatJdbcSource(), new ObjectName("Catalina:type=DataSource,host=localhost,context=/ebx,class=javax.sql.DataSource,name=\"jdbc/STAGING\""));
        m.registerMBean(new TomcatJdbcSource(), new ObjectName("Catalina:type=DataSource,host=localhost,context=/ebx,class=javax.sql.DataSource,name=\"jdbc/RUN\""));
        m.registerMBean(new RunningPool(), new ObjectName("tomcat.jdbc:type=ConnectionPool,name=\"jdbc/RUN\",context=/ebx"));
        TomcatJdbcSource.STARTED.set(0);

        Map<String, JmxProbe.NamedPool> pools = JmxProbe.tomcatPools(m).stream().collect(Collectors.toMap(JmxProbe.NamedPool::name, Function.identity()));

        assertThat(TomcatJdbcSource.STARTED.get()).as("no Tomcat JDBC pool was started by reading it").isZero();
        assertThat(pools.get("jdbc/EBX_REPOSITORY").pool()).satisfies(p -> {
            assertThat(p.active()).isEqualTo(3);
            assertThat(p.idle()).isEqualTo(2);
            assertThat(p.max()).isEqualTo(20);
            assertThat(p.validates()).isFalse();
            assertThat(p.evictsIdle()).isFalse();
        });
        // not started yet: its settings, no counters
        assertThat(pools.get("jdbc/STAGING").pool()).satisfies(p -> {
            assertThat(p.active()).isNull();
            assertThat(p.max()).isEqualTo(50);
            assertThat(p.maxWaitMs()).isEqualTo(-1L);
        });
        assertThat(pools.get("jdbc/STAGING").user()).isEqualTo("stg");
        // running: its counters from its own tomcat.jdbc MBean
        assertThat(pools.get("jdbc/RUN").pool().active()).isEqualTo(4);
        assertThat(pools.get("jdbc/RUN").pool().idle()).isEqualTo(1);
        assertThat(JmxProbe.connectionPools(m, AppServer.TOMCAT)).extracting(Snapshot.ConnectionPool::name)
                .containsExactlyInAnyOrder("jdbc/EBX_REPOSITORY", "jdbc/STAGING", "jdbc/RUN");
        assertThat(TomcatJdbcSource.STARTED.get()).isZero();
        assertThat(List.of(JmxProbe.POOLS_TIMEOUT.toSeconds())).containsExactly(5L);
    }

    @Test
    void poolsThatDoNotAnswerNeverHoldTheCheckAndAreLeftAloneForAWhile() throws Exception {
        JmxProbe probe = new JmxProbe(new com.on.ebx.observability.config.SecretResolver(new tools.jackson.databind.ObjectMapper()), new LocalJvmLocator());
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        long t0 = System.nanoTime();
        JmxProbe.PoolRead r = probe.readWithin("prod", "[env=prod]", java.time.Duration.ofMillis(300), () -> {
            release.await();
            return List.of();
        });
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - t0)).isLessThan(java.time.Duration.ofSeconds(3));
        assertThat(r.problem()).isEqualTo("slow");
        assertThat(r.pools()).isEmpty();
        // the earlier read still waits: not read again, nothing waited for
        assertThat(probe.readWithin("prod", "[env=prod]", java.time.Duration.ofSeconds(5), List::of).problem()).isIn("waiting", "slow");
        release.countDown();
        Thread.sleep(200);
        // backing off: still not read
        assertThat(probe.readWithin("prod", "[env=prod]", java.time.Duration.ofSeconds(5), List::of).problem()).isEqualTo("slow");
        // an environment removed from the settings is forgotten: nothing is kept for it
        probe.forget("prod");
        assertThat(probe.readWithin("prod", "[env=prod]", java.time.Duration.ofSeconds(5), List::of).problem()).isNull();
        // another environment is read at once
        assertThat(probe.readWithin("ft", "[env=ft]", java.time.Duration.ofSeconds(5), List::of).problem()).isNull();
    }
}
