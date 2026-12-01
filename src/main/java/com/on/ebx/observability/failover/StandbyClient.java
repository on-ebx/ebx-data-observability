package com.on.ebx.observability.failover;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.ebx.EbxClient;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The HTTP requests EBX offers for failover with hot standby (EBX administration guide, "Repository administration":
 * "Failover with hot standby" and "Repository status information and logs"), the same ones an administrator sends with curl:
 * <pre>
 *   curl "http://standby:8080/ebx/?repositoryInformationRequest=state"             D, O, S or N
 *   curl "http://standby:8080/ebx/?repositoryInformationRequest=heart_beat_count"  contacts with the repository
 *   curl "http://standby:8080/ebx/?repositoryInformationRequest=info"              registration details (free text)
 *   curl "http://standby:8080/ebx/?activationKeyFromStandbyMode=&lt;activation key&gt;"     take over the repository
 * </pre>
 * States: D stopped, O owns the repository (up), S started in failover standby mode and waiting (ready to be
 * activated), N tried to take the repository but another EBX holds it.
 * The activation key is ebx.repository.ownership.activationkey of the main EBX. It is never logged or shown:
 * every text that leaves this class has it masked.
 */
@Component
public class StandbyClient {

    /** What {@code ?repositoryInformationRequest} says about an EBX. */
    /** details = the standby's own words from ?repositoryInformationRequest=info (EBX may change its format: shown, never parsed). */
    public record Info(String state, Long heartBeats, int httpStatus, String error, String raw, String details) {
        Info(String state, Long heartBeats, int httpStatus, String error, String raw) {
            this(state, heartBeats, httpStatus, error, raw, null);
        }

        /** describe() plus the standby's details, for alerts and events. */
        public String describeWithDetails() {
            return describe() + (details == null || details.isBlank() ? "" : ". Standby details: " + details);
        }

        public boolean answered() { return error == null && httpStatus >= 200 && httpStatus < 300; }
        /** S: started in failover standby mode, waiting to be activated */
        public boolean waiting() { return "S".equals(state); }
        /** O: has exclusive ownership of the repository */
        public boolean owner() { return "O".equals(state); }

        public String describe() {
            if (error != null) {
                return "not answering (" + error + ")";
            }
            if (httpStatus >= 300 && httpStatus < 400) {
                return "was redirected (HTTP " + httpStatus + "): check the activation URL, or a proxy or login page in front of EBX";
            }
            if (!answered()) {
                return "answered HTTP " + httpStatus;
            }
            if (state == null) {
                return "answered, but its repository state could not be read";
            }
            return switch (state) {
                case "S" -> "waiting in standby mode (S)";
                case "O" -> "owns the repository (O)";
                case "N" -> "could not take the repository: another EBX holds it (N)";
                case "D" -> "stopped (D)";
                default -> "state " + state;
            };
        }
    }

    public record Activation(boolean accepted, int httpStatus, String message) { }

    // "/ebx/" with the slash: Tomcat answers "/ebx?..." with a 302 redirect to "/ebx/?...", which would hide the answer
    static final String INFO_QUERY = "/ebx/?repositoryInformationRequest=";
    static final String ACTIVATE_QUERY = "/ebx/?activationKeyFromStandbyMode=";
    private static final Pattern STATE = Pattern.compile("(?i)\"?state\"?\\s*[:=]\\s*\"?([DOSN])\\b");
    private static final Pattern BEATS = Pattern.compile("(?i)\"?heart_beat_count\"?\\s*[:=]\\s*\"?(\\d+)");

    private final EbxClient ebx;
    private final SecretResolver secrets;

    public StandbyClient(EbxClient ebx, SecretResolver secrets) {
        this.ebx = ebx;
        this.secrets = secrets;
    }

    /** The curl commands for a standby address, with the key replaced by a variable. */
    public static String curlCommands(String base) {
        if (base == null) {
            return null;
        }
        return "curl -sS \"" + base + INFO_QUERY + "state\"\n"
                + "curl -sS \"" + base + INFO_QUERY + "info\"\n"
                + "curl -sS \"" + base + ACTIVATE_QUERY + "$EBX_ACTIVATION_KEY\"";
    }

    /** Asks the standby for its repository state, then (when it answers) its heartbeat count. */
    public Info info(FailoverPlan plan) {
        if (plan == null || plan.address() == null) {
            return new Info(null, null, 0, "no standby address", null);
        }
        ObsConfig.Instance t = target(plan);
        EbxClient.Result r = ebx.get(t, INFO_QUERY + "state", false);
        Info info = parse(r.status(), r.body(), r.error());
        if (!info.answered()) {
            return info;
        }
        Long beats = info.heartBeats();
        if (beats == null) {
            EbxClient.Result hb = ebx.get(t, INFO_QUERY + "heart_beat_count", false);
            if (hb.ok() && hb.body() != null && hb.body().trim().matches("\\d{1,18}")) {
                beats = Long.valueOf(hb.body().trim());
            }
        }
        EbxClient.Result in = ebx.get(t, INFO_QUERY + "info", false);
        String details = in.ok() ? details(in.body()) : null;
        info = new Info(info.state(), beats, info.httpStatus(), info.error(), info.raw(), details);
        return info;
    }

