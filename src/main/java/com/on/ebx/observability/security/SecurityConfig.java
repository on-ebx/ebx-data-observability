package com.on.ebx.observability.security;

import com.on.ebx.observability.access.AreaFilter;
import com.on.ebx.observability.access.BuiltInAccounts;
import com.on.ebx.observability.access.PasswordChangeFilter;
import com.on.ebx.observability.access.Permissions;
import com.on.ebx.observability.access.Role;
import com.on.ebx.observability.access.UserStore;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.setup.SetupService;
import com.on.ebx.observability.store.ObsStore;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.logout.LogoutFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;
import org.springframework.security.web.access.ExceptionTranslationFilter;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.util.ClassUtils;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.Supplier;


/**
 * Three roles ({@link Role}): VIEWER (dashboard, alerts, events), ADMIN (configuration, users and permissions, known-issue
 * rules, approvals) and OPERATOR (the control plane, /api/v1/control). A person has exactly the roles given, and may do
 * what any of them allows; every role may view. On top of the roles, each
 * screen area may be read-write, read-only or hidden per role ({@link AreaFilter}, {@link Permissions}), and a named user
 * whose password an administrator chose changes it first ({@link PasswordChangeFilter}). The MCP endpoint uses its own
 * per-client bearer tokens; Prometheus scraping and the health probe are open.
 *
 * <p>People sign in with the built-in admin account or a named user (HTTP basic, or the sign-in page), or with single
 * sign-on (OIDC or SAML 2.0). The identity provider is loaded at start (obs.security.sso.type) so an administrator can
 * test a sign-in; single sign-on is then switched on (obs.security.sso.enabled), which applies at once. Only login ids
 * mapped to the admin, operator or viewer role get in ({@link SsoRoles}). The built-in accounts can stay as a direct way in
 * (obs.security.sso.direct-access: any, local or off; {@link DirectAccessFilter}), or be turned off with one line,
 * obs.security.built-in.enabled=false, which applies while single sign-on is on.
 */
@Configuration
public class SecurityConfig {

    private static final Logger LOG = LoggerFactory.getLogger(SecurityConfig.class);

    /**
     * The pages and files anyone may load (GET) without signing in: the sign-in, signed-out and setup pages and what
     * they need. A name ending in /** stands for everything under that folder.
     */
    static final String[] OPEN_FILES = {"/favicon.ico", "/favicon.svg", "/images/**", "/app.css", "/setup", "/startup", "/setup.html", "/setup.js", "/fields.js",
        "/i18n/**", "/signin", "/signed-out", "/sso-test-done", "/signed-out.html", "/signin.html", "/signin.js", "/signin.css", "/signed-out.js", "/fonts/**", "/sso-test-done.html",
        "/sso-test-done.js", "/api/v1/theme", "/api/v1/signin-info"};

