package com.on.ebx.observability.ebx;

import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.Test;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** HTTPS to an EBX with a self-signed certificate: refused by Java, accepted once that exact certificate is trusted. */
class EbxTlsTest {

    private HttpsServer server;
    private String url;

    /** An HTTPS server with a new self-signed certificate (CN=ebx-test, so not for 127.0.0.1). */
    private void start() throws Exception {
        Path dir = java.nio.file.Files.createTempDirectory("tls");
        Path ks = dir.resolve("ebx.p12");
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair", "-alias", "ebx",
                "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=ebx-test", "-validity", "30", "-storetype", "PKCS12",
                "-keystore", ks.toString(), "-storepass", "changeit", "-keypass", "changeit").redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        assertThat(p.waitFor()).isEqualTo(0);
        KeyStore k = KeyStore.getInstance("PKCS12");
        try (FileInputStream in = new FileInputStream(ks.toFile())) {
            k.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(k, "changeit".toCharArray());
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(ctx));
        server.createContext("/", x -> {
            byte[] b = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, b.length);
            try (OutputStream o = x.getResponseBody()) {
                o.write(b);
            }
        });
        server.start();
        url = "https://127.0.0.1:" + server.getAddress().getPort();
    }

    private ObsConfig.Instance env(String pin) {
        ObsConfig.Instance in = new ObsConfig.Instance();
        in.setId("t");
        in.setBaseUrl(url);
        in.setTlsCertificate(pin);
        return in;
    }

    @Test
    void untrustedThenTrusted() throws Exception {
        start();
        try {
            check();
        } finally {
            server.stop(0);
        }
    }

    private void check() {
        EbxClient c = new EbxClient(new SecretResolver(new ObjectMapper()));
        EbxClient.Result refused = c.get(env(null), "/x", false);
        assertThat(refused.status()).isEqualTo(0);
        assertThat(refused.error()).contains("certification path");
        assertThat(refused.error()).contains("Trust this certificate");

        Map<String, Object> cert = EbxTls.peek(url, 5000);
        assertThat(cert.get("selfSigned")).isEqualTo(Boolean.TRUE);
        assertThat(cert.get("trustedByJava")).isEqualTo(Boolean.FALSE);
        assertThat(String.valueOf(cert.get("subject"))).contains("CN=ebx-test");
        String fp = (String) cert.get("fingerprint");
        assertThat(EbxTls.normalise(fp)).isEqualTo(fp);

        // trusted: accepted even though the certificate names another host than 127.0.0.1
        EbxClient.Result ok = c.get(env(fp.replace(":", "").toLowerCase()), "/x", false);
        assertThat(ok.status()).isEqualTo(200);

        // "any" (a standby an administrator chose not to check): accepted whatever the certificate
        assertThat(c.get(env(EbxTls.ANY), "/x", false).status()).isEqualTo(200);

        // another fingerprint (its first digit changed, so it always differs): still refused
        String other = (fp.charAt(0) == '0' ? "1" : "0") + fp.substring(1);
        assertThat(other).isNotEqualTo(fp);
        assertThat(c.get(env(other), "/x", false).status()).isEqualTo(0);
    }

    @Test
    void fingerprintsAreNormalised() {
        String hex = "ab".repeat(32);
        assertThat(EbxTls.normalise(hex)).isEqualTo(("AB:".repeat(32)).substring(0, 95));
        assertThat(EbxTls.normalise("SHA256: " + hex.toUpperCase())).isEqualTo(EbxTls.normalise(hex));
        assertThat(EbxTls.normalise("not a fingerprint")).isNull();
        assertThat(EbxTls.normalise(null)).isNull();
    }

    @Test
    void peekOnlyForHttps() {
        boolean refused = false;
        try {
            EbxTls.peek("http://localhost:8080", 1000);
        } catch (IllegalArgumentException e) {
            refused = true;
        }
        assertThat(refused).isTrue();
    }
}
