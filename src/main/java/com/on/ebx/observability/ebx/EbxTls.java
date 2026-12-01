package com.on.ebx.observability.ebx;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * HTTPS to an EBX whose certificate the Java of the monitor does not trust (self-signed, or signed by a company CA
 * that is not in its trust store): "PKIX path building failed".
 * <p>
 * An administrator can trust that one certificate for that one environment: its SHA-256 fingerprint is kept as
 * {@code obs.instances[n].tls-certificate}. The connection is then accepted when the server shows exactly that
 * certificate (the host name is not checked against it: the certificate itself is what was approved); any other
 * certificate must still be trusted by Java as usual. Nothing is ever trusted blindly.
 */
public final class EbxTls {

    /** A standby setting: accept any certificate (no check), chosen by an administrator for one standby. */
    public static final String ANY = "any";

    private EbxTls() { }

    /** "AB:CD:...": the SHA-256 fingerprint of a certificate, upper case, bytes separated by colons. */
    public static String fingerprint(X509Certificate c) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(c.getEncoded());
            return HexFormat.ofDelimiter(":").withUpperCase().formatHex(d);
        } catch (Exception e) {
            throw new IllegalStateException("cannot read the certificate: " + e.getMessage());
        }
    }

    /** The same fingerprint written in any usual way (colons, spaces or none, any case); null when it is not one. */
    public static String normalise(String fp) {
        if (fp == null) {
            return null;
        }
        String hex = fp.replaceAll("(?i)^sha-?256[:=\\s]*", "").replaceAll("[\\s:]", "").toUpperCase(Locale.ROOT);
        if (!hex.matches("[0-9A-F]{64}")) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 64; i += 2) {
            if (i > 0) {
                sb.append(':');
            }
            sb.append(hex, i, i + 2);
        }
        return sb.toString();
    }

    /**
     * An SSL context that trusts what Java trusts, plus the one certificate with this fingerprint; with {@link #ANY},
     * one that accepts any certificate (the connection is still encrypted, but whom it reaches is not checked).
     */
    public static SSLContext context(String pinned) {
        try {
            X509ExtendedTrustManager java = javaTrust();
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[] {new Pinned(java, ANY.equalsIgnoreCase(pinned) ? ANY : normalise(pinned))}, null);
            return ctx;
        } catch (Exception e) {
            throw new IllegalStateException("cannot prepare HTTPS: " + e.getMessage(), e);
        }
    }

    static X509ExtendedTrustManager javaTrust() throws Exception {
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init((KeyStore) null);
        for (TrustManager t : f.getTrustManagers()) {
            if (t instanceof X509ExtendedTrustManager x) {
                return x;
            }
        }
        throw new IllegalStateException("no X.509 trust manager");
    }

    /** Java's own checks first (with the host name); else the approved certificate, matched exactly. */
    static final class Pinned extends X509ExtendedTrustManager {
        private final X509ExtendedTrustManager java;
        private final String pinned;

        Pinned(X509ExtendedTrustManager java, String pinned) {
            this.java = java;
            this.pinned = pinned;
        }

        private boolean approved(X509Certificate[] chain) {
            if (pinned == null || chain == null || chain.length == 0) {
                return false;
            }
            if (ANY.equals(pinned)) {
                return true;
            }
            try {
                chain[0].checkValidity();
            } catch (CertificateException e) {
                return false;   // an expired certificate is never accepted, approved or not
            }
            return pinned.equals(fingerprint(chain[0]));
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            if (approved(chain)) {
                return;
            }
            java.checkServerTrusted(chain, authType, engine);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            if (approved(chain)) {
                return;
            }
            java.checkServerTrusted(chain, authType, socket);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            if (approved(chain)) {
                return;
            }
            java.checkServerTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            java.checkClientTrusted(chain, authType, engine);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            java.checkClientTrusted(chain, authType, socket);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            java.checkClientTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return java.getAcceptedIssuers();
        }
    }

    /**
     * The certificate an HTTPS address shows, to let an administrator decide whether to trust it: who it is for, who
     * signed it, when it expires and its fingerprint, and whether Java already trusts it. Only the TLS handshake is
     * made: no request is sent.
     */
    public static Map<String, Object> peek(String url, int timeoutMs) {
        URI u;
        try {
            u = URI.create(url.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException("Not an address: " + url);
        }
        if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null) {
            throw new IllegalArgumentException("Only an https:// address has a certificate to check.");
        }
        int port = u.getPort() > 0 ? u.getPort() : 443;
        X509Certificate[][] seen = new X509Certificate[1][];
        X509TrustManager record = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) { }
            @Override public void checkServerTrusted(X509Certificate[] c, String a) { seen[0] = c; }   // only recorded, the session is closed at once
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[] {record}, null);
            try (Socket raw = new Socket()) {
                raw.connect(new InetSocketAddress(u.getHost(), port), timeoutMs);
                raw.setSoTimeout(timeoutMs);
                try (SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(raw, u.getHost(), port, true)) {
                    s.startHandshake();
                    SSLSession ses = s.getSession();
                    if (seen[0] == null && ses.getPeerCertificates().length > 0) {
                        List<X509Certificate> l = new ArrayList<>();
                        for (Certificate c : ses.getPeerCertificates()) {
                            l.add((X509Certificate) c);
                        }
                        seen[0] = l.toArray(new X509Certificate[0]);
                    }
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("Could not read the certificate of " + u.getHost() + ":" + port + ": " + e.getMessage());
        }
        if (seen[0] == null || seen[0].length == 0) {
            throw new IllegalStateException("The server showed no certificate.");
        }
        X509Certificate c = seen[0][0];
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("host", u.getHost());
        out.put("port", port);
        out.put("subject", c.getSubjectX500Principal().getName());
        out.put("issuer", c.getIssuerX500Principal().getName());
        out.put("selfSigned", c.getSubjectX500Principal().equals(c.getIssuerX500Principal()));
        out.put("validFrom", c.getNotBefore().toInstant().toString());
        out.put("validUntil", c.getNotAfter().toInstant().toString());
        boolean valid;
        try {
            c.checkValidity();
            valid = true;
        } catch (CertificateException e) {
            valid = false;
        }
        out.put("valid", valid);
        out.put("names", names(c));
        out.put("fingerprint", fingerprint(c));
        out.put("chainLength", seen[0].length);
        boolean trusted;
        try {
            javaTrust().checkServerTrusted(seen[0], c.getPublicKey().getAlgorithm().equals("EC") ? "ECDHE_ECDSA" : "ECDHE_RSA");
            trusted = true;
        } catch (Exception e) {
            trusted = false;
        }
        out.put("trustedByJava", trusted);
        return out;
    }

    private static List<String> names(X509Certificate c) {
        List<String> out = new ArrayList<>();
        try {
            if (c.getSubjectAlternativeNames() != null) {
                for (List<?> n : c.getSubjectAlternativeNames()) {
                    if (n.size() >= 2 && n.get(1) instanceof String s) {
                        out.add(s);
                    }
                }
            }
        } catch (Exception e) {
            // none
        }
        return out;
    }
}
