package com.on.ebx.observability.notify;

import com.on.ebx.observability.config.ObsConfig;
import org.junit.jupiter.api.Test;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** How the mail server is reached on each usual port, and what a failed email means for the person fixing it. */
class MailSettingsTest {

    @Test
    void port465IsSslFromTheStartTheOthersUseStarttls() {
        Properties ssl = Senders.smtpProperties(465, true, true);
        assertThat(ssl).containsEntry("mail.smtp.ssl.enable", "true").doesNotContainKey("mail.smtp.starttls.enable");
        assertThat(Senders.smtpProperties(587, true, true)).containsEntry("mail.smtp.starttls.enable", "true").doesNotContainKey("mail.smtp.ssl.enable");
        assertThat(Senders.smtpProperties(25, false, false)).containsEntry("mail.smtp.starttls.enable", "false");
    }

    /** STARTTLS cannot be stripped by someone in between, and the server's certificate must name the mail server. */
    @Test
    void starttlsIsRequiredAndTheServerNameIsChecked() {
        assertThat(Senders.smtpProperties(587, true, true)).containsEntry("mail.smtp.starttls.required", "true")
                .containsEntry("mail.smtp.ssl.checkserveridentity", "true");
        assertThat(Senders.smtpProperties(465, true, true)).containsEntry("mail.smtp.ssl.checkserveridentity", "true");
        // a relay without a password keeps working as before: TLS when offered, nothing required
        assertThat(Senders.smtpProperties(25, true, false)).containsEntry("mail.smtp.starttls.enable", "true")
                .doesNotContainKey("mail.smtp.starttls.required").doesNotContainKey("mail.smtp.ssl.checkserveridentity");
        // a plain-text relay, as set (obs.mail.starttls=false): nothing required
        assertThat(Senders.smtpProperties(25, false, true)).doesNotContainKey("mail.smtp.starttls.required");
        assertThat(Senders.smtpProperties(587, true, true)).containsEntry("mail.smtp.connectiontimeout", "10000").containsEntry("mail.smtp.timeout", "10000");
    }

    /** The error a real send gives, to a server that is not there. */
    private static Exception sendTo(String host, int port) {
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost(host);
        s.setPort(port);
        s.getJavaMailProperties().putAll(Senders.smtpProperties(port, true, true));
        s.getJavaMailProperties().put("mail.smtp.connectiontimeout", "2000");
        s.setUsername("user@b.co");
        s.setPassword("pw");
        s.getJavaMailProperties().put("mail.smtp.auth", "true");
        SimpleMailMessage m = new SimpleMailMessage();
        m.setFrom("from@b.co");
        m.setTo("a@b.co");
        m.setSubject("s");
        m.setText("t");
        try {
            s.send(m);
            return null;
        } catch (Exception e) {
            return e;
        }
    }

    @Test
    void aFailedEmailSaysWhatToCheck() {
        ObsConfig.Mail m = new ObsConfig.Mail();
        m.setHost("smtp.nowhere.invalid");
        assertThat(Senders.explain(sendTo("smtp.nowhere.invalid", 587), m)).contains("not known").contains("smtp.nowhere.invalid");
        m.setHost("127.0.0.1");
        m.setPort(1);
        assertThat(Senders.explain(sendTo("127.0.0.1", 1), m)).contains("does not answer on port 1");
        assertThat(Senders.explain(new RuntimeException("x", new RuntimeException("535 5.7.3 Authentication unsuccessful")), m))
                .contains("refused the user or password");
        assertThat(Senders.explain(new RuntimeException("550 5.7.60 SMTP; Client does not have permissions to send as this sender"), m))
                .contains("refused the sender");
        assertThat(Senders.explain(new RuntimeException("something odd"), m)).isEqualTo("The email was not sent: something odd");
    }
}
