package com.on.ebx.observability.collect;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.rmi.server.RMISocketFactory;

/**
 * JMX connections to a Java process of this same machine go through 127.0.0.1.
 * <p>
 * JMX runs over RMI in two steps: the client asks for a connection object, which carries the address the target
 * names for itself (its java.rmi.server.hostname, else this machine's network address, such as 192.168.1.5), then
 * connects to that address. Firewalls and endpoint security products on company laptops may refuse a connection to
 * the machine's own network address ("Permission denied: connect"), so local attach (jmx.local=true) and a JMX
 * port on this machine failed there. When the address named is one of this machine's own, the connection is made
 * to 127.0.0.1 instead (the local JMX agent accepts connections from this machine on every address); if nothing
 * answers there (an agent bound to that one address only), the address named is used as before. Other machines
 * are connected to as before.
 */
public final class LoopbackRmiSockets extends RMISocketFactory {

    private static final Logger LOG = LoggerFactory.getLogger(LoopbackRmiSockets.class);

    private final RMISocketFactory plain;

    LoopbackRmiSockets(RMISocketFactory plain) {
        this.plain = plain;
    }

    /** Installs it for this JVM (once, at start); a factory set before is left in place. */
    public static void install() {
        try {
            if (RMISocketFactory.getSocketFactory() == null) {
                RMISocketFactory.setSocketFactory(new LoopbackRmiSockets(RMISocketFactory.getDefaultSocketFactory()));
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("JMX connections to this machine keep its network address: {}", e.toString());
        }
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        if (ownAddress(host)) {
            try {
                return plain.createSocket(InetAddress.getLoopbackAddress().getHostAddress(), port);
            } catch (IOException notOnLoopback) {
                // an agent listening on that one address only
                return plain.createSocket(host, port);
            }
        }
        return plain.createSocket(host, port);
    }

    @Override
    public ServerSocket createServerSocket(int port) throws IOException {
        return plain.createServerSocket(port);
    }

    /** The host is this machine under its network address or name (not already the loopback address). */
    static boolean ownAddress(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        try {
            InetAddress a = InetAddress.getByName(host);
            return !a.isLoopbackAddress() && (a.isAnyLocalAddress() || NetworkInterface.getByInetAddress(a) != null);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
