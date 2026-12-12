package com.fitnessanalyzer.cloud.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fitnessanalyzer.cloud.config.DeviceSessionProperties;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.DeviceSession;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.repository.DeviceSessionRepository;
import com.fitnessanalyzer.cloud.repository.WorkspaceRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** X-Device-Key guard: active session required, inactive workspace keeps the 404 path. */
class DeviceSessionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-05T07:00:00Z");
    private static final UUID ACCOUNT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID WORKSPACE_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID DEVICE_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final Account ACCOUNT = new Account(ACCOUNT_ID, null, "A", "ACTIVE",
            null, null, NOW, NOW);
    private static final Workspace ACTIVE_WORKSPACE = new Workspace(WORKSPACE_ID, "ws", ACCOUNT_ID,
            "WS", 1, "ACTIVE", "OWNER", NOW, NOW, null);
    private static final Workspace UNBOUND_WORKSPACE = new Workspace(WORKSPACE_ID, "ws", ACCOUNT_ID,
            "WS", 1, "UNBOUND", "OWNER", NOW, NOW, NOW);
    private static final DeviceSession SESSION = new DeviceSession(UUID.randomUUID(), DEVICE_ID,
            ACCOUNT_ID, WORKSPACE_ID, "https://issuer.test", "sid-1", "sub-a", "ACTIVE", NOW, NOW,
            NOW.plusSeconds(3600), null, null);

    private DeviceSessionRepository sessions;
    private WorkspaceRepository workspaces;
    private AuditService auditService;
    private DeviceSessionService service;

    @BeforeEach
    void setUp() {
        sessions = mock(DeviceSessionRepository.class);
        workspaces = mock(WorkspaceRepository.class);
        auditService = mock(AuditService.class);
        DeviceSessionProperties properties = new DeviceSessionProperties();
        properties.setTtlSeconds(3600);
        service = new DeviceSessionService(sessions, workspaces, auditService, properties);
    }

    @Test
    void activeSessionIsAcceptedAndSlidesExpiry() {
        when(sessions.findActiveByIdentity(ACCOUNT_ID, WORKSPACE_ID, "dev-key", "https://issuer.test", "sub-a", "sid-1"))
                .thenReturn(Optional.of(SESSION));

        DeviceSession resolved = service.enforce(ACCOUNT, WORKSPACE_ID, "dev-key", new IdpSession("https://issuer.test", "sid-1", "sub-a", Instant.now().plusSeconds(300)));

        assertThat(resolved.id()).isEqualTo(SESSION.id());
        verify(sessions).touch(eq(SESSION.id()), any());
    }

    @Test
    void missingHeaderIs403DeviceNotActive() {
        assertThatThrownBy(() -> service.enforce(ACCOUNT, WORKSPACE_ID, null, new IdpSession("https://issuer.test", "sid-1", "sub-a", Instant.now().plusSeconds(300))))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(403);
                    assertThat(ex.code()).isEqualTo("device_not_active");
                });
        verify(sessions, never()).findActiveByIdentity(any(), any(), any(), any(), any(), any());
        verify(auditService).recordDenied(eq(ACCOUNT), eq("device.session.check"),
                eq("workspace"), eq(WORKSPACE_ID.toString()), eq(WORKSPACE_ID), any());
    }

    @Test
    void blankHeaderIs403DeviceNotActive() {
        assertThatThrownBy(() -> service.enforce(ACCOUNT, WORKSPACE_ID, "  ", new IdpSession("https://issuer.test", "sid-1", "sub-a", Instant.now().plusSeconds(300))))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("device_not_active"));
    }

    @Test
    void activeWorkspaceWithoutSessionIs403() {
        when(sessions.findActiveByIdentity(ACCOUNT_ID, WORKSPACE_ID, "dev-key", "https://issuer.test", "sub-a", "sid-1"))
                .thenReturn(Optional.empty());
        when(workspaces.findById(WORKSPACE_ID)).thenReturn(Optional.of(ACTIVE_WORKSPACE));

        assertThatThrownBy(() -> service.enforce(ACCOUNT, WORKSPACE_ID, "dev-key", new IdpSession("https://issuer.test", "sid-1", "sub-a", Instant.now().plusSeconds(300))))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(403);
                    assertThat(ex.code()).isEqualTo("device_not_active");
                });
    }

    @Test
    void unboundWorkspaceSkipsDeviceCheckSoServiceCanReturn404() {
        when(sessions.findActiveByIdentity(ACCOUNT_ID, WORKSPACE_ID, "dev-key", "https://issuer.test", "sub-a", "sid-1"))
                .thenReturn(Optional.empty());
        when(workspaces.findById(WORKSPACE_ID)).thenReturn(Optional.of(UNBOUND_WORKSPACE));

        assertThat(service.enforce(ACCOUNT, WORKSPACE_ID, "dev-key", new IdpSession("https://issuer.test", "sid-1", "sub-a", Instant.now().plusSeconds(300)))).isNull();
        verify(auditService, never()).recordDenied(any(), any(), any(), any(), any(), any());
    }

    @Test
    void missingWorkspaceSkipsDeviceCheck() {
        when(sessions.findActiveByIdentity(ACCOUNT_ID, WORKSPACE_ID, "dev-key", "https://issuer.test", "sub-a", "sid-1"))
                .thenReturn(Optional.empty());
        when(workspaces.findById(WORKSPACE_ID)).thenReturn(Optional.empty());

        assertThat(service.enforce(ACCOUNT, WORKSPACE_ID, "dev-key", new IdpSession("https://issuer.test", "sid-1", "sub-a", Instant.now().plusSeconds(300)))).isNull();
    }

    @Test
    void expiredSessionIsNotActive() {
        when(sessions.findActiveByIdentity(ACCOUNT_ID, WORKSPACE_ID, "dev-key", "https://issuer.test", "sub-a", "sid-1"))
                .thenReturn(Optional.empty());
        when(workspaces.findById(WORKSPACE_ID)).thenReturn(Optional.of(ACTIVE_WORKSPACE));

        assertThatThrownBy(() -> service.enforce(ACCOUNT, WORKSPACE_ID, "dev-key", new IdpSession("https://issuer.test", "sid-1", "sub-a", Instant.now().plusSeconds(300))))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.code()).isEqualTo("device_not_active");
                });
    }
}
