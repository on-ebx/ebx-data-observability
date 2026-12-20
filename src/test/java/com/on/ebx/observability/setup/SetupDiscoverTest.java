package com.on.ebx.observability.setup;

import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.config.ConfigService;
import com.on.ebx.observability.harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Looking for EBX on this machine: a database password found in Tomcat's context.xml is never in the answer. */
class SetupDiscoverTest {

    @TempDir
    Path dir;

    @Test
    void theAnswerHoldsAReferenceNeverTheFoundPassword() throws Exception {
        Path tomcat = Files.createDirectories(dir.resolve("tomcat"));
        Files.createDirectories(tomcat.resolve("conf"));
        Files.writeString(tomcat.resolve("conf/context.xml"), """
                <Context>
                  <Resource name="jdbc/EBX_REPOSITORY" type="javax.sql.DataSource" url="jdbc:postgresql://db:5432/ebx"
                            username="ebx_ro" password="pw-secret-1"/>
                </Context>
                """);
        Path ebxHome = Files.createDirectories(dir.resolve("ebx-home"));
        Files.writeString(ebxHome.resolve("ebx.properties"), "ebx.persistence.factory=postgresql\n");
        LocalJvmLocator locator = mock(LocalJvmLocator.class);
        when(locator.list()).thenReturn(List.of(new LocalJvmLocator.LocalJvm("4242", "Tomcat", true, ebxHome.toString(), "tomcat",
                tomcat.toString(), null, tomcat.toString(), List.of(8080), List.of(), "21", null)));
        try (TestEnv env = new TestEnv(dir, "")) {
            ConfigService cfg = env.config;
            List<SetupService.Found> found = new SetupService(cfg, locator).discover(secret -> "found:" + "0".repeat(32));
            assertThat(found).hasSize(1);
            assertThat(found.get(0).databaseUrl()).isEqualTo("jdbc:postgresql://db:5432/ebx");
            assertThat(found.get(0).databasePasswordRef()).isEqualTo("found:" + "0".repeat(32));
            String json = new ObjectMapper().writeValueAsString(found);
            assertThat(json).doesNotContain("pw-secret-1").doesNotContain("\"databasePassword\"");
        }
    }
}
