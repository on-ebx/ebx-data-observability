package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.rmi.server.RMISocketFactory;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A JMX connection to this machine's own network address goes through 127.0.0.1. */
class LoopbackRmiSocketsTest {

    @Test
    void thisMachinesAddressesAreRecognised() throws Exception {
        assertThat(LoopbackRmiSockets.ownAddress("127.0.0.1")).isFalse();   // already the loopback
        assertThat(LoopbackRmiSockets.ownAddress("localhost")).isFalse();
        assertThat(LoopbackRmiSockets.ownAddress("203.0.113.9")).isFalse(); // another machine
        assertThat(LoopbackRmiSockets.ownAddress("")).isFalse();
        assertThat(LoopbackRmiSockets.ownAddress(null)).isFalse();
        String own = networkAddress();
        if (own != null) {
            assertThat(LoopbackRmiSockets.ownAddress(own)).isTrue();
        }
    }

    /** An agent that only accepts 127.0.0.1 (like a refused own address): reached when the connection names the network address. */
    @Test
    void aConnectionToTheOwnNetworkAddressIsMadeOnLoopback() throws Exception {
        String own = networkAddress();
        Assumptions.assumeTrue(own != null, "this machine has no network address besides the loopback");
        try (ServerSocket agent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            int port = agent.getLocalPort();
            RMISocketFactory plain = RMISocketFactory.getDefaultSocketFactory();
            assertThatThrownBy(() -> plain.createSocket(own, port).close()).isInstanceOf(java.io.IOException.class);
            try (Socket s = new LoopbackRmiSockets(plain).createSocket(own, port)) {
                assertThat(s.getInetAddress().isLoopbackAddress()).isTrue();
            }
        }
    }

    /** An agent bound to the network address only: the address named is used after all. */
    @Test
    void anAgentOnTheNetworkAddressOnlyIsStillReached() throws Exception {
        String own = networkAddress();
        Assumptions.assumeTrue(own != null, "this machine has no network address besides the loopback");
        try (ServerSocket agent = new ServerSocket(0, 50, InetAddress.getByName(own));
             Socket s = new LoopbackRmiSockets(RMISocketFactory.getDefaultSocketFactory()).createSocket(own, agent.getLocalPort())) {
            assertThat(s.getInetAddress().getHostAddress()).isEqualTo(own);
        }
    }

    private static String networkAddress() throws Exception {
        for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (n.isUp() && !n.isLoopback()) {
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a instanceof Inet4Address) {
                        return a.getHostAddress();
                    }
                }
            }
        }
        return null;
    }
}
