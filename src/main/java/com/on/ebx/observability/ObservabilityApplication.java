package com.on.ebx.observability;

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
        SpringApplication app = new SpringApplication(ObservabilityApplication.class);
        app.addListeners(new ApplicationPidFileWriter());
        app.run(args);
    }
}
