package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.logout.LogoutSuccessHandler;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;

/**
 * Where Sign out leads once this service's session has ended. Someone who signed in with single sign-on goes on to the
 * identity provider's sign-out address (obs.security.sso.logout-url), so the company sign-in ends too and the next
 * visit asks for it again; everyone else, or when no address is set, sees this service's signed-out page.
 *
 * <p>The address may hold {return} (this service's signed-out page, for the provider to send people back to) and
 * {id_token} (the OIDC ID token, which most providers want as id_token_hint); both are URL-encoded.
 */
public final class SsoLogout implements LogoutSuccessHandler {

    static final String SIGNED_OUT = "/signed-out.html";

    private final Supplier<ObsConfig.Sso> sso;

    public SsoLogout(Supplier<ObsConfig.Sso> sso) {
        this.sso = sso;
    }

    @Override
    public void onLogoutSuccess(HttpServletRequest req, HttpServletResponse res, Authentication auth) throws IOException {
        String back = ServletUriComponentsBuilder.fromContextPath(req).path(SIGNED_OUT).toUriString();
        String url = sso.get().getLogoutUrl();
        if (url != null && fromSingleSignOn(auth)) {
            res.sendRedirect(target(url, back, idToken(auth)));
        } else {
            res.sendRedirect(req.getContextPath() + SIGNED_OUT);
        }
    }

    /** A single sign-on sign-in (OIDC or SAML): not a built-in account, which signs in with a user name and password. */
    static boolean fromSingleSignOn(Authentication auth) {
        return auth != null && !(auth instanceof UsernamePasswordAuthenticationToken);
    }

    /** The identity provider's sign-out address with {return} and {id_token} filled in (URL-encoded; empty when unknown). */
    static String target(String url, String back, String idToken) {
        return url.replace("{return}", encode(back)).replace("{id_token}", encode(idToken));
    }

    private static String idToken(Authentication auth) {
        return auth != null && auth.getPrincipal() instanceof OidcUser u && u.getIdToken() != null ? u.getIdToken().getTokenValue() : null;
    }

    private static String encode(String v) {
        return v == null ? "" : URLEncoder.encode(v, StandardCharsets.UTF_8);
    }
}
