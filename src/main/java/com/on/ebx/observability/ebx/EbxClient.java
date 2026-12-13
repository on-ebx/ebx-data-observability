package com.on.ebx.observability.ebx;

import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.HttpCalls;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Small HTTP client for the EBX REST services. Read-only: it never
 * changes anything in EBX and never creates tokens.
 */
@Component
public class EbxClient {

    public static final String HEALTH = "/ebx-dataservices/rest/health/v1/check";
    /** Repository state, no login: O owner, S standby, N not owner, D stopped. Answered by EBX 5.9 and later. */
    public static final String REPOSITORY_STATE = "/ebx/?repositoryInformationRequest=state";
    public static final String DATA = "/ebx-dataservices/rest/data/v1/";

    public record Result(int status, String body, long millis, String error) {
        public boolean ok() {
            return error == null && status >= 200 && status < 300;
        }

        public boolean reachable() {
            return error == null && status > 0;
        }
    }

    /** A response above this size is not read: the monitor never holds large EBX pages in memory. */
    static final int MAX_BODY = 8 * 1024 * 1024;

    private final SecretResolver secrets;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    /** One client per trusted certificate (obs.instances[n].tls-certificate): Java's trust store plus that certificate. */
    private final ConcurrentHashMap<String, HttpClient> pinned = new ConcurrentHashMap<>();

    HttpClient client(ObsConfig.Instance in) {
        String fp = EbxTls.ANY.equalsIgnoreCase(String.valueOf(in.getTlsCertificate())) ? EbxTls.ANY : EbxTls.normalise(in.getTlsCertificate());
        if (fp == null) {
            return http;
        }
        return pinned.computeIfAbsent(fp, k -> HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .sslContext(EbxTls.context(k))
                .build());
    }

    public EbxClient(SecretResolver secrets) {
        this.secrets = secrets;
    }

    public Result get(ObsConfig.Instance in, String pathAndQuery, boolean authenticated) {
        return authenticated ? get(in, pathAndQuery, in.getUser(), in.getPassword()) : get(in, pathAndQuery, null, null);
    }

    /** GET without a login that gives up after {@code limit} when it is shorter than the environment's timeout. */
    public Result get(ObsConfig.Instance in, String pathAndQuery, Duration limit) {
        return get(in, pathAndQuery, null, null, limit);
    }

    /** GET with explicit credentials (user + password reference); no user = no login. */
    public Result get(ObsConfig.Instance in, String pathAndQuery, String user, String passwordRef) {
        return get(in, pathAndQuery, user, passwordRef, null);
    }

    private Result get(ObsConfig.Instance in, String pathAndQuery, String user, String passwordRef, Duration limit) {
        long t0 = System.nanoTime();
        Duration timeout = in.getTimeout() != null ? in.getTimeout() : Duration.ofSeconds(10);
        if (limit != null && limit.compareTo(timeout) < 0) {
            timeout = limit;
        }
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base(in) + pathAndQuery))
                    .timeout(timeout)
                    .header("Accept", "application/json")
                    .header("User-Agent", "ebx-data-observability")
                    .GET();
            if (user != null && !user.isBlank()) {
                String pwd = secrets.resolve(passwordRef);
                String token = Base64.getEncoder().encodeToString(
                        (user + ":" + (pwd == null ? "" : pwd)).getBytes(StandardCharsets.UTF_8));
                b.header("Authorization", "Basic " + token);
            }
            HttpResponse<InputStream> rsp = client(in).send(b.build(), HttpResponse.BodyHandlers.ofInputStream());
            String body;
            try (InputStream in2 = rsp.body()) {
                // the request timeout covers the headers only: the body gets what is left of it, then is closed
                Duration left = timeout.minusNanos(System.nanoTime() - t0);
                byte[] bytes = HttpCalls.readAtMost(in2, MAX_BODY, left.compareTo(Duration.ofSeconds(1)) < 0 ? Duration.ofSeconds(1) : left);
                if (bytes.length > MAX_BODY) {
                    return new Result(rsp.statusCode(), null, elapsed(t0), "Response larger than " + (MAX_BODY / 1024 / 1024) + " MB; not read");
                }
                body = new String(bytes, StandardCharsets.UTF_8);
            }
            return new Result(rsp.statusCode(), body, elapsed(t0), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(0, null, elapsed(t0), "interrupted");
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return new Result(0, null, elapsed(t0), e.getClass().getSimpleName() + ": " + msg + tlsHint(e, in.getBaseUrl()));
        }
    }

    /** Path of a table in the data REST API: B{dataspace}/{dataset}/root/Table */
    public static String tablePath(String dataspace, String dataset, String table) {
        String t = table.startsWith("/") ? table.substring(1) : table;
        StringBuilder sb = new StringBuilder(DATA).append('B').append(enc(dataspace)).append('/').append(enc(dataset));
        for (String part : t.split("/")) {
            if (!part.isEmpty()) {
                sb.append('/').append(enc(part));
            }
        }
        return sb.toString();
    }

    public static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** For an HTTPS address whose certificate Java does not trust, or an HTTP address on an HTTPS port: what to do. */
    static String tlsHint(Throwable e, String baseUrl) {
        boolean https = baseUrl != null && baseUrl.trim().toLowerCase(Locale.ROOT).startsWith("https:");
        for (Throwable t = e; t != null; t = t.getCause()) {
            String n = t.getClass().getName();
            String m = String.valueOf(t.getMessage());
            if (https && (n.contains("SSLHandshake") || n.contains("CertPath") || n.contains("CertificateException")
                    || m.contains("PKIX") || m.contains("unable to find valid certification path") || m.contains("No subject alternative"))) {
                return " (the HTTPS certificate of this EBX is not trusted by the Java that runs the monitor: an administrator can"
                        + " click Test, then Trust this certificate, add it or the company CA that signed it to Java's trust store,"
                        + " or use the HTTP port of EBX)";
            }
            if (!https && (n.contains("SSL") || m.contains("HTTP/1.1 header parser received no bytes") || m.contains("EOF reached"))) {
                return " (if this port is an HTTPS port, the address must start with https://)";
            }
        }
        return "";
    }

    private static String base(ObsConfig.Instance in) {
        String u = in.getBaseUrl();
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    private static long elapsed(long t0) {
        return (System.nanoTime() - t0) / 1_000_000;
    }
}
