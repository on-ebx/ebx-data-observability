package com.on.ebx.observability.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;

import static org.assertj.core.api.Assertions.assertThat;

/** What the audit trail records, and how a line reads. */
class AuditTrailTest {

    private static MockHttpServletRequest req(String method, String path) {
        MockHttpServletRequest r = new MockHttpServletRequest(method, path);
        r.setRequestURI(path);
        return r;
    }

    @Test
    void changesAndDownloadsOfTheApiAreAuditedReadingIsNot() {
        assertThat(AuditTrail.audited(req("PUT", "/api/v1/config/values"))).isTrue();
        assertThat(AuditTrail.audited(req("POST", "/api/v1/admin/events/delete"))).isTrue();
        assertThat(AuditTrail.audited(req("DELETE", "/api/v1/config/instances/prod"))).isTrue();
        assertThat(AuditTrail.audited(req("GET", "/api/v1/admin/diagnostics/prod/logs/7/download"))).isTrue();
        assertThat(AuditTrail.audited(req("GET", "/api/v1/fleet"))).isFalse();
        assertThat(AuditTrail.audited(req("GET", "/index.html"))).isFalse();
        assertThat(AuditTrail.audited(req("POST", "/mcp"))).isFalse();
    }

    @Test
    void aLineSaysWhoWhatHowAndFromWhereNeverTheBody() {
        assertThat(AuditTrail.line("admin", "PUT", "/api/v1/config/values", 200, "10.0.0.4"))
                .isEqualTo("admin: PUT /api/v1/config/values done from 10.0.0.4");
        assertThat(AuditTrail.line("viewer", "DELETE", "/api/v1/config/instances/x", 403, null)).endsWith("refused (not allowed)");
        assertThat(AuditTrail.line("anonymous", "POST", "/api/v1/collect", 401, null)).contains("refused (not signed in)");
        assertThat(AuditTrail.line("admin", "POST", "/api/v1/config/instances", 400, null)).contains("failed (400)");
        assertThat(AuditTrail.user(null)).isEqualTo("anonymous");
        assertThat(AuditTrail.user(new AnonymousAuthenticationToken("k", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")))).isEqualTo("anonymous");
        assertThat(AuditTrail.user(UsernamePasswordAuthenticationToken.authenticated("jane", null, AuthorityUtils.createAuthorityList("ROLE_ADMIN")))).isEqualTo("jane");
    }
}
