package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Stuck request threads, long EBX tasks and lock contention, told from the threads seen in looks a minute apart. */
class ThreadWatchTest {

    private static final Instant T0 = Instant.parse("2026-12-11T10:00:00Z");
    private static final Duration FIVE = Duration.ofMinutes(5);
    private static final List<String> NONE = ThreadWatch.expected("");

    private static StackTraceElement f(String cls, String method) {
        return new StackTraceElement(cls, method, cls.substring(cls.lastIndexOf('.') + 1) + ".java", 42);
    }

    private static ThreadWatch.T t(long id, String name, Thread.State state, String lock, String owner, StackTraceElement... stack) {
        return new ThreadWatch.T(id, name, state, stack, lock, owner, null);
    }

    private static ThreadWatch.T cpu(ThreadWatch.T t, long cpuSeconds) {
        return new ThreadWatch.T(t.id(), t.name(), t.state(), t.stack(), t.lockName(), t.lockOwner(), cpuSeconds * 1_000_000_000L);
    }

    /** A request thread (under Tomcat's servlet frames) on the given frames. */
    private static ThreadWatch.T request(long id, Thread.State state, String lock, String owner, StackTraceElement... top) {
        StackTraceElement[] s = java.util.Arrays.copyOf(top, top.length + 2);
        s[top.length] = f("org.apache.catalina.core.StandardWrapperValve", "invoke");
        s[top.length + 1] = f("org.apache.coyote.http11.Http11Processor", "service");
        return t(id, "http-nio-8080-exec-" + id, state, lock, owner, s);
    }

    /** A request thread waiting in a JDBC read, under EBX code. */
    private static ThreadWatch.T database(long id) {
        return t(id, "http-nio-8080-exec-" + id, Thread.State.RUNNABLE, null, null,
                f("sun.nio.ch.NioSocketImpl", "read"), f("java.net.SocketInputStream", "read"), f("org.postgresql.core.VisibleBufferedInputStream", "read"),
                f("org.postgresql.jdbc.PgStatement", "executeQuery"), f("com.orchestranetworks.service.ProcedureContext", "doCreate"),
                f("com.acme.mdm.ImportService", "run"), f("org.apache.catalina.core.StandardWrapperValve", "invoke"));
    }

    /** An idle pool thread waiting for its next request. */
    private static ThreadWatch.T idle(long id) {
        return t(id, "http-nio-8080-exec-" + id, Thread.State.WAITING, "java.util.concurrent.locks.AbstractQueuedSynchronizer$ConditionObject@1", null,
                f("jdk.internal.misc.Unsafe", "park"), f("java.util.concurrent.locks.LockSupport", "park"), f("org.apache.tomcat.util.threads.TaskQueue", "take"),
                f("java.util.concurrent.ThreadPoolExecutor", "getTask"), f("java.util.concurrent.ThreadPoolExecutor", "runWorker"));
    }

    @Test
    void aRequestThreadOnTheSameWaitForLongerThanTheLimitIsStuckWithItsCause() {
        ThreadWatch w = new ThreadWatch();
        assertThat(w.look(List.of(database(1), idle(2)), null, T0, FIVE, NONE).stuck()).isEmpty();
        assertThat(w.look(List.of(database(1), idle(2)), null, T0.plusSeconds(240), FIVE, NONE).stuck()).isEmpty();
        Snapshot.Threads t = w.look(List.of(database(1), idle(2)), null, T0.plusSeconds(300), FIVE, NONE);
        assertThat(t.checked()).isTrue();
        assertThat(t.stuck()).singleElement().satisfies(s -> {
            assertThat(s.thread()).isEqualTo("http-nio-8080-exec-1");
            assertThat(s.kind()).isEqualTo("request");
            assertThat(s.seconds()).isEqualTo(300);
            assertThat(s.cause()).isEqualTo("database");
            // the first frame of EBX or project code, not the driver's
            assertThat(s.where()).startsWith("com.orchestranetworks.service.ProcedureContext.doCreate");
            assertThat(s.stack()).hasSizeLessThanOrEqualTo(ThreadWatch.STACK_SHOWN).first().asString().contains("NioSocketImpl");
        });
    }

