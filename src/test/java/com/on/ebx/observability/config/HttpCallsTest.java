package com.on.ebx.observability.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A server that sends the headers and then stops (or a dropped connection) never keeps an HTTP call for ever. */
class HttpCallsTest {

    private ServerSocket server;
    private final List<Socket> open = new CopyOnWriteArrayList<>();
    private final HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @BeforeEach
    void stallingServer() throws IOException {
        server = new ServerSocket(0);
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Socket s = server.accept();
                    open.add(s);   // kept open, never finished: as a stopped server or a dropped connection
                    OutputStream o = s.getOutputStream();
                    o.write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nabc".getBytes(StandardCharsets.US_ASCII));
                    o.flush();
                }
            } catch (IOException e) {
                // closed at the end of the test
            }
        }, "stalling-server");
        t.setDaemon(true);
        t.start();
    }

    @AfterEach
    void close() throws IOException {
        server.close();
        for (Socket s : open) {
            s.close();
        }
    }

    private HttpRequest request(Duration timeout) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getLocalPort() + "/")).timeout(timeout).build();
    }

    @Test
    void aWholeAnswerIsWaitedForAtMostTheRequestTimeout() {
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> HttpCalls.send(client, request(Duration.ofMillis(800)), HttpResponse.BodyHandlers.ofString()))
                .isInstanceOf(HttpTimeoutException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aStreamedBodyIsClosedAtItsDeadline() throws Exception {
        HttpResponse<InputStream> r = client.send(request(Duration.ofSeconds(5)), HttpResponse.BodyHandlers.ofInputStream());
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> HttpCalls.readAtMost(r.body(), 1000, Duration.ofMillis(800))).isInstanceOf(IOException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aBodyReadInTimeLeavesNoDeadlineBehind() throws Exception {
        int before = HttpCalls.waitingDeadlines();
        byte[] read = HttpCalls.readAtMost(new ByteArrayInputStream(new byte[10]), 100, Duration.ofHours(1));
        assertThat(read).hasSize(10);
        assertThat(HttpCalls.waitingDeadlines()).isEqualTo(before);
    }
}
