package com.on.ebx.observability.harness;

import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Named users written straight into the users file of a service's data folder (obs.home/secrets/users.json) before it
 * starts: people who already chose their own password, so they are not asked to change it. The integration tests use
 * them for the viewer and operator roles (there are no built-in viewer and operator accounts).
 */
public final class TestUsers {

    /** One named user: name, role (viewer, operator or admin) and password. */
    public record User(String name, String role, String password) { }

    private TestUsers() {
    }

    /**
     * The data folder of a service started by a test: the one the build gives (obs.home), else a folder of the test,
     * never the developer's own.
     */
    public static Path home(Path testDir) {
        String given = System.getProperty("obs.home");
        return given != null && !given.isBlank() ? Path.of(given) : testDir.resolve("home");
    }

    /** Replaces the users file of that data folder with these users. */
    public static void write(Path home, User... users) throws IOException {
        PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        List<String> rows = new ArrayList<>();
        for (User u : users) {
            rows.add("{\"name\":\"" + u.name() + "\",\"roles\":[\"" + u.role().toUpperCase(Locale.ROOT) + "\"],\"passwordHash\":\""
                    + encoder.encode(u.password()) + "\",\"enabled\":true,\"mustChangePassword\":false,"
                    + "\"created\":\"2026-12-01T10:00:00Z\",\"changed\":\"2026-12-01T10:00:00Z\"}");
        }
        Path f = home.resolve("secrets").resolve("users.json");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "{\"version\":1,\"users\":[" + String.join(",", rows) + "]}", StandardCharsets.UTF_8);
    }
}
