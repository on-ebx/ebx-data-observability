package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The stuck-thread analysis of Diagnostics: what did not move between looks, the busiest threads and crowded locks. */
class ThreadAnalysisTest {

    private static final Instant AT = Instant.parse("2026-12-27T10:00:00Z");
    private static final long TEN_SECONDS = 10_000_000_000L;
    private static final String LOCK = "com.orchestranetworks.Repository@1a2b";

    private static StackTraceElement f(String cls, String method) {
        return new StackTraceElement(cls, method, cls.substring(cls.lastIndexOf('.') + 1) + ".java", 42);
    }

    private static ThreadWatch.T t(long id, String name, Thread.State state, String lock, String owner, Long cpuNanos, StackTraceElement... stack) {
        return new ThreadWatch.T(id, name, state, stack, lock, owner, cpuNanos);
    }

    /** A request waiting in a JDBC read, under EBX code. */
    private static ThreadWatch.T database(long id, String table) {
        return t(id, "http-nio-8080-exec-" + id, Thread.State.RUNNABLE, null, null, 1_000_000L,
                f("sun.nio.ch.NioSocketImpl", "read"), f("java.net.SocketInputStream", "read"), f("org.postgresql.jdbc.PgStatement", "executeQuery"),
                f("com.orchestranetworks.service.ProcedureContext", "doCreate"), f("com.acme.mdm." + table, "run"),
                f("org.apache.catalina.core.StandardWrapperValve", "invoke"));
    }

    /** A request blocked on the repository lock held by exec-1. */
    private static ThreadWatch.T blocked(long id) {
        return t(id, "http-nio-8080-exec-" + id, Thread.State.BLOCKED, LOCK, "http-nio-8080-exec-1", 0L,
                f("com.orchestranetworks.Repository", "commit"), f("com.acme.mdm.Save", "run"), f("org.apache.catalina.core.StandardWrapperValve", "invoke"));
    }

    /** An idle pool thread. */
    private static ThreadWatch.T idle(long id) {
        return t(id, "http-nio-8080-exec-" + id, Thread.State.WAITING, "java.util.concurrent.locks.AbstractQueuedSynchronizer$ConditionObject@1", null, 0L,
                f("jdk.internal.misc.Unsafe", "park"), f("org.apache.tomcat.util.threads.TaskQueue", "take"), f("java.util.concurrent.ThreadPoolExecutor", "getTask"));
    }

    /** An EBX thread computing on the same frames, with the processor time used so far. */
    private static ThreadWatch.T loop(long id, long cpuNanos) {
        return t(id, "ebx-validation", Thread.State.RUNNABLE, null, null, cpuNanos,
                f("com.orchestranetworks.validation.Checker", "check"), f("com.orchestranetworks.validation.Runner", "run"));
    }

    /** This service's own JMX connection: reading its socket, never shown. */
    private static ThreadWatch.T rmi(long id) {
        return t(id, "RMI TCP Connection(3)-127.0.0.1", Thread.State.RUNNABLE, null, null, 0L,
                f("sun.nio.ch.NioSocketImpl", "read"), f("java.net.SocketInputStream", "read"), f("sun.rmi.transport.tcp.TCPTransport", "handleMessages"));
    }

    @SafeVarargs
    private static Map<Long, ThreadWatch.T> look(ThreadWatch.T... threads) {
        Map<Long, ThreadWatch.T> m = new LinkedHashMap<>();
        for (ThreadWatch.T t : threads) {
            m.put(t.id(), t);
        }
        return m;
    }

