package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.store.ObsStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Single sign-on, step by step (Configuration > Sign-in):
 * <ol>
 *   <li>save the identity provider settings, and <b>check</b> them (from this server, nobody signs in);</li>
 *   <li>restart, which loads the identity provider;</li>
 *   <li><b>test</b> a sign-in: an administrator signs in at the identity provider in a separate window; what comes
 *       back (user, groups, the role they would get) is shown, and the administrator stays who they were;</li>
 *   <li><b>switch on</b>: possible only after a test sign-in that went through. It applies at once.</li>
 *   <li><b>switch off</b>: people sign in with the built-in accounts again, at once. An administrator who signed in with
 *       single sign-on first <b>tests a built-in sign-in</b> (an administrator's user name and password, checked without
 *       signing in), so it is known that someone can still get in.</li>
 * </ol>
 * The built-in accounts can be turned off altogether with one line of the properties file,
 * obs.security.built-in.enabled=false; it applies while single sign-on is on.
 */
@RestController
public class SsoController {

    private final ConfigService config;
    private final SecretResolver secrets;
    private final ObsStore store;
    private final SsoState state;
    private final UserDetailsService users;
    private final PasswordEncoder encoder;
    private final LoginThrottle throttle;

    public SsoController(ConfigService config, SecretResolver secrets, ObsStore store, SsoState state, UserDetailsService users,
                         PasswordEncoder encoder, LoginThrottle throttle) {
        this.state = state;
        this.users = users;
        this.encoder = encoder;
        this.throttle = throttle;
        this.config = config;
        this.secrets = secrets;
        this.store = store;
    }

    private ObsConfig.Sso sso() {
        return config.get().getSecurity().getSso();
    }

    /** For the sign-in page (no sign-in needed): what it offers to this visitor. */
    @GetMapping("/api/v1/signin-info")
    public Map<String, Object> signinInfo(HttpServletRequest req) {
        ObsConfig.Sso s = sso();
        boolean on = state.active(s);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("appName", config.get().appName());
        m.put("sso", on);
        m.put("label", on ? SsoEnvironment.label(s) : null);
        m.put("start", on ? SecurityConfig.startPath(s).substring(1) : null);
        m.put("direct", DirectAccessFilter.allowed(state, s, req));
        return m;
    }

    /** Where single sign-on stands: provider saved and loaded, tested, switched on. */
    @GetMapping("/api/v1/admin/sso/state")
    public Map<String, Object> state() {
        ObsConfig.Sso s = sso();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("saved", s.effectiveType());
        m.put("running", state.running());
        m.put("loaded", s.configured() && state.loaded(s));
        m.put("enabled", s.isEnabled());
        m.put("active", state.active(s));
        m.put("directAccess", s.effectiveDirectAccess());
        m.put("builtIn", s.builtInEnabled());
        m.put("tested", state.tested());
        m.put("test", state.last());
        m.put("directTested", state.directTested());
        m.put("directTest", state.lastDirect());
        return m;
    }

    /** Checks the settings as typed (saved or not) from this server; nobody signs in. */
    @PostMapping("/api/v1/admin/sso/check")
    public Map<String, Object> check(@RequestBody Map<String, String> form) {
        ObsConfig.Sso saved = sso();
        String type = v(form, "type", saved.effectiveType());
        SsoCheck c = new SsoCheck();
        List<SsoCheck.Line> lines;
        if ("oidc".equals(type)) {
            String secret = v(form, "clientSecret", null);
            if (secret == null) {
                secret = saved.getOidc().getClientSecret();   // empty box: the saved secret
            }
            lines = c.oidc(v(form, "issuerUri", null), v(form, "clientId", null), secrets.resolveLenient(secret));
        } else if ("saml2".equals(type)) {
            lines = c.saml2(v(form, "idpMetadataUri", null), v(form, "signingKeyFile", null), v(form, "signingCertificateFile", null),
                    config.get().getServer().getHttps().isEnabled());
        } else {
            throw new IllegalArgumentException("Choose OIDC or SAML first.");
        }
        return SsoCheck.view(lines);
    }

    /** Starts a test sign-in (in its own window): the identity provider loaded now, whether single sign-on is on or not. */
    @GetMapping("/sso/test")
    public void test(HttpServletRequest req, HttpServletResponse res, Authentication who) throws IOException {
        ObsConfig.Sso s = sso();
        if (!s.configured() || !state.loaded(s) || "none".equals(state.running())) {
            res.setContentType("text/html;charset=UTF-8");
            res.getWriter().write("<!doctype html><html><head><title>Restart first</title><link rel=\"stylesheet\" href=\"app.css\"></head>"
                    + "<body class=\"setup\"><main class=\"setup-main\"><div class=\"panel\"><h2>Restart first</h2><p>The identity provider settings "
                    + "were saved after the service started. Restart it (scripts\\restart.cmd) so they are loaded, then test again.</p></div></main></body></html>");
            return;
        }
        HttpSession session = req.getSession(true);
        session.setAttribute(SsoRoles.TEST, Boolean.TRUE);
        session.setAttribute(SsoRoles.TESTER, who);
        store.event("service", ObsStore.AUDIT, "sign-in", "INFO", "test sign-in with " + s.effectiveType().toUpperCase(Locale.ROOT)
                + " started by " + (who == null ? "an administrator" : who.getName()), null, Instant.now());
        res.sendRedirect(req.getContextPath() + SecurityConfig.startPath(s));
    }

