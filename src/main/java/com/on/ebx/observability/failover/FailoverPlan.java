package com.on.ebx.observability.failover;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.ebx.EbxTls;

import java.util.Locale;

/**
 * The hot standby of one environment: its address, the main EBX's activation key, and whether it is activated
 * automatically (obs.instances[n].standby.trigger=automatic) or only with Activate now (manual, the default).
 * Set per environment: obs.instances[n].standby.*.
 */
public record FailoverPlan(String mainId, String address, String activationKey, boolean automatic, String tlsCertificate) {

    /** True when an administrator chose to accept any HTTPS certificate from this standby (not checked). */
    public boolean anyCertificate() {
        return EbxTls.ANY.equalsIgnoreCase(tlsCertificate);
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
            boolean https = addr != null && addr.toLowerCase(Locale.ROOT).startsWith("https:");
            return new FailoverPlan(in.getId(), addr, s.getActivationKey(), s.automatic(), https ? s.getTlsCertificate() : null);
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
