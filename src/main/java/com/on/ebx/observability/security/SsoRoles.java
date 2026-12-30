package com.on.ebx.observability.security;

import com.on.ebx.observability.access.Role;
import com.on.ebx.observability.config.ObsConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

/**
 * After a single sign-on (OIDC or SAML 2.0), gives the person this service's roles from what the identity provider
 * says about them:
 * <ul>
 *   <li>ADMIN when their user name or e-mail is in admin-users, or one of their groups is in admin-groups;</li>
 *   <li>VIEWER when viewer-groups is empty, or one of their groups is in it;</li>
 *   <li>otherwise they are refused, with a page that says why.</li>
 * </ul>
 * Groups come from the claims or attributes named in groups-attribute (several names allowed; Microsoft Entra ID,
 * ADFS, Okta and LDAP-style memberOf work without setting it). A group matches by its name or id, ignoring case,
 * or by the CN of an LDAP distinguished name.
 */
public class SsoRoles implements AuthenticationSuccessHandler, AuthenticationFailureHandler {

    /** session attributes of a test sign-in started from Configuration > Sign-in */
    static final String TEST = "obs.sso.test";
    static final String TESTER = "obs.sso.tester";
    static final String TEST_DONE = "/sso-test-done";

    private final Supplier<ObsConfig.Sso> live;
    private final SsoState state;
    private final Consumer<String> events;
    private final AuthenticationSuccessHandler next = new SavedRequestAwareAuthenticationSuccessHandler();
    private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();

    /** the settings as saved now (groups and on/off apply without a restart) */
    public SsoRoles(Supplier<ObsConfig.Sso> live, SsoState state, Consumer<String> events) {
        this.live = live;
        this.state = state;
        this.events = events;
    }

    /** for a fixed configuration (tests) */
    public SsoRoles(ObsConfig.Sso sso, Consumer<String> events) {
        this(() -> sso, new SsoState(), events);
    }

    /** The signed-in person with this service's roles; the identity provider's own principal is kept. */
    public static final class SsoAuthentication extends AbstractAuthenticationToken {
        private static final long serialVersionUID = 1L;
        /** the identity provider's principal (OidcUser, Saml2AuthenticatedPrincipal), as Spring types it */
        private final Object principal;
        private final String name;

        SsoAuthentication(Object principal, String name, Collection<? extends GrantedAuthority> roles) {
            super(roles);
            this.principal = principal;
            this.name = name;
            setAuthenticated(true);
        }

        @Override public Object getCredentials() { return ""; }
        @Override public Object getPrincipal() { return principal; }
        @Override public String getName() { return name; }
    }

