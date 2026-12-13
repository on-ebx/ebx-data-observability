package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** A folder that stops answering (a network share that dropped) never holds the check, and no read of it is lost. */
class FileReadsTest {

    @Test
    void aStuckReadIsLeftToFinishAndItsLateResultIsUsedNextTime() throws Exception {
        FileReads reads = new FileReads();
        CountDownLatch shareBack = new CountDownLatch(1);
        AtomicInteger started = new AtomicInteger();
        List<Boolean> reported = new ArrayList<>();

        long t0 = System.nanoTime();
        String r = reads.within("prod|ebx-logs", Duration.ofMillis(300), () -> {
            started.incrementAndGet();
            shareBack.await();
            return "lines read when the share came back";
        }, first -> {
            reported.add(first);
            return "nothing this time";
        });
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(3));
        assertThat(r).isEqualTo("nothing this time");

        // still stuck: no second read of the same folder, and it is not reported again
        assertThat(reads.within("prod|ebx-logs", Duration.ofSeconds(5), () -> {
            started.incrementAndGet();
            return "second read";
        }, first -> {
            reported.add(first);
            return "nothing this time";
        })).isEqualTo("nothing this time");
        assertThat(started.get()).isEqualTo(1);
        assertThat(reported).containsExactly(true, false);

        // another folder is read at once
        assertThat(reads.within("ft|ebx-logs", Duration.ofSeconds(5), () -> "ft lines", first -> "none")).isEqualTo("ft lines");

        // the share answers: the waiting read's result is used, then reads go on as usual
        shareBack.countDown();
        Thread.sleep(200);
        assertThat(reads.within("prod|ebx-logs", Duration.ofSeconds(5), () -> "next lines", first -> "none")).isEqualTo("lines read when the share came back");
        assertThat(reads.within("prod|ebx-logs", Duration.ofSeconds(5), () -> "next lines", first -> "none")).isEqualTo("next lines");
    }

    @Test
    void aRemovedEnvironmentIsForgotten() {
        FileReads reads = new FileReads();
        CountDownLatch never = new CountDownLatch(1);
        reads.within("gone|kernel-log", Duration.ofMillis(100), () -> {
            never.await();
            return "x";
        }, first -> "none");
        reads.forget("gone");
        assertThat(reads.within("gone|kernel-log", Duration.ofSeconds(5), () -> "read again", first -> "none")).isEqualTo("read again");
        never.countDown();
    }
}
