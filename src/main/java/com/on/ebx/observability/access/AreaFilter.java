package com.on.ebx.observability.access;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Enforces the permissions of the screen areas on the API, after the role check of the security chain: a hidden
 * area answers 403 to every call, a read-only one to every change. The screen hides and locks the same areas from
 * /api/v1/me, but never relies on that alone.
 * <p>
 * A person's own preferences (/api/v1/me/...) and asking the AI for a summary are not changes of shared settings:
 * they need the area to be visible only.
 */
public class AreaFilter extends OncePerRequestFilter {

    private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS");
    /**
     * POST calls that only read or are the person's own: allowed in a read-only area. A zip of the EBX logs only reads
     * them (who may download logs is checked by LogDownloads).
     */
    private static final List<String> OWN_OR_READ = List.of(Area.API + "/me/", Area.API + "/ai/summary", Area.API + "/ai/explain/",
            Area.API + "/control/logs/");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Permissions permissions;

    public AreaFilter(Permissions permissions) {
        this.permissions = permissions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        Area area = Area.forPath(path);
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        Set<Role> roles = Role.of(who);
        if (area == null || roles.isEmpty()) {
            chain.doFilter(req, rsp);
            return;
        }
        Access level = permissions.level(roles, area);
        if (!level.canRead()) {
            refuse(rsp, area.title() + " is not available for your role. Ask an administrator to change the permissions "
                    + "(Configuration > Users and permissions).");
            return;
        }
        if (!level.canChange() && change(req.getMethod(), path)) {
            refuse(rsp, area.title() + " is read-only for your role. Ask an administrator to change the permissions "
                    + "(Configuration > Users and permissions).");
            return;
        }
        chain.doFilter(req, rsp);
    }

    /** A call that changes something shared: not a read, not the person's own preferences. */
    static boolean change(String method, String path) {
        return !READS.contains(method) && OWN_OR_READ.stream().noneMatch(path::startsWith);
    }

    private static void refuse(HttpServletResponse rsp, String message) throws IOException {
        rsp.setStatus(HttpServletResponse.SC_FORBIDDEN);
        rsp.setContentType("application/json");
        rsp.setCharacterEncoding("UTF-8");
        rsp.getWriter().write(JSON.writeValueAsString(Map.of("error", message)));
    }
}
