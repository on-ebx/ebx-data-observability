package com.on.ebx.observability.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * A user signed in with a one-time password (set by an admin) chooses their own before anything else: until then
 * the service's calls answer 403 with {@code "mustChangePassword": true}, and the screens show the change dialog.
 * Pages and their files still load, and so do who they are ({@code GET /api/v1/me}), the password change itself
 * and Sign out.
 */
public class PasswordChangeFilter extends OncePerRequestFilter {

    private static final Set<String> ALLOWED = Set.of("GET /api/v1/me", "POST /api/v1/me/password", "GET /api/v1/theme",
            "GET /api/v1/signin-info", "GET /api/v1/about");
    private final UserDirectory users;

    public PasswordChangeFilter(UserDirectory users) {
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        String path = req.getRequestURI().substring(req.getContextPath().length());
        boolean held = who != null && who.isAuthenticated() && path.startsWith("/api/")
                && !ALLOWED.contains(req.getMethod() + " " + path)
                && users.find(who.getName()).map(u -> u.isMustChangePassword()).orElse(false);
        if (!held) {
            chain.doFilter(req, res);
            return;
        }
        res.setStatus(HttpServletResponse.SC_FORBIDDEN);
        res.setContentType("application/json");
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.getWriter().write("{\"error\":\"Choose your own password first: the one you signed in with can be used once only.\","
                + "\"mustChangePassword\":true}");
    }
}
