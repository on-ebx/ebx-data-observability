package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Single sign-on state shared by the sign-in pieces: the identity provider loaded when the service started (the
 * settings it was loaded with, as a fingerprint), the latest test sign-in, and the latest test of a built-in sign-in.
 * Single sign-on can be switched on only after a test sign-in that went through with the identity provider settings now
 * loaded, and off only after a built-in administrator sign-in was tested (or by an administrator signed in that way).
 */
@Component
public class SsoState {

    /** One test sign-in: who came back, with what, and what role they would get. */
    public record Test(Instant at, boolean ok, String user, String email, List<String> groups, List<String> roles, String reason,
                       Map<String, String> attributes, String error, String fingerprint, String type) { }

    // what this run loaded: set once at start by the security configuration, read by every request
    private volatile String runningType = "none";
    private volatile String runningFingerprint = "";
    private volatile boolean started;
    private volatile Test last;

    /** Called once at start with the settings the identity provider is loaded with. */
    void started(ObsConfig.Sso sso) {
        runningType = sso.effectiveType();
        runningFingerprint = fingerprint(sso);
        started = true;
    }

    /** The single sign-on this run started with: none, oidc or saml2 (changes apply at the next start). */
    public String running() {
        return runningType;
    }

    public String runningFingerprint() {
        return runningFingerprint;
    }

    /** True when the provider settings in the file are the ones loaded at start (no restart needed to test them). */
    public boolean loaded(ObsConfig.Sso saved) {
        if (!started) {
            return true;   // not known yet (start-up)
        }
        return saved.configured() && runningType.equals(saved.effectiveType()) && runningFingerprint.equals(fingerprint(saved));
    }

    /** Single sign-on is switched on in the file and its provider is loaded: sign-ins go through it. */
    public boolean active(ObsConfig.Sso saved) {
        return saved.active() && runningType.equals(saved.effectiveType());
    }

    /** The provider settings that need a restart when they change (not the roles, not on/off). */
    public static String fingerprint(ObsConfig.Sso s) {
        StringBuilder b = new StringBuilder(s.effectiveType());
        if ("oidc".equals(s.effectiveType())) {
            ObsConfig.Oidc o = s.getOidc();
            b.append('|').append(o.getIssuerUri()).append('|').append(o.getClientId()).append('|').append(o.getClientSecret())
                    .append('|').append(o.getScopes()).append('|').append(o.getUsernameClaim());
        } else if ("saml2".equals(s.effectiveType())) {
            ObsConfig.Saml2 sa = s.getSaml2();
            b.append('|').append(sa.getIdpMetadataUri()).append('|').append(sa.getEntityId()).append('|').append(sa.getSigningKeyFile())
                    .append('|').append(sa.getSigningCertificateFile());
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b.toString().getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        } catch (Exception e) {
            return Integer.toHexString(b.toString().hashCode());
        }
    }

    public Test last() {
        return last;
    }

    void record(Test t) {
        last = t;
    }

    /** A built-in sign-in an administrator tested before switching single sign-on off: who, when, and whether it worked. */
    public record DirectTest(Instant at, boolean ok, String user, String reason) { }

    /** How long a working test of a built-in sign-in allows switching single sign-on off. */
    static final Duration DIRECT_TEST_VALID = Duration.ofMinutes(30);

    private volatile DirectTest lastDirect;

    public DirectTest lastDirect() {
        return lastDirect;
    }

    void recordDirect(DirectTest t) {
        lastDirect = t;
    }

    /** A built-in administrator sign-in was tested and worked in the last 30 minutes. */
    public boolean directTested() {
        DirectTest t = lastDirect;
        return t != null && t.ok() && t.at().isAfter(Instant.now().minus(DIRECT_TEST_VALID));
    }

    /** The latest test went through with the provider loaded now. */
    public boolean tested() {
        Test t = last;
        return t != null && t.ok() && runningFingerprint.equals(t.fingerprint());
    }
}