    /**
     * A GET of one of {@link #OPEN_FILES}, from the request's path without the context path. Used by
     * {@link RememberedPasswordFilter}, so a password the browser remembers is not checked there.
     */
    static boolean openFile(HttpServletRequest req) {
        if (!"GET".equalsIgnoreCase(req.getMethod())) {
            return false;
        }
        String path = req.getRequestURI().substring(req.getContextPath().length());
        return Arrays.stream(OPEN_FILES).anyMatch(f -> f.endsWith("/**") ? path.startsWith(f.substring(0, f.length() - 2)) : path.equals(f));
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /** Tells the audit trail when a session ends, so an expired session is recorded. */
    @Bean
    HttpSessionEventPublisher sessionEvents() {
        return new HttpSessionEventPublisher();
    }

    @Bean
    UserDetailsService users(ConfigService config, SecretResolver secrets, PasswordEncoder encoder, UserStore named) {
        return new ConfigUsers(config, secrets, encoder, named);
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, Environment env, LoginThrottle throttle, ConfigService config, ObsStore store,
                                    SsoState ssoState, SecretResolver secrets, AuditTrail audit, SetupService setup,
                                    Permissions permissions, UserStore named, BuiltInAccounts builtIn) throws Exception {
        ObsConfig.Sso sso = config.get().getSecurity().getSso();
        ssoState.started(sso);
        Supplier<ObsConfig.Sso> live = () -> config.get().getSecurity().getSso();
        String mcpPath = env.getProperty("obs.ai.mcp.path", "/mcp");
        // open to anyone only when asked for (obs.metrics.prometheus.public=true, read at start); otherwise a scraper sends
        // the metrics token, or signs in as a viewer
        boolean openPrometheus = config.get().getMetrics().getPrometheus().isPublic();
        // where someone who is not signed in goes, also after a wrong HTTP basic password
        AuthenticationEntryPoint signIn = entryPoint(live, ssoState);
        http
                .csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(a -> {
                    // the error page of a refused request (a 401 sent to a script) is shown as it is, not sent to sign in
                    a.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    a.requestMatchers(mcpPath, mcpPath + "/**").permitAll();
                    a.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
                    if (openPrometheus) {
                        a.requestMatchers("/actuator/prometheus").permitAll();
                    } else {
                        a.requestMatchers("/actuator/prometheus").hasAnyRole("METRICS", "ADMIN", "OPERATOR", "VIEWER");
                    }
                    a.requestMatchers(HttpMethod.GET, OPEN_FILES).permitAll();
                    apiRules(a);
                })
                // a password the browser remembers from an earlier sign-in is not checked where it is not needed (open pages,
                // the first-run setup, a session): an old account must not bring the browser's password box back. First, so a
                // dropped password is not a password attempt for the filters after it.
                .addFilterBefore(new RememberedPasswordFilter(setup::needed), BasicAuthenticationFilter.class)
                // the screens' changing calls (POST, PUT, DELETE) only from this site's own pages: no cross-site request forgery.
                // Before Sign out and the sign-in form, so another site can neither sign someone out nor in
                .addFilterBefore(new SameOriginFilter(), LogoutFilter.class)
                .addFilterBefore(throttle.filter(), BasicAuthenticationFilter.class)
                .addFilterBefore(new MetricsTokenFilter(() -> config.get().getMetrics().getPrometheus(), secrets, throttle), BasicAuthenticationFilter.class)
                .addFilterBefore(new DirectAccessFilter(live, ssoState), BasicAuthenticationFilter.class)
                // changes to people apply at their next request: a deleted, switched-off or reset user's session ends, new
                // roles apply at once (before the audit trail, so it records who the person is now)
                .addFilterBefore(new SessionCheck(named, builtIn, () -> ssoState.active(live.get()),
                        req -> DirectAccessFilter.allowed(ssoState, live.get(), req)), ExceptionTranslationFilter.class)
                // the audit trail: every change and download, with the account, after sign-in and before the role check
                .addFilterBefore(audit.filter(), ExceptionTranslationFilter.class)
                // after the role check: a password chosen by an administrator is changed first, then the permissions of
                // the screen areas (hidden, read-only) apply to the API too
                .addFilterAfter(new AreaFilter(permissions), AuthorizationFilter.class)
                .addFilterAfter(new PasswordChangeFilter(named), AuthorizationFilter.class)
                // direct sign-in: HTTP basic for scripts and tools, and the form of the sign-in page for people
                // a wrong HTTP basic password is answered like no sign-in (the entry point below), not with the browser's
                // password box: pages go to the sign-in page, the page's own calls get 401, scripts get 401 with HTTP basic.
                // The wrong password still counts in LoginThrottle.
                .httpBasic(b -> b.authenticationEntryPoint(signIn))
                .formLogin(f -> f.loginPage("/signin").loginProcessingUrl("/login/direct").failureUrl("/signin?error=direct").permitAll())
                // Sign out is a POST from this site's pages (SameOriginFilter): a link or image on another site cannot sign anyone out
                .logout(l -> l.logoutRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/logout")).logoutSuccessHandler(new SsoLogout(live)).invalidateHttpSession(true).deleteCookies("JSESSIONID"))
                .headers(h -> h
                        // who may show the dashboard in a frame (obs.security.embed.allowed-sites), and the content security policy
                        .frameOptions(f -> f.disable())
                        .addHeaderWriter(new FrameHeaders(() -> config.get().getSecurity().getEmbed()))
                        .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN)));
        if (sso.configured()) {
            singleSignOn(http, sso, live, ssoState, store);
        }
        http.exceptionHandling(e -> e.authenticationEntryPoint(signIn));
        // the address to come back to after signing in is kept for pages only: a refused script or page call makes no session
        HttpSessionRequestCache comeBack = new HttpSessionRequestCache();
        comeBack.setRequestMatcher(req -> !forScripts(req) && !"XMLHttpRequest".equals(req.getHeader("X-Requested-With")));
        http.requestCache(c -> c.requestCache(comeBack));
        return http.build();
    }