    /** A user name and password to test; the password is never kept or logged. */
    public record DirectSignIn(String user, String password) { }

    /**
     * Tests a built-in sign-in (the admin account or a named administrator) without signing in, before single sign-on
     * is switched off: it must work and be an administrator. A wrong password counts like one on the sign-in page.
     */
    @PostMapping("/api/v1/admin/sso/test-direct")
    public Map<String, Object> testDirect(@RequestBody DirectSignIn body, HttpServletRequest req, Authentication who) {
        String user = body == null || body.user() == null ? "" : body.user().trim();
        if (user.isEmpty() || body.password() == null || body.password().isEmpty()) {
            throw new IllegalArgumentException("Type the user name and password of the built-in admin account or of a named administrator.");
        }
        String reason = null;
        try {
            UserDetails u = users.loadUserByUsername(user);
            if (!encoder.matches(body.password(), u.getPassword())) {
                reason = "wrong user name or password";
            } else if (!u.isEnabled()) {
                reason = "this account cannot sign in with a password (switched off, or password rules are \"single sign-on only\")";
            } else if (u.getAuthorities().stream().noneMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) {
                reason = "this account is not an administrator: after single sign-on is off, nobody could change settings with it";
            }
        } catch (UsernameNotFoundException e) {
            reason = "wrong user name or password";
        }
        if ("wrong user name or password".equals(reason)) {
            throttle.recordFailure(req.getRemoteAddr());
        }
        state.recordDirect(new SsoState.DirectTest(Instant.now(), reason == null, user, reason));
        store.event("service", ObsStore.AUDIT, "sign-in", reason == null ? "INFO" : "WARN", "built-in sign-in of " + user + " tested by "
                + (who == null ? "an administrator" : who.getName()) + (reason == null ? ": it works" : ": " + reason), null, Instant.now());
        return state();
    }

    public record Switch(Boolean enabled, String directAccess) { }

    /** Switches single sign-on on (after a test sign-in that went through) or off; applies at once. */
    @PutMapping("/api/v1/admin/sso/enabled")
    public Map<String, Object> enable(@RequestBody Switch body, Authentication who) throws IOException {
        ObsConfig.Sso s = sso();
        Map<String, String> values = new LinkedHashMap<>();
        String direct = s.effectiveDirectAccess();
        if (body.directAccess() != null) {
            String d = body.directAccess().trim().toLowerCase(Locale.ROOT);
            if (!ObsConfig.Sso.DIRECT.contains(d)) {
                throw new IllegalArgumentException("Direct sign-in: choose any, local or off.");
            }
            if (s.builtInEnabled()) {
                values.put("obs.security.sso.direct-access", d);
                direct = d;
            } else if (!"off".equals(d)) {
                throw new IllegalStateException("The built-in accounts are turned off in the properties file (obs.security.built-in.enabled=false): "
                        + "set it to true to allow direct sign-in.");
            }
        }
        boolean on = Boolean.TRUE.equals(body.enabled());
        if (Boolean.FALSE.equals(body.enabled()) && state.active(s) && (who == null || who instanceof SsoRoles.SsoAuthentication) && !state.directTested()) {
            throw new IllegalStateException("Test a built-in sign-in first (Test built-in sign-in): the user name and password of the admin account "
                    + "or of a named administrator, so someone can still get in once single sign-on is off.");
        }
        if (on) {
            if (!s.configured()) {
                throw new IllegalStateException("Choose and save an identity provider first.");
            }
            if (!state.loaded(s)) {
                throw new IllegalStateException("The identity provider settings changed since the start: restart, then test a sign-in.");
            }
            if (!state.tested()) {
                throw new IllegalStateException("Test a sign-in first (Test sign-in): single sign-on is switched on only once a sign-in went through.");
            }
            SsoState.Test t = state.last();
            if ("off".equals(direct) && (t == null || !t.roles().contains("ADMIN"))) {
                throw new IllegalStateException("With direct sign-in off, the tested login id must be an administrator, or nobody could change settings. "
                        + "Map it to the admin role, or keep direct sign-in.");
            }
        }
        if (body.enabled() != null) {
            values.put("obs.security.sso.enabled", String.valueOf(on));
        }
        if (values.isEmpty()) {
            throw new IllegalArgumentException("Nothing to change.");
        }
        config.setValues(values);
        store.event("service", ObsStore.AUDIT, "sign-in", "WARN", (body.enabled() == null ? "direct sign-in set to " + direct
                : "single sign-on switched " + (on ? "on" : "off")) + " by " + (who == null ? "an administrator" : who.getName()), null, Instant.now());
        return state();
    }

    private static String v(Map<String, String> form, String key, String dflt) {
        String x = form == null ? null : form.get(key);
        return x == null || x.isBlank() ? dflt : x.trim();
    }
}