    /** The info text as one short readable line: no markup, no line breaks, at most 400 characters. */
    static String details(String body) {
        if (body == null) {
            return null;
        }
        String d = body.replaceAll("(?s)<[^>]*>", " ").replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "")
                .replaceAll("\\s*\\R\\s*", " · ").replaceAll("[ \\t]+", " ").replaceAll("^[·\\s]+|[·\\s]+$", "");
        if (d.isEmpty()) {
            return null;
        }
        return d.length() > 400 ? d.substring(0, 400) + "..." : d;
    }

    /** True when the standby's EBX health check answers (after it took the repository), or, on EBX 5, when it owns it. */
    public boolean healthy(FailoverPlan plan) {
        if (plan == null || plan.address() == null) {
            return false;
        }
        ObsConfig.Instance t = target(plan);
        EbxClient.Result r = ebx.get(t, EbxClient.HEALTH, false);
        if (r.ok()) {
            return true;
        }
        // EBX 5.9 and 5.10 have no health service: owning the repository (state O) is the sign that it serves
        if (r.status() == 401 || r.status() == 404) {
            EbxClient.Result st = ebx.get(t, EbxClient.REPOSITORY_STATE, false);
            return st.ok() && st.body() != null && "O".equals(st.body().trim());
        }
        return false;
    }

    /** "S" (the value asked for alone), or a longer text with state=S / "state":"S". */
    static Info parse(int status, String body, String error) {
        String b = body == null ? "" : body;
        String state;
        if (b.trim().matches("(?i)[DOSN]")) {
            state = b.trim().toUpperCase(Locale.ROOT);
        } else {
            Matcher m = STATE.matcher(b);
            state = m.find() ? m.group(1).toUpperCase(Locale.ROOT) : null;
        }
        Matcher h = BEATS.matcher(b);
        Long beats = h.find() ? Long.valueOf(h.group(1)) : null;
        String raw = b.length() > 300 ? b.substring(0, 300) + "..." : b;
        return new Info(state, beats, status, error, raw.strip());
    }

    /** Sends the activation request. The standby then asks the main EBX to hand over the repository. */
    public Activation activate(FailoverPlan plan) {
        if (plan == null || plan.address() == null) {
            return new Activation(false, 0, "No standby address: set the standby's remote activation URL.");
        }
        String key;
        try {
            key = secrets.resolve(plan.activationKey());
        } catch (Exception e) {
            return new Activation(false, 0, "The activation key cannot be read: " + e.getMessage());
        }
        String problem = keyProblem(key);
        if (problem != null) {
            return new Activation(false, 0, problem);
        }
        // EBX may hold the activation request open while it takes over the repository: wait a while for an
        // answer, and when none comes in time, the request did reach it: the state check that follows tells the outcome
        ObsConfig.Instance t = target(plan);
        t.setTimeout(ACTIVATION_REQUEST_TIMEOUT);
        EbxClient.Result r = ebx.get(t, ACTIVATE_QUERY + EbxClient.enc(key), false);
        String detail = mask(r.error() != null ? r.error() : snippet(r.body()), key);
        if (r.error() != null && isTimeout(r.error())) {
            return new Activation(true, 0, "Activation request sent; the standby is taking over (no answer within "
                    + ACTIVATION_REQUEST_TIMEOUT.toSeconds() + " s, which is normal while it does)");
        }
        if (r.error() != null) {
            return new Activation(false, 0, "The standby did not answer the activation request: " + detail);
        }
        // only 2xx counts: a redirect (to the login page, or to /ebx/) means EBX did not take the request
        boolean ok = r.status() >= 200 && r.status() < 300;
        return new Activation(ok, r.status(), (ok ? "Activation request sent" : "Activation refused") + " (HTTP " + r.status() + ")"
                + (detail.isBlank() ? "" : ": " + detail));
    }

    /** How long the activation request may stay open before the service stops waiting for its answer. */
    static final Duration ACTIVATION_REQUEST_TIMEOUT = Duration.ofSeconds(30);

    static boolean isTimeout(String error) {
        String e = error.toLowerCase(Locale.ROOT);
        return e.contains("httptimeoutexception") || e.contains("timed out") || e.contains("timeout");
    }

    /** EBX: "an alphanumeric ASCII string longer than 8 characters". */
    public static String keyProblem(String key) {
        if (key == null || key.isBlank()) {
            return "No activation key: enter the main EBX's ebx.repository.ownership.activationkey.";
        }
        if (key.length() <= 8 || !key.matches("[A-Za-z0-9]+")) {
            return "The activation key must be letters and digits only, longer than 8 characters (as EBX requires).";
        }
        return null;
    }

    /** The standby as an address to call, with its HTTPS certificate setting, if any. */
    private static ObsConfig.Instance target(FailoverPlan plan) {
        ObsConfig.Instance t = new ObsConfig.Instance();
        t.setBaseUrl(plan.address());
        t.setTlsCertificate(plan.tlsCertificate());
        return t;
    }

    static String trimEbx(String url) {
        String u = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        return u.toLowerCase(Locale.ROOT).endsWith("/ebx") ? u.substring(0, u.length() - 4) : u;
    }

    static String mask(String text, String key) {
        if (text == null) {
            return "";
        }
        String t = text.replaceAll("(?i)(activationKeyFromStandbyMode=)[^&\\s\"']*", "$1****");
        return key == null || key.isEmpty() ? t : t.replace(key, "****");
    }

    private static String snippet(String body) {
        if (body == null) {
            return "";
        }
        String b = body.replaceAll("(?s)<[^>]*>", " ").replaceAll("\\s+", " ").trim();
        return b.length() > 200 ? b.substring(0, 200) + "..." : b;
    }
}
