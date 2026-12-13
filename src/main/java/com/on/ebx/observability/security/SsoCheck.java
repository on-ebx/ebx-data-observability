package com.on.ebx.observability.security;

import com.on.ebx.observability.config.HttpCalls;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.net.ConnectException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLException;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Checks single sign-on settings before they are used, from this server (it is the one that talks to the identity
 * provider), without signing anyone in:
 * <ul>
 *   <li>OIDC: reads the provider's discovery document (issuer, endpoints, claims), and asks its token endpoint whether
 *       it knows the client id and secret (a client credentials request; a refusal for any other reason than the
 *       client itself is fine: the test sign-in checks the rest);</li>
 *   <li>SAML: reads the provider's metadata (entity id, sign-on addresses and bindings, signing certificates and when
 *       they expire, whether it wants signed requests), and the signing files of this service.</li>
 * </ul>
 */
public class SsoCheck {

    /** One line of the result: ok, info, warn or error. */
    public record Line(String level, String item, String text) { }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).proxy(ProxySelector.getDefault()).build();
    private final ObjectMapper json = new ObjectMapper();
    private final List<Line> out = new ArrayList<>();

    private void ok(String item, String text) { out.add(new Line("ok", item, text)); }
    private void info(String item, String text) { out.add(new Line("info", item, text)); }
    private void warn(String item, String text) { out.add(new Line("warn", item, text)); }
    private void error(String item, String text) { out.add(new Line("error", item, text)); }

    public static boolean ready(List<Line> lines) {
        return lines.stream().noneMatch(l -> "error".equals(l.level()));
    }

    // ---------------------------------------------------------------- OIDC
    public List<Line> oidc(String issuer, String clientId, String secret) {
        if (blank(issuer)) {
            error("Issuer URL", "Enter the issuer URL of the identity provider.");
            return out;
        }
        String iss = issuer.trim();
        if (!iss.matches("(?i)https?://\\S+")) {
            error("Issuer URL", "It must start with https://.");
            return out;
        }
        if (iss.regionMatches(true, 0, "http://", 0, 7) && !iss.matches("(?i)http://(localhost|127\\.0\\.0\\.1)(:\\d+)?(/.*)?")) {
            warn("Issuer URL", "Plain http: identity providers use https outside of tests.");
        }
        String discovery = (iss.endsWith("/") ? iss.substring(0, iss.length() - 1) : iss) + "/.well-known/openid-configuration";
        JsonNode doc;
        try {
            HttpResponse<String> r = HttpCalls.send(http, HttpRequest.newBuilder(URI.create(discovery)).timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json").GET().build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() != 200) {
                error("Discovery", discovery + " answered HTTP " + r.statusCode() + ": check the issuer URL (for Entra ID it ends with /v2.0).");
                return out;
            }
            doc = json.readTree(r.body());
        } catch (Exception e) {
            error("Discovery", "Cannot read " + discovery + " from this server: " + reason(e)
                    + ". If the server reaches the internet through a proxy, start Java with -Dhttps.proxyHost and -Dhttps.proxyPort.");
            return out;
        }
        ok("Discovery", "read from " + discovery);
        String docIssuer = doc.path("issuer").asString("");
        if (!docIssuer.equals(iss)) {
            error("Issuer URL", "The provider calls itself '" + docIssuer + "', not '" + iss + "'. Use exactly its value, or sign-ins are refused.");
        } else {
            ok("Issuer URL", docIssuer);
        }
        for (String f : List.of("authorization_endpoint", "token_endpoint", "jwks_uri")) {
            if (doc.path(f).asString("").isEmpty()) {
                error("Discovery", "The discovery document has no " + f + ".");
            }
        }
        JsonNode claims = doc.path("claims_supported");
        if (claims.isArray()) {
            boolean groups = false;
            for (JsonNode c : claims) {
                String n = c.asString();
                groups |= n.equals("groups") || n.equals("roles");
            }
            if (!groups) {
                info("Groups", "The provider does not list a groups or roles claim; ask for one in the app registration (the test sign-in shows what arrives).");
            }
        }
        if (blank(clientId)) {
            error("Client id", "Enter the client id (application id) of the registration.");
            return out;
        }
        if (blank(secret)) {
            warn("Client secret", "No client secret: most providers require one for a web application.");
            return out;
        }
        String token = doc.path("token_endpoint").asString("");
        if (!token.isEmpty()) {
            clientCredentials(token, clientId.trim(), secret);
        }
        return out;
    }

    /** Asks the token endpoint about the client; only an invalid_client answer means the id or secret is wrong. */
    private void clientCredentials(String token, String clientId, String secret) {
        try {
            String basic = Base64.getEncoder().encodeToString((URLEncoder.encode(clientId, StandardCharsets.UTF_8) + ":"
                    + URLEncoder.encode(secret, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8));
            HttpResponse<String> r = HttpCalls.send(http, HttpRequest.newBuilder(URI.create(token)).timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Basic " + basic).header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials")).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 200) {
                ok("Client id and secret", "accepted by the provider");
                return;
            }
            String err = "";
            try {
                JsonNode e = json.readTree(r.body());
                err = e.path("error").asString("") + (e.path("error_description").isMissingNode() ? "" : ": " + firstLine(e.path("error_description").asString("")));
            } catch (Exception ignored) {
                err = "HTTP " + r.statusCode();
            }
            if (err.startsWith("invalid_client")) {
                error("Client id and secret", "The provider refuses them (" + err + "): check the client id, and copy the secret again (its value, not its id).");
            } else {
                ok("Client id and secret", "known to the provider (it answered '" + err + "' to a request that needs no user; the test sign-in checks the rest)");
            }
        } catch (Exception e) {
            info("Client id and secret", "Not checked here (" + reason(e) + "); the test sign-in checks them.");
        }
    }

    // ---------------------------------------------------------------- SAML
    public List<Line> saml2(String metadata, String signingKeyFile, String signingCertificateFile, boolean https) {
        if (blank(metadata)) {
            error("Identity provider metadata", "Enter its URL, or the path of the downloaded metadata XML.");
            return out;
        }
        byte[] xml;
        String m = metadata.trim();
        try {
            if (m.matches("(?i)https?://.*")) {
                HttpResponse<byte[]> r = HttpCalls.send(http, HttpRequest.newBuilder(URI.create(m)).timeout(Duration.ofSeconds(15)).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                if (r.statusCode() != 200) {
                    error("Identity provider metadata", m + " answered HTTP " + r.statusCode() + ".");
                    return out;
                }
                xml = r.body();
            } else {
                xml = Files.readAllBytes(Path.of(m.replaceFirst("(?i)^file:", "")));
            }
        } catch (Exception e) {
            error("Identity provider metadata", "Cannot read " + m + " from this server: " + reason(e) + ".");
            return out;
        }
        Document d;
        try {
            d = parse(xml);
        } catch (Exception e) {
            error("Identity provider metadata", "Not readable SAML metadata: " + reason(e) + ".");
            return out;
        }
        String md = "urn:oasis:names:tc:SAML:2.0:metadata";
        NodeList idps = d.getElementsByTagNameNS(md, "IDPSSODescriptor");
        if (idps.getLength() == 0) {
            error("Identity provider metadata", "It has no IDPSSODescriptor: this is not an identity provider's metadata (perhaps a service provider's).");
            return out;
        }
        Element idp = (Element) idps.item(0);
        Element entity = (Element) idp.getParentNode();
        ok("Identity provider", entity.getAttribute("entityID"));
        NodeList sso = idp.getElementsByTagNameNS(md, "SingleSignOnService");
        List<String> bindings = new ArrayList<>();
        for (int i = 0; i < sso.getLength(); i++) {
            Element e = (Element) sso.item(i);
            String b = e.getAttribute("Binding");
            bindings.add(b.substring(b.lastIndexOf(':') + 1) + " " + e.getAttribute("Location"));
        }
        if (bindings.isEmpty()) {
            error("Sign-on address", "The metadata has no SingleSignOnService.");
        } else {
            ok("Sign-on address", String.join("; ", bindings));
        }
        boolean wantsSigned = "true".equalsIgnoreCase(idp.getAttribute("WantAuthnRequestsSigned"));
        NodeList certs = idp.getElementsByTagNameNS("http://www.w3.org/2000/09/xmldsig#", "X509Certificate");
        int signing = 0;
        for (int i = 0; i < certs.getLength(); i++) {
            Element c = (Element) certs.item(i);
            Element key = ancestor(c, md, "KeyDescriptor");
            if (key != null && "encryption".equals(key.getAttribute("use"))) {
                continue;
            }
            signing++;
            try {
                X509Certificate x = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(
                        new ByteArrayInputStream(Base64.getMimeDecoder().decode(c.getTextContent().trim())));
                long days = ChronoUnit.DAYS.between(Instant.now(), x.getNotAfter().toInstant());
                String who = x.getSubjectX500Principal().getName();
                if (days < 0) {
                    error("Signing certificate", who + " expired " + (-days) + " days ago: ask for the provider's current metadata.");
                } else if (days < 30) {
                    warn("Signing certificate", who + " expires in " + days + " days.");
                } else {
                    ok("Signing certificate", who + ", valid " + days + " more days");
                }
            } catch (Exception e) {
                warn("Signing certificate", "One certificate cannot be read: " + reason(e));
            }
        }
        if (signing == 0) {
            error("Signing certificate", "The metadata has no signing certificate: answers could not be checked.");
        }
        boolean key = !blank(signingKeyFile);
        boolean cert = !blank(signingCertificateFile);
        if (key != cert) {
            error("Request signing", "Set both the signing key file and the signing certificate file, or neither.");
        } else if (key) {
            for (String f : List.of(signingKeyFile, signingCertificateFile)) {
                if (!Files.isRegularFile(Path.of(f.trim().replaceFirst("(?i)^file:", "")))) {
                    error("Request signing", "File not found: " + f);
                }
            }
            ok("Request signing", "requests are signed");
        } else if (wantsSigned) {
            error("Request signing", "The identity provider wants signed requests (WantAuthnRequestsSigned): set the signing key and certificate files.");
        }
        if (!https) {
            warn("HTTPS", "SAML sign-in needs HTTPS (or localhost): the identity provider posts its answer back, so the session cookie is Secure.");
        }
        return out;
    }

    private static Document parse(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        DocumentBuilder b = f.newDocumentBuilder();
        return b.parse(new ByteArrayInputStream(xml));
    }

    private static Element ancestor(Element e, String ns, String name) {
        for (Node n = e.getParentNode(); n instanceof Element p; n = p.getParentNode()) {
            if (name.equals(p.getLocalName()) && ns.equals(p.getNamespaceURI())) {
                return p;
            }
        }
        return null;
    }

    private static String reason(Exception e) {
        for (Throwable c = e; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c instanceof HttpConnectTimeoutException || c instanceof HttpTimeoutException) {
                return "no answer in time";
            }
            if (c instanceof ConnectException || c instanceof ClosedChannelException) {
                return "nothing answers at that address (connection refused or blocked)";
            }
            if (c instanceof UnknownHostException) {
                return "unknown host " + c.getMessage();
            }
            if (c instanceof SSLException) {
                return "HTTPS failed (" + firstLine(String.valueOf(c.getMessage())) + "): if the certificate is signed by your company, add its CA to Java's trust store";
            }
            if (c instanceof NoSuchFileException) {
                return "file not found";
            }
        }
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + firstLine(t.getMessage()));
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\n');
        String l = i < 0 ? s : s.substring(0, i);
        return l.length() > 200 ? l.substring(0, 200) + "..." : l;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    public static Map<String, Object> view(List<Line> lines) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ready", ready(lines));
        m.put("lines", lines);
        return m;
    }
}
