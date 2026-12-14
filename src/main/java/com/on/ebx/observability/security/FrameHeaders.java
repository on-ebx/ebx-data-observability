package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.header.HeaderWriter;

import java.util.List;
import java.util.function.Supplier;

/**
 * The content security policy, and who may show the dashboard in a frame, read at each response so a change to
 * obs.security.embed.allowed-sites applies at once.
 * <ul>
 *   <li>No sites listed (default): only this service's own pages may frame it (frame-ancestors 'self' and
 *       X-Frame-Options SAMEORIGIN), which stops click-jacking.</li>
 *   <li>Sites listed: frame-ancestors 'self' plus those sites. X-Frame-Options is then left out, since it cannot
 *       name other sites and browsers that know frame-ancestors ignore it anyway.</li>
 * </ul>
 * The SAML hand-over pages get no content security policy: Spring's POST-binding page submits itself with a small
 * inline script.
 */
final class FrameHeaders implements HeaderWriter {

    static final String POLICY = "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; "
            + "script-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'self'";

    /** Browser features the pages never use, switched off for them and for anything they could load. */
    static final String PERMISSIONS = "camera=(), microphone=(), geolocation=(), payment=(), usb=()";

    private final Supplier<ObsConfig.Embed> embed;

    FrameHeaders(Supplier<ObsConfig.Embed> embed) {
        this.embed = embed;
    }

    @Override
    public void writeHeaders(HttpServletRequest request, HttpServletResponse response) {
        List<String> sites = sites();
        if (sites.isEmpty() && !response.containsHeader("X-Frame-Options")) {
            response.setHeader("X-Frame-Options", "SAMEORIGIN");
        }
        if (!request.getServletPath().startsWith("/saml2/") && !response.containsHeader("Content-Security-Policy")) {
            response.setHeader("Content-Security-Policy", policy(sites));
        }
        if (!response.containsHeader("Permissions-Policy")) {
            response.setHeader("Permissions-Policy", PERMISSIONS);
        }
    }

    static String policy(List<String> sites) {
        return sites.isEmpty() ? POLICY : POLICY + " " + String.join(" ", sites);
    }

    private List<String> sites() {
        try {
            ObsConfig.Embed e = embed.get();
            return e == null ? List.of() : e.sites();
        } catch (RuntimeException ex) {
            return List.of();   // settings not readable: stay closed
        }
    }
}
