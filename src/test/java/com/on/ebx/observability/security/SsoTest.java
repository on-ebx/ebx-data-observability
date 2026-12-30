package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SsoTest {

    private static ObsConfig.Sso sso(String adminUsers, String viewerUsers, String adminGroups, String viewerGroups) {
        ObsConfig.Sso s = new ObsConfig.Sso();
        s.setType("oidc");
        s.setAdminUsers(adminUsers);
        s.setViewerUsers(viewerUsers);
        s.setAdminGroups(adminGroups);
        s.setViewerGroups(viewerGroups);
        return s;
    }

    private static SsoRoles roles(String adminUsers, String viewerUsers, String adminGroups, String viewerGroups) {
        return new SsoRoles(sso(adminUsers, viewerUsers, adminGroups, viewerGroups), e -> { });
    }

    @Test
    void onlyLoginIdsMappedToARoleGetIn() {
        SsoRoles r = roles("jane.doe@company.com, ops", "joe, ann@company.com", null, null);
        // by user name or e-mail, ignoring case
        assertThat(r.decide("jdoe", Map.of("email", "Jane.Doe@company.com")).roles()).containsExactly("ADMIN");
        assertThat(r.decide("OPS", Map.of()).roles()).containsExactly("ADMIN");
        assertThat(r.decide("joe", Map.of()).roles()).containsExactly("VIEWER");
        assertThat(r.decide("a.s", Map.of("email", "ann@company.com")).roles()).containsExactly("VIEWER");
        // anyone else: not authorized, and told their login id needs a role
        SsoRoles.Decision no = r.decide("bob", Map.of("email", "bob@company.com"));
        assertThat(no.roles()).isEmpty();
        assertThat(no.reason()).contains("login id bob (bob@company.com) is not mapped to the admin, operator or viewer role");
        // nothing mapped at all: nobody gets in
        assertThat(roles(null, null, null, null).decide("anyone", Map.of()).roles()).isEmpty();
    }

    @Test
    void starLetsEveryoneView() {
        SsoRoles r = roles("ops", "*", null, null);
        assertThat(r.decide("someone", Map.of()).roles()).containsExactly("VIEWER");
        assertThat(r.decide("ops", Map.of()).roles()).as("admin by login id, viewer as everyone").containsExactly("ADMIN", "VIEWER");
    }

    @Test
    void groupsWorkToo() {
        SsoRoles r = roles(null, null, "EBX-Obs-Admins", "EBX-Obs-Viewers");
        assertThat(r.decide("jane", Map.of("groups", List.of("Finance", "ebx-obs-admins"))).roles()).containsExactly("ADMIN");
        assertThat(r.decide("ann", Map.of("roles", List.of("EBX-Obs-Viewers"))).roles()).containsExactly("VIEWER");
        SsoRoles.Decision no = r.decide("bob", Map.of("groups", List.of("Finance")));
        assertThat(no.roles()).isEmpty();
        assertThat(no.reason()).contains("Finance");
        assertThat(r.decide("eve", Map.of()).reason()).contains("sent no groups");
        // SAML attribute lists, Entra ID ids under its own claim name, LDAP distinguished names
        SsoRoles ids = roles(null, null, "ebx admins, 3f2a-11ee", null);
        assertThat(ids.decide("u1", Map.of("http://schemas.microsoft.com/ws/2008/06/identity/claims/groups", List.of("3F2A-11EE"))).roles())
                .containsExactly("ADMIN");
        assertThat(ids.decide("u2", Map.of("memberOf", List.of("CN=EBX Admins,OU=Groups,DC=company,DC=com"))).roles())
                .containsExactly("ADMIN");
    }

    @Test
    void directSignInFollowsItsSettingOnlyWhileSingleSignOnIsOn() {
        ObsConfig.Sso s = sso("ops", null, null, null);
        SsoState state = new SsoState();
        state.started(s);   // the provider is loaded
        // single sign-on off: the built-in accounts always work, whatever direct-access says
        s.setDirectAccess("off");
        assertThat(state.active(s)).isFalse();
        assertThat(DirectAccessFilter.allowed(state, s, null)).isTrue();
        // on: off means off
        s.setEnabled(true);
        assertThat(state.active(s)).isTrue();
        assertThat(DirectAccessFilter.allowed(state, s, null)).isFalse();
        s.setDirectAccess("any");
        assertThat(DirectAccessFilter.allowed(state, s, null)).isTrue();
        // provider settings changed since the start: not loaded, so single sign-on is not in use until a restart
        s.getOidc().setClientId("another");
        assertThat(state.loaded(s)).isFalse();
    }

    @Test
    void oneLineTurnsTheBuiltInAccountsOffButOnlyWhileSingleSignOnIsOn() {
        ObsConfig.Security sec = new Binder(new MapConfigurationPropertySource(Map.of("obs.security.built-in.enabled", "false",
                "obs.security.sso.type", "oidc", "obs.security.sso.oidc.client-id", "obs", "obs.security.sso.direct-access", "any")))
                .bind("obs.security", ObsConfig.Security.class).get();
        ObsConfig.Sso s = sec.getSso();
        assertThat(s.builtInEnabled()).isFalse();
        assertThat(s.effectiveDirectAccess()).as("built-in off wins over direct-access=any").isEqualTo("off");
        SsoState state = new SsoState();
        state.started(s);
        assertThat(DirectAccessFilter.allowed(state, s, null)).as("single sign-on off: nobody is locked out").isTrue();
        s.setEnabled(true);
        assertThat(DirectAccessFilter.allowed(state, s, null)).isFalse();
        // back on with the same one line
        sec.getBuiltIn().setEnabled(true);
        assertThat(DirectAccessFilter.allowed(state, s, null)).isTrue();
        // a settings file without the line: on
        assertThat(new ObsConfig.Security().getSso().builtInEnabled()).isTrue();
    }

    private static OAuth2AuthenticationToken oidc(Map<String, Object> claims) {
        Map<String, Object> all = new LinkedHashMap<>(claims);
        all.put("sub", "00u1a2b3");
        OidcIdToken token = new OidcIdToken("t", Instant.now(), Instant.now().plusSeconds(60), all);
        DefaultOidcUser user = new DefaultOidcUser(AuthorityUtils.NO_AUTHORITIES, token, "sub");
        return new OAuth2AuthenticationToken(user, AuthorityUtils.NO_AUTHORITIES, "sso");
    }

    @Test
    void theLoginIdComesFromTheClaimsEachProviderSends() {
        // Entra ID, Okta, Keycloak: preferred_username
        OAuth2AuthenticationToken okta = oidc(Map.of("preferred_username", "jane@company.com", "email", "jane.doe@company.com"));
        assertThat(SsoRoles.loginId(okta, SsoRoles.attributes(okta.getPrincipal()), "preferred_username")).isEqualTo("jane@company.com");
        // a claim chosen in username-claim
        assertThat(SsoRoles.loginId(okta, SsoRoles.attributes(okta.getPrincipal()), "email")).isEqualTo("jane.doe@company.com");
        // AWS Cognito and some Ping setups: no preferred_username, so e-mail, then cognito:username, then sub
        OAuth2AuthenticationToken cognito = oidc(Map.of("email", "joe@company.com", "cognito:username", "joe"));
        assertThat(SsoRoles.loginId(cognito, SsoRoles.attributes(cognito.getPrincipal()), "preferred_username")).isEqualTo("joe@company.com");
        OAuth2AuthenticationToken noEmail = oidc(Map.of("cognito:username", "joe"));
        assertThat(SsoRoles.loginId(noEmail, SsoRoles.attributes(noEmail.getPrincipal()), null)).isEqualTo("joe");
        OAuth2AuthenticationToken bare = oidc(Map.of());
        assertThat(SsoRoles.loginId(bare, SsoRoles.attributes(bare.getPrincipal()), "preferred_username")).isEqualTo("00u1a2b3");
        // not OIDC (SAML, or a built-in account): the name as given (SAML NameID)
        UsernamePasswordAuthenticationToken other = UsernamePasswordAuthenticationToken.authenticated("ann@company.com", null, AuthorityUtils.NO_AUTHORITIES);
        assertThat(SsoRoles.loginId(other, Map.of("email", "x@company.com"), "email")).isEqualTo("ann@company.com");
        // AWS Cognito groups are read without setting groups-attribute
        assertThat(roles(null, null, "ebx-admins", null).decide("joe", Map.of("cognito:groups", List.of("ebx-admins"))).roles()).containsExactly("ADMIN");
    }

    @Test
    void shortSettingsBecomeSpringSettings() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("t", Map.of(
                "obs.security.sso.type", "oidc",
                "obs.security.sso.oidc.issuer-uri", "https://login.example.com/tenant/v2.0",
                "obs.security.sso.oidc.client-id", "abc",
                "obs.security.sso.oidc.client-secret", "s3cret",
                "server.servlet.session.cookie.same-site", "strict")));
        new SsoEnvironment().postProcessEnvironment(env, null);
        assertThat(env.getProperty("spring.security.oauth2.client.provider.sso.issuer-uri")).isEqualTo("https://login.example.com/tenant/v2.0");
        assertThat(env.getProperty("spring.security.oauth2.client.registration.sso.client-id")).isEqualTo("abc");
        assertThat(env.getProperty("spring.security.oauth2.client.registration.sso.client-secret")).isEqualTo("s3cret");
        // "sub" is in every ID token; the login id comes from the claims afterwards (SsoRoles.loginId)
        assertThat(env.getProperty("spring.security.oauth2.client.provider.sso.user-name-attribute")).isEqualTo("sub");
        assertThat(env.getProperty("server.servlet.session.cookie.same-site")).isEqualTo("lax");

        StandardEnvironment saml = new StandardEnvironment();
        saml.getPropertySources().addFirst(new MapPropertySource("t", Map.of(
                "obs.security.sso.type", "saml2",
                "obs.security.sso.saml2.idp-metadata-uri", "C:\\idp\\metadata.xml")));
        new SsoEnvironment().postProcessEnvironment(saml, null);
        assertThat(saml.getProperty("spring.security.saml2.relyingparty.registration.sso.assertingparty.metadata-uri")).isEqualTo("file:C:/idp/metadata.xml");
        assertThat(saml.getProperty("server.servlet.session.cookie.same-site")).isEqualTo("none");
        assertThat(saml.getProperty("server.servlet.session.cookie.secure")).isEqualTo("true");

        StandardEnvironment none = new StandardEnvironment();
        new SsoEnvironment().postProcessEnvironment(none, null);
        assertThat(none.getProperty("spring.security.oauth2.client.registration.sso.client-id")).isNull();
    }

    @Test
    void operatorsAreMappedByLoginIdOrGroupAndMayAlsoBeAdministrators() {
        ObsConfig.Sso s = sso("boss", null, null, null);
        s.setOperatorUsers("ops.lead@company.com, boss");
        s.setOperatorGroups("EBX-Ops");
        SsoRoles r = new SsoRoles(s, e -> { });
        assertThat(r.decide("x", Map.of("email", "ops.lead@company.com")).roles()).containsExactly("OPERATOR");
        assertThat(r.decide("y", Map.of("groups", List.of("ebx-ops"))).roles()).containsExactly("OPERATOR");
        assertThat(r.decide("boss", Map.of()).roles()).containsExactly("ADMIN", "OPERATOR");
        assertThat(SsoRoles.asWho(List.of("ADMIN", "OPERATOR"))).isEqualTo("an administrator and operator");
        assertThat(SsoRoles.asWho(List.of("VIEWER"))).isEqualTo("a viewer");
        assertThat(r.decide("nobody", Map.of()).roles()).isEmpty();
    }
}