    /** Who may call the API, the pages and the actuator: the role of each path, most precise first (then AreaFilter). */
    private static void apiRules(AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry a) {
        // first-run setup: the controller itself allows it only while needed, from this machine or for an admin
        a.requestMatchers("/api/v1/setup/**").permitAll();
        a.requestMatchers("/api/v1/admin/**", "/sso/test").hasRole("ADMIN");
        // the Java processes of this machine (the environment wizard): listing them attaches to each one
        a.requestMatchers("/api/v1/jmx/**").hasRole("ADMIN");
        // this service's own status and log files (the status bar): administrators and operators, never viewers
        a.requestMatchers("/api/v1/service", "/api/v1/service/**").hasAnyRole("ADMIN", "OPERATOR");
        // the EBX logs of the Control tab: every role by role; their screen area (Users and permissions) decides who sees them
        a.requestMatchers("/api/v1/control/logs", "/api/v1/control/logs/**").hasAnyRole(Role.any());
        // the control plane: start, stop, restart EBX and CI/CD pipelines, for operators only
        a.requestMatchers("/api/v1/control", "/api/v1/control/**").hasRole("OPERATOR");
        // a user's own screen preferences: viewers may change them too
        a.requestMatchers("/api/v1/me/**").hasAnyRole(Role.any());
        // asking the AI for a summary (POST: it spends the token budget); viewers may
        a.requestMatchers(HttpMethod.POST, "/api/v1/ai/summary", "/api/v1/ai/explain/*", "/api/v1/ai/explain/tip/*").hasAnyRole(Role.any());
        a.requestMatchers(HttpMethod.GET, "/api/**").hasAnyRole(Role.any());
        a.requestMatchers("/api/**").hasRole("ADMIN");
        a.requestMatchers("/actuator/**").hasRole("ADMIN");
        a.anyRequest().hasAnyRole(Role.any());
    }

