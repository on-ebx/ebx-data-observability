package com.on.ebx.observability.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * HTTP calls that always end. Java's request timeout only covers the wait for the answer's headers: a server (or a
 * network path) that sends the headers and then stops, or a connection dropped without a reset, would keep the call
 * reading the body for ever. Here the whole exchange, body included, is given the request's timeout, then cancelled.
 */
public final class HttpCalls {

    /** Closes bodies still being read at their deadline (one daemon thread for the whole service). */
    private static final ScheduledThreadPoolExecutor DEADLINES = deadlines();

    private HttpCalls() { }

    private static ScheduledThreadPoolExecutor deadlines() {
        ScheduledThreadPoolExecutor e = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "obs-http-deadline");
            t.setDaemon(true);
            return t;
        });
        // a body read in time leaves the queue at once, instead of being held there until its deadline
        e.setRemoveOnCancelPolicy(true);
        return e;
    }

    /** Number of deadlines waiting (tests). */
    static int waitingDeadlines() {
        return DEADLINES.getQueue().size();
    }

    /**
     * Sends the request and reads its whole answer within the request's timeout (default 30 s); after it the exchange
     * is cancelled and an {@link HttpTimeoutException} thrown, as for a server that never answers.
     */
    public static <T> HttpResponse<T> send(HttpClient client, HttpRequest request, HttpResponse.BodyHandler<T> body)
            throws IOException, InterruptedException {
        Duration limit = request.timeout().orElse(Duration.ofSeconds(30));
        CompletableFuture<HttpResponse<T>> f = client.sendAsync(request, body);
        try {
            return f.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new HttpTimeoutException("no complete answer within " + limit.toSeconds() + " s");
        } catch (InterruptedException e) {
            f.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof IOException io) {
                throw io;
            }
            throw new IOException(c == null ? e.getMessage() : c.getMessage(), c);
        }
    }

    /**
     * Reads at most max + 1 bytes of a streamed body, closing it at the deadline: a body that stops coming then ends
     * with an IOException instead of keeping the thread.
     */
    public static byte[] readAtMost(InputStream in, int max, Duration remaining) throws IOException {
        ScheduledFuture<?> close = DEADLINES.schedule(() -> {
            try {
                in.close();
            } catch (IOException ignored) {
                // closing is all that matters
            }
        }, Math.max(1, remaining.toMillis()), TimeUnit.MILLISECONDS);
        try {
            return in.readNBytes(max + 1);
        } finally {
            close.cancel(false);
        }
    }
}
