package com.on.ebx.observability.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.function.BooleanSupplier;

/**
 * Keeps a password that the browser remembers from an earlier sign-in from getting in the way.
 *
 * <p>Once someone has typed a user and password in the browser's own password box (HTTP basic), the browser sends them
 * with every request to this address until it is closed. When that account no longer works (a new settings file, a
 * first-run setup after a reset, a changed password), every request fails and the browser shows its password box
 * again, even on the pages that need no sign-in, such as the setup and the sign-in page. This filter drops the
 * remembered password, so it is not checked at all:
 * <ul>
 *   <li>on the open pages and files ({@link SecurityConfig#openFile}), which need no sign-in;</li>
 *   <li>on the setup page's own calls while the setup is needed: the setup then allows this machine or its token, not
 *       an account;</li>
 *   <li>when someone is already signed in (the sign-in page or single sign-on): that session wins.</li>
 * </ul>
 * Scripts and tools sending HTTP basic to the API are not affected, and a wrong password there still counts in
 * {@link LoginThrottle}. It runs before the other sign-in filters, so a dropped password is not a password attempt.
 */
public class RememberedPasswordFilter extends OncePerRequestFilter {

    private static final String AUTHORIZATION = "Authorization";

    private final BooleanSupplier setupNeeded;

    /**
     * @param setupNeeded true while the first-run setup is needed (no settings file, or no EBX environment in it)
     */
    public RememberedPasswordFilter(BooleanSupplier setupNeeded) {
        this.setupNeeded = setupNeeded;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
        chain.doFilter(basic(req) && notNeeded(req) ? new WithoutPassword(req) : req, rsp);
    }

    /** The request carries an HTTP basic user and password. */
    static boolean basic(HttpServletRequest req) {
        String auth = req.getHeader(AUTHORIZATION);
        return auth != null && auth.regionMatches(true, 0, "Basic ", 0, 6);
    }

    /** The password is not needed here: an open page or file, the setup's own call while it is needed, or a session. */
    private boolean notNeeded(HttpServletRequest req) {
        return SecurityConfig.openFile(req) || (setupCall(req) && setupNeeded.getAsBoolean()) || signedIn();
    }

    /** A call of the first-run setup page (it always sends the X-Obs-Setup header). */
    static boolean setupCall(HttpServletRequest req) {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        return path.startsWith("/api/v1/setup/") && "1".equals(req.getHeader("X-Obs-Setup"));
    }

    /** Someone is already signed in for this request (their session was read before this filter). */
    private static boolean signedIn() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a != null && a.isAuthenticated() && !(a instanceof AnonymousAuthenticationToken);
    }

    /** The same request without its Authorization header. */
    static final class WithoutPassword extends HttpServletRequestWrapper {

        WithoutPassword(HttpServletRequest req) {
            super(req);
        }

        @Override
        public String getHeader(String name) {
            return AUTHORIZATION.equalsIgnoreCase(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return AUTHORIZATION.equalsIgnoreCase(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            return Collections.enumeration(Collections.list(super.getHeaderNames()).stream()
                    .filter(n -> !AUTHORIZATION.equalsIgnoreCase(n)).toList());
        }
    }
}
