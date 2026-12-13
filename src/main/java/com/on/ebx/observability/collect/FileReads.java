package com.on.ebx.observability.collect;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Reads of folders that may be network shares (the EBX and application-server log folders, kernel.log), each within a
 * time limit. A share that stops answering blocks a read in the operating system, where it cannot be interrupted: here
 * the check goes on without it, and no second read of the same folder starts while the first still waits. When the
 * waiting read finally ends, its result is used at the next check, so no log line is lost (the readers keep their place
 * in each file). At most {@link #MAX_WAITING} reads wait at a time, whatever the number of shares down.
 */
@Component
public class FileReads {

    /** Longest wait for one read: far below the check's watchdog, far above a healthy share. */
    public static final Duration LIMIT = Duration.ofSeconds(30);
    static final int MAX_WAITING = 8;

    private final ExecutorService pool = new ThreadPoolExecutor(0, MAX_WAITING, 60, TimeUnit.SECONDS, new SynchronousQueue<>(), r -> {
        Thread t = new Thread(r, "obs-file-read");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Future<?>> waiting = new ConcurrentHashMap<>();

    /**
     * The result of read within the limit. Otherwise slow gives the result to use (it is told true the first time this
     * read is found stuck, to report it once). key: the environment and what is read, so reads of one folder never
     * overlap.
     */
    @SuppressWarnings("unchecked")
    public <T> T within(String key, Duration limit, Callable<T> read, Function<Boolean, T> slow) {
        Future<?> earlier = waiting.get(key);
        if (earlier != null) {
            if (!earlier.isDone()) {
                return slow.apply(false);
            }
            waiting.remove(key);
            try {
                return (T) earlier.get();   // the late result of the read that waited: its lines are not lost
            } catch (Exception e) {
                // it failed in the end: read again below
            }
        }
        Future<T> f;
        try {
            f = pool.submit(read);
        } catch (RejectedExecutionException full) {
            return slow.apply(false);
        }
        try {
            return f.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            waiting.put(key, f);
            return slow.apply(true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            waiting.put(key, f);
            return slow.apply(false);
        } catch (Exception e) {
            Throwable c = e.getCause();
            throw c instanceof RuntimeException r ? r : new IllegalStateException(c == null ? e : c);
        }
    }

    /** Forgets the reads of an environment removed from the settings. */
    public void forget(String instanceId) {
        waiting.keySet().removeIf(k -> k.startsWith(instanceId + "|"));
    }

    @PreDestroy
    void close() {
        pool.shutdownNow();
    }
}
