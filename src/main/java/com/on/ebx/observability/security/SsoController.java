package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.store.ObsStore;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single sign-on, step by step (Configuration > Sign-in):
 * <ol>
 *   <li>save the identity provider settings, and <b>check</b> them (from this server, nobody signs in);</li>
 *   <li>restart, which loads the identity provider;</li>
 *   <li><b>test</b> a sign-in: an administrator signs in at the identity provider in a separate window; what comes
 *       back (user, groups, the role they would get) is shown, and the administrator stays who they were;</li>
 *   <li><b>switch on</b>: possible only after a test sign-in that went through. It applies at once, and can be
 *       switched off again at once.</li>
 * </ol>
 */
@RestController
public class SsoController {

    private final ConfigService config;
    private final SecretResolver secrets;
    private final ObsStore store;

    public SsoController(ConfigService config, SecretResolver secrets, ObsStore store) {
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
        boolean on = SsoState.active(s);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("appName", config.get().appName());
        m.put("sso", on);
        m.put("label", on ? SsoEnvironment.label(s) : null);
        m.put("start", on ? SecurityConfig.startPath(s).substring(1) : null);
        m.put("direct", DirectAccessFilter.allowed(s, req));
        return m;
    }

    /** Where single sign-on stands: provider saved and loaded, tested, switched on. */
    @GetMapping("/api/v1/admin/sso/state")
    public Map<String, Object> state() {
        ObsConfig.Sso s = sso();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("saved", s.effectiveType());
        m.put("running", SsoState.runningType());
        m.put("loaded", s.configured() && SsoState.loaded(s));
        m.put("enabled", s.isEnabled());
        m.put("active", SsoState.active(s));
        m.put("directAccess", s.effectiveDirectAccess());
        m.put("tested", SsoState.tested());
        m.put("test", SsoState.lastTest());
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
        if (!s.configured() || !SsoState.loaded(s) || "none".equals(SsoState.runningType())) {
            res.setContentType("text/html;charset=UTF-8");
            res.getWriter().write("<!doctype html><html><head><title>Restart first</title><link rel=\"stylesheet\" href=\"app.css\"></head>"
                    + "<body class=\"setup\"><main class=\"setup-main\"><div class=\"panel\"><h2>Restart first</h2><p>The identity provider settings "
                    + "were saved after the service started. Restart it (scripts\\restart.cmd) so they are loaded, then test again.</p></div></main></body></html>");
            return;
        }
        HttpSession session = req.getSession(true);
        session.setAttribute(SsoRoles.TEST, Boolean.TRUE);
        session.setAttribute(SsoRoles.TESTER, who);
        store.event("service", "security", "sign-in", "INFO", "test sign-in with " + s.effectiveType().toUpperCase(java.util.Locale.ROOT)
                + " started by " + (who == null ? "an administrator" : who.getName()), null, Instant.now());
        res.sendRedirect(req.getContextPath() + SecurityConfig.startPath(s));
    }

    public record Switch(Boolean enabled, String directAccess) { }

    /** Switches single sign-on on (after a test sign-in that went through) or off; applies at once. */
    @PutMapping("/api/v1/admin/sso/enabled")
    public Map<String, Object> enable(@RequestBody Switch body, Authentication who) throws IOException {
        ObsConfig.Sso s = sso();
        Map<String, String> values = new LinkedHashMap<>();
        if (body.directAccess() != null) {
            String d = body.directAccess().trim().toLowerCase(java.util.Locale.ROOT);
            if (!ObsConfig.Sso.DIRECT.contains(d)) {
                throw new IllegalArgumentException("Direct sign-in: choose any, local or off.");
            }
            values.put("obs.security.sso.direct-access", d);
        }
        String direct = body.directAccess() != null ? body.directAccess().trim().toLowerCase(java.util.Locale.ROOT) : s.effectiveDirectAccess();
        boolean on = Boolean.TRUE.equals(body.enabled());
        if (on) {
            if (!s.configured()) {
                throw new IllegalStateException("Choose and save an identity provider first.");
            }
            if (!SsoState.loaded(s)) {
                throw new IllegalStateException("The identity provider settings changed since the start: restart, then test a sign-in.");
            }
            if (!SsoState.tested()) {
                throw new IllegalStateException("Test a sign-in first (Test sign-in): single sign-on is switched on only once a sign-in went through.");
            }
            SsoState.Test t = SsoState.lastTest();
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
        store.event("service", "security", "sign-in", "WARN", (body.enabled() == null ? "direct sign-in set to " + direct
                : "single sign-on switched " + (on ? "on" : "off")) + " by " + (who == null ? "an administrator" : who.getName()), null, Instant.now());
        return state();
    }

    private static String v(Map<String, String> form, String key, String dflt) {
        String x = form == null ? null : form.get(key);
        return x == null || x.isBlank() ? dflt : x.trim();
    }

    @ExceptionHandler({IllegalStateException.class, IllegalArgumentException.class})
    public ResponseEntity<Map<String, Object>> problem(RuntimeException e) {
        return ResponseEntity.status(e instanceof IllegalArgumentException ? HttpStatus.BAD_REQUEST : HttpStatus.CONFLICT)
                .body(Map.of("error", e.getMessage()));
    }
}
