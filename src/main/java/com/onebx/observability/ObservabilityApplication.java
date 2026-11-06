package com.onebx.observability;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.ApplicationPidFileWriter;

/**
 * ebx-data-observability (Lite edition).
 * Configuration: ebx-data-observability.properties in the working folder,
 * or the file named by the OBS_CONFIG environment variable.
 */
@SpringBootApplication
public class ObservabilityApplication {

    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(ObservabilityApplication.class);
        app.addListeners(new ApplicationPidFileWriter());
        app.run(args);
    }
}