    @Test
    void threadsOnTheSameWaitInEveryLookAreShownWithTheirCauseRequestsFirst() {
        var r = ThreadAnalysis.analyse(List.of(
                look(database(2, "Import"), blocked(3), idle(4), rmi(9), loop(5, 0)),
                look(database(2, "Import"), blocked(3), idle(4), rmi(9), loop(5, 4_000_000_000L)),
                look(database(2, "Import"), blocked(3), idle(4), rmi(9), loop(5, 9_000_000_000L))), TEN_SECONDS, AT);
        assertThat(r.seconds()).isEqualTo(10);
        assertThat(r.total()).isEqualTo(5);
        assertThat(r.states()).containsEntry("RUNNABLE", 3).containsEntry("BLOCKED", 1).containsEntry("WAITING", 1);
        assertThat(r.unchanged()).extracting(ThreadAnalysis.Held::thread)
                .containsExactly("http-nio-8080-exec-2", "http-nio-8080-exec-3", "ebx-validation");
        assertThat(r.unchanged()).extracting(ThreadAnalysis.Held::cause).containsExactly("database", "lock", "running");
        assertThat(r.unchanged().get(0).where()).startsWith("com.orchestranetworks.service.ProcedureContext.doCreate");
        assertThat(r.unchanged().get(1).detail()).isEqualTo("http-nio-8080-exec-1");
        assertThat(r.unchanged().get(2).cpuPercent()).isEqualTo(90.0);
    }

    @Test
    void aThreadThatMovedOrRestedIsNotShown() {
        var r = ThreadAnalysis.analyse(List.of(
                look(database(2, "Import"), loop(5, 0)),
                look(database(2, "Export"), loop(5, 100_000_000L))), TEN_SECONDS, AT);
        // the request is on other code in the second look; the EBX thread used 1 % of a processor (resting, not looping)
        assertThat(r.unchanged()).isEmpty();
        assertThat(r.busiest()).isEmpty();
    }

    @Test
    void theBusiestThreadsAreSortedByProcessorShareAndTheJmxThreadIsLeftOut() {
        ThreadWatch.T other = t(6, "ebx-indexer", Thread.State.RUNNABLE, null, null, 0L, f("com.orchestranetworks.index.Writer", "write"));
        ThreadWatch.T otherLater = t(6, "ebx-indexer", Thread.State.RUNNABLE, null, null, 2_000_000_000L, f("com.orchestranetworks.index.Writer", "flush"));
        var r = ThreadAnalysis.analyse(List.of(look(loop(5, 0), other, rmi(9)), look(loop(5, 6_000_000_000L), otherLater, rmi(9))), TEN_SECONDS, AT);
        assertThat(r.cpuMeasured()).isTrue();
        assertThat(r.busiest()).extracting(ThreadAnalysis.Busy::thread).containsExactly("ebx-validation", "ebx-indexer");
        assertThat(r.busiest()).extracting(ThreadAnalysis.Busy::cpuPercent).containsExactly(60.0, 20.0);
    }

    @Test
    void aLockIsCrowdedOnlyWhenTheSameHolderKeepsTwoThreadsWaitingSinceTheFirstLook() {
        var crowded = ThreadAnalysis.analyse(List.of(look(blocked(3), blocked(4)), look(blocked(3), blocked(4), blocked(7))), TEN_SECONDS, AT);
        assertThat(crowded.locks()).singleElement().satisfies(p -> {
            assertThat(p.lock()).isEqualTo(LOCK);
            assertThat(p.holder()).isEqualTo("http-nio-8080-exec-1");
            assertThat(p.waiters()).isEqualTo(3);
        });
        var moment = ThreadAnalysis.analyse(List.of(look(idle(3)), look(blocked(3), blocked(4))), TEN_SECONDS, AT);
        assertThat(moment.locks()).isEmpty();
    }

    @Test
    void runsAgainstARealJvm() throws Exception {
        var r = ThreadAnalysis.run(ManagementFactory.getPlatformMBeanServer(), 2, Duration.ofMillis(50));
        assertThat(r.looks()).isEqualTo(2);
        assertThat(r.total()).isPositive();
        assertThat(r.states().values().stream().mapToInt(Integer::intValue).sum()).isEqualTo(r.total());
    }
}
