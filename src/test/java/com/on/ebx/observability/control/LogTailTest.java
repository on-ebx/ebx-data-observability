package com.on.ebx.observability.control;

import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The last 1000 lines of kernel.log and of the application server's console log, read again only when they changed;
 * read backwards from the end, only those lines, whole and in order.
 */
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

    @TempDir
    Path tmp;

    private Path file(String text) throws Exception {
        return Files.writeString(tmp.resolve("kernel.log"), text);
    }

    private static String lines(int from, int to, String end) {
        return IntStream.rangeClosed(from, to).mapToObj(i -> "line " + i).collect(Collectors.joining(end, "", end));
    }

    @Test
    void searchKeepsTheNewestMatchingLinesOfTheWholeFile() throws Exception {
        Path f = Files.writeString(tmp.resolve("kernel.log"), IntStream.rangeClosed(1, 5000)
                .mapToObj(i -> (i % 100 == 0 ? "ERROR request " : "INFO request ") + i).collect(Collectors.joining("\n")) + "\n");
        LogSearch.Scan s = LogSearch.scan(f, "error", 10);
        assertThat(s.total()).isEqualTo(50);
        assertThat(s.wholeFile()).isTrue();
        assertThat(s.lines()).hasSize(10).startsWith("ERROR request 4100").endsWith("ERROR request 5000");
        assertThat(LogSearch.scan(f, "nothing like this", 10).lines()).isEmpty();
    }

    @Test
    void linesAreCutAsTheRegularExpressionDid() {
        for (String t : List.of("", "a", "a\n", "a\r\nb", "a\n\nb\r\n", "\r\n", "x\ry\nz", "\n\n")) {
            assertThat(LogTail.splitLines(t)).as(t.replace("\r", "\\r").replace("\n", "\\n")).containsExactly(t.split("\r?\n", -1));
        }
    }

    @Test
    void aShortFileIsReadWhole() throws Exception {
        assertThat(LogTail.last(file("a\nb\nc\n"), 1000)).containsExactly("a", "b", "c");
        assertThat(LogTail.last(file("a\nb\nc"), 1000)).containsExactly("a", "b", "c");
        assertThat(LogTail.last(file(""), 1000)).isEmpty();
    }

    @Test
    void onlyTheLastLinesAreKeptWithOrWithoutAFinalLineEnd() throws Exception {
        assertThat(LogTail.last(file(lines(1, 5000, "\n")), 1000)).hasSize(1000).startsWith("line 4001").endsWith("line 5000");
        String noEnd = lines(1, 5000, "\n");
        assertThat(LogTail.last(file(noEnd.substring(0, noEnd.length() - 1)), 3)).containsExactly("line 4998", "line 4999", "line 5000");
        assertThat(LogTail.last(file(lines(1, 10, "\r\n")), 2)).containsExactly("line 9", "line 10");
    }

    @Test
    void aBlockBoundaryInsideALineKeepsTheLineWhole() throws Exception {
        String big = "x".repeat(100_000) + "\n" + lines(1, 3, "\n");
        assertThat(LogTail.last(file(big), 4)).hasSize(4).last().isEqualTo("line 3");
        assertThat(LogTail.last(file(big), 4).get(0)).hasSize(2000 + 3);
    }

    @Test
    void aFileLargerThanTheWindowLeavesOutTheCutFirstLine() throws Exception {
        // lines of 100 bytes: the 2 MB window starts inside one of them
        String row = "y".repeat(99) + "\n";
        Path f = file(row.repeat((LogTail.MAX_BYTES / 100) + 50) + "last\n");
        List<String> got = LogTail.last(f, Integer.MAX_VALUE);
        assertThat(got).allMatch(l -> l.equals("y".repeat(99)) || l.equals("last"));
        assertThat(got).last().isEqualTo("last");
    }
}
