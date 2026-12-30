package com.on.ebx.observability.security;

import com.on.ebx.observability.access.BuiltInAccounts;
import com.on.ebx.observability.access.LocalUser;
import com.on.ebx.observability.access.PasswordRules;
import com.on.ebx.observability.access.Role;
import com.on.ebx.observability.access.UserStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Changes to people apply at their next request, not when their session ends: a session whose named user was deleted,
 * switched off or given a new password by an administrator ends (the next call gets 401); a named user whose roles
 * changed keeps the session with the new roles. A built-in account whose password was removed (or whose name changed)
 * is off; a single sign-on session ends when single sign-on is switched off, and a built-in account's session (the admin
 * account or a named user) when direct sign-in is no longer allowed for it (obs.security.built-in.enabled=false,
 * obs.security.sso.direct-access off or local). Only sessions are checked: HTTP basic is
 * checked at every request anyway. One look-up in memory per request, no password hashing, no file read.
 */
public class SessionCheck extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(SessionCheck.class);
    /**
     * A short fingerprint of the password hash a named user's session was opened with (not the hash itself): a new
     * password chosen by an administrator ends the session.
     */
    static final String PASSWORD_STAMP = SessionCheck.class.getName() + ".password";

    private final UserStore users;
    private final BuiltInAccounts builtIn;
    private final BooleanSupplier ssoOn;
    private final Predicate<HttpServletRequest> directAllowed;
    private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();

    public SessionCheck(UserStore users, BuiltInAccounts builtIn, BooleanSupplier ssoOn, Predicate<HttpServletRequest> directAllowed) {
        this.users = users;
        this.directAllowed = directAllowed;
        this.builtIn = builtIn;
        this.ssoOn = ssoOn;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
        HttpSession session = req.getSession(false);
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (session != null && a != null && a.isAuthenticated() && fromSession(session, a)) {
            String why = check(session, a, req, rsp);
            if (why != null) {
                LOG.info("Session of {} ended: {}", a.getName(), why);
                session.invalidate();
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(req, rsp);
    }

    /**
     * The sign-in kept in the session by an earlier request (not one made for this request alone, such as HTTP basic or
     * the metrics token, which Spring may also keep in a session it creates now).
     */
    private static boolean fromSession(HttpSession session, Authentication a) {
        if (session.isNew()) {
            return false;
        }
        Object kept = session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        return kept instanceof SecurityContext c && c.getAuthentication() == a;
    }

    /** Why the session ends, or null when it goes on (with its roles brought up to date). */
    private String check(HttpSession session, Authentication a, HttpServletRequest req, HttpServletResponse rsp) {
        if (a instanceof SsoRoles.SsoAuthentication) {
            return ssoOn.getAsBoolean() ? null : "single sign-on is switched off";
        }
        if (!(a instanceof UsernamePasswordAuthenticationToken)) {
            return null;
        }
        if (!directAllowed.test(req)) {
            return "sign-in with the built-in accounts is turned off";
        }
        String name = a.getName();
        // the same order as the sign-in (ConfigUsers): the built-in admin account first
        if (builtIn.find(name).isPresent()) {
            return null;
        }
        Optional<LocalUser> named = users.find(name);
        if (named.isEmpty()) {
            return "the account was deleted";
        }
        LocalUser u = named.get();
        if (!u.enabled()) {
            return "the account was switched off";
        }
        if (PasswordRules.SSO.equals(users.policy())) {
            return "named users sign in with single sign-on only";
        }
        Object stamp = session.getAttribute(PASSWORD_STAMP);
        Integer now = u.passwordHash() == null ? 0 : u.passwordHash().hashCode();
        if (stamp != null && !stamp.equals(now) && u.mustChangePassword()) {
            return "an administrator chose a new password";
        }
        if (!now.equals(stamp)) {
            session.setAttribute(PASSWORD_STAMP, now);   // the first request, or the person changed it themselves
        }
        Collection<? extends GrantedAuthority> want = Role.authorities(u.roles());
        if (!names(want).equals(names(a.getAuthorities()))) {
            UsernamePasswordAuthenticationToken changed = UsernamePasswordAuthenticationToken.authenticated(a.getPrincipal(), null, want);
            changed.setDetails(a.getDetails());
            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication(changed);
            SecurityContextHolder.setContext(ctx);
            contexts.saveContext(ctx, req, rsp);
        }
        return null;
    }

    private static Set<String> names(Collection<? extends GrantedAuthority> all) {
        return all.stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }
}
