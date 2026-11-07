package com.on.ebx.observability.ai;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** What is sent to an AI provider never carries secrets or email addresses. */
class RedactionTest {

    @Test
    void masksSecretsTokensAndEmails() {
        String r = SummaryService.redact("login failed for jane.doe@example.com password=Secret123 token: abc Bearer eyJhbGciOi.x.y api_key=K1");
        assertThat(r).doesNotContain("jane.doe@example.com", "Secret123", "eyJhbGciOi", "K1");
        assertThat(r).contains("<email>", "password=***", "Bearer ***");
    }
}
