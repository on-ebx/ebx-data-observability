package com.on.ebx.observability.setup;

import com.on.ebx.observability.api.ConfigController;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.config.ConfigService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    private static final Set<String> LOCAL = Set.of("127.0.0.1", "0:0:0:0:0:0:0:1", "::1");

    private final SetupService setup;
    private final ConfigController configController;
    private final ConfigService config;
    private final LocalJvmLocator locator;

    public SetupController(SetupService setup, ConfigController configController, ConfigService config, LocalJvmLocator locator) {
        this.setup = setup;
        this.configController = configController;
        this.config = config;
        this.locator = locator;
    }

    @GetMapping("/status")
    public Map<String, Object> status(HttpServletRequest req) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("needed", setup.needed());
        m.put("allowed", allowed(req));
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
    public Map<String, Object> test(HttpServletRequest req, @RequestBody ConfigController.InstanceForm form) {
        require(req, true);
        return configController.testInstance(form);
    }

    @PostMapping("/certificate")
    public Map<String, Object> certificate(HttpServletRequest req, @RequestBody Map<String, String> body) {
        require(req, true);
        return configController.certificate(body);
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
        return java.security.MessageDigest.isEqual(want.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                got.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8));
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

    private static boolean local(HttpServletRequest req) {
        return LOCAL.contains(req.getRemoteAddr());
    }

    private static boolean admin() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a != null && a.isAuthenticated() && a.getAuthorities().stream().anyMatch(g -> "ROLE_ADMIN".equals(g.getAuthority()));
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Map<String, Object>> forbidden(SecurityException e) {
        return ResponseEntity.status(403).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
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
