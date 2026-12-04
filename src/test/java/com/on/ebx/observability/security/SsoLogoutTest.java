package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Sign out: built-in accounts see the signed-out page; single sign-on goes on to the identity provider's sign-out. */
class SsoLogoutTest {

    private static String signOut(String logoutUrl, Authentication auth) throws Exception {
        ObsConfig.Sso sso = new ObsConfig.Sso();
        sso.setLogoutUrl(logoutUrl);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/logout");
        req.setScheme("https");
        req.setServerName("obs.example.com");
        req.setServerPort(443);
        MockHttpServletResponse res = new MockHttpServletResponse();
        new SsoLogout(() -> sso).onLogoutSuccess(req, res, auth);
        return res.getRedirectedUrl();
    }

    private static Authentication oidc() {
        OidcIdToken token = new OidcIdToken("eyJ.token.sig", Instant.now(), Instant.now().plusSeconds(60), Map.of("sub", "jane"));
        DefaultOidcUser user = new DefaultOidcUser(AuthorityUtils.createAuthorityList("ROLE_VIEWER"), token);
        return new OAuth2AuthenticationToken(user, user.getAuthorities(), "sso");
    }

    @Test
    void singleSignOnGoesOnToTheIdentityProvidersSignOut() throws Exception {
        String url = "https://idp.example.com/logout?id_token_hint={id_token}&post_logout_redirect_uri={return}";
        assertThat(signOut(url, oidc()))
                .isEqualTo("https://idp.example.com/logout?id_token_hint=eyJ.token.sig&post_logout_redirect_uri=https%3A%2F%2Fobs.example.com%2Fsigned-out.html");
        // SAML (or any single sign-on without an ID token): the placeholder is left empty
        Authentication saml = new TestingAuthenticationToken("jane", null, "ROLE_VIEWER");
        assertThat(signOut(url, saml)).startsWith("https://idp.example.com/logout?id_token_hint=&post_logout_redirect_uri=https%3A");
    }

    @Test
    void builtInAccountsAndNoAddressShowTheSignedOutPage() throws Exception {
        Authentication builtIn = UsernamePasswordAuthenticationToken.authenticated("admin", null, AuthorityUtils.createAuthorityList("ROLE_ADMIN"));
        assertThat(signOut("https://idp.example.com/logout", builtIn)).isEqualTo("/signed-out.html");
        assertThat(signOut(null, oidc())).isEqualTo("/signed-out.html");
        assertThat(signOut("https://idp.example.com/logout", null)).isEqualTo("/signed-out.html");
    }
}
