package com.on.ebx.observability.web;

import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import org.apache.catalina.valves.RemoteIpValve;
import org.junit.jupiter.api.Test;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** The HTTPS key store is checked before Tomcat uses it, so a bad one never stops the service. */
class WebServerConfigTest {

    @TempDir
    Path dir;

    private Path keyStore(String password) throws Exception {
        Path ks = dir.resolve("obs-https.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "obs", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "30", "-storetype", "PKCS12", "-keystore", ks.toString(), "-storepass", password,
                "-dname", "CN=localhost").redirectErrorStream(true).start();
        assertThat(p.waitFor(60, TimeUnit.SECONDS)).isTrue();
        assertThat(p.exitValue()).isZero();
        return ks;
    }

    @Test
    void keyStoreIsCheckedBeforeUse() throws Exception {
        SecretResolver secrets = new SecretResolver(new ObjectMapper());
        ObsConfig.Https https = new ObsConfig.Https();
        https.setEnabled(true);
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).contains("key-store is not set");

        https.setKeyStore(dir.resolve("missing.p12").toString());
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).contains("not found");

        https.setKeyStore(keyStore("changeit-123").toString());
        https.setKeyStorePassword("wrong-password");
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).contains("cannot be opened");

        https.setKeyStorePassword("changeit-123");
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).isNull();

        https.setKeyAlias("nope");
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).contains("no entry named 'nope'");
        https.setKeyAlias("obs");
        assertThat(WebServerConfig.checkKeyStore(https, secrets)).isNull();
    }

    @Test
    void onlyTheListedProxiesAreTrustedForForwardedHeaders() {
        TomcatServletWebServerFactory none = new TomcatServletWebServerFactory();
        WebServerConfig.trustProxies(none, List.of());
        assertThat(none.getEngineValves()).isEmpty();

        TomcatServletWebServerFactory f = new TomcatServletWebServerFactory();
        WebServerConfig.trustProxies(f, List.of("10.0.0.5", "::1"));
        RemoteIpValve v = (RemoteIpValve) f.getEngineValves().iterator().next();
        Pattern trusted = Pattern.compile(v.getInternalProxies());
        assertThat(trusted.matcher("10.0.0.5").matches()).isTrue();
        assertThat(trusted.matcher("::1").matches()).isTrue();
        // not Tomcat's default (every private network), and no look-alikes
        assertThat(trusted.matcher("10.0.0.6").matches()).isFalse();
        assertThat(trusted.matcher("10.0.0.50").matches()).isFalse();
        assertThat(trusted.matcher("192.168.1.1").matches()).isFalse();
        assertThat(v.getHostHeader()).isEqualTo("X-Forwarded-Host");
    }

    @Test
    void theDashboardIsServedUnderItsPathAndAWrongPathKeepsTheRoot() {
        TomcatServletWebServerFactory f = new TomcatServletWebServerFactory();
        WebServerConfig.contextPath(f, "/ebx-observability/");
        assertThat(f.getContextPath()).isEqualTo("/ebx-observability");
        assertThat(f.getEngineValves()).hasAtLeastOneElementOfType(WebServerConfig.RootRedirect.class);
        TomcatServletWebServerFactory root = new TomcatServletWebServerFactory();
        WebServerConfig.contextPath(root, null);
        assertThat(root.getContextPath()).isEmpty();
        TomcatServletWebServerFactory wrong = new TomcatServletWebServerFactory();
        WebServerConfig.contextPath(wrong, "/a b");
        assertThat(wrong.getContextPath()).isEmpty();
        assertThat(wrong.getEngineValves()).isEmpty();
    }

    @Test
    void oldBookmarksAtTheRootGoToThePath() {
        WebServerConfig.RootRedirect r = new WebServerConfig.RootRedirect("/ebx-observability");
        assertThat(r.target("/")).isEqualTo("/ebx-observability/");
        assertThat(r.target("/index.html")).isEqualTo("/ebx-observability/");
        assertThat(r.target("/startup")).isEqualTo("/ebx-observability/setup");
        assertThat(r.target("/setup")).isEqualTo("/ebx-observability/setup");
        assertThat(r.target("/setup.html")).isEqualTo("/ebx-observability/setup");
        // nothing else: the API, health and files only answer under the path
        assertThat(r.target("/api/v1/fleet")).isNull();
        assertThat(r.target("/actuator/health")).isNull();
        assertThat(r.target("//evil.example")).isNull();
    }

    @Test
    void healthChecksAreKnownUnderThePath() {
        assertThat(WebServerConfig.healthProbe(request("", "/actuator/health"))).isTrue();
        assertThat(WebServerConfig.healthProbe(request("/ebx-observability", "/ebx-observability/actuator/health/liveness"))).isTrue();
        assertThat(WebServerConfig.healthProbe(request("/ebx-observability", "/ebx-observability/"))).isFalse();
        assertThat(WebServerConfig.healthProbe(request("", "/api/v1/fleet"))).isFalse();
    }

    private static MockHttpServletRequest request(String contextPath, String uri) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", uri);
        r.setContextPath(contextPath);
        return r;
    }

    private static MockHttpServletRequest plainHttp(String host, String uri, String query) {
        MockHttpServletRequest r = new MockHttpServletRequest("GET", uri);
        r.setServerName(host);
        r.setQueryString(query);
        return r;
    }

    /** HTTP is sent on to HTTPS at the public address, or at the host asked for when it is a host name: never elsewhere. */
    @Test
    void theHttpsRedirectNeverGoesToAnotherSiteChosenByTheClient() {
        assertThat(WebServerConfig.httpsTarget(plainHttp("obs.company.com", "/ebx-observability/", "env=a"), null, 8443))
                .isEqualTo("https://obs.company.com:8443/ebx-observability/?env=a");
        assertThat(WebServerConfig.httpsTarget(plainHttp("10.0.0.5", "/", null), "", 443)).isEqualTo("https://10.0.0.5/");
        assertThat(WebServerConfig.httpsTarget(plainHttp("::1", "/", null), null, 8443)).isEqualTo("https://[::1]:8443/");
        // the public address wins over whatever the client sent
        assertThat(WebServerConfig.httpsTarget(plainHttp("evil.example", "/x", null), "https://obs.company.com/ebx-observability", 8443))
                .isEqualTo("https://obs.company.com/x");
        // a Host header that is not a host name: no redirect
        for (String bad : new String[] {"evil.example/", "user@evil.example", "evil.example\\x", "a b", ""}) {
            assertThat(WebServerConfig.httpsTarget(plainHttp(bad, "/", null), null, 8443)).as(bad).isNull();
        }
        // an http:// public address is not used for the HTTPS redirect
        assertThat(WebServerConfig.httpsTarget(plainHttp("obs", "/", null), "http://obs.company.com", 8443)).isEqualTo("https://obs:8443/");
    }
}
