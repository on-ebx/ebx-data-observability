package com.on.ebx.observability.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationFailureBadCredentialsEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * Slows down password guessing: after 10 wrong passwords from one address within
 * 15 minutes, that address gets HTTP 429 for 15 minutes. A successful login clears it.
 * Bounded memory: the table is pruned when it grows large.
 */
@Component
public class LoginThrottle {

    private static final Logger LOG = LoggerFactory.getLogger(LoginThrottle.class);
    static final int MAX_FAILURES = 10;
    static final long WINDOW_MS = 15 * 60_000L;
    private static final int MAX_TRACKED = 10_000;

    private record Failures(int count, long first, long blockedUntil) { }

    private final Map<String, Failures> table = new ConcurrentHashMap<>();
    private final List<BiConsumer<String, Integer>> blockedListeners = new CopyOnWriteArrayList<>();

    /** Told the address and the count of wrong passwords when an address gets blocked (the audit trail). */
    public void onBlocked(BiConsumer<String, Integer> listener) {
        blockedListeners.add(listener);
    }

    @EventListener
    public void onFailure(AuthenticationFailureBadCredentialsEvent e) {
        recordFailure(address(e.getAuthentication().getDetails()));
    }

    /** A wrong password or token from this address (also used by the MCP and metrics token checks). */
    public void recordFailure(String ip) {
        if (ip == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (table.size() > MAX_TRACKED) {
            table.entrySet().removeIf(x -> now - x.getValue().first() > WINDOW_MS && now > x.getValue().blockedUntil());
        }
        Failures after = table.compute(ip, (k, f) -> {
            if (f == null || now - f.first() > WINDOW_MS) {
                return new Failures(1, now, 0);
            }
            int c = f.count() + 1;
            long until = c >= MAX_FAILURES ? now + WINDOW_MS : f.blockedUntil();
            return new Failures(c, f.first(), until);
        });
        // compute runs once per failure, so exactly one failure reaches the count that blocks
        if (after.count() == MAX_FAILURES && after.blockedUntil() > 0) {
            LOG.warn("{} wrong passwords from {}; this address is blocked for 15 minutes.", MAX_FAILURES, ip);
            blockedListeners.forEach(l -> l.accept(ip, MAX_FAILURES));
        }
    }

    @EventListener
    public void onSuccess(AuthenticationSuccessEvent e) {
        String ip = address(e.getAuthentication().getDetails());
        if (ip != null) {
            table.remove(ip);
        }
    }

    public boolean blocked(String ip) {
        Failures f = ip == null ? null : table.get(ip);
        return f != null && System.currentTimeMillis() < f.blockedUntil();
    }

    /** The filter placed before the login filter in the security chain (not registered on its own). */
    public OncePerRequestFilter filter() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
                // only new password attempts are stopped: people already signed in (session, single sign-on) behind the same
                // address (a proxy, a company network) keep working
                if (passwordAttempt(req) && blocked(req.getRemoteAddr())) {
                    rsp.setStatus(429);
                    rsp.setHeader("Retry-After", "900");
                    rsp.setContentType("application/json");
                    rsp.getWriter().write("{\"error\":\"Too many wrong passwords from this address; try again in 15 minutes.\"}");
                    return;
                }
                chain.doFilter(req, rsp);
            }
        };
    }

    /** A built-in account's password: HTTP basic, or the form of the sign-in page. */
    static boolean passwordAttempt(HttpServletRequest req) {
        String auth = req.getHeader("Authorization");
        return (auth != null && auth.regionMatches(true, 0, "Basic ", 0, 6)) || "/login/direct".equals(req.getServletPath());
    }

    private static String address(Object details) {
        return details instanceof WebAuthenticationDetails d ? d.getRemoteAddress() : null;
    }
}
