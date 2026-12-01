package com.on.ebx.observability.setup;

import tools.jackson.databind.ObjectMapper;
import com.on.ebx.observability.api.ConfigController;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.config.SecretResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** First-run setup: from no settings file to a complete, documented one. */
class SetupServiceTest {

    @TempDir
    Path dir;

    private static ConfigController.InstanceForm env(String id, String url) {
        return new ConfigController.InstanceForm(id, "dev", url, "admin", "ebx-pass", null, null, null, null, true, null,
                null, null, null, null, false, false, null, null, null, null, null, null, null, null, null, null, null);
    }

    private SetupService service(ConfigService cfg) {
        SecretResolver secrets = new SecretResolver(new ObjectMapper());
        secrets.attach(cfg);
        return new SetupService(cfg, secrets, new LocalJvmLocator());
    }

    @Test
    void anEbxOnHttpAndHttpsOffersBothAddresses() {
        assertThat(SetupService.addresses(java.util.List.of(8080, 8443), java.util.List.of(8443)))
                .containsExactly("http://localhost:8080", "https://localhost:8443");
        // HTTPS only: the address found is an https:// one
        assertThat(SetupService.addresses(java.util.List.of(8443), java.util.List.of(8443))).containsExactly("https://localhost:8443");
        assertThat(SetupService.addresses(null, null)).isEmpty();
    }

    @Test
    void firstRunWritesADocumentedSettingsFile() throws Exception {
        Path file = dir.resolve("ebx-data-observability.properties");
        ConfigService cfg = new ConfigService(new MockEnvironment().withProperty("obs.config", file.toString()));
        SetupService setup = service(cfg);
        assertThat(setup.needed()).isTrue();

        setup.complete(new SetupService.Form("admin-pass-1", null, "full", List.of(env("ft", "http://localhost:8080")),
                "oncall@company.com", null, "smtp.company.com", 587, null, null, null, false, null));

        assertThat(setup.needed()).isFalse();
        String text = Files.readString(file);
        assertThat(text).contains("# 6. EBX ENVIRONMENTS", "obs.instances[0].id=ft", "obs.instances[0].base-url=http://localhost:8080",
                "obs.security.admin.password=admin-pass-1", "obs.edition=full", "obs.mail.host=smtp.company.com",
                "obs.alerts.critical.email=oncall@company.com");
        assertThat(text).doesNotContain("my-ebx");
        // the mail host replaced its commented example in section 8 instead of landing at the end
        assertThat(text.indexOf("obs.mail.host=")).isLessThan(text.indexOf("# 9. FAILOVER"));
        assertThat(cfg.get().getInstances()).hasSize(1);
        assertThat(cfg.loadError()).isNull();
    }

    @Test
    void encryptedChoiceCreatesAKeyAndEncryptsEveryPassword() throws Exception {
        Path file = dir.resolve("ebx-data-observability.properties");
        ConfigService cfg = new ConfigService(new MockEnvironment().withProperty("obs.config", file.toString()));
        Files.writeString(file, "obs.home=" + dir.toString().replace('\\', '/') + "/home\n");
        cfg.reload();
        SetupService setup = service(cfg);
        setup.complete(new SetupService.Form("admin-pass-1", "viewer-pass", "lite", List.of(env("ft", "http://localhost:8080")),
                null, null, null, null, null, null, null, true, null));
        String text = Files.readString(file);
        assertThat(text).contains("obs.secrets.mode=encrypted", "obs.secrets.master-key=file:");
        assertThat(cfg.get().getInstances().get(0).getPassword()).startsWith("ENC(");
        assertThat(cfg.get().getSecurity().getAdmin().getPassword()).startsWith("ENC(");
        assertThat(dir.resolve("home/secrets/master.key")).exists();
    }

