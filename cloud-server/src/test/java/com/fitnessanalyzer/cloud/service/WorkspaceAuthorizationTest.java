package com.fitnessanalyzer.cloud.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.repository.DeviceRepository;
import com.fitnessanalyzer.cloud.repository.DeviceSessionRepository;
import com.fitnessanalyzer.cloud.repository.EntitlementRepository;
import com.fitnessanalyzer.cloud.repository.MembershipRepository;
import com.fitnessanalyzer.cloud.repository.WorkspaceRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.WorkspaceDtos.RegisterWorkspaceRequest;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unit tests for the workspace authorization decision and registration/idempotency rules, using
 * mocked repositories (no database). Covers 404/403/409 and owner-only decisions plus audit calls.
 */
class WorkspaceAuthorizationTest {

    private static final Instant NOW = Instant.parse("2026-12-05T07:00:00Z");
    private static final UUID ACCOUNT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID OTHER_ACCOUNT_ID = UUID.fromString("99999999-9999-9999-9999-999999999999");
    private static final UUID WORKSPACE_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final Account ACCOUNT = new Account(ACCOUNT_ID, "a@example.test", "A", "ACTIVE",
            null, null, NOW, NOW);

    private WorkspaceRepository workspaceRepository;
    private MembershipRepository membershipRepository;
    private DeviceRepository deviceRepository;
    private DeviceSessionRepository deviceSessionRepository;
    private EntitlementRepository entitlementRepository;
    private AuditService auditService;
    private BackupCleanupService backupCleanupService;
    private WorkspaceService service;

    @BeforeEach
    void setUp() {
        workspaceRepository = mock(WorkspaceRepository.class);
        membershipRepository = mock(MembershipRepository.class);
        deviceRepository = mock(DeviceRepository.class);
        deviceSessionRepository = mock(DeviceSessionRepository.class);
        entitlementRepository = mock(EntitlementRepository.class);
        auditService = mock(AuditService.class);
        backupCleanupService = mock(BackupCleanupService.class);
        service = new WorkspaceService(workspaceRepository, membershipRepository, deviceRepository,
                deviceSessionRepository, entitlementRepository, auditService,
                backupCleanupService, new NoOpTransactionManager());
    }