    /** The decision for one person: their roles, or why they are refused (roles empty). */
    record Decision(String user, List<String> roles, Set<String> groups, String reason) { }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response, Authentication auth) throws IOException, ServletException {
        ObsConfig.Sso sso = live.get();
        Map<String, Object> attrs = attributes(auth.getPrincipal());
        Decision d = decide(loginId(auth, attrs, sso.getOidc().getUsernameClaim()), attrs);
        String via = "oidc".equals(sso.effectiveType()) ? "OIDC" : "SAML";
        HttpSession session = request.getSession(false);
        if (session != null && Boolean.TRUE.equals(session.getAttribute(TEST))) {
            // a test from Configuration > Sign-in: note what came back, and give the administrator their own sign-in back
            state.record(new SsoState.Test(Instant.now(), true, d.user(), email(attrs), List.copyOf(d.groups()), d.roles(), d.reason(),
                    printable(attrs), null, state.runningFingerprint(), sso.effectiveType()));
            events.accept("INFO|test sign-in with " + via + ": " + d.user() + " came back"
                    + (d.roles().isEmpty() ? ", and would be refused (" + d.reason() + ")" : " and would be " + asWho(d.roles())));
            endTest(request, response, session);
            return;
        }
        if (!sso.active()) {
            d = new Decision(d.user(), List.of(), d.groups(), "single sign-on is not switched on yet (an administrator tests it first)");
        }
        if (d.roles().isEmpty()) {
            SecurityContextHolder.clearContext();
            HttpSession s = request.getSession(false);
            if (s != null) {
                s.invalidate();
            }
            events.accept("WARN|" + d.user() + " signed in with " + via + " but is refused: " + d.reason());
            refuse(response, d);
            return;
        }
        List<GrantedAuthority> authorities = new ArrayList<>();
        d.roles().forEach(r -> authorities.add(new SimpleGrantedAuthority("ROLE_" + r)));
        SsoAuthentication mapped = new SsoAuthentication(auth.getPrincipal(), d.user(), authorities);
        mapped.setDetails(auth.getDetails());
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(mapped);
        SecurityContextHolder.setContext(ctx);
        contexts.saveContext(ctx, request, response);
        events.accept("INFO|" + d.user() + " signed in with " + via + " as " + asWho(d.roles())
                + (d.reason() == null ? "" : " (" + d.reason() + ")"));
        next.onAuthenticationSuccess(request, response, mapped);
    }

    /** The identity provider refused, or its answer did not check out (signature, issuer, clock...). */
    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException e) throws IOException {
        HttpSession session = request.getSession(false);
        String why = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (session != null && Boolean.TRUE.equals(session.getAttribute(TEST))) {
            state.record(new SsoState.Test(Instant.now(), false, null, null, List.of(), List.of(), null, Map.of(), why,
                    state.runningFingerprint(), live.get().effectiveType()));
            events.accept("WARN|test sign-in failed: " + why);
            endTest(request, response, session);
            return;
        }
        events.accept("WARN|single sign-on failed: " + why);
        response.sendRedirect(request.getContextPath() + "/signin?error=sso");
    }

    /** Puts back the administrator who started the test, and shows the page that says the test is over. */
    private void endTest(HttpServletRequest request, HttpServletResponse response, HttpSession session) throws IOException {
        Object tester = session.getAttribute(TESTER);
        session.removeAttribute(TEST);
        session.removeAttribute(TESTER);
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        if (tester instanceof Authentication a) {
            ctx.setAuthentication(a);
        }
        SecurityContextHolder.setContext(ctx);
        contexts.saveContext(ctx, request, response);
        response.sendRedirect(request.getContextPath() + TEST_DONE);
    }

    private static String email(Map<String, Object> attrs) {
        return first(attrs, "email", "mail", "upn", "http://schemas.xmlsoap.org/ws/2005/05/identity/claims/emailaddress",
                "http://schemas.xmlsoap.org/ws/2005/05/identity/claims/upn", "urn:oid:0.9.2342.19200300.100.1.3");
    }

    /**
     * The person's login id. SAML: the name the identity provider sent (NameID). OIDC: the username-claim, or when the
     * provider does not send it the first of preferred_username (Entra ID, Okta, Keycloak), email, upn and
     * cognito:username (AWS Cognito); the subject (sub) when none is there.
     */
    static String loginId(Authentication auth, Map<String, Object> attrs, String claim) {
        Object p = auth.getPrincipal();
        if (p == null || !p.getClass().getName().contains(".oauth2.")) {
            return auth.getName();
        }
        String id = claim == null || claim.isBlank() ? null : first(attrs, claim.trim());
        if (id == null) {
            id = first(attrs, "preferred_username", "email", "upn", "cognito:username");
        }
        return id != null ? id : auth.getName();
    }

    /** Claims or attributes as short text, for the test result (tokens and very long values are left out). */
    static Map<String, String> printable(Map<String, Object> attrs) {
        Map<String, String> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        attrs.forEach((k, v) -> {
            String lk = k.toLowerCase(Locale.ROOT);
            if (lk.contains("token") || lk.equals("nonce") || lk.equals("at_hash") || lk.equals("c_hash")) {
                return;
            }
            Set<String> vals = new LinkedHashSet<>();
            values(v, vals);
            String text = String.join(", ", vals);
            out.put(k, text.length() > 300 ? text.substring(0, 300) + "..." : text);
        });
        return out;
    }

    /**
     * The roles of a person: administrator when their login id (user name or e-mail) is in admin-users or one of
     * their groups is in admin-groups; operator likewise with operator-users and operator-groups; viewer when their
     * login id is in viewer-users (* = everyone) or one of their groups is in viewer-groups. Every role may view.
     * Nobody else gets in: their login id has to be mapped to a role first.
     */
    Decision decide(String user, Map<String, Object> attrs) {
        ObsConfig.Sso sso = live.get();
        Set<String> groups = groups(attrs);
        String email = email(attrs);
        List<String> roles = new ArrayList<>();
        List<String> why = new ArrayList<>();
        mapped(Role.ADMIN, sso.getAdminUsers(), sso.getAdminGroups(), user, email, groups, roles, why);
        mapped(Role.OPERATOR, sso.getOperatorUsers(), sso.getOperatorGroups(), user, email, groups, roles, why);
        mapped(Role.VIEWER, sso.getViewerUsers(), sso.getViewerGroups(), user, email, groups, roles, why);
        if (!roles.isEmpty()) {
            return new Decision(user, List.copyOf(roles), groups, String.join("; ", why));
        }
        boolean noGroups = list(sso.getAdminGroups()).isEmpty() && list(sso.getOperatorGroups()).isEmpty() && list(sso.getViewerGroups()).isEmpty();
        String ids = user + (email != null && !email.equalsIgnoreCase(user) ? " (" + email + ")" : "");
        return new Decision(user, List.of(), groups, "login id " + ids + " is not mapped to the admin, operator or viewer role"
                + (noGroups ? "" : groups.isEmpty()
                        ? ", and the identity provider sent no groups (looked for under " + String.join(", ", attributeNames()) + ")"
                        : ", and none of their groups is (" + String.join(", ", groups) + ")"));
    }

    /** Adds the role when the login id or one of the groups is mapped to it, with the reason. */
    private static void mapped(Role role, String users, String groupList, String user, String email, Set<String> groups,
                               List<String> roles, List<String> why) {
        Set<String> ids = list(users);
        String id = listed(ids, user, email);
        String group = id == null ? match(groups, list(groupList)) : null;
        if (id != null) {
            why.add("login id " + id + " is mapped to the " + role.id() + " role");
        } else if (role == Role.VIEWER && ids.contains("*")) {
            why.add("everyone may view");
        } else if (group != null) {
            why.add("member of " + group);
        } else {
            return;
        }
        roles.add(role.name());
    }

    /** How a decision reads in sentences: "an administrator and operator", "a viewer". */
    static String asWho(List<String> roles) {
        List<String> names = new ArrayList<>();
        for (Role r : Role.values()) {
            if (roles.contains(r.name())) {
                names.add(r.label());
            }
        }
        String text = String.join(" and ", names);
        return ("aeiou".indexOf(text.charAt(0)) >= 0 ? "an " : "a ") + text;
    }

    /** The login id (user name or e-mail) found in a list, or null. */
    private static String listed(Set<String> ids, String user, String email) {
        if (ids.contains(lower(user))) {
            return user;
        }
        return email != null && ids.contains(lower(email)) ? email : null;
    }

    private List<String> attributeNames() {
        ObsConfig.Sso sso = live.get();
        String names = sso.getGroupsAttribute() == null || sso.getGroupsAttribute().isBlank()
                ? ObsConfig.Sso.DEFAULT_GROUP_ATTRIBUTES : sso.getGroupsAttribute();
        List<String> out = new ArrayList<>();
        for (String n : names.split(",")) {
            if (!n.isBlank()) {
                out.add(n.trim());
            }
        }
        return out;
    }

    private Set<String> groups(Map<String, Object> attrs) {
        Set<String> out = new LinkedHashSet<>();
        for (String name : attributeNames()) {
            for (Map.Entry<String, Object> e : attrs.entrySet()) {
                if (e.getKey().equalsIgnoreCase(name)) {
                    values(e.getValue(), out);
                }
            }
        }
        return out;
    }

    private static void values(Object v, Set<String> out) {
        if (v == null) {
            return;
        }
        if (v instanceof Collection<?> c) {
            c.forEach(x -> values(x, out));
        } else if (v instanceof Object[] a) {
            for (Object x : a) {
                values(x, out);
            }
        } else if (!v.toString().isBlank()) {
            out.add(v.toString().trim());
        }
    }

    /** The allowed group a person is in: by name or id ignoring case, or by the CN of an LDAP DN. */
    static String match(Set<String> groups, Set<String> allowed) {
        for (String g : groups) {
            String lg = lower(g);
            if (allowed.contains(lg)) {
                return g;
            }
            if (lg.startsWith("cn=")) {
                int comma = lg.indexOf(',');
                String cn = lg.substring(3, comma < 0 ? lg.length() : comma).trim();
                if (allowed.contains(cn)) {
                    return g;
                }
            }
        }
        return null;
    }

    private static String first(Map<String, Object> attrs, String... names) {
        for (String n : names) {
            for (Map.Entry<String, Object> e : attrs.entrySet()) {
                if (e.getKey().equalsIgnoreCase(n)) {
                    Set<String> v = new LinkedHashSet<>();
                    values(e.getValue(), v);
                    if (!v.isEmpty()) {
                        return v.iterator().next();
                    }
                }
            }
        }
        return null;
    }

    static Set<String> list(String csv) {
        Set<String> out = new LinkedHashSet<>();
        if (csv != null) {
            for (String s : csv.split("[,;]")) {
                if (!s.isBlank()) {
                    out.add(lower(s.trim()));
                }
            }
        }
        return out;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    /**
     * The claims (OIDC) or attributes (SAML) of the identity provider's principal. Both principals have
     * getAttributes(); it is read by name so this class does not need the OIDC and SAML libraries at compile time.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> attributes(Object principal) {
        if (principal == null) {
            return Map.of();
        }
        try {
            Method m = principal.getClass().getMethod("getAttributes");
            Object v = m.invoke(principal);
            if (v instanceof Map<?, ?> map) {
                return (Map<String, Object>) map;
            }
        } catch (Exception e) {
            // no attributes: roles by user name only
        }
        return Map.of();
    }

    private void refuse(HttpServletResponse response, Decision d) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("text/html;charset=UTF-8");
        String html = "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>Not authorized</title>"
                + "<link rel=\"stylesheet\" href=\"/app.css\"></head><body class=\"setup\"><main class=\"setup-main\"><div class=\"panel\">"
                + "<h2>You are not authorized</h2><p>You signed in as <b>" + esc(d.user()) + "</b>, but your login id has to be mapped to the "
                + "admin, operator or viewer role first.</p><p class=\"hint\">" + esc(d.reason()) + ".</p>"
                + "<p class=\"hint\">Ask an administrator of EBX Observability to add your login id to the admin or viewer users "
                + "(Configuration &gt; Sign-in, or obs.security.sso.admin-users / viewer-users in the properties file), or one of your groups.</p>"
                + "<form method=\"post\" action=\"/logout\"><button type=\"submit\">Sign out</button></form></div></main></body></html>";
        response.getOutputStream().write(html.getBytes(StandardCharsets.UTF_8));
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
