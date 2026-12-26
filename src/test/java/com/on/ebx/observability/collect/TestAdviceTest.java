package com.on.ebx.observability.collect;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** A failed Test line says what it means and what to do, in plain words, in all three languages. */
class TestAdviceTest {

    private static EnvironmentCheck.Result result(Snapshot.Health h, Snapshot.SignIn s, Snapshot.Database d, String logs) {
        return new EnvironmentCheck.Result(h, false, s, d, logs, "not configured", null, "tomcat", "Tomcat", null).withAdvice();
    }

    @Test
    void theUsualFailuresGetAPlainExplanation() {
        assertThat(TestAdvice.health(0, "ConnectException: ConnectException")).isEqualTo(TestAdvice.NOTHING_ANSWERS);
        assertThat(TestAdvice.health(0, "UnknownHostException: ebx-prd")).isEqualTo(TestAdvice.UNKNOWN_HOST);
        assertThat(TestAdvice.health(0, "HttpTimeoutException: request timed out")).isEqualTo(TestAdvice.TOO_SLOW);
        assertThat(TestAdvice.health(0, "SSLHandshakeException: PKIX path building failed")).isEqualTo(TestAdvice.NOT_TRUSTED);
        assertThat(TestAdvice.health(404, "Health check returned HTTP 404")).isEqualTo(TestAdvice.NOT_EBX);
        assertThat(TestAdvice.health(503, "EBX reports it is not ready (HTTP 503)")).isEqualTo(TestAdvice.NOT_READY);
        assertThat(TestAdvice.signIn("AUTH", "EBX refused the user (HTTP 401)")).isEqualTo(TestAdvice.SIGN_IN_REFUSED);
        assertThat(TestAdvice.database("SQLServerException: This driver is not configured for integrated authentication. ClientConnectionId:x"))
                .isEqualTo(TestAdvice.DB_WINDOWS);
        assertThat(TestAdvice.database("PSQLException: FATAL: password authentication failed for user \"ebx\"")).isEqualTo(TestAdvice.DB_LOGIN);
        assertThat(TestAdvice.database("SQLServerException: Login failed for user 'ebx'.")).isEqualTo(TestAdvice.DB_LOGIN);
        assertThat(TestAdvice.database("SQLException: ORA-01017: invalid username/password; logon denied")).isEqualTo(TestAdvice.DB_LOGIN);
        assertThat(TestAdvice.database("SQLServerException: The TCP/IP connection to the host db, port 1433 has failed")).isEqualTo(TestAdvice.DB_UNREACHABLE);
        assertThat(TestAdvice.database("PSQLException: FATAL: database \"ebx2\" does not exist")).isEqualTo(TestAdvice.DB_MISSING);
        assertThat(TestAdvice.database("JdbcSQLNonTransientConnectionException: Database may be already in use")).isEqualTo(TestAdvice.DB_H2_LOCKED);
        assertThat(TestAdvice.database("SQLException: No suitable driver found for jdbc:mysql://x")).isEqualTo(TestAdvice.DB_NO_DRIVER);
        assertThat(TestAdvice.jmx("JMX: IllegalStateException: No local Java process matching '/y/ft' was found (same OS user and group required)"))
                .isEqualTo(TestAdvice.JMX_NOT_FOUND);
        assertThat(TestAdvice.jmx("JMX: ConnectException: Connection refused to host: 10.0.0.5")).isEqualTo(TestAdvice.JMX_REFUSED);
        assertThat(TestAdvice.jmx("JMX: SecurityException: Authentication failed! Invalid username or password")).isEqualTo(TestAdvice.JMX_LOGIN);
        // an error not known: no advice, the technical text stays the only one
        assertThat(TestAdvice.database("Something new")).isNull();
    }

    @Test
    void onlyFailedLinesGetAdvice() {
        Map<String, String> a = result(new Snapshot.Health("UNREACHABLE", 0, 3, "ConnectException: ConnectException"), null,
                new Snapshot.Database("OFF", null, 0, null), "folder not found: C:/ebx/logs").advice();
        assertThat(a).containsOnlyKeys("health", "logs");
        assertThat(a.get("logs")).isEqualTo(TestAdvice.FOLDER);
        Map<String, String> ok = result(new Snapshot.Health("UP", 200, 3, null), new Snapshot.SignIn("OFF", 0, "No EBX user given"),
                new Snapshot.Database("UP", "PostgreSQL", 4, null), "folder found").advice();
        assertThat(ok).isEmpty();
    }

    @Test
    void everyExplanationIsTranslated() throws IOException {
        for (String lang : new String[] {"", "_fr", "_es"}) {
            Properties p = new Properties();
            try (InputStream in = getClass().getResourceAsStream("/static/i18n/messages" + lang + ".properties")) {
                p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
            for (String text : TestAdvice.TEXTS) {
                String key = p.stringPropertyNames().stream().filter(k -> k.startsWith("ui.test_fix_")).filter(k -> {
                    try (InputStream en = getClass().getResourceAsStream("/static/i18n/messages.properties")) {
                        Properties e = new Properties();
                        e.load(new InputStreamReader(en, StandardCharsets.UTF_8));
                        return text.equals(e.getProperty(k));
                    } catch (IOException x) {
                        return false;
                    }
                }).findFirst().orElse(null);
                assertThat(key).as(lang + ": " + text).isNotNull();
                assertThat(p.getProperty(key)).as(lang + " " + key).isNotBlank();
            }
        }
    }
}
