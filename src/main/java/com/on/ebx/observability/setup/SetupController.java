package com.on.ebx.observability.setup;

import com.on.ebx.observability.api.EnvironmentForms;
import com.on.ebx.observability.api.EnvironmentsController;
import com.on.ebx.observability.api.FoundSecrets;
import com.on.ebx.observability.api.InstanceForm;
import com.on.ebx.observability.collect.EnvironmentCheck;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.security.ClientAddress;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The first-run setup screens' API. Open without a login, but only while setup is needed,
 * no admin account exists yet ({@link SetupService#locked()}), and only from the machine the
 * service runs on (or for a signed-in admin, who can also use it later to add environments). Writes need the X-Obs-Setup header, which a page
 * from another site cannot send, so no other web page can drive the setup.
 * <p>
 * A server without a desktop (a Linux VM, a container) can be set up from another machine:
 * start it with the environment variable OBS_SETUP_TOKEN (the deployables start scripts make
 * one and print the address), then open setup?token=... from any browser. The token only
 * works while setup is needed, and is compared in constant time.
 */
@RestController
@RequestMapping("/api/v1/setup")
public class SetupController {

    private final SetupService setup;
    private final EnvironmentForms forms;
    private final EnvironmentCheck check;
    private final ConfigService config;
    private final LocalJvmLocator locator;
    private final NotificationService notifier;
    private final FoundSecrets found;
    /** When the last test email was sent (System.nanoTime): one every few seconds at most. */
    private final AtomicLong lastMailTest = new AtomicLong();

    public SetupController(SetupService setup, EnvironmentForms forms, EnvironmentCheck check, ConfigService config, LocalJvmLocator locator,
                           NotificationService notifier, FoundSecrets found) {
        this.setup = setup;
        this.forms = forms;
        this.check = check;
        this.config = config;
        this.locator = locator;
        this.notifier = notifier;
        this.found = found;
    }

    /**
     * Whether the setup is needed and may be used from here. Open without a login, so someone who may not use it learns
     * nothing more: not where the settings file is, nor how many environments there are.
     */
    @GetMapping("/status")
    public Map<String, Object> status(HttpServletRequest req) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("needed", setup.needed());
        boolean allowed = allowed(req);
        m.put("allowed", allowed);
        if (!allowed) {
            if (setup.needed() && setup.locked()) {
                // an admin account exists: the setup page asks to sign in first
                m.put("signIn", true);
            }
            return m;
        }
        m.put("local", local(req));
        m.put("admin", admin());
        m.put("adminConfigured", setup.locked());
        if (setup.locked()) {
            // the setup then keeps that account and says so
            String user = config.get().getSecurity().getAdmin().getUser();
            m.put("adminUser", user == null || user.isBlank() ? "admin" : user.trim());
        }
        m.put("configFile", config.file().toString());
        m.put("canDiscover", locator.available());
        m.put("environments", config.get().getInstances().size());
        return m;
    }

    @GetMapping("/discover")
    public List<SetupService.Found> discover(HttpServletRequest req) {
        require(req, false);
        // a database password found in the server's settings stays here: the browser gets a reference to it
        return setup.discover(secret -> found.hold(req, secret));
    }

    @PostMapping("/test")
    public EnvironmentCheck.Result test(HttpServletRequest req, @RequestBody InstanceForm form) {
        require(req, true);
        return check.run(forms.forTest(found.resolve(req, form)));
    }

    @PostMapping("/certificate")
    public Map<String, Object> certificate(HttpServletRequest req, @RequestBody Map<String, String> body) {
        require(req, true);
        return EnvironmentsController.peekCertificate(body);
    }

    /** The mail server typed in the Alerts step, before anything is saved. */
    public record MailForm(String host, Integer port, String from, String user, String password, String to) { }

    /** Sends a test email with the mail server typed in the Alerts step (nothing is saved). */
    @PostMapping("/mail-test")
    public NotificationService.MailTest mailTest(HttpServletRequest req, @RequestBody MailForm f) {
        require(req, true);
        if (f.host() == null || f.host().isBlank()) {
            throw new IllegalArgumentException("Type the mail server first.");
        }
        String to = f.to() == null ? "" : f.to().trim();
        if (!to.matches("[^@\\s,]+@[^@\\s,]+\\.[^@\\s,]+")) {
            throw new IllegalArgumentException("Type an email address to send the test to.");
        }
        if (f.port() != null && (f.port() < 1 || f.port() > 65535)) {
            throw new IllegalArgumentException("The port is a number from 1 to 65535, usually 587.");
        }
        if (f.user() != null && !f.user().isBlank() && (f.password() == null || f.password().isEmpty())) {
            throw new IllegalArgumentException("Type the password of the mail user, or leave the user empty if the server needs no sign-in.");
        }
        long now = System.nanoTime(), last = lastMailTest.get();
        if (last != 0 && now - last < TimeUnit.SECONDS.toNanos(5) || !lastMailTest.compareAndSet(last, now)) {
            throw new IllegalStateException("A test email was just sent; wait a few seconds.");
        }
        ObsConfig.Mail m = new ObsConfig.Mail();
        m.setHost(f.host().trim());
        m.setPort(f.port() == null ? 587 : f.port());
        m.setFrom(f.from());
        m.setUser(f.user());
        return notifier.testMail(m, f.password(), to);
    }

    @PostMapping("/complete")
    public Map<String, Object> complete(HttpServletRequest req, @RequestBody SetupService.Form form) throws IOException {
        require(req, true);
        // the first-run setup never takes a found password by reference: only the environment wizard does
        if (form.environments() != null && form.environments().stream().anyMatch(e -> e != null && FoundSecrets.isRef(e.databasePassword()))) {
            throw new IllegalArgumentException("Type the database password, or leave it empty.");
        }
        return setup.complete(form);
    }

    private boolean allowed(HttpServletRequest req) {
        // once an admin account exists, only a signed-in admin: deleting every environment does not open the setup again
        return admin() || (setup.needed() && !setup.locked() && (local(req) || tokenMatches(req)));
    }

    /** OBS_SETUP_TOKEN (or obs.setup.token), sent by the setup page as the X-Obs-Setup-Token header. */
    private boolean tokenMatches(HttpServletRequest req) {
        String want = System.getenv("OBS_SETUP_TOKEN");
        if (want == null || want.isBlank()) {
            want = System.getProperty("obs.setup.token");
        }
        String got = req.getHeader("X-Obs-Setup-Token");
        if (want == null || want.isBlank() || want.trim().length() < 16 || got == null) {
            return false;
        }
        return MessageDigest.isEqual(want.trim().getBytes(StandardCharsets.UTF_8),
                got.trim().getBytes(StandardCharsets.UTF_8));
    }

    private void require(HttpServletRequest req, boolean write) {
        if (!allowed(req)) {
            throw new SecurityException(setup.needed() && setup.locked()
                    ? "An admin account already exists: sign in as admin, then open the setup again."
                    : setup.needed()
                    ? "Open the setup on the machine where the service runs (http://localhost:...), use the setup address printed by the start script, or sign in as admin."
                    : "Setup is already done. Sign in as admin to add environments.");
        }
        if (write && !"1".equals(req.getHeader("X-Obs-Setup"))) {
            throw new SecurityException("Missing setup header.");
        }
    }

    /** This machine itself; never a request relayed by a reverse proxy running here. */
    private static boolean local(HttpServletRequest req) {
        return ClientAddress.fromThisMachine(req);
    }

    private static boolean admin() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a != null && a.isAuthenticated() && a.getAuthorities().stream().anyMatch(g -> "ROLE_ADMIN".equals(g.getAuthority()));
    }

    /**
     * The first-run setup's address is /setup: while the setup is needed the dashboard's address opens it, and the older
     * addresses (/startup, /setup.html) send people on to it, with their query (the setup token). Only for requests
     * from the browser: /setup itself shows setup.html by a forward, which this filter does not see.
     */
    @Bean
    static FilterRegistrationBean<OncePerRequestFilter> setupRedirect(SetupService setup) {
        OncePerRequestFilter f = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
                String p = req.getRequestURI().substring(req.getContextPath().length());
                boolean old = "GET".equals(req.getMethod()) && ("/startup".equals(p) || "/setup.html".equals(p));
                if (old || (("/".equals(p) || "/index.html".equals(p)) && setup.needed())) {
                    rsp.setStatus(302);
                    rsp.setHeader("Location", req.getContextPath() + "/setup" + (old && req.getQueryString() != null ? "?" + req.getQueryString() : ""));
                    return;
                }
                chain.doFilter(req, rsp);
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>(f);
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return reg;
    }
}
