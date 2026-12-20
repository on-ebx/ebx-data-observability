package com.on.ebx.observability.setup;

import com.on.ebx.observability.api.FoundSecrets;
import com.on.ebx.observability.collect.LocalJvmLocator;
import com.on.ebx.observability.config.ObsConfig;
import com.on.ebx.observability.harness.TestEnv;
import com.on.ebx.observability.notify.NotificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The test email of the setup's Alerts step: only from where the setup may be used, checked first, never too often. */
class SetupMailTestTest {

    @TempDir
    Path dir;

    private static MockHttpServletRequest from(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/v1/setup/mail-test");
        r.setRemoteAddr(ip);
        r.addHeader("X-Obs-Setup", "1");
        return r;
    }

    @Test
    void aTestEmailIsCheckedThenSentWithTheTypedServer() throws Exception {
        try (TestEnv env = new TestEnv(dir, "")) {
            SetupService setup = mock(SetupService.class);
            when(setup.needed()).thenReturn(true);
            NotificationService notifier = mock(NotificationService.class);
            when(notifier.testMail(any(), any(), any())).thenReturn(new NotificationService.MailTest(true, "Sent to a@b.co."));
            SetupController c = new SetupController(setup, null, null, env.config, mock(LocalJvmLocator.class), notifier, new FoundSecrets());

            // not from this machine: refused before anything is tried
            assertThatThrownBy(() -> c.mailTest(from("10.0.0.9"), new SetupController.MailForm("smtp.x.co", 587, null, null, null, "a@b.co")))
                    .isInstanceOf(SecurityException.class);
            // what is missing or wrong is said in words, nothing is sent
            assertThatThrownBy(() -> c.mailTest(from("127.0.0.1"), new SetupController.MailForm(" ", 587, null, null, null, "a@b.co")))
                    .hasMessageContaining("mail server");
            assertThatThrownBy(() -> c.mailTest(from("127.0.0.1"), new SetupController.MailForm("smtp.x.co", 587, null, null, null, "not-an-email")))
                    .hasMessageContaining("email address");
            assertThatThrownBy(() -> c.mailTest(from("127.0.0.1"), new SetupController.MailForm("smtp.x.co", 70000, null, null, null, "a@b.co")))
                    .hasMessageContaining("port");
            assertThatThrownBy(() -> c.mailTest(from("127.0.0.1"), new SetupController.MailForm("smtp.x.co", 587, null, "user@b.co", "", "a@b.co")))
                    .hasMessageContaining("password");
            verify(notifier, never()).testMail(any(), any(), any());

            // sent with the server as typed (trimmed; 587 when no port), the password as typed
            assertThat(c.mailTest(from("127.0.0.1"), new SetupController.MailForm(" smtp.x.co ", null, "from@b.co", "user@b.co", "pw", " a@b.co ")).ok()).isTrue();
            verify(notifier).testMail(argThat((ObsConfig.Mail m) -> "smtp.x.co".equals(m.getHost()) && m.getPort() == 587
                    && "user@b.co".equals(m.getUser())), eq("pw"), eq("a@b.co"));
            // and not again right away
            assertThatThrownBy(() -> c.mailTest(from("127.0.0.1"), new SetupController.MailForm("smtp.x.co", 587, null, null, null, "a@b.co")))
                    .isInstanceOf(IllegalStateException.class);
        }
    }
}
