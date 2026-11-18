package com.on.ebx.observability.failover;

import com.on.ebx.observability.config.ObsConfig;

import java.util.ArrayList;
import java.util.List;

/**
 * The hot standby of one environment: its address, the main EBX's activation key, and whether it is activated
 * automatically (obs.instances[n].standby.trigger=automatic) or only with Activate now (manual, the default).
 *
 * <p>Each environment's own standby (obs.instances[n].standby.*) comes first. The older single-environment
 * settings (obs.failover.instance with standby or standby-url, and activation-key) still work for the
 * environment they name until the Failover tab is saved once, which moves them to that environment.
 */
public record FailoverPlan(String mainId, String address, String activationKey, boolean automatic, boolean legacy, String tlsCertificate) {

    /** A standby without a certificate setting of its own (Java's trust store decides). */
    public FailoverPlan(String mainId, String address, String activationKey, boolean automatic, boolean legacy) {
        this(mainId, address, activationKey, automatic, legacy, null);
    }

    /** True when an administrator chose to accept any HTTPS certificate from this standby (not checked). */
    public boolean anyCertificate() {
        return com.on.ebx.observability.ebx.EbxTls.ANY.equalsIgnoreCase(tlsCertificate);
    }

    public static List<FailoverPlan> all(ObsConfig cfg) {
        List<FailoverPlan> out = new ArrayList<>();
        for (ObsConfig.Instance in : cfg.getInstances()) {
            FailoverPlan p = of(cfg, in.getId());
            if (p != null) {
                out.add(p);
            }
        }
        return out;
    }

    /** The standby of one environment, or null when it has none. */
    public static FailoverPlan of(ObsConfig cfg, String mainId) {
        ObsConfig.Instance in = mainId == null ? null : cfg.findInstance(mainId);
        if (in == null) {
            return null;
        }
        ObsConfig.Standby s = in.getStandby();
        if (s != null && s.configured()) {
            String addr = toAddress(s.getUrl());
            boolean https = addr != null && addr.toLowerCase(java.util.Locale.ROOT).startsWith("https:");
            return new FailoverPlan(in.getId(), addr, s.getActivationKey(), s.automatic(), false, https ? s.getTlsCertificate() : null);
        }
        ObsConfig.Failover f = cfg.getFailover();
        if (f.getInstance() != null && f.getInstance().equalsIgnoreCase(in.getId())) {
            String legacy = f.getStandbyUrl() != null && !f.getStandbyUrl().isBlank() ? f.getStandbyUrl()
                    : f.getStandby() != null && cfg.findInstance(f.getStandby()) != null ? cfg.findInstance(f.getStandby()).getBaseUrl() : null;
            // the older settings were automatic whenever obs.failover.enabled was on
            return new FailoverPlan(in.getId(), toAddress(legacy), f.getActivationKey(), f.isEnabled(), true);
        }
        return null;
    }

    /** "http://h:8080/ebx/?activationKeyFromStandbyMode=..." or "http://h:8080/" -> "http://h:8080" */
    public static String toAddress(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String u = url.trim();
        int q = u.indexOf('?');
        if (q >= 0) {
            u = u.substring(0, q);
        }
        return StandbyClient.trimEbx(u);
    }
}
