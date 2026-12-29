package com.on.ebx.observability.access;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

/**
 * A named user whose password was chosen by an administrator changes it before anything else: until then the API
 * answers 403 (with passwordChange=true) to everything but who they are and the password change itself. Pages still
 * load, and the screen opens the password dialog. One look-up in memory per request.
 */
public class PasswordChangeFilter extends OncePerRequestFilter {

    /** What the screen needs to show the password dialog. */
    static final Set<String> ALLOWED = Set.of(Area.API + "/me", Area.API + "/me/password", Area.API + "/theme", Area.API + "/about",
            Area.API + "/signin-info");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final UserStore users;

    public PasswordChangeFilter(UserStore users) {
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        if (path.startsWith(Area.API + "/") && !ALLOWED.contains(path) && mustChange(SecurityContextHolder.getContext().getAuthentication())) {
            rsp.setStatus(HttpServletResponse.SC_FORBIDDEN);
            rsp.setContentType("application/json");
            rsp.setCharacterEncoding("UTF-8");
            rsp.getWriter().write(JSON.writeValueAsString(Map.of("error",
                    "Choose a new password first: yours was set by an administrator.", "passwordChange", true)));
            return;
        }
        chain.doFilter(req, rsp);
    }

    /**
     * Someone signed in with a password (not single sign-on) who has to change it: a named user whose password an
     * administrator chose. A change of the password rules never makes anyone change a password they already have.
     */
    boolean mustChange(Authentication a) {
        if (!(a instanceof UsernamePasswordAuthenticationToken) || !a.isAuthenticated()) {
            return false;
        }
        return users.find(a.getName()).map(LocalUser::mustChangePassword).orElse(false);
    }
}