    @Test
    void threadsThatMoveOnOrGoIdleAreNotStuck() {
        ThreadWatch w = new ThreadWatch();
        w.look(List.of(database(1)), null, T0, FIVE, NONE);
        // it went back to the pool in between: its next wait starts the clock again
        w.look(List.of(idle(1)), null, T0.plusSeconds(120), FIVE, NONE);
        assertThat(w.look(List.of(database(1)), null, T0.plusSeconds(360), FIVE, NONE).stuck()).isEmpty();
        // a busy thread whose frames change at every look (many short requests) is not stuck either
        ThreadWatch v = new ThreadWatch();
        for (int i = 0; i <= 10; i++) {
            ThreadWatch.T busy = t(5, "default task-5", Thread.State.RUNNABLE, null, null, f("com.acme.Calc", "step" + i), f("io.undertow.servlet.handlers.ServletInitialHandler", "handleRequest"));
            assertThat(v.look(List.of(busy), null, T0.plusSeconds(60L * i), FIVE, NONE).stuck()).isEmpty();
        }
    }

    @Test
    void onTomcatTheServerSaysHowLongEachRequestHasRunAndItsAddress() {
        ThreadWatch w = new ThreadWatch();
        Map<String, ThreadWatch.Running> running = Map.of("http-nio-8080-exec-1", new ThreadWatch.Running("http-nio-8080-exec-1", 420_000, "/ebx/rest/data/v1/BReference"),
                "http-nio-8080-exec-3", new ThreadWatch.Running("http-nio-8080-exec-3", 2_000, "/ebx/"));
        // caught once on a wait is not enough: the same wait must still be there at the next look
        assertThat(w.look(List.of(database(1), database(3)), running, T0, FIVE, NONE).stuck()).isEmpty();
        Snapshot.Threads t = w.look(List.of(database(1), database(3)), running, T0.plusSeconds(60), FIVE, NONE);
        assertThat(t.stuck()).singleElement().satisfies(s -> {
            assertThat(s.seconds()).isEqualTo(420);
            assertThat(s.uri()).isEqualTo("/ebx/rest/data/v1/BReference");
        });
    }

    @Test
    void locksAreNamedWithTheirOwnerAndEbxTasksAreLongTasksNotStuck() {
        ThreadWatch w = new ThreadWatch();
        ThreadWatch.T owner = cpu(t(9, "ebx-scheduler-worker-1", Thread.State.RUNNABLE, null, null,
                f("com.acme.mdm.NightlyLoad", "copyRows"), f("com.acme.mdm.NightlyLoad", "run"), f("java.util.concurrent.ThreadPoolExecutor", "runWorker")), 10);
        List<ThreadWatch.T> blocked = new java.util.ArrayList<>();
        for (long i = 1; i <= 6; i++) {
            blocked.add(t(i, "http-nio-8080-exec-" + i, Thread.State.BLOCKED, "java.lang.Object@5f1", "ebx-scheduler-worker-1",
                    f("com.acme.mdm.Cache", "get"), f("org.apache.catalina.core.StandardWrapperValve", "invoke")));
        }
        blocked.add(owner);
        assertThat(w.look(blocked, null, T0, FIVE, NONE).busiestLock()).as("a pile-up seen once is not named").isNull();
        // the owner keeps working inside the same task (its top frame changes), the others keep waiting
        ThreadWatch.T later = cpu(t(9, "ebx-scheduler-worker-1", Thread.State.RUNNABLE, null, null,
                f("com.acme.mdm.NightlyLoad", "writeRow"), f("com.acme.mdm.NightlyLoad", "run"), f("java.util.concurrent.ThreadPoolExecutor", "runWorker")), 400);
        blocked.set(6, later);
        Snapshot.Threads t = w.look(blocked, null, T0.plusSeconds(600), FIVE, NONE);
        assertThat(t.blocked()).isEqualTo(6);
        assertThat(t.busiestLock()).isEqualTo("java.lang.Object@5f1");
        assertThat(t.busiestLockOwner()).isEqualTo("ebx-scheduler-worker-1");
        assertThat(t.busiestLockWaiters()).isEqualTo(6);
        assertThat(t.stuck()).hasSize(6).allSatisfy(s -> {
            assertThat(s.cause()).isEqualTo("lock");
            assertThat(s.detail()).isEqualTo("ebx-scheduler-worker-1");
        });
        assertThat(t.longTasks()).singleElement().satisfies(s -> {
            assertThat(s.thread()).isEqualTo("ebx-scheduler-worker-1");
            assertThat(s.kind()).isEqualTo("ebx");
            assertThat(s.seconds()).isEqualTo(600);
        });
    }

