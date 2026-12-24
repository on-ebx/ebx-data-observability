package com.on.ebx.observability;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.Socket;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The control panel of {@code tools/control-panel}: it compiles for Java 17 without warnings, shows the state the
 * status script gives, runs a button's script and shows its output, and refuses what does not come from its own page
 * (another host name, a changing call without its header, another site's origin). It runs against a fake project
 * folder whose scripts only print, never against a real service.
 */
class ControlPanelToolTest {

    private static final Path TOOL = Path.of("tools", "control-panel");
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");

    @TempDir
    Path temp;

    private Object panel;
    private int port;

    @BeforeEach
    void startPanel() throws Exception {
        Path project = fakeProject(temp.resolve("project"));
        Path pages = temp.resolve("pages");
        Files.createDirectories(pages);
        for (String f : List.of("index.html", "panel.js", "panel.css")) Files.copy(TOOL.resolve(f), pages.resolve(f));
        panel = constructor().newInstance(project, pages, 0);
        panel.getClass().getMethod("start").invoke(panel);
        port = (int) panel.getClass().getMethod("port").invoke(panel);
    }

    @AfterEach
    void stopPanel() throws Exception {
        if (panel != null) panel.getClass().getMethod("stop").invoke(panel);
    }

    @Test
    void servesThePageWithAStrictContentPolicy() throws IOException {
        String r = request("GET", "/", "localhost:" + port, null, null);
        assertThat(r).startsWith("HTTP/1.1 200").contains("panel.js").contains("default-src 'self'");
        assertThat(r).doesNotContain("<script>").doesNotContain(" onclick=");
    }

    @Test
    void showsTheStateGivenByTheStatusScript() throws IOException {
        String r = request("GET", "/api/status", "localhost:" + port, null, null);
        assertThat(r).startsWith("HTTP/1.1 200").contains("\"state\":\"running\"")
                .contains("\"pid\":\"" + ProcessHandle.current().pid() + "\"").contains("\"health\":\"200\"")
                .contains("\"port\":\"48123\"");
    }

    @Test
    void refusesAnotherHostName() throws IOException {
        assertThat(request("GET", "/api/status", "attacker.example:" + port, null, null)).startsWith("HTTP/1.1 403");
    }

    @Test
    void refusesChangingCallsThatDoNotComeFromItsPage() throws IOException {
        String host = "localhost:" + port;
        assertThat(request("POST", "/api/stop", host, null, null)).startsWith("HTTP/1.1 403");
        assertThat(request("POST", "/api/stop", host, "1", "https://attacker.example")).startsWith("HTTP/1.1 403");
        assertThat(request("GET", "/api/stop", host, "1", null)).startsWith("HTTP/1.1 404");
        assertThat(request("POST", "/api/format-disk", host, "1", "http://" + host)).startsWith("HTTP/1.1 404");
    }

    @Test
    void runsTheScriptOfAButtonAndShowsItsOutput() throws Exception {
        String host = "localhost:" + port;
        assertThat(request("POST", "/api/start", host, "1", "http://" + host)).startsWith("HTTP/1.1 202");
        String status = "";
        for (int i = 0; i < 100 && !status.contains("\"lastExit\":0"); i++) {
            Thread.sleep(100);
            status = request("GET", "/api/status", host, null, null);
        }
        assertThat(status).contains("\"lastAction\":\"start\"").contains("\"lastExit\":0")
                .contains("started --no-browser").contains("\"busy\":null");
    }

    @Test
    void refusesAFolderThatIsNotTheProject() throws Exception {
        Path empty = Files.createDirectories(temp.resolve("empty"));
        Object other = constructor().newInstance(empty, empty, 0);
        assertThatThrownBy(() -> {
            try {
                other.getClass().getMethod("start").invoke(other);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Not an ebx-data-observability project");
    }

    /**
     * Compiles the tool for Java 17 with every warning as an error, and returns its constructor. It is compiled on
     * its own (an empty class path): the tool needs nothing else, and the test's class path may name jars that do
     * not exist, which javac would report as warnings.
     */
    private Constructor<?> constructor() throws IOException, ClassNotFoundException, NoSuchMethodException {
        Path classes = Files.createDirectories(temp.resolve("classes"));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int rc = javac.run(null, null, errors, "--release", "17", "-Xlint:all,-path", "-Werror", "-classpath", classes.toString(),
                "-d", classes.toString(), TOOL.resolve("ControlPanel.java").toString());
        assertThat(rc).as(errors.toString(StandardCharsets.UTF_8)).isZero();
        @SuppressWarnings("resource") // the loader stays open while the panel's threads may still load classes
        URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader());
        return loader.loadClass("ControlPanel").getConstructor(Path.class, Path.class, int.class);
    }

    /** A project folder with status and start scripts that only print, for Windows and for the others. */
    private static Path fakeProject(Path root) throws IOException {
        Files.createDirectories(root.resolve("scripts"));
        Files.createDirectories(root.resolve("launch"));
        Files.writeString(root.resolve("launch/start-options.properties"), "port=48123\nhome=observability-data\n");
        String line = "Running (PID " + ProcessHandle.current().pid() + "): http://localhost:48123/ebx-observability/   health: 200";
        if (WINDOWS) {
            Files.writeString(root.resolve("scripts/status.cmd"), "@echo " + line.replace("(", "^(").replace(")", "^)")
                    + "\r\n@exit /b 0\r\n");
            Files.writeString(root.resolve("scripts/start.cmd"), "@echo started %*\r\n@exit /b 0\r\n");
        } else {
            Files.writeString(root.resolve("scripts/status.sh"), "echo '" + line + "'\nexit 0\n");
            Files.writeString(root.resolve("scripts/start.sh"), "echo started \"$@\"\nexit 0\n");
        }
        return root;
    }

    /** One HTTP request over a plain socket, so that the Host and Origin headers can be set freely. */
    private String request(String method, String path, String host, String panelHeader, String origin) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(10_000);
            StringBuilder req = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: " + host + "\r\n");
            if (panelHeader != null) req.append("X-Control-Panel: ").append(panelHeader).append("\r\n");
            if (origin != null) req.append("Origin: ").append(origin).append("\r\n");
            req.append("Content-Length: 0\r\nConnection: close\r\n\r\n");
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            out.flush();
            InputStream in = s.getInputStream();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
