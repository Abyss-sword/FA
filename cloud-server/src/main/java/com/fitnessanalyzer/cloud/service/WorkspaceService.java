package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.repository.DeviceRepository;
import com.fitnessanalyzer.cloud.repository.DeviceSessionRepository;
import com.fitnessanalyzer.cloud.repository.EntitlementRepository;
import com.fitnessanalyzer.cloud.repository.MembershipRepository;
import com.fitnessanalyzer.cloud.repository.WorkspaceRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.WorkspaceDtos.RegisterWorkspaceRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Workspace binding and authorization.
 *
 * <p>Every workspace-scoped endpoint resolves the workspace, then requires an ACTIVE membership
 * for the JWT account. The path id is only a resource identifier; it never grants access and is
 * always combined with the identity from the token.</p>
 */
@Service
public class WorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceService.class);

    private final WorkspaceRepository workspaceRepository;
    private final MembershipRepository membershipRepository;
    private final DeviceRepository deviceRepository;
    private final DeviceSessionRepository deviceSessionRepository;
    private final EntitlementRepository entitlementRepository;
    private final AuditService auditService;
    private final BackupCleanupService backupCleanupService;
    private final TransactionTemplate transactionTemplate;

    public WorkspaceService(WorkspaceRepository workspaceRepository,
            MembershipRepository membershipRepository,
            DeviceRepository deviceRepository,
            DeviceSessionRepository deviceSessionRepository,
            EntitlementRepository entitlementRepository,
            AuditService auditService,
            BackupCleanupService backupCleanupService,
            PlatformTransactionManager transactionManager) {
        this.workspaceRepository = workspaceRepository;
        this.membershipRepository = membershipRepository;
        this.deviceRepository = deviceRepository;
        this.deviceSessionRepository = deviceSessionRepository;
        this.entitlementRepository = entitlementRepository;
        this.auditService = auditService;
        this.backupCleanupService = backupCleanupService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public List<Workspace> list(Account account) {
        return workspaceRepository.listForAccount(account.id());
    }

    /**
     * Idempotent registration keyed by the globally unique clientWorkspaceId. The first call
     * creates the workspace + OWNER membership + default entitlements; a repeat call by the same
     * owner returns the same workspace; another account gets 409.
     */
    public RegisterResult register(Account account, RegisterWorkspaceRequest request) {
        String clientWorkspaceId = validateClientWorkspaceId(request.clientWorkspaceId());
        String displayName = validateDisplayName(request.displayName());
        int schemaVersion = request.schemaVersion() == null ? 1 : request.schemaVersion();
        if (schemaVersion < 1 || schemaVersion > 10000) {
            throw ApiException.validation("schemaVersion must be between 1 and 10000");
        }

        try {
            RegisterResult result = transactionTemplate.execute(status ->
                    doRegister(account, clientWorkspaceId, displayName, schemaVersion));
            if (result == null) {
                throw new IllegalStateException("workspace registration returned no result");
            }
            return result;
        } catch (DuplicateKeyException race) {
            // Another request created the same clientWorkspaceId concurrently. Re-run in a fresh
            // transaction; this second pass sees the winning row and follows the existing path.
            log.info("concurrent workspace registration for clientWorkspaceId; retrying idempotently");
            return transactionTemplate.execute(status ->
                    doRegister(account, clientWorkspaceId, displayName, schemaVersion));
        }
    }

    private RegisterResult doRegister(Account account, String clientWorkspaceId, String displayName,
            int schemaVersion) {
        var existing = workspaceRepository.findByClientWorkspaceId(clientWorkspaceId);
        if (existing.isPresent()) {
            Workspace workspace = existing.get();
            if (!workspace.ownerAccountId().equals(account.id())) {
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("clientWorkspaceId", clientWorkspaceId);
                detail.put("reason", "owned_by_another_account");
                auditService.recordDenied(account, "workspace.register", "workspace",
                        clientWorkspaceId, null, detail);
                throw ApiException.conflict("workspace_conflict",
                        "clientWorkspaceId is already bound to another account");
            }
            if (!workspace.active()) {
                workspaceRepository.reactivate(workspace.id(), displayName, schemaVersion);
                membershipRepository.ensureOwner(workspace.id(), account.id());
                entitlementRepository.ensureDefaults(workspace.id());
                Workspace rebound = workspaceRepository.findById(workspace.id())
                        .orElseThrow(() -> ApiException.notFound("Workspace not found"));
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("clientWorkspaceId", clientWorkspaceId);
                detail.put("schemaVersion", schemaVersion);
                auditService.recordSuccess(account, "workspace.rebind", "workspace",
                        workspace.id().toString(), workspace.id(), detail);
                return new RegisterResult(withRole(rebound, "OWNER"), false);
            }
            membershipRepository.ensureOwner(workspace.id(), account.id());
            entitlementRepository.ensureDefaults(workspace.id());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("clientWorkspaceId", clientWorkspaceId);
            detail.put("idempotent", true);
            auditService.recordSuccess(account, "workspace.register", "workspace",
                    workspace.id().toString(), workspace.id(), detail);
            return new RegisterResult(withRole(workspace, "OWNER"), false);
        }

        UUID workspaceId = UUID.randomUUID();
        workspaceRepository.insert(workspaceId, clientWorkspaceId, account.id(), displayName, schemaVersion);
        membershipRepository.ensureOwner(workspaceId, account.id());
        entitlementRepository.ensureDefaults(workspaceId);
        Workspace created = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> ApiException.notFound("Workspace not found"));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("clientWorkspaceId", clientWorkspaceId);
        detail.put("schemaVersion", schemaVersion);
        detail.put("created", true);
        auditService.recordSuccess(account, "workspace.register", "workspace",
                workspaceId.toString(), workspaceId, detail);
        return new RegisterResult(withRole(created, "OWNER"), true);
    }

    public Workspace get(Account account, UUID workspaceId) {
        return requireMember(account, workspaceId);
    }

    /** Resolves an ACTIVE workspace and requires an ACTIVE membership for the caller. */
    public Workspace requireMember(Account account, UUID workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> ApiException.notFound("Workspace not found"));
        if (!workspace.active()) {
            throw ApiException.notFound("Workspace not found");
        }
        String role = membershipRepository.findActiveRole(workspaceId, account.id()).orElse(null);
        if (role == null) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("reason", "not_a_member");
            auditService.recordDenied(account, "workspace.access", "workspace",
                    workspaceId.toString(), workspaceId, detail);
            throw ApiException.forbidden("You do not have access to this workspace");
        }
        return withRole(workspace, role);
    }

    public Workspace requireOwner(Account account, UUID workspaceId) {
        Workspace workspace = requireMember(account, workspaceId);
        if (!"OWNER".equals(workspace.role())) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("reason", "owner_required");
            auditService.recordDenied(account, "workspace.owner_action", "workspace",
                    workspaceId.toString(), workspaceId, detail);
            throw ApiException.forbidden("Only the workspace owner may perform this operation");
        }
        return workspace;
    }

    /**
     * Owner unbinds the cloud workspace: the row is soft-deleted, membership/device access is
     * revoked and local data is untouched. Re-registering by the same owner reactivates it.
     */
    @Transactional
    public void unbind(Account account, UUID workspaceId) {
        Workspace workspace = requireOwner(account, workspaceId);
        workspaceRepository.unbind(workspaceId);
        membershipRepository.revokeAllForWorkspace(workspaceId);
        deviceRepository.revokeAllForWorkspace(workspaceId);
        // The IdP account session stays valid for account-level APIs; every workspace
        // session is revoked so no device can keep using this binding.
        deviceSessionRepository.revokeAllForWorkspace(workspaceId, "WORKSPACE_UNBOUND");
        // 3.5-A：入队该工作区全部非 DELETED 备份的异步删除任务，并撤销恢复密钥信封。
        // 只写数据库，不阻塞解绑主流程；实际对象删除由定时清理任务带重试执行。
        backupCleanupService.enqueueForWorkspace(workspaceId, "WORKSPACE_DELETE");
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("clientWorkspaceId", workspace.clientWorkspaceId());
        detail.put("scope", "cloud-binding-only");
        auditService.recordSuccess(account, "workspace.unbind", "workspace",
                workspaceId.toString(), workspaceId, detail);
    }

    private static Workspace withRole(Workspace workspace, String role) {
        return new Workspace(workspace.id(), workspace.clientWorkspaceId(),
                workspace.ownerAccountId(), workspace.displayName(), workspace.schemaVersion(),
                workspace.state(), role, workspace.createdAt(), workspace.updatedAt(),
                workspace.deletedAt());
    }

    private static String validateClientWorkspaceId(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (!trimmed.matches("^[A-Za-z0-9][A-Za-z0-9._:-]{2,199}$")) {
            throw ApiException.validation(
                    "clientWorkspaceId must start with a letter or digit and contain 3-200 safe characters");
        }
        return trimmed;
    }

    private static String validateDisplayName(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 200) {
            throw ApiException.validation("displayName must be 1-200 characters");
        }
        return trimmed;
    }
}