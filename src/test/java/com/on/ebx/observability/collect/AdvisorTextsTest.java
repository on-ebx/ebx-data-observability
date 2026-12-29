package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The screens show the advice in the chosen language by matching its English text with messages.properties (whole, or
 * with {0}, {1} where a value goes). Every sentence Advisor writes must so have its translation, in all three languages.
 */
class AdvisorTextsTest {

    private static final String ERROR = "Connection refused";

    private static Properties load(String name) throws IOException {
        Properties p = new Properties();
        try (InputStream in = AdvisorTextsTest.class.getResourceAsStream("/static/i18n/" + name)) {
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return p;
    }

    /** True when the screens would translate this text: an English text, whole or as a pattern with values. */
    private static boolean translated(String text, Properties en) {
        for (String v : en.stringPropertyNames().stream().filter(k -> k.startsWith("ui.")).map(en::getProperty).toList()) {
            v = v.trim();
            if (v.equals(text)) {
                return true;
            }
            if (v.matches(".*\\{\\d}.*")) {
                StringBuilder re = new StringBuilder("^");
                for (String part : v.split("\\{\\d}", -1)) {
                    re.append(Pattern.quote(part)).append("(.+?)");
                }
                re.setLength(re.length() - "(.+?)".length());
                if (Pattern.compile(re.append('$').toString()).matcher(text).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ObsConfig cfg() throws IOException {
        return ConfigService.bind(String.join("\n",
                "obs.instances[0].id=ft",
                "obs.instances[0].base-url=http://localhost:8080",
                "obs.instances[0].user=obs-reader",
                "obs.instances[0].slow-threshold=100ms",
                "obs.instances[0].logs=shared-folder",
                "obs.instances[0].log-dir=/no/such/folder",
                "obs.instances[0].server.log-dir=/no/such/server/folder", ""));
    }

    @Test
    void everySentenceOfTheAdviceIsTranslated() throws Exception {
        Properties en = load("messages.properties");
        List<Snapshot.Advice> all = new ArrayList<>();
        for (String server : List.of("tomcat", "jboss", "liberty")) {
            ObsConfig cfg = cfg();
            ObsConfig.Instance in = cfg.getInstances().get(0);
            for (Snapshot.Health h : List.of(new Snapshot.Health("UNREACHABLE", 0, 0, ERROR), new Snapshot.Health("DOWN", 503, 5, "HTTP 503"),
                    new Snapshot.Health("DOWN", 404, 5, "HTTP 404"), new Snapshot.Health("UP", 200, 500, null),
                    new Snapshot.Health(Probes.STARTING, 0, 0, "EBX is starting: its JVM started 40 s ago (allowed: 10 min, obs.thresholds.startup-grace)"),
                    new Snapshot.Health(Probes.STANDBY, 200, 5, Probes.DR_STANDBY))) {
                Snapshot s = new Snapshot();
                s.setAppServer(server);
                s.setHealth(h);
                s.setDatabase(new Snapshot.Database("DOWN", "postgresql", 0, ERROR));
                s.setJvm(new Snapshot.Jvm("OK", 900d, 1000d, 90d, 95d, 50d, 40d, 10L, 200, 2, 10d, 100L, 190, 200, false, null));
                s.setTomcat(new Snapshot.Tomcat(true, 0, 0, 100, 7, 0, 5d, null));
                s.setChecks(new ArrayList<>(List.of(
                        new Snapshot.TableCheck("ds/d/root/T", "ds", "d", "/root/T", null, null, false, null, null, "ERROR", "HTTP 401 (Unauthorized)"),
                        new Snapshot.TableCheck("ds/d/root/U", "ds", "d", "/root/U", 10L, 90000L, false, 3600L, null, "STALE", null),
                        new Snapshot.TableCheck("ds/d/root/V", "ds", "d", "/root/V", 10L, 60L, false, null, 500d, "LOW", null),
                        new Snapshot.TableCheck("ds/d/root/W", "ds", "d", "/root/W", 10L, 60L, false, null, null, "HIGH", null))));
                s.setDataNote("Data health is checked on the active EBX: this DR environment is in standby.");
                s.setDisks(List.of(
                        new Snapshot.Disk(DiskProbe.LOGS, "OK", 1000L, 50L, 95d, 1d, 1d, null, true, null, 0),
                        new Snapshot.Disk("repository", "OK", 1000L, 100L, 91d, 1d, 1d, null, true, null, 0),
                        new Snapshot.Disk(DiskProbe.LOGS, "OK", 1000L, 900L, 10d, 9d, 90d, null, true, null, 4),
                        new Snapshot.Disk("repository", "OK", 1000L, 900L, 10d, 9d, 90d, null, true, null, 4),
                        new Snapshot.Disk(DiskProbe.LOGS, "ERROR", null, null, null, null, null, null, true, "access denied", 0),
                        new Snapshot.Disk("repository", "ERROR", null, null, null, null, null, null, true, "access denied", 0)));
                Map<String, Long> timings = new LinkedHashMap<>();
                timings.put("Repository database", 25_000L);
                s.setTimings(timings);
                all.addAll(Advisor.advise(cfg, in, s));
                // threads: not looked at (read-only JMX user, or an error), one or many stuck; the memory forecast is never advice
                Snapshot.Stuck stuck = new Snapshot.Stuck("http-nio-8080-exec-1", "request", 400, "database", null, "com.acme.X.run(X.java:1)", null, List.of());
                for (Snapshot.Threads tr : List.of(Snapshot.Threads.notChecked("readonly", null), Snapshot.Threads.notChecked("error", null),
                        new Snapshot.Threads(true, null, 7, "java.lang.Object@1", "ebx-scheduler-worker-1", 7, List.of(stuck), List.of(), List.of(), 0, null),
                        new Snapshot.Threads(true, null, 0, null, null, 0, Collections.nCopies(12, stuck), List.of(), List.of(), 0, null))) {
                    s.setThreads(tr);
                    s.setHeapForecast(new Snapshot.HeapForecast("RISING", 3.5, 2.0, 80.0, 90));
                    all.addAll(Advisor.advise(cfg, in, s));
                }
                // the database connections: every suggestion, with and without a pool
                Snapshot.Pool poor = new Snapshot.Pool(40, 2, 40, 0, 40, -1L, false, false);
                Snapshot.Pool big = new Snapshot.Pool(4, 6, 100, 0, 10, 30_000L, true, true);
                Snapshot.Sessions busyDb = new Snapshot.Sessions("OK", 30, 20, 9, 2, 7200L, 1500L, "ebx-01", 190, 200, java.util.Map.of(), null);
                Snapshot.Sessions noHost = new Snapshot.Sessions("OK", 1, 6, 6, 1, 7200L, 1500L, null, 10, 200, java.util.Map.of(), null);
                List<Double> peaks = java.util.Arrays.asList(null, null, 9.0, 12.0, 8.0, 11.0, 10.0);
                for (String product : List.of("postgresql", "oracle", "h2")) {
                    s.setConnections(new Snapshot.Connections("direct", List.of(
                            new Snapshot.DataSourceUse("ebx.properties", true, null, noHost, null, product, List.of(), 0, 0),
                            new Snapshot.DataSourceUse("jdbc/A", false, poor, busyDb, null, product, peaks, 5, 12),
                            new Snapshot.DataSourceUse("jdbc/B", false, big, Snapshot.Sessions.failed("NOT_CHECKED", DbSessions.grant("jdbc:" + product + ":x")),
                                    null, product, peaks, 5, 0)), 3, null, null));
                    all.addAll(Advisor.advise(cfg, in, s));
                }
                s.setConnections(null);
                s.setThreads(null);
                s.setHeapForecast(null);
                for (String st : List.of("WARNING", "EXPIRED", "MISSING")) {
                    s.setEbx(new Snapshot.Ebx(new Snapshot.License(st, "Trial", "2026-12-20", 15L, null), null));
                    all.addAll(Advisor.advise(cfg, in, s));
                }
                s.setDatabase(new Snapshot.Database("UP", "postgresql", 99_999, null));
                all.addAll(Advisor.advise(cfg, in, s));
            }
        }
        // the fixes chosen from the error text
        ObsConfig.Instance in = cfg().getInstances().get(0);
        List<String> texts = new ArrayList<>();
        for (String url : List.of("jdbc:postgresql:x", "jdbc:oracle:x", "jdbc:sqlserver:x", "jdbc:h2:x")) {
            texts.add(DbSessions.grant(url));
        }
        for (String e : List.of("Connection refused", "Connection is broken", "Database may be already in use: locked", "password authentication failed",
                "timed out", "something else")) {
            texts.add(Advisor.databaseFix("h2", e));
            texts.add(Advisor.databaseFix("postgresql", e));
        }
        for (AppServer server : AppServer.values()) {
            for (String e : List.of("no client jar", "Attach API not available", "no local Java process", "Connection refused", "bad credentials", "other")) {
                texts.add(Advisor.jmxFix(in, server, e));
            }
        }
        for (String e : List.of("HTTP 404", "HTTP 403", "HTTP 500")) {
            texts.add(Advisor.dataFix(e));
        }
        texts.add(Advisor.human(null));
        texts.add(Advisor.human(300_000L));
        // a held-back processor, on Windows and by the BIOS on Linux
        for (Snapshot.Cpu cpu : List.of(new Snapshot.Cpu("x", null, 2600, 800, 800, "windows", 0L),
                new Snapshot.Cpu("x @ 2.40GHz", 2.4, null, null, 1200, "bios", 0L))) {
            Advisor.cpuAdvice(new Snapshot.Platform(null, null, null, null, null, null, null, null, null, null, null, null, null,
                    null, null, null, null, cpu), all);
        }
        for (Snapshot.Advice a : all) {
            texts.add(a.reason());
            texts.add(a.fix());
        }
        // texts from elsewhere (an error EBX or the database gave) are shown as they are
        Set<String> missing = new TreeSet<>();
        for (String t : texts) {
            if (t != null && !t.equals(ERROR) && !t.startsWith("HTTP ") && !translated(t, en)) {
                missing.add(t);
            }
        }
        assertThat(all).hasSizeGreaterThan(60);
        assertThat(missing).as("advice texts without a translation key in messages.properties").isEmpty();
    }

    @Test
    void theThreeLanguagesHaveTheSameKeys() throws Exception {
        Set<String> en = load("messages.properties").stringPropertyNames();
        assertThat(load("messages_fr.properties").stringPropertyNames()).isEqualTo(en);
        assertThat(load("messages_es.properties").stringPropertyNames()).isEqualTo(en);
    }
}
