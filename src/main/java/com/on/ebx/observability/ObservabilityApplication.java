package com.on.ebx.observability;

import com.on.ebx.observability.collect.LoopbackRmiSockets;
import com.on.ebx.observability.config.SecretsCli;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.ApplicationPidFileWriter;

/**
 * EBX Observability / EBX Data Observability (one code base, obs.edition=lite|full).
 * Configuration: ebx-data-observability.properties in the working folder,
 * or the file named by the OBS_CONFIG environment variable.
 */
@SpringBootApplication
public class ObservabilityApplication {

    public static void main(String[] args) {
        if (SecretsCli.handles(args)) {
            // password tools: encrypt / genkey / verify, without starting the service
            System.exit(SecretsCli.run(args, System.out, System.err));
        }
        rmiTimeouts();
        // JMX to a Java process of this machine through 127.0.0.1, not the machine's network address (firewalls)
        LoopbackRmiSockets.install();
        SpringApplication app = new SpringApplication(ObservabilityApplication.class);
        app.addListeners(new ApplicationPidFileWriter());
        app.run(args);
    }

    /**
     * JMX (remote, and local attach, which is RMI too) waits for an answer forever by default: a JVM that stops
     * answering (shutting down, suspended, a half-open connection after a restart) would hold a check for good.
     * These bound every call; values given with -D are kept.
     */
    static void rmiTimeouts() {
        System.setProperty("sun.rmi.transport.tcp.responseTimeout", System.getProperty("sun.rmi.transport.tcp.responseTimeout", "120000"));
        System.setProperty("sun.rmi.transport.connectionTimeout", System.getProperty("sun.rmi.transport.connectionTimeout", "15000"));
        System.setProperty("sun.rmi.transport.tcp.handshakeTimeout", System.getProperty("sun.rmi.transport.tcp.handshakeTimeout", "15000"));
    }
}
