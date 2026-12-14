package com.on.ebx.observability.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * Cross-site request forgery guard. The screens change settings with POST, PUT and DELETE calls; a page on another
 * site must not be able to make a signed-in browser send them (the browser would add the session cookie, or the
 * HTTP basic credentials it remembers). Browsers say where a request comes from (Sec-Fetch-Site, Origin): a changing
 * request from another site is refused with 403. Scripts and tools (curl, monitoring, MCP clients) send neither header
 * and are not affected; reading (GET) is never blocked.
 * <p>
 * Not checked: the single sign-on hand-over addresses, where the identity provider posts back from its own site.
 */
public class SameOriginFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(SameOriginFilter.class);
    private static final Set<String> SAFE = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
        if (!SAFE.contains(req.getMethod()) && !ssoHandOver(req.getServletPath()) && crossSite(req)) {
            LOG.warn("Refused a {} {} sent from another site (Origin: {}, Sec-Fetch-Site: {})", req.getMethod(), req.getRequestURI(),
                    req.getHeader("Origin"), req.getHeader("Sec-Fetch-Site"));
            rsp.setStatus(HttpServletResponse.SC_FORBIDDEN);
            rsp.setContentType("application/json");
            rsp.getWriter().write("{\"error\":\"Request from another site refused\"}");
            return;
        }
        chain.doFilter(req, rsp);
    }

    static boolean ssoHandOver(String path) {
        return path != null && (path.startsWith("/login/saml2/") || path.startsWith("/saml2/") || path.startsWith("/logout/saml2/")
                || path.startsWith("/login/oauth2/"));
    }

    /** True when the browser says the request comes from another site. */
    static boolean crossSite(HttpServletRequest req) {
        String fetchSite = req.getHeader("Sec-Fetch-Site");
        if (fetchSite != null) {
            String f = fetchSite.trim().toLowerCase(Locale.ROOT);
            if (f.equals("cross-site")) {
                return true;
            }
            if (f.equals("same-origin") || f.equals("none")) {
                return false;   // "none": typed in the address bar or a bookmark
            }
            // same-site (another port or sub-domain of this site): decided by Origin below
        }
        String origin = req.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            // an old browser sends no Origin: the page it comes from (Referer), when given, must be of this site;
            // without either it is not sent by a browser page (curl, tools)
            String referer = req.getHeader("Referer");
            if (referer == null || referer.isBlank()) {
                return false;
            }
            origin = referer;
        }
        if (origin.trim().equals("null")) {
            return true;    // sandboxed or local-file page
        }
        String host;
        try {
            URI u = URI.create(origin.trim());
            host = u.getHost() == null ? null : (u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "")).toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return true;
        }
        if (host == null) {
            return true;
        }
        return !(sameHost(host, req.getHeader("Host"), origin) || sameHost(host, req.getHeader("X-Forwarded-Host"), origin));
    }

    private static boolean sameHost(String originHost, String header, String origin) {
        if (header == null || header.isBlank()) {
            return false;
        }
        String h = header.split(",")[0].trim().toLowerCase(Locale.ROOT);
        if (h.equals(originHost)) {
            return true;
        }
        // the default port may be left out on either side
        String scheme = origin.trim().toLowerCase(Locale.ROOT).startsWith("https:") ? ":443" : ":80";
        return (h + scheme).equals(originHost) || h.equals(originHost + scheme);
    }
}
