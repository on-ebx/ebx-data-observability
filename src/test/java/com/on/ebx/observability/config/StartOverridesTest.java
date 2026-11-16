package com.on.ebx.observability.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** --port / --home of the start scripts: -Dobs.server.port / -Dobs.home win over the settings file. */
class StartOverridesTest {

    private static StandardEnvironment env(Path file, Map<String, Object> sys, String... args) {
        StandardEnvironment e = new StandardEnvironment();
        e.getPropertySources().replace(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
                new MapPropertySource(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME, sys));
        e.getPropertySources().addLast(new MapPropertySource("test", Map.of("OBS_CONFIG", file.toString())));
        if (args.length > 0) {
            e.getPropertySources().addFirst(new SimpleCommandLinePropertySource(args));
        }
        return e;
    }

    private static Path file(String text) throws Exception {
        Path dir = Files.createTempDirectory("obs-start");
        Path f = dir.resolve("ebx-data-observability.properties");
        Files.writeString(f, text);
        return f;
    }

    @Test
    void systemPropertiesWinOverTheFile() throws Exception {
        Path f = file("obs.server.port=48090\nobs.home=observability-data\n");
        Path other = f.getParent().resolve("other");
        ConfigService c = new ConfigService(env(f, Map.of("obs.server.port", "9090", "obs.home", other.toString())));
        assertThat(c.get().getServer().getPort()).isEqualTo(9090);
        assertThat(c.get().getHome()).isEqualTo(other.toString());
        assertThat(c.overrides()).containsKeys("obs.server.port", "obs.home");
    }

    @Test
    void commandLineArgumentsWork() throws Exception {
        Path f = file("obs.server.port=48090\n");
        ConfigService c = new ConfigService(env(f, Map.of(), "--obs.server.port=9191"));
        assertThat(c.get().getServer().getPort()).isEqualTo(9191);
    }

    @Test
    void noOverridesKeepTheFileAndAreNotShown() throws Exception {
        Path f = file("obs.server.port=48100\n");
        ConfigService c = new ConfigService(env(f, Map.of()));
        assertThat(c.get().getServer().getPort()).isEqualTo(48100);
        assertThat(c.overrides()).isEmpty();
    }

    @Test
    void sameAsTheFileIsNotShownAndBadPortIsIgnored() throws Exception {
        Path f = file("obs.server.port=48100\n");
        ConfigService same = new ConfigService(env(f, Map.of("obs.server.port", "48100")));
        assertThat(same.overrides()).isEmpty();
        ConfigService bad = new ConfigService(env(f, Map.of("obs.server.port", "abc")));
        assertThat(bad.get().getServer().getPort()).isEqualTo(48100);
    }

    @Test
    void stillWinsAfterTheFileChanges() throws Exception {
        Path f = file("obs.server.port=48100\n");
        ConfigService c = new ConfigService(env(f, Map.of("obs.server.port", "9090")));
        Files.writeString(f, "obs.server.port=48101\nobs.instances[0].id=a\n");
        c.reload();
        assertThat(c.get().getServer().getPort()).isEqualTo(9090);
        assertThat(c.overrides()).containsEntry("obs.server.port", "9090");
    }
}