    /**
     * Where someone who is not signed in goes, decided at each request so switching single sign-on on or off applies
     * at once: the page's own calls get 401 (the page then reloads); scripts and tools calling /api or /actuator are
     * asked for a built-in account over HTTP basic. People go to the sign-in page: with single sign-on off, for a
     * built-in account (a session, so Sign out ends it; the browser's own password box could not be signed out of);
     * with it on, for the choice of single sign-on or a built-in account when direct sign-in is allowed for them, else
     * straight to the identity provider. Inside a frame (EBX), the sign-in page comes back to the framed address.
     */
    private static AuthenticationEntryPoint entryPoint(Supplier<ObsConfig.Sso> live, SsoState state) {
        BasicAuthenticationEntryPoint basic = new BasicAuthenticationEntryPoint();
        basic.setRealmName("EBX Observability");
        basic.afterPropertiesSet();
        AuthenticationEntryPoint status = new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED);
        AuthenticationEntryPoint signinPage = new LoginUrlAuthenticationEntryPoint("/signin");
        return (req, res, ex) -> {
            ObsConfig.Sso sso = live.get();
            boolean xhr = "XMLHttpRequest".equals(req.getHeader("X-Requested-With"));
            boolean ssoOn = state.active(sso);
            if (xhr) {
                status.commence(req, res, ex);
            } else if (forScripts(req)) {
                // scripts and tools: a built-in account over HTTP basic, when direct sign-in is allowed for them
                if (!ssoOn || DirectAccessFilter.allowed(state, sso, req)) {
                    basic.commence(req, res, ex);
                } else {
                    status.commence(req, res, ex);
                }
            } else if ("iframe".equals(req.getHeader("Sec-Fetch-Dest"))) {
                // inside a frame (EBX): identity providers refuse to show their page there, so the sign-in page offers it in a
                // new window, then comes back to the framed address
                String back = req.getRequestURI().substring(req.getContextPath().length()) + (req.getQueryString() == null ? "" : "?" + req.getQueryString());
                res.sendRedirect(req.getContextPath() + "/signin?then=" + URLEncoder.encode(back, StandardCharsets.UTF_8));
            } else if (!ssoOn || DirectAccessFilter.allowed(state, sso, req)) {
                signinPage.commence(req, res, ex);
            } else {
                new LoginUrlAuthenticationEntryPoint(startPath(sso)).commence(req, res, ex);
            }
        };
    }

    /**
     * A call of the API or of the actuator (scripts, tools, Prometheus), from the request's path without the context
     * path: the servlet path is empty here (the application is mapped to the whole site), so it cannot tell.
     */
    static boolean forScripts(HttpServletRequest req) {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        return path.startsWith("/api/") || path.startsWith("/actuator/");
    }

    /** Where a single sign-on starts: /oauth2/authorization/sso or /saml2/authenticate/sso. */
    public static String startPath(ObsConfig.Sso sso) {
        return "oidc".equals(sso.effectiveType()) ? "/oauth2/authorization/" + SsoEnvironment.REGISTRATION : "/saml2/authenticate/" + SsoEnvironment.REGISTRATION;
    }

    /**
     * OIDC or SAML 2.0 sign-in with the identity provider loaded at start. While single sign-on is off it is used
     * only for test sign-ins from Configuration > Sign-in; roles come from the identity provider's groups.
     */
    private void singleSignOn(HttpSecurity http, ObsConfig.Sso sso, Supplier<ObsConfig.Sso> live, SsoState ssoState, ObsStore store) throws Exception {
        String type = sso.effectiveType();
        SsoRoles roles = new SsoRoles(live, ssoState, e -> {
            int bar = e.indexOf('|');
            try {
                store.event("service", ObsStore.AUDIT, "sign-in", e.substring(0, bar), e.substring(bar + 1), null, Instant.now());
            } catch (Exception ignored) {
                // events are best-effort
            }
            LOG.info("Sign-in: {}", e.substring(bar + 1));
        });
        if ("oidc".equals(type)) {
            if (!ClassUtils.isPresent("org.springframework.security.oauth2.client.registration.ClientRegistrationRepository", getClass().getClassLoader())) {
                throw new IllegalStateException("obs.security.sso.type=oidc needs the OIDC libraries (spring-boot-starter-security-oauth2-client) in this build.");
            }
            http.oauth2Login(o -> o.loginPage("/signin").successHandler(roles).failureHandler(roles));
        } else {
            if (!ClassUtils.isPresent("org.springframework.security.saml2.provider.service.registration.RelyingPartyRegistrationRepository", getClass().getClassLoader())) {
                throw new IllegalStateException("obs.security.sso.type=saml2 needs the SAML libraries (spring-boot-starter-security-saml2, built "
                        + "without -DskipSaml) in this build.");
            }
            http.saml2Login(s -> s.loginPage("/signin").successHandler(roles).failureHandler(roles));
            // this service's SAML metadata, to give to the identity provider: /saml2/service-provider-metadata/sso
            http.saml2Metadata(Customizer.withDefaults());
        }
        LOG.info("Single sign-on: {} ({}) loaded; {}; direct sign-in with the built-in accounts: {}", type.toUpperCase(Locale.ROOT),
                SsoEnvironment.label(sso), sso.active() ? "switched on" : "switched off (test sign-ins only)", sso.effectiveDirectAccess());
    }
}
