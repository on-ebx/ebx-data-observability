import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Control panel of EBX Observability: a small always-on page on this machine (127.0.0.1 only) with Start, Stop,
 * Restart and Update, so the service can be started and stopped from a browser tab that stays open.
 *
 * <p>It runs the project's own scripts ({@code scripts/status}, {@code start}, {@code stop}, {@code restart}, as
 * {@code .sh} or, on Windows, {@code .cmd}), so it sees and does exactly what they do. No dependencies: run it as a
 * source file, {@code java ControlPanel.java} (Java 17 or later), from its folder.
 *
 * <p>System properties: {@code obs.root} (the project folder; default two folders up from the working folder) and
 * {@code panel.port} (48099). Output of the actions goes to {@code out/action.log} next to this file.
 */
public final class ControlPanel {

    /** Longest time an action (a build with tests, say) may run before it is stopped. */
    static final Duration ACTION_LIMIT = Duration.ofMinutes(30);
    /** How often new commits on GitHub are looked for. */
    static final Duration UPDATE_CHECK_EVERY = Duration.ofMinutes(15);

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win");
    private static final Pattern RUNNING = Pattern.compile("Running \\(PID (\\d+)\\): (\\S+)\\s+health: (\\S*)");
    private static final Map<String, String> PAGE_FILES = Map.of(
            "/", "index.html", "/index.html", "index.html", "/panel.js", "panel.js", "/panel.css", "panel.css");

    private final Path root;
    private final Path panelDir;
    private final int requestedPort;
    private final Map<String, String> actions;
    private final Object lock = new Object();
    private final Deque<String> actionOut = new ArrayDeque<>();
    private HttpServer server;
    private ExecutorService requests;
    private ScheduledExecutorService timer;

    // current or last action, guarded by lock
    private String runningAction;
    private String lastAction;
    private Integer lastExit;
    private Instant actionStarted;
    private Instant actionFinished;

    // status cache and GitHub check, written by one thread at a time
    private volatile Map<String, Object> cached;
    private volatile long cachedAt;
    private volatile Integer behind;
    private volatile List<String> newCommits = List.of();
    private volatile Instant lastFetch;
    private volatile String fetchError;
    private volatile boolean fetching;

    /**
     * A control panel for one project folder.
     *
     * @param root     the ebx-data-observability project folder (holds {@code scripts/})
     * @param panelDir the folder of the page files ({@code index.html}, {@code panel.js}, {@code panel.css})
     * @param port     the port on 127.0.0.1; 0 picks a free one (tests)
     */
    public ControlPanel(Path root, Path panelDir, int port) {
        this.root = root.toAbsolutePath().normalize();
        this.panelDir = panelDir.toAbsolutePath().normalize();
        this.requestedPort = port;
        this.actions = actionCommands();
    }

    /** Starts the panel from the command line; see the class comment for the settings. */
    public static void main(String[] args) throws IOException {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        String r = System.getProperty("obs.root", "");
        Path root = r.isBlank() ? dir.getParent().getParent() : Path.of(r);
        ControlPanel panel = new ControlPanel(root, dir, Integer.getInteger("panel.port", 48099));
        panel.start();
        System.err.println(Instant.now() + " Control panel on http://localhost:" + panel.port() + "/ for " + panel.root);
    }

    /** The commands of the buttons, with the project's own scripts for this system. */
    private static Map<String, String> actionCommands() {
        String ext = WINDOWS ? ".cmd" : ".sh";
        String run = WINDOWS ? "call scripts\\" : "sh scripts/";
        Map<String, String> a = new LinkedHashMap<>();
        a.put("start", run + "start" + ext + " --no-browser");
        a.put("stop", run + "stop" + ext);
        a.put("restart", run + "restart" + ext + " --no-browser");
        a.put("update", "git pull --ff-only origin main && " + run + "restart" + ext + " --no-browser");
        return a;
    }

