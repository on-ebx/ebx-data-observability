package com.on.ebx.observability.control;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Logs pushed as they are written: the tail at once, then only the new lines, nothing while nothing changes. */
class LogStreamsTest {

    @TempDir
    Path dir;

    /** What a page received. */
    static final class Page implements LogStreams.Sink {
        final List<Map<String, LogTail.Tail>> got = new ArrayList<>();
        int heartbeats;
        boolean closed;
        boolean gone;

        @Override
        public void send(Map<String, LogTail.Tail> changed) throws IOException {
            if (gone) {
                throw new IOException("the page went away");
            }
            got.add(changed);
        }

        @Override
        public void heartbeat() {
            heartbeats++;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    @Test
    void theTailThenOnlyTheNewLinesAndNothingWhileTheFileIsTheSame() throws Exception {
        Path ebx = Files.createDirectories(dir.resolve("ebxLog"));
        Files.writeString(ebx.resolve("kernel.log"), "one\ntwo\n");
        try (TestEnv env = new TestEnv(dir, "obs.instances[0].id=prod\nobs.instances[0].base-url=http://127.0.0.1:1\nobs.instances[0].log-dir="
                + ebx.toString().replace('\\', '/') + "\n")) {
            LogStreams streams = new LogStreams(new LogTail(env.config));
            try {
                Page page = new Page();
                streams.add("prod", List.of(LogTail.Which.KERNEL), 100, Map.of(), page);
                streams.tick();
                assertThat(page.got).hasSize(1);
                assertThat(page.got.get(0).get("kernel").lines()).containsExactly("one", "two");
                streams.tick();
                assertThat(page.got).as("nothing new: nothing sent").hasSize(1);
                Files.writeString(ebx.resolve("kernel.log"), "three\n", StandardOpenOption.APPEND);
                streams.tick();
                assertThat(page.got).hasSize(2);
                assertThat(page.got.get(1).get("kernel").append()).isTrue();
                assertThat(page.got.get(1).get("kernel").lines()).containsExactly("three");
                page.gone = true;
                Files.writeString(ebx.resolve("kernel.log"), "four\n", StandardOpenOption.APPEND);
                streams.tick();
                assertThat(page.closed).isTrue();
                assertThat(streams.count()).isZero();
            } finally {
                streams.destroy();
            }
        }
    }

    @Test
    void aMissingLogIsSaidOnce() throws Exception {
        try (TestEnv env = new TestEnv(dir, "obs.instances[0].id=bare\nobs.instances[0].base-url=http://127.0.0.1:1\n")) {
            LogStreams streams = new LogStreams(new LogTail(env.config));
            try {
                Page page = new Page();
                streams.add("bare", List.of(LogTail.Which.KERNEL, LogTail.Which.SERVER), 100, Map.of(), page);
                streams.tick();
                streams.tick();
                assertThat(page.got).hasSize(1);
                assertThat(page.got.get(0).get("kernel").missing()).contains("EBX log folder");
            } finally {
                streams.destroy();
            }
        }
    }
}
