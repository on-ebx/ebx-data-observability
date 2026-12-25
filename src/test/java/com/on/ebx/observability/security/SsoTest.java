package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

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
        assertThat(r.decide("jdoe", Map.of("email", "Jane.Doe@company.com")).roles()).containsExactly("ADMIN", "OPERATOR", "VIEWER");
        assertThat(r.decide("OPS", Map.of()).roles()).containsExactly("ADMIN", "OPERATOR", "VIEWER");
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
        assertThat(r.decide("ops", Map.of()).roles()).containsExactly("ADMIN", "OPERATOR", "VIEWER");
    }

    @Test
    void groupsWorkToo() {
        SsoRoles r = roles(null, null, "EBX-Obs-Admins", "EBX-Obs-Viewers");
        assertThat(r.decide("jane", Map.of("groups", List.of("Finance", "ebx-obs-admins"))).roles()).containsExactly("ADMIN", "OPERATOR", "VIEWER");
        assertThat(r.decide("ann", Map.of("roles", List.of("EBX-Obs-Viewers"))).roles()).containsExactly("VIEWER");
        SsoRoles.Decision no = r.decide("bob", Map.of("groups", List.of("Finance")));
        assertThat(no.roles()).isEmpty();
        assertThat(no.reason()).contains("Finance");
        assertThat(r.decide("eve", Map.of()).reason()).contains("sent no groups");
        // SAML attribute lists, Entra ID ids under its own claim name, LDAP distinguished names
        SsoRoles ids = roles(null, null, "ebx admins, 3f2a-11ee", null);
        assertThat(ids.decide("u1", Map.of("http://schemas.microsoft.com/ws/2008/06/identity/claims/groups", List.of("3F2A-11EE"))).roles())
                .containsExactly("ADMIN", "OPERATOR", "VIEWER");
        assertThat(ids.decide("u2", Map.of("memberOf", List.of("CN=EBX Admins,OU=Groups,DC=company,DC=com"))).roles())
                .containsExactly("ADMIN", "OPERATOR", "VIEWER");
    }

    @Test
    void operatorsByLoginIdOrGroupAndAdminsComeFirst() {
        ObsConfig.Sso s = sso("ops-lead", null, "ebx-admins", "ebx-viewers");
        s.setOperatorUsers("night.shift@company.com");
        s.setOperatorGroups("EBX-Operators");
        SsoRoles r = new SsoRoles(s, e -> { });
        assertThat(r.decide("ns", Map.of("email", "Night.Shift@company.com")).roles()).containsExactly("OPERATOR", "VIEWER");
        assertThat(r.decide("tom", Map.of("groups", List.of("ebx-operators"))).roles()).containsExactly("OPERATOR", "VIEWER");
        // in the operator and the admin groups: the higher role
        assertThat(r.decide("amy", Map.of("groups", List.of("ebx-operators", "ebx-admins"))).roles()).containsExactly("ADMIN", "OPERATOR", "VIEWER");
        assertThat(r.decide("vic", Map.of("groups", List.of("ebx-viewers"))).roles()).containsExactly("VIEWER");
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
        assertThat(env.getProperty("spring.security.oauth2.client.provider.sso.user-name-attribute")).isEqualTo("preferred_username");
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
}
