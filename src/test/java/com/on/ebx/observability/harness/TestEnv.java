package com.on.ebx.observability.harness;

import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.alert.AlertEngine;
import com.on.ebx.observability.alert.IgnoreRuleService;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.SecretResolver;
import com.on.ebx.observability.config.SecretsGuard;
import com.on.ebx.observability.full.FullNotifier;
import com.on.ebx.observability.notify.NotificationService;
import com.on.ebx.observability.store.ObsStore;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Test harness: writes an ebx-data-observability.properties into a temporary
 * folder and builds the services by hand (no Spring context), with the
 * DuckDB store in the same folder. Secrets are file: references.
 */
public final class TestEnv implements AutoCloseable {

    public final Path dir;
    public final Path file;
    public final ObjectMapper mapper = new ObjectMapper();
    public final SecretResolver secrets = new SecretResolver(mapper);
    public final ConfigService config;
    public final ObsStore store;
    public final IgnoreRuleService ignore;
    public final NotificationService notifier;
    public final AlertEngine alerts;

    public TestEnv(Path dir, String properties) throws Exception {
        this.dir = dir;
        Files.writeString(dir.resolve("ebx-password.txt"), FakeEbx.PASSWORD, StandardCharsets.UTF_8);
        this.file = dir.resolve("ebx-data-observability.properties");
        Files.writeString(file, "obs.home=" + dir.toString().replace('\\', '/') + "/home\n" + properties, StandardCharsets.UTF_8);
        this.config = new ConfigService(new MockEnvironment().withProperty("obs.config", file.toString()));
        this.secrets.attach(config);
        this.store = new ObsStore(config);
        this.ignore = new IgnoreRuleService(config);
        this.notifier = new NotificationService(config, secrets, store, mapper, new FullNotifier(secrets, store, mapper));
        this.alerts = new AlertEngine(store, ignore, notifier);
    }

    /** Properties for one environment pointing at a fake EBX. */
    public static String instance(String id, String environment, String baseUrl, Path dir) {
        return String.join("\n",
                "obs.instances[0].id=" + id,
                "obs.instances[0].environment=" + environment,
                "obs.instances[0].base-url=" + baseUrl,
                "obs.instances[0].user=" + FakeEbx.USER,
                "obs.instances[0].password=file:" + dir.resolve("ebx-password.txt").toString().replace('\\', '/'),
                "obs.instances[0].database.enabled=false",
                "obs.instances[0].timeout=5s",
                "obs.checks[0].dataspace=CustomerMaster",
                "obs.checks[0].dataset=Customer",
                "obs.checks[0].table=/root/Customer",
                "obs.checks[0].freshness=24h",
                "");
    }

    /** Encrypts the plain passwords of the settings file, as the service does at start ({@link SecretsGuard}). */
    public void protect() throws IOException {
        new SecretsGuard(config, secrets).protect();
    }

    public void rewrite(String properties) throws IOException {
        Files.writeString(file, "obs.home=" + dir.toString().replace('\\', '/') + "/home\n" + properties, StandardCharsets.UTF_8);
        config.reload();
    }

    @Override
    public void close() {
        notifier.stop();
        store.close();
    }
}