    @Test
    void otherThreadsAreLeftAloneAndARestartForgetsEverything() {
        ThreadWatch w = new ThreadWatch();
        ThreadWatch.T gc = t(1, "G1 Conc#0", Thread.State.RUNNABLE, null, null, f("com.acme.Some", "work"));
        w.look(List.of(gc, database(2)), null, T0, FIVE, NONE);
        w.reset();
        Snapshot.Threads t = w.look(List.of(gc, database(2)), null, T0.plusSeconds(600), FIVE, NONE);
        assertThat(t.stuck()).isEmpty();
        assertThat(t.longTasks()).isEmpty();
    }

    /** One of EBX's own threads: sleeping between rounds, or in a loop, as in a thread dump of EBX 6. */
    private static ThreadWatch.T ebx(long id, String name, Thread.State state, long cpuSeconds, StackTraceElement... stack) {
        return cpu(t(id, name, state, null, null, stack), cpuSeconds);
    }

    @Test
    void ebxThreadsRestingBetweenRoundsAreLeftOutAndOnlyWorkingOnesAreShown() {
        ThreadWatch w = new ThreadWatch();
        java.util.function.LongFunction<List<ThreadWatch.T>> threads = c -> List.of(
                ebx(1, "ebx-watchdog", Thread.State.TIMED_WAITING, c / 1000, f("java.lang.Thread", "sleep"), f("com.onwbp.base.resource.ResourcesWatchdog", "run")),
                ebx(2, "ebx-memorySupervisor", Thread.State.WAITING, c / 1000, f("java.lang.Object", "wait"), f("java.lang.ref.ReferenceQueue", "remove"),
                        f("com.orchestranetworks.cce.memory.MemorySupervisor", "pollReferenceQueue")),
                ebx(3, "ebx-addon-mame-license", Thread.State.TIMED_WAITING, 0, f("java.lang.Thread", "sleep"),
                        f("com.onwbp.base.misc.thread.ThreadUtils", "sleepNoCatchingInterrupt"), f("com.orchestranetworks.addon.AddonLicenseWatchdog", "run")),
                // the repository heartbeat, caught in its short database write
                ebx(4, "ebx-rro-334-unique", Thread.State.RUNNABLE, c / 500, f("sun.nio.ch.NioSocketImpl", "read"), f("org.postgresql.jdbc.PgStatement", "executeUpdate"),
                        f("com.orchestranetworks.cce.rdb.rro.RroHeartBeatThread", "run")),
                ebx(5, "ebx-workflow-workItemSupervisor", Thread.State.RUNNABLE, c / 1000, f("com.orchestranetworks.workflow.impl.execution.WfiWorkItemSupervisor", "run")),
                // an import working all along: most of the processor
                ebx(6, "ebx-import-1", Thread.State.RUNNABLE, c / 2, f("com.orchestranetworks.addon.dex.Importer", "parseRow"),
                        f("com.orchestranetworks.addon.dex.Importer", "run")));
        w.look(threads.apply(0), null, T0, FIVE, NONE);
        Snapshot.Threads t = w.look(threads.apply(1200), null, T0.plusSeconds(1200), FIVE, NONE);
        assertThat(t.longTasks()).extracting(Snapshot.Stuck::thread).containsExactly("ebx-import-1");
        assertThat(t.stuck()).isEmpty();
        assertThat(t.longRequests()).isEmpty();
    }

