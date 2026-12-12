package com.fitnessanalyzer.cloud.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fitnessanalyzer.cloud.config.DeviceSessionProperties;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Device;
import com.fitnessanalyzer.cloud.domain.DeviceSession;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.repository.DeviceRepository;
import com.fitnessanalyzer.cloud.repository.DeviceSessionRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.DeviceDtos.RegisterDeviceRequest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Device registration idempotency and revocation failure semantics (mocked repositories). */
class DeviceServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-05T07:00:00Z");
    private static final UUID ACCOUNT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID WORKSPACE_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID OTHER_WORKSPACE_ID =
            UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID DEVICE_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final UUID SESSION_ID = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final String DEVICE_KEY = "6f1f7c2a-0f5c-4d8d-9c31-2c3e1a4b5d6e";
    private static final Account ACCOUNT = new Account(ACCOUNT_ID, "a@example.test", "A",
            "ACTIVE", null, null, NOW, NOW);
    private static final Workspace WORKSPACE = new Workspace(WORKSPACE_ID, "ws-test", ACCOUNT_ID,
            "Test", 1, "ACTIVE", "OWNER", NOW, NOW, null);
    private static final Device ACTIVE_DEVICE = new Device(DEVICE_ID, WORKSPACE_ID, ACCOUNT_ID,
            DEVICE_KEY, "PC", "WINDOWS", "ACTIVE", NOW, null);
    private static final Device REVOKED_DEVICE = new Device(DEVICE_ID, WORKSPACE_ID, ACCOUNT_ID,
            DEVICE_KEY, "PC", "WINDOWS", "REVOKED", NOW, NOW);
    private static final DeviceSession[] SESSIONS = {
            new DeviceSession(SESSION_ID, DEVICE_ID, ACCOUNT_ID, WORKSPACE_ID, "https://issuer.test", "sid-1", "sub-a",
                    "ACTIVE", NOW, NOW, NOW.plusSeconds(3600), null, null),
            new DeviceSession(UUID.randomUUID(), DEVICE_ID, ACCOUNT_ID, WORKSPACE_ID, "https://issuer.test", "sid-2",
                    "sub-a", "ACTIVE", NOW, NOW, NOW.plusSeconds(3600), null, null)
    };
    private static final IdpSession IDP = new IdpSession("https://issuer.test", "sid-1", "sub-a",
            NOW.plusSeconds(300));

    private DeviceRepository repository;
    private DeviceSessionRepository sessions;
    private WorkspaceService workspaceService;
    private AuditService auditService;
    private KeycloakAdminClient keycloakAdmin;
    private DeviceService service;

    @BeforeEach
    void setUp() {
        repository = mock(DeviceRepository.class);
        sessions = mock(DeviceSessionRepository.class);
        workspaceService = mock(WorkspaceService.class);
        auditService = mock(AuditService.class);
        keycloakAdmin = mock(KeycloakAdminClient.class);
        DeviceSessionProperties properties = new DeviceSessionProperties();
        properties.setTtlSeconds(3600);
        service = new DeviceService(repository, sessions, workspaceService, auditService,
                keycloakAdmin, properties, mock(com.fitnessanalyzer.cloud.repository.IdpSessionGuardRepository.class),
                mock(DeviceRevocationService.class));
        when(workspaceService.requireMember(ACCOUNT, WORKSPACE_ID)).thenReturn(WORKSPACE);
    }

    @Test
    void registrationCreatesDeviceAndSession() {
        when(repository.insertIfAbsent(any(), eq(WORKSPACE_ID), eq(ACCOUNT_ID), eq(DEVICE_KEY),
                eq("PC"), eq("WINDOWS"))).thenReturn(1);
        when(repository.findByAccountAndDeviceKey(ACCOUNT_ID, WORKSPACE_ID, DEVICE_KEY))
                .thenReturn(Optional.of(ACTIVE_DEVICE));
        when(sessions.insertIfAbsent(any(), eq(DEVICE_ID), eq(ACCOUNT_ID), eq(WORKSPACE_ID),
                eq("sid-1"), eq("sub-a"), eq("https://issuer.test"), any())).thenReturn(1);
        when(sessions.findByDeviceAndSid(DEVICE_ID, "sid-1"))
                .thenReturn(Optional.of(SESSIONS[0]));

        DeviceService.Registration result = service.register(ACCOUNT, WORKSPACE_ID,
                new RegisterDeviceRequest(DEVICE_KEY, "PC", "WINDOWS"), IDP);

        assertThat(result.created()).isTrue();
        assertThat(result.deviceCreated()).isTrue();
        assertThat(result.sessionCreated()).isTrue();
        assertThat(result.device().id()).isEqualTo(DEVICE_ID);
        verify(auditService).recordSuccess(eq(ACCOUNT), eq("device.register"), eq("device"),
                eq(DEVICE_ID.toString()), eq(WORKSPACE_ID), any());
    }

    @Test
    void repeatedRegistrationOfSameLoginIsIdempotent() {
        when(repository.insertIfAbsent(any(), any(), any(), anyString(), anyString(), anyString()))
                .thenReturn(0);
        when(repository.findByAccountAndDeviceKey(ACCOUNT_ID, WORKSPACE_ID, DEVICE_KEY))
                .thenReturn(Optional.of(ACTIVE_DEVICE));
        when(sessions.insertIfAbsent(any(), any(), any(), any(), anyString(), anyString(), anyString(), any()))
                .thenReturn(0);
        when(sessions.findByDeviceAndSid(DEVICE_ID, "sid-1"))
                .thenReturn(Optional.of(SESSIONS[0]));

        DeviceService.Registration result = service.register(ACCOUNT, WORKSPACE_ID,
                new RegisterDeviceRequest(DEVICE_KEY, "PC", "WINDOWS"), IDP);

        assertThat(result.created()).isFalse();
        assertThat(result.session().id()).isEqualTo(SESSION_ID);
        verify(sessions).touch(eq(SESSION_ID), any());
        verify(repository, never()).updateMetadata(any(), anyString(), anyString());
    }

    @Test
    void newLoginOnSameDeviceAddsSession() {
        when(repository.insertIfAbsent(any(), any(), any(), anyString(), anyString(), anyString()))
                .thenReturn(0);
        when(repository.findByAccountAndDeviceKey(ACCOUNT_ID, WORKSPACE_ID, DEVICE_KEY))
                .thenReturn(Optional.of(ACTIVE_DEVICE));
        when(sessions.insertIfAbsent(any(), eq(DEVICE_ID), eq(ACCOUNT_ID), eq(WORKSPACE_ID),
                eq("sid-2"), eq("sub-a"), eq("https://issuer.test"), any())).thenReturn(1);
        when(sessions.findByDeviceAndSid(DEVICE_ID, "sid-2"))
                .thenReturn(Optional.of(SESSIONS[1]));

        DeviceService.Registration result = service.register(ACCOUNT, WORKSPACE_ID,
                new RegisterDeviceRequest(DEVICE_KEY, "PC", "WINDOWS"),
                new IdpSession("https://issuer.test", "sid-2", "sub-a", NOW.plusSeconds(300)));

        assertThat(result.created()).isTrue();
        assertThat(result.deviceCreated()).isFalse();
        assertThat(result.device().id()).isEqualTo(DEVICE_ID);
    }

    @Test
    void deviceKeyInAnotherWorkspaceConflicts() {
        when(repository.insertIfAbsent(any(), any(), any(), anyString(), anyString(), anyString()))
                .thenReturn(0);
        Device otherWorkspace = new Device(DEVICE_ID, OTHER_WORKSPACE_ID, ACCOUNT_ID, DEVICE_KEY,
                "PC", "WINDOWS", "ACTIVE", NOW, null);
        when(repository.findByAccountAndDeviceKey(ACCOUNT_ID, WORKSPACE_ID, DEVICE_KEY))
                .thenReturn(Optional.of(otherWorkspace));

        assertThatThrownBy(() -> service.register(ACCOUNT, WORKSPACE_ID,
                new RegisterDeviceRequest(DEVICE_KEY, "PC", "WINDOWS"), IDP))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.code()).isEqualTo("device_in_other_workspace");
                });
        verify(repository, never()).reactivate(any(), any(), anyString(), anyString());
    }

    @Test
    void replayOfRevokedLoginIsRejected() {
        when(repository.insertIfAbsent(any(), any(), any(), anyString(), anyString(), anyString()))
                .thenReturn(0);
        when(repository.findByAccountAndDeviceKey(ACCOUNT_ID, WORKSPACE_ID, DEVICE_KEY))
                .thenReturn(Optional.of(REVOKED_DEVICE));
        DeviceSession revokedSession = new DeviceSession(SESSION_ID, DEVICE_ID, ACCOUNT_ID,
                WORKSPACE_ID, "https://issuer.test", "sid-1", "sub-a", "REVOKED", NOW, NOW, NOW.plusSeconds(60),
                NOW, "DEVICE_REVOKED");
        when(sessions.findByDeviceAndSid(DEVICE_ID, "sid-1"))
                .thenReturn(Optional.of(revokedSession));

        assertThatThrownBy(() -> service.register(ACCOUNT, WORKSPACE_ID,
                new RegisterDeviceRequest(DEVICE_KEY, "PC", "WINDOWS"), IDP))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.code()).isEqualTo("device_revoked");
                });
        verify(repository, never()).reactivate(any(), any(), anyString(), anyString());
        verify(sessions, never()).insertIfAbsent(any(), any(), any(), any(), anyString(),
                anyString(), anyString(), any());
    }

    @Test
    void freshLoginReactivatesRevokedDevice() {
        when(repository.insertIfAbsent(any(), any(), any(), anyString(), anyString(), anyString()))
                .thenReturn(0);
        when(repository.findByAccountAndDeviceKey(ACCOUNT_ID, WORKSPACE_ID, DEVICE_KEY))
                .thenReturn(Optional.of(REVOKED_DEVICE));
        when(sessions.findByDeviceAndSid(DEVICE_ID, "sid-new"))
                .thenReturn(Optional.empty(), Optional.of(SESSIONS[0]));
        when(repository.reactivate(DEVICE_ID, WORKSPACE_ID, "PC", "WINDOWS")).thenReturn(1);
        when(repository.findByIdAndWorkspace(DEVICE_ID, WORKSPACE_ID))
                .thenReturn(Optional.of(ACTIVE_DEVICE));
        when(sessions.insertIfAbsent(any(), eq(DEVICE_ID), eq(ACCOUNT_ID), eq(WORKSPACE_ID),
                eq("sid-new"), eq("sub-a"), eq("https://issuer.test"), any())).thenReturn(1);

        DeviceService.Registration result = service.register(ACCOUNT, WORKSPACE_ID,
                new RegisterDeviceRequest(DEVICE_KEY, "PC", "WINDOWS"),
                new IdpSession("https://issuer.test", "sid-new", "sub-a", NOW.plusSeconds(300)));

        assertThat(result.deviceReactivated()).isTrue();
        assertThat(result.created()).isTrue();
        verify(repository).reactivate(DEVICE_ID, WORKSPACE_ID, "PC", "WINDOWS");
    }

    @Test
    void invalidDeviceKeyIsRejectedBeforeWrites() {
        assertThatThrownBy(() -> service.register(ACCOUNT, WORKSPACE_ID,
                new RegisterDeviceRequest("not-a-uuid", "PC", "WINDOWS"), IDP))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));
        verify(repository, never()).insertIfAbsent(any(), any(), any(), anyString(), anyString(),
                anyString());
    }

}