    @Test
    void missingWorkspaceIs404() {
        when(workspaceRepository.findById(WORKSPACE_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.requireMember(ACCOUNT, WORKSPACE_ID))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(404);
                    assertThat(ex.code()).isEqualTo("not_found");
                });
    }

    @Test
    void unboundWorkspaceIs404EvenForFormerOwner() {
        when(workspaceRepository.findById(WORKSPACE_ID))
                .thenReturn(Optional.of(workspace("UNBOUND", ACCOUNT_ID, NOW)));
        assertThatThrownBy(() -> service.requireMember(ACCOUNT, WORKSPACE_ID))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.status().value()).isEqualTo(404));
        verify(auditService, never()).recordDenied(any(), any(), any(), any(), any(), any());
    }

    @Test
    void nonMemberIsForbiddenAndAudited() {
        when(workspaceRepository.findById(WORKSPACE_ID))
                .thenReturn(Optional.of(workspace("ACTIVE", ACCOUNT_ID, null)));
        when(membershipRepository.findActiveRole(WORKSPACE_ID, ACCOUNT_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.requireMember(ACCOUNT, WORKSPACE_ID))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(403);
                    assertThat(ex.code()).isEqualTo("forbidden");
                });
        verify(auditService).recordDenied(eq(ACCOUNT), eq("workspace.access"), eq("workspace"),
                eq(WORKSPACE_ID.toString()), eq(WORKSPACE_ID), any());
    }

    @Test
    void memberCanAccessButCannotActAsOwner() {
        when(workspaceRepository.findById(WORKSPACE_ID))
                .thenReturn(Optional.of(workspace("ACTIVE", ACCOUNT_ID, null)));
        when(membershipRepository.findActiveRole(WORKSPACE_ID, ACCOUNT_ID)).thenReturn(Optional.of("MEMBER"));

        Workspace workspace = service.requireMember(ACCOUNT, WORKSPACE_ID);
        assertThat(workspace.role()).isEqualTo("MEMBER");

        assertThatThrownBy(() -> service.requireOwner(ACCOUNT, WORKSPACE_ID))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.status().value()).isEqualTo(403));
        verify(auditService).recordDenied(eq(ACCOUNT), eq("workspace.owner_action"), eq("workspace"),
                eq(WORKSPACE_ID.toString()), eq(WORKSPACE_ID), any());
    }

    @Test
    void ownerCanAccessAndUnbindRevokesAccess() {
        when(workspaceRepository.findById(WORKSPACE_ID))
                .thenReturn(Optional.of(workspace("ACTIVE", ACCOUNT_ID, null)));
        when(membershipRepository.findActiveRole(WORKSPACE_ID, ACCOUNT_ID)).thenReturn(Optional.of("OWNER"));

        Workspace workspace = service.requireOwner(ACCOUNT, WORKSPACE_ID);
        assertThat(workspace.role()).isEqualTo("OWNER");

        service.unbind(ACCOUNT, WORKSPACE_ID);
        verify(workspaceRepository).unbind(WORKSPACE_ID);
        verify(membershipRepository).revokeAllForWorkspace(WORKSPACE_ID);
        verify(deviceRepository).revokeAllForWorkspace(WORKSPACE_ID);
        verify(deviceSessionRepository).revokeAllForWorkspace(WORKSPACE_ID, "WORKSPACE_UNBOUND");
        verify(backupCleanupService).enqueueForWorkspace(WORKSPACE_ID, "WORKSPACE_DELETE");
        verify(auditService).recordSuccess(eq(ACCOUNT), eq("workspace.unbind"), eq("workspace"),
                eq(WORKSPACE_ID.toString()), eq(WORKSPACE_ID), any());
    }

    @Test
    void registeringAnotherAccountsClientWorkspaceIdIs409AndAudited() {
        when(workspaceRepository.findByClientWorkspaceId("ws-taken"))
                .thenReturn(Optional.of(workspace("ACTIVE", OTHER_ACCOUNT_ID, null)));

        assertThatThrownBy(() -> service.register(ACCOUNT, new RegisterWorkspaceRequest(
                "ws-taken", "Taken", 1)))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.code()).isEqualTo("workspace_conflict");
                });
        verify(auditService).recordDenied(eq(ACCOUNT), eq("workspace.register"), eq("workspace"),
                eq("ws-taken"), isNull(), any());
        verify(workspaceRepository, never()).insert(any(), any(), any(), any(), anyInt());
    }

    @Test
    void repeatRegistrationByOwnerIsIdempotent() {
        Workspace existing = workspace("ACTIVE", ACCOUNT_ID, null);
        when(workspaceRepository.findByClientWorkspaceId("ws-mine")).thenReturn(Optional.of(existing));

        RegisterResult result = service.register(ACCOUNT,
                new RegisterWorkspaceRequest("ws-mine", "Mine", 1));

        assertThat(result.created()).isFalse();
        assertThat(result.workspace().id()).isEqualTo(WORKSPACE_ID);
        assertThat(result.workspace().role()).isEqualTo("OWNER");
        verify(workspaceRepository, never()).insert(any(), any(), any(), any(), anyInt());
        verify(membershipRepository).ensureOwner(WORKSPACE_ID, ACCOUNT_ID);
        verify(entitlementRepository).ensureDefaults(WORKSPACE_ID);
    }

    @Test
    void registrationCreatesWorkspaceOwnerMembershipAndDefaults() {
        when(workspaceRepository.findByClientWorkspaceId("ws-new")).thenReturn(Optional.empty());
        when(workspaceRepository.findById(any(UUID.class)))
                .thenReturn(Optional.of(workspace("ACTIVE", ACCOUNT_ID, null)));

        RegisterResult result = service.register(ACCOUNT,
                new RegisterWorkspaceRequest("ws-new", "New", 1));

        assertThat(result.created()).isTrue();
        assertThat(result.workspace().role()).isEqualTo("OWNER");
        verify(workspaceRepository).insert(any(UUID.class), eq("ws-new"), eq(ACCOUNT_ID),
                eq("New"), eq(1));
        verify(membershipRepository).ensureOwner(any(UUID.class), eq(ACCOUNT_ID));
        verify(entitlementRepository).ensureDefaults(any(UUID.class));
    }

    @Test
    void reRegisteringAnUnboundWorkspaceRebindsSameId() {
        Workspace unbound = workspace("UNBOUND", ACCOUNT_ID, NOW);
        when(workspaceRepository.findByClientWorkspaceId("ws-rebind")).thenReturn(Optional.of(unbound));
        when(workspaceRepository.findById(WORKSPACE_ID))
                .thenReturn(Optional.of(workspace("ACTIVE", ACCOUNT_ID, null)));

        RegisterResult result = service.register(ACCOUNT,
                new RegisterWorkspaceRequest("ws-rebind", "Rebind", 2));

        assertThat(result.created()).isFalse();
        assertThat(result.workspace().id()).isEqualTo(WORKSPACE_ID);
        assertThat(result.workspace().state()).isEqualTo("ACTIVE");
        verify(workspaceRepository).reactivate(WORKSPACE_ID, "Rebind", 2);
        verify(membershipRepository).ensureOwner(WORKSPACE_ID, ACCOUNT_ID);
        verify(entitlementRepository).ensureDefaults(WORKSPACE_ID);
    }

    @Test
    void invalidClientWorkspaceIdIsRejectedBeforeAnyDatabaseWork() {
        assertThatThrownBy(() -> service.register(ACCOUNT,
                new RegisterWorkspaceRequest(" ", "x", 1)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));
        verify(workspaceRepository, never()).findByClientWorkspaceId(any());
    }

    private static Workspace workspace(String state, UUID owner, Instant deletedAt) {
        return new Workspace(WORKSPACE_ID, "ws-test", owner, "Test WS", 1, state, null,
                NOW, NOW, deletedAt);
    }

    /** Minimal transaction manager so the service's TransactionTemplate works in a unit test. */
    private static final class NoOpTransactionManager implements PlatformTransactionManager {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
        }

        @Override
        public void rollback(TransactionStatus status) {
        }
    }
}