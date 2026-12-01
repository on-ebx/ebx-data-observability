package com.on.ebx.observability.setup;

import com.on.ebx.observability.api.EnvironmentForms;
import com.on.ebx.observability.api.EnvironmentsController;
import com.on.ebx.observability.api.InstanceForm;
import com.on.ebx.observability.collect.EnvironmentCheck;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.config.ConfigService;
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

/**
 * The first-run setup screens' API. Open without a login, but only while setup is needed
 * and only from the machine the service runs on (or for a signed-in admin, who can also
 * use it later to add environments). Writes need the X-Obs-Setup header, which a page
 * from another site cannot send, so no other web page can drive the setup.
 * <p>
 * A server without a desktop (a Linux VM, a container) can be set up from another machine:
 * start it with the environment variable OBS_SETUP_TOKEN (the deployables start scripts make
 * one and print the address), then open setup.html?token=... from any browser. The token only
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

    public SetupController(SetupService setup, EnvironmentForms forms, EnvironmentCheck check, ConfigService config, LocalJvmLocator locator) {
        this.setup = setup;
        this.forms = forms;
        this.check = check;
        this.config = config;
        this.locator = locator;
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
            return m;
        }
        m.put("local", local(req));
        m.put("admin", admin());
        m.put("adminConfigured", setup.adminConfigured());
        m.put("configFile", config.file().toString());
        m.put("canDiscover", locator.available());
        m.put("environments", config.get().getInstances().size());
        return m;
    }

    @GetMapping("/discover")
    public List<SetupService.Found> discover(HttpServletRequest req) {
        require(req, false);
        return setup.discover();
    }

    @PostMapping("/test")
    public EnvironmentCheck.Result test(HttpServletRequest req, @RequestBody InstanceForm form) {
        require(req, true);
        return check.run(forms.forTest(form));
    }

    @PostMapping("/certificate")
    public Map<String, Object> certificate(HttpServletRequest req, @RequestBody Map<String, String> body) {
        require(req, true);
        return EnvironmentsController.peekCertificate(body);
    }

    @PostMapping("/complete")
    public Map<String, Object> complete(HttpServletRequest req, @RequestBody SetupService.Form form) throws IOException {
        require(req, true);
        return setup.complete(form);
    }

    private boolean allowed(HttpServletRequest req) {
        return admin() || (setup.needed() && (local(req) || tokenMatches(req)));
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
            throw new SecurityException(setup.needed()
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

    /** While setup is needed, the report's address opens the setup instead. */
    @Bean
    static FilterRegistrationBean<OncePerRequestFilter> setupRedirect(SetupService setup) {
        OncePerRequestFilter f = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
                String p = req.getRequestURI();
                if (("/".equals(p) || "/index.html".equals(p)) && setup.needed()) {
                    rsp.setStatus(302);
                    rsp.setHeader("Location", "/setup.html");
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
