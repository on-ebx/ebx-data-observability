package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.function.Supplier;

/**
 * A Prometheus scraper signs in with Authorization: Bearer and obs.metrics.prometheus.token, read at each request.
 * It gets the METRICS role for that request only (nothing is kept in a session), which opens /actuator/prometheus and
 * nothing else. Wrong tokens count like wrong passwords ({@link LoginThrottle}).
 */
public class MetricsTokenFilter extends OncePerRequestFilter {

    static final String PATH = "/actuator/prometheus";

    private final Supplier<ObsConfig.Prometheus> settings;
    private final SecretResolver secrets;
    private final LoginThrottle throttle;

    public MetricsTokenFilter(Supplier<ObsConfig.Prometheus> settings, SecretResolver secrets, LoginThrottle throttle) {
        this.settings = settings;
        this.secrets = secrets;
        this.throttle = throttle;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String auth = req.getHeader("Authorization");
        return !PATH.equals(req.getServletPath()) || auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
        String ip = req.getRemoteAddr();
        if (throttle.blocked(ip)) {
            refuse(rsp, 429, "Too many wrong tokens from this address; try again in 15 minutes.");
            return;
        }
        if (!matches(req.getHeader("Authorization").substring(7).trim(), secrets.resolve(settings.get().getToken()))) {
            throttle.recordFailure(ip);
            refuse(rsp, 401, "A valid metrics token is required (obs.metrics.prometheus.token).");
            return;
        }
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated("prometheus", null, List.of(new SimpleGrantedAuthority("ROLE_METRICS"))));
        SecurityContextHolder.setContext(ctx);
        chain.doFilter(req, rsp);
    }

    /** Constant-time comparison; a token shorter than the minimum never matches. */
    static boolean matches(String presented, String expected) {
        if (expected == null || expected.isBlank() || expected.trim().length() < ObsConfig.Prometheus.MIN_TOKEN) {
            return false;
        }
        return MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), expected.trim().getBytes(StandardCharsets.UTF_8));
    }

    private static void refuse(HttpServletResponse rsp, int status, String why) throws IOException {
        rsp.setStatus(status);
        if (status == 401) {
            rsp.setHeader("WWW-Authenticate", "Bearer");
        }
        if (status == 429) {
            rsp.setHeader("Retry-After", "900");
        }
        rsp.setContentType("application/json;charset=UTF-8");
        rsp.getOutputStream().write(("{\"error\":\"" + why + "\"}").getBytes(StandardCharsets.UTF_8));
    }
}
