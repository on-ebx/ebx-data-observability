package com.on.ebx.observability.security;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.SecretResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;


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
        return new ConfigUsers(config, secrets, encoder);
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, Environment env, LoginThrottle throttle) throws Exception {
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
                    a.requestMatchers(HttpMethod.GET, "/favicon.ico", "/favicon.svg", "/images/**", "/app.css", "/setup.html", "/setup.js", "/fields.js", "/i18n/**").permitAll();
                    // first-run setup: the controller itself allows it only while needed, from this machine or for an admin
                    a.requestMatchers("/api/v1/setup/**").permitAll();
                    a.requestMatchers("/api/v1/admin/**").hasRole("ADMIN");
                    // a user's own screen preferences: viewers may change them too
                    a.requestMatchers("/api/v1/me/**").hasRole("VIEWER");
                    a.requestMatchers(HttpMethod.GET, "/api/**").hasRole("VIEWER");
                    a.requestMatchers("/api/**").hasRole("ADMIN");
                    a.requestMatchers("/actuator/**").hasRole("ADMIN");
                    a.anyRequest().hasRole("VIEWER");
                })
                .httpBasic(Customizer.withDefaults())
                .addFilterBefore(throttle.filter(), BasicAuthenticationFilter.class)
                .headers(h -> h
                        .frameOptions(f -> f.sameOrigin())
                        .contentSecurityPolicy(c -> c.policyDirectives("default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; "
                                + "script-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'self'"))
                        .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN)));
        return http.build();
    }
}