    /** Opens the port and starts looking for updates; refuses a folder that is not an ebx-data-observability project. */
    public void start() throws IOException {
        if (!Files.isRegularFile(root.resolve(statusScript()))) {
            throw new IllegalArgumentException("Not an ebx-data-observability project folder (no "
                    + statusScript() + "): " + root + ". Set -Dobs.root to the project folder.");
        }
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), requestedPort), 0);
        server.createContext("/", this::handle);
        requests = Executors.newFixedThreadPool(4);
        server.setExecutor(requests);
        server.start();
        timer = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "update-check"));
        timer.scheduleWithFixedDelay(this::checkUpdates, 5, UPDATE_CHECK_EVERY.toSeconds(), TimeUnit.SECONDS);
    }

    /** Closes the port and stops the update check (an action already running finishes on its own). */
    public void stop() {
        if (server != null) server.stop(0);
        if (requests != null) requests.shutdownNow();
        if (timer != null) timer.shutdownNow();
    }

    /** The port the panel listens on. */
    public int port() {
        return server.getAddress().getPort();
    }

    private static String statusScript() {
        return WINDOWS ? "scripts/status.cmd" : "scripts/status.sh";
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    // ---------------------------------------------------------------- HTTP

    /** Serves the page and the API. Only this machine's own page may use it (Host, header and Origin checked). */
    private void handle(HttpExchange ex) throws IOException {
        try {
            String host = String.valueOf(ex.getRequestHeaders().getFirst("Host"));
            if (!host.equals("localhost:" + port()) && !host.equals("127.0.0.1:" + port())) {
                send(ex, 403, "text/plain", "Forbidden: open http://localhost:" + port() + "/");
                return;
            }
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod();
            if (method.equals("GET") && PAGE_FILES.containsKey(path)) {
                String file = PAGE_FILES.get(path);
                send(ex, 200, contentType(file), Files.readString(panelDir.resolve(file)));
            } else if (method.equals("GET") && path.equals("/api/status")) {
                send(ex, 200, "application/json", json(status()));
            } else if (method.equals("POST") && path.startsWith("/api/")) {
                post(ex, path.substring("/api/".length()));
            } else {
                send(ex, 404, "text/plain", "Not found");
            }
        } catch (IOException | RuntimeException e) {
            send(ex, 500, "application/json", json(Map.of("error", String.valueOf(e.getMessage()))));
        } finally {
            ex.close();
        }
    }

    /** A button: starts an action, or the update check. */
    private void post(HttpExchange ex, String name) throws IOException {
        if (!trustedPost(ex)) {
            send(ex, 403, "application/json", json(Map.of("error", "Refused: use the buttons of the control panel page.")));
        } else if (name.equals("check-updates")) {
            daemon(this::checkUpdates, "update-check-now").start();
            send(ex, 202, "application/json", json(Map.of("ok", true)));
        } else if (!actions.containsKey(name)) {
            send(ex, 404, "application/json", json(Map.of("error", "Unknown action: " + name)));
        } else {
            String busy = startAction(name);
            if (busy == null) send(ex, 202, "application/json", json(Map.of("ok", true, "action", name)));
            else send(ex, 409, "application/json", json(Map.of("error", "Wait: " + busy + " is still running.")));
        }
    }

    /** Changing calls only from this page: a header other sites cannot send, and this page's own origin. */
    private boolean trustedPost(HttpExchange ex) {
        if (!"1".equals(ex.getRequestHeaders().getFirst("X-Control-Panel"))) return false;
        String origin = ex.getRequestHeaders().getFirst("Origin");
        return origin == null || origin.equals("http://localhost:" + port()) || origin.equals("http://127.0.0.1:" + port());
    }

    private static String contentType(String file) {
        if (file.endsWith(".js")) return "text/javascript; charset=utf-8";
        if (file.endsWith(".css")) return "text/css; charset=utf-8";
        return "text/html; charset=utf-8";
    }

    private static void send(HttpExchange ex, int code, String type, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("Content-Security-Policy",
                "default-src 'self'; img-src 'self' data:; frame-ancestors 'none'; form-action 'none'; base-uri 'none'");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    // ---------------------------------------------------------------- status

    /** What the page shows; the status script runs at most every 1.5 s whatever the number of open tabs. */
    Map<String, Object> status() {
        Map<String, Object> c = cached;
        if (c == null || System.currentTimeMillis() - cachedAt >= 1500) {
            c = readStatus();
            cached = c;
            cachedAt = System.currentTimeMillis();
        }
        return withAction(c);
    }

    private Map<String, Object> readStatus() {
        Map<String, Object> s = new LinkedHashMap<>();
        Result st = WINDOWS ? run(20, "cmd", "/c", "call scripts\\status.cmd") : run(20, "sh", "scripts/status.sh");
        s.put("state", switch (st.exit) {
            case 0 -> "running";
            case 1 -> "unhealthy";
            case 3 -> "stopped";
            default -> "unknown";
        });
        s.put("statusText", st.out.strip());
        Matcher m = RUNNING.matcher(st.out);
        if (m.find()) {
            s.put("pid", m.group(1));
            s.put("url", m.group(2));
            s.put("health", m.group(3));
            s.put("uptimeSeconds", uptimeSeconds(m.group(1)));
        }
        String settings = lineValue(st.out, "settings:");
        String data = lineValue(st.out, "data:");
        s.put("settings", settings != null ? settings : root.resolve("ebx-data-observability.properties").toString());
        Path dataDir = data != null ? Path.of(data) : root.resolve(option("home", "observability-data"));
        s.put("data", dataDir.toString());
        s.put("port", option("port", "48090"));
        s.put("edition", property(root.resolve("ebx-data-observability.properties"), "obs.edition", "lite"));
        Result git = run(10, "git", "log", "-1", "--format=%h%x09%cI%x09%s");
        if (git.exit == 0 && git.out.contains("\t")) {
            String[] g = git.out.strip().split("\t", 3);
            s.put("commit", g[0]);
            s.put("commitDate", g[1]);
            s.put("commitSubject", g.length > 2 ? g[2] : "");
        }
        s.put("logTail", tail(dataDir.resolve("logs").resolve("console.log"), 30));
        s.put("panelPort", port());
        return s;
    }

    /** Seconds since the process started, from the system (works on Windows, Linux and macOS); null when unknown. */
    private static Long uptimeSeconds(String pid) {
        Optional<Instant> started = ProcessHandle.of(Long.parseLong(pid)).flatMap(p -> p.info().startInstant());
        return started.map(t -> Duration.between(t, Instant.now()).toSeconds()).orElse(null);
    }

    private Map<String, Object> withAction(Map<String, Object> base) {
        Map<String, Object> s = new LinkedHashMap<>(base);
        synchronized (lock) {
            s.put("busy", runningAction);
            s.put("lastAction", lastAction);
            s.put("lastExit", lastExit);
            s.put("actionStarted", text(actionStarted));
            s.put("actionFinished", text(actionFinished));
            s.put("actionOut", new ArrayList<>(actionOut));
        }
        s.put("behind", behind);
        s.put("newCommits", newCommits);
        s.put("lastFetch", text(lastFetch));
        s.put("fetchError", fetchError);
        s.put("fetching", fetching);
        return s;
    }

    private static String text(Instant t) {
        return t == null ? null : t.toString();
    }

    static String lineValue(String out, String key) {
        for (String line : out.split("\n")) {
            String t = line.strip();
            if (t.startsWith(key)) return t.substring(key.length()).strip();
        }
        return null;
    }

    private String option(String key, String dflt) {
        String v = property(root.resolve("launch").resolve("start-options.properties"), key, null);
        return v == null || v.isBlank() ? dflt : v;
    }

    static String property(Path file, String key, String dflt) {
        try {
            for (String line : Files.readAllLines(file)) {
                String t = line.strip();
                int i = t.indexOf('=');
                if (!t.startsWith("#") && i > 0 && t.substring(0, i).strip().equals(key)) return t.substring(i + 1).strip();
            }
        } catch (IOException e) {
            return dflt;
        }
        return dflt;
    }

    /** The last lines of a file, reading at most its last 24 KB. */
    static List<String> tail(Path file, int lines) {
        List<String> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) return out;
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            long len = f.length();
            int n = (int) Math.min(len, 24 * 1024);
            byte[] b = new byte[n];
            f.seek(len - n);
            f.readFully(b);
            String[] all = new String(b, StandardCharsets.UTF_8).split("\r?\n");
            for (int i = Math.max(n == len ? 0 : 1, all.length - lines); i < all.length; i++) out.add(all[i]);
        } catch (IOException e) {
            out.add("(cannot read " + file + ": " + e.getMessage() + ")");
        }
        return out;
    }

    // ---------------------------------------------------------------- actions

    /** Starts an action in the background; returns null, or the name of the action that still runs. */
    String startAction(String name) {
        synchronized (lock) {
            if (runningAction != null) return runningAction;
            runningAction = name;
            lastAction = name;
            lastExit = null;
            actionStarted = Instant.now();
            actionFinished = null;
            actionOut.clear();
        }
        cachedAt = 0;
        daemon(() -> runAction(name), "action-" + name).start();
        return null;
    }

    private void runAction(String name) {
        int exit = -1;
        Path log = panelDir.resolve("out").resolve("action.log");
        try {
            Files.createDirectories(log.getParent());
            Files.writeString(log, Instant.now() + " " + name + System.lineSeparator());
            List<String> cmd = WINDOWS ? List.of("cmd", "/c", actions.get(name)) : List.of("/bin/sh", "-c", actions.get(name));
            Process p = process(cmd).start();
            try (BufferedReader rd = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line = rd.readLine(); line != null; line = rd.readLine()) {
                    addOut(line);
                    Files.writeString(log, line + System.lineSeparator(), StandardOpenOption.APPEND);
                }
            }
            if (p.waitFor(ACTION_LIMIT.toMinutes(), TimeUnit.MINUTES)) {
                exit = p.exitValue();
            } else {
                p.destroyForcibly();
                addOut("Stopped after " + ACTION_LIMIT.toMinutes() + " minutes without an end.");
            }
        } catch (IOException e) {
            addOut("Could not run " + name + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            addOut(name + " was interrupted.");
        } finally {
            synchronized (lock) {
                runningAction = null;
                lastExit = exit;
                actionFinished = Instant.now();
            }
            cachedAt = 0;
        }
        if (name.equals("update")) checkUpdates();
    }

    private void addOut(String line) {
        synchronized (lock) {
            actionOut.addLast(line);
            while (actionOut.size() > 400) actionOut.removeFirst();
        }
    }

    // ---------------------------------------------------------------- GitHub

    /** Looks for new commits on origin/main (git fetch, bounded); the page offers Update and restart when there are. */
    void checkUpdates() {
        if (fetching) return;
        fetching = true;
        try {
            Result f = run(90, "git", "fetch", "-q", "origin", "main");
            if (f.exit != 0) {
                fetchError = f.out.isBlank() ? "git fetch failed (exit " + f.exit + ")" : f.out.strip();
            } else {
                fetchError = null;
                Result c = run(10, "git", "rev-list", "--count", "HEAD..origin/main");
                behind = c.exit == 0 ? Integer.valueOf(c.out.strip()) : null;
                Result l = run(10, "git", "log", "--format=%h %s", "-n", "15", "HEAD..origin/main");
                newCommits = l.exit == 0 && !l.out.isBlank() ? List.of(l.out.strip().split("\n")) : List.of();
            }
            lastFetch = Instant.now();
        } finally {
            fetching = false;
        }
    }

    // ---------------------------------------------------------------- helpers

    /** Exit code and output of a command. */
    record Result(int exit, String out) {
    }

    /** A process in the project folder, without input, with Homebrew and the usual folders on its PATH. */
    private ProcessBuilder process(List<String> cmd) {
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(root.toFile()).redirectErrorStream(true)
                .redirectInput(ProcessBuilder.Redirect.from(new File(WINDOWS ? "NUL" : "/dev/null")));
        if (!WINDOWS) {
            String path = System.getenv().getOrDefault("PATH", "");
            pb.environment().put("PATH", "/opt/homebrew/bin:/opt/homebrew/sbin:/usr/local/bin:" + path + ":/usr/bin:/bin:/usr/sbin:/sbin");
        }
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        return pb;
    }

    /** Runs a short command with a time limit; never waits for ever, even when the command does. */
    private Result run(int timeoutSeconds, String... cmd) {
        try {
            Process p = process(List.of(cmd)).start();
            CompletableFuture<byte[]> out = CompletableFuture.supplyAsync(() -> {
                try {
                    return p.getInputStream().readAllBytes();
                } catch (IOException e) {
                    return new byte[0];
                }
            });
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return new Result(-1, String.join(" ", cmd) + " gave no answer within " + timeoutSeconds + " s");
            }
            return new Result(p.exitValue(), new String(out.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, "interrupted");
        } catch (Exception e) {
            return new Result(-1, String.join(" ", cmd) + ": " + e.getMessage());
        }
    }

    /** JSON for maps, lists, strings, numbers, booleans and null. */
    static String json(Object o) {
        StringBuilder sb = new StringBuilder();
        write(sb, o);
        return sb.toString();
    }

    private static void write(StringBuilder sb, Object o) {
        if (o == null) {
            sb.append("null");
        } else if (o instanceof Number || o instanceof Boolean) {
            sb.append(o);
        } else if (o instanceof Map<?, ?> m) {
            sb.append('{');
            String sep = "";
            for (Map.Entry<?, ?> e : m.entrySet()) {
                sb.append(sep);
                sep = ",";
                quote(sb, String.valueOf(e.getKey()));
                sb.append(':');
                write(sb, e.getValue());
            }
            sb.append('}');
        } else if (o instanceof Iterable<?> it) {
            sb.append('[');
            String sep = "";
            for (Object v : it) {
                sb.append(sep);
                sep = ",";
                write(sb, v);
            }
            sb.append(']');
        } else {
            quote(sb, o.toString());
        }
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '<' -> sb.append("\\u003c");
                default -> {
                    if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch));
                    else sb.append(ch);
                }
            }
        }
        sb.append('"');
    }
}
