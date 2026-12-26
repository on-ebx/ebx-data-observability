package com.on.ebx.observability.collect;

import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * The Test button of the environment wizard (and of the first-run setup): every part of one environment checked once,
 * before it is saved. Never on a schedule: the EBX user's sign-in is checked here only.
 */
@Service
public class EnvironmentCheck {

    /**
     * What the Test button shows, one line per part; null for a part that was not tried. advice: for each failed part
     * (health, signIn, database, jmx, logs, serverLogs), what it means and what to do, in plain words (TestAdvice).
     */
    public record Result(Snapshot.Health health, Boolean ebx5, Snapshot.SignIn signIn, Snapshot.Database database, String logs,
                         String serverLogs, Snapshot.Jvm jmx, String serverType, String serverName, Map<String, String> advice) {

        Result withAdvice() {
            return new Result(health, ebx5, signIn, database, logs, serverLogs, jmx, serverType, serverName, TestAdvice.of(this));
        }
    }

    private final Probes probes;
    private final LogTailer logs;
    private final JmxProbe jmx;

    public EnvironmentCheck(Probes probes, LogTailer logs, JmxProbe jmx) {
        this.probes = probes;
        this.logs = logs;
        this.jmx = jmx;
    }

    public Result run(ObsConfig.Instance in) {
        if (in.getBaseUrl() == null || in.getBaseUrl().isBlank()) {
            return new Result(new Snapshot.Health("UNREACHABLE", 0, 0, "No URL"), null, null, null, null, null, null, null, null, Map.of());
        }
        Snapshot.Health h = probes.health(in);
        boolean ebx5 = probes.isEbx5(in.getId());
        // the EBX user is needed by data health only
        Snapshot.SignIn signIn = "UP".equals(h.status()) && !ebx5 ? probes.signIn(in) : null;
        String logState = in.getLogDir() == null ? "not configured" : (logs.enabled(in) ? "folder found" : "folder not found: " + in.getLogDir());
        String serverDir = in.getServer().getLogDir();
        String serverLogs = serverDir == null ? "not configured"
                : (logs.serverLogsEnabled(in) ? "folder found" : "folder not found: " + serverDir);
        AppServer server = jmx.server(in);
        return new Result(h, ebx5, signIn, probes.database(in), logState, serverLogs, jmx.enabled(in) ? jmx.read(in) : null,
                server.id(), server.label(), null).withAdvice();
    }
}
