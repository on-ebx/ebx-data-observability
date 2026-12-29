package com.on.ebx.observability.web;

import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.catalina.valves.RemoteIpValve;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Ports of the dashboard, from ebx-data-observability.properties (read at start):
 * <pre>
 *   obs.server.port=48090                 HTTP
 *   obs.server.https.enabled=true        adds HTTPS on obs.server.https.port (8443)
 *   obs.server.http.enabled=false        HTTPS only
 *   obs.server.https.redirect-http=true  HTTP requests are sent to the HTTPS address
 * </pre>
 * The certificate is a PKCS12 (or JKS) key store; its password may be plain text,
 * ENC(...) or a reference like every other password. A key store that cannot be
 * opened never stops the service: HTTPS is left off, an error is logged and shown
 * on the Configuration screen, and the dashboard stays reachable over HTTP.
 */
@Configuration
public class WebServerConfig {

    private static final Logger LOG = LoggerFactory.getLogger(WebServerConfig.class);

    /** What was actually started, for the Configuration screen. */
    public record Ports(Integer http, Integer https, String problem) { }

    private volatile Ports ports = new Ports(null, null, null);

    public Ports ports() {
        return ports;
    }

    /** Runs after Spring Boot's own customizers, so these ports win over server.port. */
    private interface LastCustomizer extends WebServerFactoryCustomizer<TomcatServletWebServerFactory>, Ordered {
        @Override
        default int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }
    }

    /** The translation files are UTF-8 text (not a download), so they can be compressed and cached like the rest. */
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> obsMimeTypes() {
        return factory -> {
            MimeMappings m = new MimeMappings();
            m.add("properties", "text/plain;charset=UTF-8");
            factory.addMimeMappings(m);
        };
    }

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> obsPorts(ConfigService config, SecretResolver secrets) {
        return (LastCustomizer) factory -> {
            ObsConfig.Server srv = config.get().getServer();
            ObsConfig.Https https = srv.getHttps();
            if (srv.getAddress() != null && !srv.getAddress().isBlank()) {
                try {
                    factory.setAddress(InetAddress.getByName(srv.getAddress().trim()));
                } catch (Exception e) {
                    LOG.error("obs.server.address '{}' is not a valid address; listening on all addresses.", srv.getAddress());
                }
            }
            trustProxies(factory, srv.trustedProxyList());
            contextPath(factory, srv.getContextPath());
            int httpPort = srv.getPort();
            if (!https.isEnabled()) {
                factory.setPort(httpPort);
                ports = new Ports(httpPort, null, null);
                return;
            }
            String problem = checkKeyStore(https, secrets);
            if (problem != null) {
                LOG.error("HTTPS is not started: {} The dashboard stays on HTTP port {}.", problem, httpPort);
                factory.setPort(httpPort);
                ports = new Ports(httpPort, null, problem);
                return;
            }
            String password = secrets.resolve(https.getKeyStorePassword());
            if (srv.getHttp().isEnabled()) {
                factory.setPort(httpPort);
                Connector c = new Connector(TomcatServletWebServerFactory.DEFAULT_PROTOCOL);
                c.setPort(https.getPort());
                applySsl(c, https, password);
                factory.addAdditionalConnectors(c);
                ports = new Ports(httpPort, https.getPort(), null);
                LOG.info("Dashboard on http port {} and https port {}", httpPort, https.getPort());
            } else {
                factory.setPort(https.getPort());
                factory.addConnectorCustomizers(c -> applySsl(c, https, password));
                ports = new Ports(null, https.getPort(), null);
                LOG.info("Dashboard on https port {} only", https.getPort());
            }
        };
    }

    /** A health check (start and status scripts, load balancers), under the path of the dashboard: never redirected. */
    static boolean healthProbe(HttpServletRequest req) {
        return req.getRequestURI().startsWith(req.getContextPath() + "/actuator/health");
    }

    /** The path the dashboard is served under (obs.server.context-path); a path that is not valid keeps the root. */
    static void contextPath(TomcatServletWebServerFactory factory, String path) {
        String ctx = ObsConfig.Server.cleanContextPath(path);
        if (ctx == null) {
            LOG.error("obs.server.context-path '{}' is not a path such as /ebx-observability; the dashboard stays at the root of its port.", path);
        } else if (!ctx.isEmpty()) {
            factory.setContextPath(ctx);
            factory.addEngineValves(new RootRedirect(ctx));
            LOG.info("Dashboard under the path {}", ctx);
        }
    }

    /**
     * The dashboard's addresses at the root of the port (/, /index.html, /setup, /startup, /setup.html), from bookmarks made
     * before it moved under its path: sent on to the same page under the path. Nothing else answers at the root.
     */
    static final class RootRedirect extends ValveBase {

        private final String path;

        RootRedirect(String path) {
            super(true);
            this.path = path;
        }

        /** Where a request for this address at the root goes, or null when it is not one of the dashboard's pages. */
        String target(String uri) {
            return switch (uri) {
                case "/", "/index.html" -> path + "/";
                case "/setup", "/startup", "/setup.html" -> path + "/setup";
                default -> null;
            };
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            String to = "GET".equals(request.getMethod()) ? target(request.getRequestURI()) : null;
            if (to == null) {
                getNext().invoke(request, response);
                return;
            }
            response.sendRedirect(to + (request.getQueryString() == null ? "" : "?" + request.getQueryString()));
        }
    }

    /**
     * Behind the reverse proxies of obs.server.trusted-proxies, the client's address (X-Forwarded-For), scheme
     * (X-Forwarded-Proto), host and port (X-Forwarded-Host, -Port) replace the proxy's. Only those exact addresses are trusted: Tomcat's default list (every
     * private network) would let anyone on the network claim to be 127.0.0.1.
     */
    static void trustProxies(TomcatServletWebServerFactory factory, List<String> proxies) {
        if (proxies.isEmpty()) {
            return;
        }
        RemoteIpValve v = new RemoteIpValve();
        v.setInternalProxies(proxies.stream().map(Pattern::quote).collect(Collectors.joining("|")));
        v.setTrustedProxies("");
        v.setRemoteIpHeader("X-Forwarded-For");
        v.setProtocolHeader("X-Forwarded-Proto");
        // the public address (sign-in redirects, single sign-on) as the browser sees it
        v.setHostHeader("X-Forwarded-Host");
        v.setPortHeader("X-Forwarded-Port");
        factory.addEngineValves(v);
        LOG.info("Client addresses taken from X-Forwarded-For when sent by {}", proxies);
    }

    /** Sends plain-HTTP browsers to HTTPS when obs.server.https.redirect-http=true (health probes excepted). */
    @Bean
    FilterRegistrationBean<OncePerRequestFilter> httpsRedirect(ConfigService config) {
        OncePerRequestFilter f = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest req, HttpServletResponse rsp, FilterChain chain) throws ServletException, IOException {
                Ports p = ports;
                ObsConfig.Https https = config.get().getServer().getHttps();
                if (!req.isSecure() && p.https() != null && https.isRedirectHttp() && !healthProbe(req)) {
                    String to = httpsTarget(req, config.get().getServer().getPublicUrl(), p.https());
                    if (to == null) {
                        rsp.sendError(400, "Open this service with its host name or IP address.");
                        return;
                    }
                    rsp.setStatus(308);
                    rsp.setHeader("Location", to);
                    return;
                }
                chain.doFilter(req, rsp);
            }
        };
        FilterRegistrationBean<OncePerRequestFilter> reg = new FilterRegistrationBean<>(f);
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return reg;
    }

    /** A host name, an IPv4 address or an IPv6 address: no slash, at sign, backslash or anything else that ends a host name. */
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.-]{0,252}|\\[[0-9A-Fa-f:.]{2,45}\\]|[0-9A-Fa-f:.]{2,45}");

    /**
     * Where a plain-HTTP request is sent on HTTPS: the address people use (obs.server.public-url) when it is an https://
     * one, otherwise the host name the browser asked for, on the HTTPS port. Null when that host name is not one (the
     * Host header is sent by the client: it never chooses another site to go to).
     */
    static String httpsTarget(HttpServletRequest req, String publicUrl, int httpsPort) {
        String path = req.getRequestURI() + (req.getQueryString() == null ? "" : "?" + req.getQueryString());
        if (publicUrl != null && publicUrl.trim().regionMatches(true, 0, "https://", 0, 8)) {
            try {
                URI u = URI.create(publicUrl.trim());
                if (u.getHost() != null && u.getRawUserInfo() == null) {
                    return "https://" + u.getRawAuthority() + path;
                }
            } catch (IllegalArgumentException e) {
                // not an address: the host name asked for, below (ConfigValidator reports the setting)
            }
        }
        String host = req.getServerName();
        if (host == null || !HOST.matcher(host).matches()) {
            return null;
        }
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        return "https://" + host + (httpsPort == 443 ? "" : ":" + httpsPort) + path;
    }

    private static void applySsl(Connector c, ObsConfig.Https https, String password) {
        c.setScheme("https");
        c.setSecure(true);
        if (c.getProtocolHandler() instanceof AbstractHttp11Protocol<?> proto) {
            proto.setSSLEnabled(true);
        }
        SSLHostConfig host = new SSLHostConfig();
        SSLHostConfigCertificate cert = new SSLHostConfigCertificate(host, SSLHostConfigCertificate.Type.UNDEFINED);
        cert.setCertificateKeystoreFile(Path.of(https.getKeyStore().trim()).toAbsolutePath().toString());
        cert.setCertificateKeystorePassword(password);
        cert.setCertificateKeystoreType(type(https));
        if (https.getKeyAlias() != null && !https.getKeyAlias().isBlank()) {
            cert.setCertificateKeyAlias(https.getKeyAlias().trim());
        }
        host.addCertificate(cert);
        c.addSslHostConfig(host);
    }

    private static String type(ObsConfig.Https https) {
        return https.getKeyStoreType() == null || https.getKeyStoreType().isBlank() ? "PKCS12" : https.getKeyStoreType().trim();
    }

    /** Null when the key store opens with its password (and holds the alias, when one is set); otherwise why not. */
    public static String checkKeyStore(ObsConfig.Https https, SecretResolver secrets) {
        if (https.getKeyStore() == null || https.getKeyStore().isBlank()) {
            return "obs.server.https.key-store is not set.";
        }
        Path ks = Path.of(https.getKeyStore().trim());
        if (!Files.isReadable(ks)) {
            return "Key store not found or not readable: " + ks + ".";
        }
        String password = secrets.resolve(https.getKeyStorePassword());
        if (password == null) {
            return "obs.server.https.key-store-password is missing or cannot be resolved.";
        }
        try (InputStream in = Files.newInputStream(ks)) {
            KeyStore store = KeyStore.getInstance(type(https));
            store.load(in, password.toCharArray());
            if (https.getKeyAlias() != null && !https.getKeyAlias().isBlank() && !store.containsAlias(https.getKeyAlias().trim())) {
                return "Key store has no entry named '" + https.getKeyAlias().trim() + "'.";
            }
            return null;
        } catch (Exception e) {
            return "Key store " + ks + " cannot be opened (" + e.getMessage() + "); check the password and key-store-type.";
        }
    }
}
