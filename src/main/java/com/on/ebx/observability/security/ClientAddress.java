package com.on.ebx.observability.security;

import jakarta.servlet.http.HttpServletRequest;

import java.net.InetAddress;
import java.util.List;

/**
 * Where a request comes from. A reverse proxy on this machine makes every request arrive from 127.0.0.1: such a
 * request carries the proxy's forwarding headers, so it is never taken as "from this machine". With the proxy listed
 * in obs.server.trusted-proxies, the client's own address replaces the proxy's before any of this runs
 * ({@code WebServerConfig}).
 */
public final class ClientAddress {

    /** Headers a reverse proxy adds; their presence means the connection is not the person's own. */
    static final List<String> FORWARDING = List.of("Forwarded", "X-Forwarded-For", "X-Real-IP");

    private ClientAddress() {
    }

    /** Sent by a browser or tool on this machine itself, not relayed by a proxy. */
    public static boolean fromThisMachine(HttpServletRequest req) {
        if (forwarded(req)) {
            return false;
        }
        try {
            return InetAddress.getByName(req.getRemoteAddr()).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }

    static boolean forwarded(HttpServletRequest req) {
        for (String h : FORWARDING) {
            String v = req.getHeader(h);
            if (v != null && !v.isBlank()) {
                return true;
            }
        }
        return false;
    }
}
