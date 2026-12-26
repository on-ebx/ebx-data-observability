package com.on.ebx.observability.control;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The last 1000 lines of kernel.log and of the application server's console log, read again only when they changed. */
class LogTailTest {

    @Test
    void theLastLinesOfKernelLogAndTheNewestConsoleLog(@TempDir Path dir) throws Exception {
        Path ebx = Files.createDirectories(dir.resolve("ebxLog"));
        Path tomcat = Files.createDirectories(dir.resolve("tomcat-logs"));
        Files.writeString(ebx.resolve("kernel.log"), IntStream.rangeClosed(1, 1500).mapToObj(i -> "line " + i).collect(Collectors.joining("\n")) + "\n");
        Files.writeString(tomcat.resolve("catalina.2026-12-25.log"), "old\n");
        Files.setLastModifiedTime(tomcat.resolve("catalina.2026-12-25.log"), FileTime.fromMillis(1_000_000));
        Files.writeString(tomcat.resolve("catalina.out"), "Server startup in [12345] milliseconds\n");
        String d = dir.toString().replace('\\', '/');
        try (TestEnv env = new TestEnv(dir, "obs.instances[0].id=prod\nobs.instances[0].base-url=http://127.0.0.1:1\nobs.instances[0].log-dir=" + d
                + "/ebxLog\nobs.instances[0].server.type=tomcat\nobs.instances[0].server.log-dir=" + d + "/tomcat-logs\n"
                + "obs.instances[1].id=bare\nobs.instances[1].base-url=http://127.0.0.1:1\n")) {
            LogTail logs = new LogTail(env.config);
            LogTail.Tail k = logs.tail("prod", LogTail.Which.KERNEL, 1000, null);
            assertThat(k.file()).isEqualTo("kernel.log");
            assertThat(k.lines()).hasSize(1000).startsWith("line 501").endsWith("line 1500");
            LogTail.Tail again = logs.tail("prod", LogTail.Which.KERNEL, 1000, k.known());
            assertThat(again.unchanged()).isTrue();
            assertThat(again.lines()).isEmpty();
            // the file grows: only the new lines come, the first one ending the unfinished last line
            Files.writeString(ebx.resolve("kernel.log"), "line 1501 part", StandardOpenOption.APPEND);
            LogTail.Tail grown = logs.tail("prod", LogTail.Which.KERNEL, 1000, k.known());
            assertThat(grown.append()).isTrue();
            assertThat(grown.continues()).isFalse();
            assertThat(grown.lines()).containsExactly("line 1501 part");
            Files.writeString(ebx.resolve("kernel.log"), " two\nline 1502\n", StandardOpenOption.APPEND);
            LogTail.Tail more = logs.tail("prod", LogTail.Which.KERNEL, 1000, grown.known());
            assertThat(more.continues()).isTrue();
            assertThat(more.lines()).containsExactly(" two", "line 1502");
            // rotated (smaller): the whole tail again
            Files.writeString(ebx.resolve("kernel.log"), "fresh start\n");
            LogTail.Tail rotated = logs.tail("prod", LogTail.Which.KERNEL, 1000, more.known());
            assertThat(rotated.append()).isFalse();
            assertThat(rotated.lines()).containsExactly("fresh start");
            LogTail.Tail s = logs.tail("prod", LogTail.Which.SERVER, 1000, null);
            assertThat(s.server()).isEqualTo("Tomcat");
            assertThat(s.file()).isEqualTo("catalina.out");
            assertThat(s.lines()).containsExactly("Server startup in [12345] milliseconds");
            assertThat(logs.tail("bare", LogTail.Which.KERNEL, 1000, null).missing()).contains("EBX log folder");
        }
    }
}
