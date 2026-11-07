package com.on.ebx.observability.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.on.ebx.observability.api.ConfigController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** "Encrypt all plain passwords": only plain secrets change; comments, references and other keys stay as written. */
class EncryptFileTest {

    @TempDir
    Path dir;

    @Test
    void plainSecretsBecomeEncValues() throws Exception {
        String key = SecretCipher.generateKey();
        Path kf = dir.resolve("master.key");
        Files.writeString(kf, key);
        Path file = dir.resolve("obs.properties");
        Files.writeString(file, String.join("\n",
                "# my comment",
                "obs.home=" + dir.toString().replace('\\', '/') + "/home",
                "obs.secrets.master-key=file:" + kf.toString().replace('\\', '/'),
                "obs.instances[0].id=dev",
                "obs.instances[0].base-url=http://localhost:8080",
                "obs.instances[0].user=obs-reader",
                "obs.instances[0].password=pa\\=ss",
                "obs.security.admin.password=env:OBS_ADMIN",
                "obs.alerts.webhook.url=https://hooks.example.com/x",
                "obs.ai.llm.api-key=sk-123",
                ""));
        ConfigService cfg = new ConfigService(new MockEnvironment().withProperty("obs.config", file.toString()));
        SecretResolver r = new SecretResolver(new ObjectMapper());
        r.attach(cfg);

        int n = cfg.encryptPlainSecrets(ConfigController::isSecretKey, r::encrypt);

        assertThat(n).isEqualTo(2);
        String text = Files.readString(file);
        assertThat(text).contains("# my comment", "obs.security.admin.password=env:OBS_ADMIN",
                "obs.alerts.webhook.url=https://hooks.example.com/x", "obs.secrets.master-key=file:");
        assertThat(cfg.get().getInstances().get(0).getPassword()).startsWith("ENC(");
        assertThat(r.resolve(cfg.get().getInstances().get(0).getPassword())).isEqualTo("pa=ss");
        assertThat(r.resolve(cfg.get().getAi().getLlm().getApiKey())).isEqualTo("sk-123");
        assertThat(Files.list(dir).map(f -> f.getFileName().toString())).noneMatch(name -> name.endsWith(".bak") || name.endsWith(".tmp"));
        assertThat(cfg.encryptPlainSecrets(ConfigController::isSecretKey, r::encrypt)).isZero();
    }
}
