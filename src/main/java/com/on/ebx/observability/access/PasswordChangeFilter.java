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
import java.util.Optional;
import java.util.Set;

/**
 * Someone whose password was chosen by an administrator (a named user), or does not follow the password rules (a
 * built-in account), changes it before anything else: until then the API
 * answers 403 (with passwordChange=true) to everything but who they are and the password change itself. Pages still
 * load, and the screen opens the password dialog. One look-up in memory per request.
 */
public class PasswordChangeFilter extends OncePerRequestFilter {

    /** What the screen needs to show the password dialog. */
    static final Set<String> ALLOWED = Set.of(Area.API + "/me", Area.API + "/me/password", Area.API + "/theme", Area.API + "/about",
            Area.API + "/signin-info");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final UserStore users;
    private final BuiltInAccounts builtIn;

    public PasswordChangeFilter(UserStore users, BuiltInAccounts builtIn) {
        this.users = users;
        this.builtIn = builtIn;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        if (path.startsWith(Area.API + "/") && !ALLOWED.contains(path) && mustChange(SecurityContextHolder.getContext().getAuthentication())) {
            rsp.setStatus(HttpServletResponse.SC_FORBIDDEN);
            rsp.setContentType("application/json");
            rsp.setCharacterEncoding("UTF-8");
            rsp.getWriter().write(JSON.writeValueAsString(Map.of("error",
                    "Choose a new password first: yours was set by an administrator or does not follow the password rules.", "passwordChange", true)));
            return;
        }
        chain.doFilter(req, rsp);
    }

    /**
     * Someone signed in with a password (not single sign-on) who has to change it: a named user whose password an
     * administrator chose, or a built-in account whose password does not follow the password rules.
     */
    boolean mustChange(Authentication a) {
        if (!(a instanceof UsernamePasswordAuthenticationToken) || !a.isAuthenticated()) {
            return false;
        }
        Optional<LocalUser> named = users.find(a.getName());
        return named.isPresent() ? named.get().mustChangePassword() : builtIn.mustChange(a.getName());
    }
}