    @Test
    void runningItAgainAddsOrReplacesEnvironments() throws Exception {
        Path file = dir.resolve("ebx-data-observability.properties");
        ConfigService cfg = new ConfigService(new MockEnvironment().withProperty("obs.config", file.toString()));
        SetupService setup = service(cfg);
        setup.complete(new SetupService.Form("admin-pass-1", null, "lite", List.of(env("ft", "http://localhost:8080")),
                null, null, null, null, null, null, null, false, null));
        setup.complete(new SetupService.Form(null, null, null, List.of(env("sales", "http://localhost:9988"), env("ft", "http://localhost:8081")),
                null, null, null, null, null, null, null, false, null));
        assertThat(cfg.get().getInstances()).extracting(i -> i.getId()).containsExactly("sales", "ft");
        assertThat(cfg.get().findInstance("ft").getBaseUrl()).isEqualTo("http://localhost:8081");
    }

    @Test
    void simpleAdminNameAndPasswordAreAccepted() throws Exception {
        Path file = dir.resolve("ebx-data-observability.properties");
        ConfigService cfg = new ConfigService(new MockEnvironment().withProperty("obs.config", file.toString()));
        service(cfg).complete(new SetupService.Form("admin", null, "lite", List.of(env("ft", "http://localhost:8080")),
                null, null, null, null, null, null, null, false, "admin"));
        assertThat(cfg.get().getSecurity().getAdmin().getUser()).isEqualTo("admin");
        assertThat(cfg.get().getSecurity().getAdmin().getPassword()).isEqualTo("admin");
    }

    @Test
    void badInputIsExplained() throws Exception {
        ConfigService cfg = new ConfigService(new MockEnvironment().withProperty("obs.config", dir.resolve("x.properties").toString()));
        SetupService setup = service(cfg);
        assertThatThrownBy(() -> setup.complete(new SetupService.Form("", null, null, List.of(env("ft", "http://h")),
                null, null, null, null, null, null, null, false, null))).hasMessageContaining("admin password");
        assertThatThrownBy(() -> setup.complete(new SetupService.Form("admin-pass-1", null, null, List.of(env("a\nb", "http://h")),
                null, null, null, null, null, null, null, false, null))).hasMessageContaining("line break");
        assertThatThrownBy(() -> setup.complete(new SetupService.Form("admin-pass-1", null, null, List.of(env("ft", "localhost:8080")),
                null, null, null, null, null, null, null, false, null))).hasMessageContaining("http://");
        assertThatThrownBy(() -> setup.complete(new SetupService.Form("admin-pass-1", null, null, List.of(),
                null, null, null, null, null, null, null, false, null))).hasMessageContaining("at least one");
    }

    @Test
    void foldersOfAFoundEbxAreWorkedOut() throws Exception {
        Path project = Files.createDirectories(dir.resolve("FT"));
        Path home = Files.createDirectories(project.resolve("ebx-home/home"));
        Files.createDirectories(home.resolve("ebxLog"));
        Files.writeString(home.resolve("ebx.properties"), "ebx.persistence.url=jdbc:h2:${ebx.home}/ebxRepository/ebx\n");
        Path tomcat = Files.createDirectories(project.resolve("ebx-server"));
        assertThat(SetupService.projectFolder(home.toString(), tomcat.toString())).isEqualTo(project.toString().replace('\\', '/'));
        assertThat(SetupService.suggestId(project.toString())).isEqualTo("ft");
        assertThat(SetupService.suggestId("C:/on/ebx/623/sales-workspace")).isEqualTo("sales");
        assertThat(SetupService.ebxLogDir(home.toString(), home.resolve("ebx.properties").toString())).endsWith("ebxLog");
        assertThat(SetupService.embeddedDatabase(home.resolve("ebx.properties").toString())).isTrue();
    }

    @Test
    void namesWithSpacesAndDotsGetAnAutomaticId() throws Exception {
        Path file = dir.resolve("ebx-data-observability.properties");
        ConfigService cfg = new ConfigService(new MockEnvironment().withProperty("obs.config", file.toString()));
        service(cfg).complete(new SetupService.Form("admin-pass-1", null, "lite", List.of(env("Sales EU 6.3", "http://localhost:8080")),
                null, null, null, null, null, null, null, false, null));
        assertThat(Files.readString(file)).contains("obs.instances[0].label=Sales EU 6.3");
        var in = cfg.get().getInstances().get(0);
        assertThat(in.getId()).isEqualTo("sales-eu-6-3");
        assertThat(in.getLabel()).isEqualTo("Sales EU 6.3");
        assertThat(in.displayName()).isEqualTo("Sales EU 6.3");
    }
}
