package com.fitnessanalyzer.cloud.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.repository.AuditRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Proves audit detail sanitization: sensitive keys redacted, unknown keys dropped, values bounded. */
class AuditServiceSanitizationTest {

    private static final Account ACTOR = new Account(
            UUID.fromString("11111111-1111-1111-1111-111111111111"),
            "a@example.test", "A", "ACTIVE", null, null,
            Instant.parse("2026-12-05T07:00:00Z"), Instant.parse("2026-12-05T07:00:00Z"));

    @Test
    void sensitiveKeysAreRedactedAndUnknownKeysDropped() throws Exception {
        AuditRepository repository = mock(AuditRepository.class);
        AuditService service = new AuditService(repository, new ObjectMapper());

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("clientWorkspaceId", "ws-test");
        detail.put("password", "SuperSecret!");
        detail.put("access_token", "eyJhbGciOi...");
        detail.put("email", "a@example.test");
        detail.put("subject", "subject-a");
        detail.put("bad key!", "must be dropped");
        detail.put("note", "x".repeat(500));

        service.recordSuccess(ACTOR, "workspace.register", "workspace",
                "ws-test", null, detail);

        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(repository).insert(any(UUID.class), any(UUID.class), any(), any(), any(),
                any(), any(), any(), jsonCaptor.capture());
        String json = jsonCaptor.getValue();

        assertThat(json).doesNotContain("SuperSecret!").doesNotContain("eyJhbGciOi")
                .doesNotContain("a@example.test").doesNotContain("subject-a");
        assertThat(json).doesNotContain("bad key!");
        JsonNode parsed = new ObjectMapper().readTree(json);
        assertThat(parsed.get("password").asText()).isEqualTo("[REDACTED]");
        assertThat(parsed.get("access_token").asText()).isEqualTo("[REDACTED]");
        assertThat(parsed.get("email").asText()).isEqualTo("[REDACTED]");
        assertThat(parsed.get("clientWorkspaceId").asText()).isEqualTo("ws-test");
        assertThat(parsed.get("note").asText()).hasSize(160);
    }
}
