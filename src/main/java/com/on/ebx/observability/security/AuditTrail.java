package com.on.ebx.observability.security;

import com.on.ebx.observability.store.ObsStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.authentication.event.LogoutSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;

/**
 * The audit trail: who signed in or out (or failed to), and who changed what, kept in Events under the source
 * {@code audit} for {@code obs.store.audit-retention} (a year by default). Audit entries cannot be deleted from the
 * Events tab nor by clearing the history, so the trail stays complete.
 * <p>
 * A change is any POST, PUT or DELETE of the API (settings, environments, passwords, alerts, events, diagnostics...)
 * and any download: it is recorded with the account, the call (method and path, never the body or the query, which
 * may hold secrets), its result and the client address. Calls refused by the sign-in or the role are recorded too.
 * Built-in account sign-ins of the sign-in page, sign-outs and every wrong password are recorded; single sign-on
 * sign-ins are recorded where they are checked (SsoRoles).
 */
@Component
public class AuditTrail {

    /** Source of the audit entries in Events. */
    public static final String SOURCE = ObsStore.AUDIT;

    private static final Logger LOG = LoggerFactory.getLogger(AuditTrail.class);
    private static final Set<String> CHANGES = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final ObsStore store;

    public AuditTrail(ObsStore store) {
        this.store = store;
    }

    /** Records one audit entry (best effort: the trail never stops a request). */
    public void record(String level, String message) {
        try {
            store.event("service", SOURCE, SOURCE, level, message, null, Instant.now());
        } catch (Exception e) {
            LOG.warn("Audit entry not recorded ({}): {}", e.getMessage(), message);
        }
    }

    @EventListener
    public void signedIn(InteractiveAuthenticationSuccessEvent e) {
        record("INFO", "Signed in: " + e.getAuthentication().getName() + from(e.getAuthentication()));
    }

    @EventListener
    public void refused(AbstractAuthenticationFailureEvent e) {
        record("WARN", "Sign-in refused for '" + e.getAuthentication().getName() + "'" + from(e.getAuthentication())
                + ": " + e.getException().getClass().getSimpleName().replaceAll("([a-z])([A-Z])", "$1 $2").replace(" Exception", "").toLowerCase());
    }

    @EventListener
    public void signedOut(LogoutSuccessEvent e) {
        record("INFO", "Signed out: " + e.getAuthentication().getName() + from(e.getAuthentication()));
    }

    private static String from(Authentication a) {
        return a != null && a.getDetails() instanceof WebAuthenticationDetails d && d.getRemoteAddress() != null ? " from " + d.getRemoteAddress() : "";
    }

    /** The filter that records changes; it sits in the security chain, after sign-in and before the role check. */
    public OncePerRequestFilter filter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
                if (!audited(req)) {
                    chain.doFilter(req, rsp);
                    return;
                }
                Authentication who = SecurityContextHolder.getContext().getAuthentication();
                boolean failed = true;
                try {
                    chain.doFilter(req, rsp);
                    failed = false;
                } finally {
                    int status = failed ? 500 : rsp.getStatus();
                    record(status >= 400 ? "WARN" : "INFO", line(user(who), req.getMethod(), path(req), status, req.getRemoteAddr()));
                }
            }
        };
    }

    /** A change of the API, or a download. */
    static boolean audited(HttpServletRequest req) {
        String path = path(req);
        if (!path.startsWith("/api/")) {
            return false;
        }
        return CHANGES.contains(req.getMethod()) || path.endsWith("/download");
    }

    static String line(String user, String method, String path, int status, String address) {
        String what = status == 401 ? "refused (not signed in)" : status == 403 ? "refused (not allowed)" : status >= 400 ? "failed (" + status + ")" : "done";
        return user + ": " + method + " " + path + " " + what + (address == null ? "" : " from " + address);
    }

    static String user(Authentication a) {
        return a == null || a instanceof AnonymousAuthenticationToken || !a.isAuthenticated() ? "anonymous" : a.getName();
    }

    private static String path(HttpServletRequest req) {
        String uri = req.getRequestURI();
        return uri.substring(Math.min(uri.length(), req.getContextPath().length()));
    }
}
