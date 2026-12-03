package com.on.ebx.observability.full;

import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.collect.Snapshot;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Entry point of the Full edition. The collector calls it only when
 * obs.edition=full; everything it does is configured under obs.full.*.
 */
@Component
public class FullEdition {

    private record Cached(Snapshot.DeepDatabase value, long at) { }
    private record Reclaimed(Snapshot.Reclaim value, long at) { }

    private final DeepDatabaseProbe deepDatabase;
    private final ArchiveService archive;
    private final ObsStore store;
    private final Map<String, Cached> deepCache = new ConcurrentHashMap<>();
    private final Map<String, Reclaimed> reclaimCache = new ConcurrentHashMap<>();

    public FullEdition(DeepDatabaseProbe deepDatabase, ArchiveService archive, ObsStore store) {
        this.deepDatabase = deepDatabase;
        this.archive = archive;
        this.store = store;
    }

    /** Per environment, during its collection. */
    public void collect(ObsConfig cfg, ObsConfig.Instance in, Snapshot s, List<AlertEngine.Candidate> extra) {
        ObsConfig.FullDatabase fd = cfg.getFull().getDatabase();
        if (fd.isEnabled() && ObsConfig.databaseMonitored(in) && "UP".equals(s.getDatabase().status())) {
            Cached c = deepCache.get(in.getId());
            long now = System.currentTimeMillis();
            if (c == null || now - c.at() >= fd.getInterval().toMillis()) {
                Snapshot.DeepDatabase d = deepDatabase.check(cfg, in);
                c = new Cached(d, now);
                deepCache.put(in.getId(), c);
                if (d != null && "OK".equals(d.status())) {
                    sample(in, "db_connections", d.connections());
                    sample(in, "db_long_queries", d.longQueries());
                    sample(in, "db_blocked_sessions", d.blockedSessions());
                    if (d.sizeMb() != null) {
                        store.sample(in.getId(), "db_size_mb", null, d.sizeMb());
                    }
                }
            }
            s.setDeepDatabase(c.value());
            // space the database could give back: a heavier read of its statistics, so once an hour by default
            Reclaimed r = reclaimCache.get(in.getId());
            Duration every = fd.getReclaimInterval() == null ? Duration.ofHours(1) : fd.getReclaimInterval();
            if (r == null || now - r.at() >= every.toMillis()) {
                Snapshot.Reclaim rc = deepDatabase.reclaim(in);
                r = new Reclaimed(rc, now);
                reclaimCache.put(in.getId(), r);
                if (rc != null && rc.reclaimableMb() != null) {
                    store.sample(in.getId(), "db_reclaimable_mb", null, rc.reclaimableMb());
                }
            }
            s.setReclaim(r.value());
        }
    }

    /** Once per cycle, after every environment was checked. */
    public void afterCycle(ObsConfig cfg, Map<String, Snapshot> latest) {
        archive.maybeRun(cfg);
    }

    /** Status of each Full feature, for the Configuration screen. */
    public Map<String, Object> status(ObsConfig cfg) {
        ObsConfig.Full f = cfg.getFull();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("active", cfg.isFullEdition());
        m.put("deepDatabaseChecks", f.getDatabase().isEnabled() ? "on, every " + f.getDatabase().getInterval().toMinutes() + " min" : "off");
        m.put("archive", f.getArchive().isEnabled() ? f.getArchive().getUrl() + " - " + archive.lastResult() : "off");
        m.put("oncall", f.getOncall().getProvider() + " (environments: " + f.getOncall().getEnvironments() + ")");
        boolean dd = f.getIntegrations().getDatadogApiKey() != null && !f.getIntegrations().getDatadogApiKey().isBlank();
        boolean sp = f.getIntegrations().getSplunkHecUrl() != null && !f.getIntegrations().getSplunkHecUrl().isBlank();
        m.put("integrations", (dd ? "Datadog events " : "") + (sp ? "Splunk HEC" : "") + (!dd && !sp ? "none" : ""));
        return m;
    }

    private void sample(ObsConfig.Instance in, String metric, Integer v) {
        if (v != null) {
            store.sample(in.getId(), metric, null, v);
        }
    }
}
