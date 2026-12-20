package com.on.ebx.observability.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Passwords the service finds in the server's own settings while looking for EBX on this machine (the JNDI datasource
 * jdbc/EBX_REPOSITORY of the application server). The browser never gets them: it gets a reference
 * ({@code found:<32 hexadecimal digits>}), kept in the person's session for {@link #KEEP}, and Test and Save turn it
 * back into the password here. A reference works only in the session that asked for it, and is gone after its use in
 * a save, when it expires, at sign-out or when the session times out. The holder is not serializable, so the server
 * never writes it to disk with the session.
 */
@Component
public class FoundSecrets {

    /** How long a found password is kept for its Test and Save. */
    static final Duration KEEP = Duration.ofMinutes(10);
    /** At most this many found passwords per session (the oldest go first). */
    static final int MAX = 20;

    private static final String ATTRIBUTE = FoundSecrets.class.getName();
    private static final Pattern REF = Pattern.compile("found:[0-9a-f]{32}");

    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    public FoundSecrets() {
        this(Clock.systemUTC());
    }

    FoundSecrets(Clock clock) {
        this.clock = clock;
    }

    /** One session's found passwords: not Serializable on purpose (a server saving sessions leaves it out). */
    private static final class Held {
        private final Map<String, Entry> entries = new LinkedHashMap<>();
    }

    private record Entry(String secret, Instant until) { }

    /** A reference to this password for the browser, kept in the request's session; null for no password. */
    public String hold(HttpServletRequest req, String secret) {
        if (secret == null || secret.isEmpty()) {
            return null;
        }
        byte[] b = new byte[16];
        random.nextBytes(b);
        String ref = "found:" + HexFormat.of().formatHex(b);
        Held h = held(req.getSession(true), true);
        synchronized (h) {
            purge(h);
            if (h.entries.size() >= MAX) {
                Iterator<String> oldest = h.entries.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
            h.entries.put(ref, new Entry(secret, clock.instant().plus(KEEP)));
        }
        return ref;
    }

    /** True when the value is a reference given by {@link #hold}, not a password. */
    public static boolean isRef(String value) {
        return value != null && REF.matcher(value).matches();
    }

    /** The form with its found database password put back; a form without a reference is returned as it is. */
    public InstanceForm resolve(HttpServletRequest req, InstanceForm form) {
        if (form == null || !isRef(form.databasePassword())) {
            return form;
        }
        HttpSession s = req.getSession(false);
        Held h = s == null ? null : held(s, false);
        Entry e = null;
        if (h != null) {
            synchronized (h) {
                purge(h);
                e = h.entries.get(form.databasePassword());
            }
        }
        if (e == null) {
            throw new IllegalArgumentException("The database password found on this machine is no longer kept (after " + KEEP.toMinutes()
                    + " minutes, or a sign-out): click Use this EBX again, or type the password.");
        }
        return form.withDatabasePassword(e.secret());
    }

    /** Drops every found password of the request's session (after a save, when the wizard closes). */
    public void forget(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s != null) {
            s.removeAttribute(ATTRIBUTE);
        }
    }

    private void purge(Held h) {
        Instant now = clock.instant();
        h.entries.values().removeIf(e -> !e.until().isAfter(now));
    }

    private static Held held(HttpSession s, boolean create) {
        synchronized (s) {
            Object o = s.getAttribute(ATTRIBUTE);
            if (o instanceof Held h) {
                return h;
            }
            if (!create) {
                return null;
            }
            Held h = new Held();
            s.setAttribute(ATTRIBUTE, h);
            return h;
        }
    }
}
