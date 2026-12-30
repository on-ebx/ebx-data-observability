package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

/**
 * Direct sign-in with the built-in accounts, the admin account and the named users (HTTP basic, or the form of the
 * sign-in page) while single sign-on is on, as chosen in obs.security.sso.direct-access, or off altogether with
 * obs.security.built-in.enabled=false:
 * <ul>
 *   <li>any (default): from anywhere, for people (the sign-in page offers both) and for scripts and monitoring tools;</li>
 *   <li>local: only from this machine (a way in when the identity provider is down, without opening it to the network);</li>
 *   <li>off: single sign-on only.</li>
 * </ul>
 * While single sign-on is off, the built-in accounts always work, so nobody is locked out.
 */
public class DirectAccessFilter extends OncePerRequestFilter {

    private final Supplier<ObsConfig.Sso> live;
    private final SsoState state;

    public DirectAccessFilter(Supplier<ObsConfig.Sso> live, SsoState state) {
        this.live = live;
        this.state = state;
    }

    /** Direct sign-in is allowed for this request (single sign-on off, or allowed from where it comes). */
    static boolean allowed(SsoState state, ObsConfig.Sso sso, HttpServletRequest req) {
        if (!state.active(sso)) {
            return true;
        }
        return switch (sso.effectiveDirectAccess()) {
            case "off" -> false;
            case "local" -> fromThisMachine(req);
            default -> true;
        };
    }

    static boolean fromThisMachine(HttpServletRequest req) {
        return ClientAddress.fromThisMachine(req);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String auth = req.getHeader("Authorization");
        boolean direct = "/login/direct".equals(req.getServletPath()) || (auth != null && auth.regionMatches(true, 0, "Basic ", 0, 6));
        ObsConfig.Sso sso = live.get();
        if (direct && !allowed(state, sso, req)) {
            if ("/login/direct".equals(req.getServletPath())) {
                res.sendRedirect(req.getContextPath() + "/signin?error=direct-off");
                return;
            }
            res.setStatus(HttpServletResponse.SC_FORBIDDEN);
            res.setContentType("application/json;charset=UTF-8");
            String why = !sso.builtInEnabled() ? "The built-in accounts are turned off (obs.security.built-in.enabled=false): use single sign-on."
                    : "off".equals(sso.effectiveDirectAccess()) ? "Sign-in with the built-in accounts is turned off: use single sign-on."
                    : "Sign-in with the built-in accounts is allowed from this machine only: use single sign-on.";
            res.getOutputStream().write(("{\"error\":\"" + why + "\"}").getBytes(StandardCharsets.UTF_8));
            return;
        }
        chain.doFilter(req, res);
    }
}