    @Test
    void addOnWorkAndBusyRequestsAreShownButNotStuck() {
        ThreadWatch w = new ThreadWatch();
        // Match and Merge waiting on the database, its add-on far under EBX's own frames
        StackTraceElement[] deep = new StackTraceElement[60];
        deep[0] = f("sun.nio.ch.NioSocketImpl", "read");
        deep[1] = f("org.postgresql.jdbc.PgStatement", "executeQuery");
        for (int i = 2; i < 55; i++) {
            deep[i] = f("com.orchestranetworks.service.Layer" + i, "call");
        }
        deep[55] = f("com.orchestranetworks.addon.mame.matching.MatchingRunner", "run");
        deep[56] = f("com.orchestranetworks.addon.mame.ui.RunMatchingService", "execute");
        deep[57] = f("jakarta.servlet.http.HttpServlet", "service");
        deep[58] = f("org.apache.catalina.core.StandardWrapperValve", "invoke");
        deep[59] = f("org.apache.coyote.http11.Http11Processor", "service");
        ThreadWatch.T mame = t(1, "http-nio-8080-exec-1", Thread.State.RUNNABLE, null, null, deep);
        // computing for long, and sending a large export to a slow browser
        ThreadWatch.T computing = request(2, Thread.State.RUNNABLE, null, null, f("com.acme.mdm.Report", "compute"));
        ThreadWatch.T sending = request(3, Thread.State.RUNNABLE, null, null, f("sun.nio.ch.SocketDispatcher", "write"),
                f("org.apache.tomcat.util.net.NioEndpoint$NioSocketWrapper", "doWrite"), f("org.apache.coyote.http11.Http11OutputBuffer", "doWrite"),
                f("com.orchestranetworks.service.ExportService", "write"));
        // a project service set as expected
        ThreadWatch.T project = request(4, Thread.State.RUNNABLE, null, null, f("sun.nio.ch.NioSocketImpl", "read"), f("org.postgresql.jdbc.PgStatement", "executeQuery"),
                f("com.acme.mdm.NightlyReconcile", "run"));
        List<ThreadWatch.T> all = List.of(mame, computing, sending, project);
        List<String> expected = ThreadWatch.expected("com.acme.mdm.NightlyReconcile, ");
        w.look(all, null, T0, FIVE, expected);
        Snapshot.Threads t = w.look(all, null, T0.plusSeconds(600), FIVE, expected);
        assertThat(t.stuck()).isEmpty();
        assertThat(t.longRequests()).extracting(Snapshot.Stuck::thread, Snapshot.Stuck::kind, Snapshot.Stuck::cause, Snapshot.Stuck::detail).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("http-nio-8080-exec-1", "expected", "database", "ebx-addon-mame"),
                org.assertj.core.groups.Tuple.tuple("http-nio-8080-exec-2", "busy", "running", null),
                org.assertj.core.groups.Tuple.tuple("http-nio-8080-exec-3", "busy", "sending", null),
                org.assertj.core.groups.Tuple.tuple("http-nio-8080-exec-4", "expected", "database", "com.acme.mdm.NightlyReconcile"));
    }

    @Test
    void waitsForADatabaseConnectionOrAReentrantLockAreStuck() {
        ThreadWatch w = new ThreadWatch();
        ThreadWatch.T pool = request(1, Thread.State.TIMED_WAITING, "java.util.concurrent.SynchronousQueue$TransferStack@1", null,
                f("jdk.internal.misc.Unsafe", "park"), f("java.util.concurrent.locks.LockSupport", "parkNanos"),
                f("com.zaxxer.hikari.util.ConcurrentBag", "borrow"), f("com.zaxxer.hikari.pool.HikariPool", "getConnection"), f("com.acme.mdm.Lookup", "find"));
        ThreadWatch.T lock = request(2, Thread.State.WAITING, "java.util.concurrent.locks.ReentrantLock$NonfairSync@7", "ebx-scheduler-worker-3",
                f("jdk.internal.misc.Unsafe", "park"), f("java.util.concurrent.locks.ReentrantLock", "lock"), f("com.acme.mdm.Cache", "refresh"));
        ThreadWatch.T other = request(3, Thread.State.WAITING, "java.util.concurrent.CountDownLatch$Sync@3", null,
                f("jdk.internal.misc.Unsafe", "park"), f("java.util.concurrent.CountDownLatch", "await"), f("com.acme.mdm.Batch", "join"));
        w.look(List.of(pool, lock, other), null, T0, FIVE, NONE);
        Snapshot.Threads t = w.look(List.of(pool, lock, other), null, T0.plusSeconds(300), FIVE, NONE);
        assertThat(t.stuck()).extracting(Snapshot.Stuck::thread, Snapshot.Stuck::cause).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("http-nio-8080-exec-1", "database"),
                org.assertj.core.groups.Tuple.tuple("http-nio-8080-exec-2", "lock"));
        assertThat(t.longRequests()).extracting(Snapshot.Stuck::thread, Snapshot.Stuck::cause)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("http-nio-8080-exec-3", "waiting"));
        assertThat(t.waitingForConnection()).isEqualTo(1);
    }

    @Test
    void aPoolThreadNamedLikeARequestThreadButServingNoRequestIsNotStuck() {
        ThreadWatch w = new ThreadWatch();
        ThreadWatch.T job = t(1, "report-exec-1", Thread.State.RUNNABLE, null, null, f("sun.nio.ch.NioSocketImpl", "read"),
                f("org.postgresql.jdbc.PgStatement", "executeQuery"), f("com.acme.Reports", "run"), f("java.util.concurrent.ThreadPoolExecutor", "runWorker"));
        w.look(List.of(job), null, T0, FIVE, NONE);
        Snapshot.Threads t = w.look(List.of(job), null, T0.plusSeconds(900), FIVE, NONE);
        assertThat(t.stuck()).isEmpty();
        assertThat(t.longRequests()).isEmpty();
    }
}
