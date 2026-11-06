package com.onebx.observability.security;

import com.onebx.observability.config.ConfigService;
import com.onebx.observability.config.ObsConfig;
import com.onebx.observability.config.SecretResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Two roles: VIEWER (report, alerts, events) and ADMIN (configuration,
 * known-issue rules, approvals). The MCP endpoint uses its own per-client
 * bearer tokens; Prometheus scraping and the health probe are open.
 */
@Configuration
public class SecurityConfig {

    private static final Logger LOG = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService users(ConfigService config, SecretResolver secrets, PasswordEncoder encoder) {
        ObsConfig.Security sec = config.get().getSecurity();
        InMemoryUserDetailsManager m = new InMemoryUserDetailsManager();
        String adminUser = sec.getAdmin().getUser() == null ? "admin" : sec.getAdmin().getUser();
        String adminPwd = secrets.resolve(sec.getAdmin().getPassword());
        if (adminPwd == null || adminPwd.isBlank()) {
            byte[] b = new byte[12];
            new SecureRandom().nextBytes(b);
            adminPwd = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
            LOG.warn("No obs.security.admin.password configured. One-time admin password for user '{}': {}", adminUser, adminPwd);
        }
        m.createUser(User.withUsername(adminUser).password(encoder.encode(adminPwd)).roles("ADMIN", "VIEWER").build());
        String viewerPwd = secrets.resolve(sec.getViewer().getPassword());
        if (viewerPwd != null && !viewerPwd.isBlank()) {
            String viewerUser = sec.getViewer().getUser() == null ? "viewer" : sec.getViewer().getUser();
            m.createUser(User.withUsername(viewerUser).password(encoder.encode(viewerPwd)).roles("VIEWER").build());
        }
        return m;
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, Environment env) throws Exception {
        String mcpPath = env.getProperty("obs.ai.mcp.path", "/mcp");
        boolean openPrometheus = Boolean.parseBoolean(env.getProperty("obs.metrics.prometheus.public", "true"));
        http
                .csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(a -> {
                    a.requestMatchers(mcpPath, mcpPath + "/**").permitAll();
                    a.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
                    if (openPrometheus) {
                        a.requestMatchers("/actuator/prometheus").permitAll();
                    }
                    a.requestMatchers(HttpMethod.GET, "/api/v1/theme").permitAll();
                    a.requestMatchers("/api/v1/admin/**").hasRole("ADMIN");
                    a.requestMatchers(HttpMethod.GET, "/api/**").hasRole("VIEWER");
                    a.requestMatchers("/api/**").hasRole("ADMIN");
                    a.requestMatchers("/actuator/**").hasRole("ADMIN");
                    a.anyRequest().hasRole("VIEWER");
                })
                .httpBasic(Customizer.withDefaults())
                .headers(h -> h.frameOptions(f -> f.sameOrigin()));
        return http.build();
    }
}
