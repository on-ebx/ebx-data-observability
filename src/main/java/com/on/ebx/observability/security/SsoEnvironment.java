package com.on.ebx.observability.security;

import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Turns the short obs.security.sso.* settings into Spring Boot's own OIDC and SAML 2.0 settings, at start:
 * <ul>
 *   <li>OIDC: one client registration "sso" found from the issuer URL (spring.security.oauth2.client.*), for any
 *   provider that publishes /.well-known/openid-configuration (Microsoft Entra ID, Okta, PingOne and PingFederate,
 *   AWS Cognito, Keycloak, Google...);</li>
 *   <li>SAML 2.0: one relying party "sso" read from the identity provider's metadata (spring.security.saml2.relyingparty.*),
 *   for Entra ID, ADFS, Okta, Ping, AWS IAM Identity Center and other SAML 2.0 providers.</li>
 * </ul>
 * The session cookie is also relaxed so the identity provider's answer reaches this service: SameSite=Lax for OIDC
 * (a redirect back), SameSite=None and Secure for SAML (a cross-site POST, so SAML needs HTTPS, or localhost).
 * The same SameSite=None and Secure cookie is used when the dashboard is shown in a frame of a site on another domain
 * (obs.security.embed.cross-site). Settings already written as spring.security.* in the properties file are left alone.
 */
public class SsoEnvironment implements EnvironmentPostProcessor {

    static final String REGISTRATION = "sso";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        Binder binder = Binder.get(env);
        ObsConfig.Sso sso = binder.bind("obs.security.sso", ObsConfig.Sso.class).orElseGet(ObsConfig.Sso::new);
        boolean crossSiteFrame = binder.bind("obs.security.embed.cross-site", Boolean.class).orElse(false);
        if (!sso.configured()) {
            if (crossSiteFrame) {
                env.getPropertySources().addFirst(new MapPropertySource("obs-sso", crossSiteCookie(new LinkedHashMap<>())));
            }
            return;
        }
        Map<String, Object> p = new LinkedHashMap<>();
        if ("oidc".equals(sso.effectiveType())) {
            ObsConfig.Oidc o = sso.getOidc();
            String reg = "spring.security.oauth2.client.registration." + REGISTRATION + ".";
            String prov = "spring.security.oauth2.client.provider." + REGISTRATION + ".";
            put(env, p, reg + "provider", REGISTRATION);
            put(env, p, reg + "client-id", o.getClientId());
            put(env, p, reg + "client-secret", secret(binder, o.getClientSecret()));
            put(env, p, reg + "scope", o.getScopes() == null || o.getScopes().isBlank() ? "openid,profile,email" : o.getScopes());
            put(env, p, reg + "client-name", label(sso));
            put(env, p, reg + "authorization-grant-type", "authorization_code");
            put(env, p, prov + "issuer-uri", o.getIssuerUri());
            // "sub" is in every ID token; the login id is then taken from username-claim, or the first of the usual
            // claims the provider sends (SsoRoles.loginId): AWS Cognito and some Ping setups send no preferred_username
            put(env, p, prov + "user-name-attribute", "sub");
            p.put("server.servlet.session.cookie.same-site", "lax");   // over the built-in strict
        } else {
            ObsConfig.Saml2 s = sso.getSaml2();
            String reg = "spring.security.saml2.relyingparty.registration." + REGISTRATION + ".";
            put(env, p, reg + "assertingparty.metadata-uri", location(s.getIdpMetadataUri()));
            put(env, p, reg + "entity-id", s.getEntityId());
            if (notBlank(s.getSigningKeyFile()) && notBlank(s.getSigningCertificateFile())) {
                put(env, p, reg + "signing.credentials[0].private-key-location", location(s.getSigningKeyFile()));
                put(env, p, reg + "signing.credentials[0].certificate-location", location(s.getSigningCertificateFile()));
            }
            p.put("server.servlet.session.cookie.same-site", "none");
            p.put("server.servlet.session.cookie.secure", "true");
        }
        if (crossSiteFrame) {
            crossSiteCookie(p);
        }
        // addresses sent to the identity provider follow the proxy in front of this service when it is listed in
        // obs.server.trusted-proxies (WebServerConfig): forwarded headers are never taken from anyone else, since they
        // would also set the client address that the throttle and "from this machine" rely on
        env.getPropertySources().addFirst(new MapPropertySource("obs-sso", p));
    }

    /**
     * The dashboard shown in a frame of a site on another domain (obs.security.embed.cross-site=true): browsers send the
     * sign-in cookie inside that frame only when it is SameSite=None and Secure, so this service needs HTTPS then.
     */
    private static Map<String, Object> crossSiteCookie(Map<String, Object> p) {
        p.put("server.servlet.session.cookie.same-site", "none");
        p.put("server.servlet.session.cookie.secure", "true");
        return p;
    }

    static String label(ObsConfig.Sso sso) {
        if (notBlank(sso.getLabel())) {
            return sso.getLabel().trim();
        }
        return "oidc".equals(sso.effectiveType()) ? "Single sign-on (OIDC)" : "Single sign-on (SAML)";
    }

    /** The client secret as written (ENC(...), env:, file:, vault: or plain), resolved like any password. */
    private static String secret(Binder binder, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            SecretResolver r = new SecretResolver(new ObjectMapper());
            r.configure(binder.bind("obs.secrets", ObsConfig.Secrets.class).orElseGet(ObsConfig.Secrets::new));
            String v = r.resolve(value);
            return v != null ? v : value;
        } catch (Exception e) {
            return value;
        }
    }

    /** A Windows or Unix path becomes a file: location; URLs and classpath: are kept. */
    static String location(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String t = v.trim();
        if (t.matches("(?i)(https?|file|classpath):.*")) {
            return t;
        }
        return "file:" + t.replace('\\', '/');
    }

    /** Sets a Spring property unless the properties file already sets it. */
    private static void put(ConfigurableEnvironment env, Map<String, Object> p, String key, String value) {
        if (value != null && !value.isBlank() && !env.containsProperty(key)) {
            p.put(key, value.trim());
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
