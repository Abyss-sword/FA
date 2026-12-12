package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.repository.EntitlementRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 云备份统一授权入口：先要求 WORKSPACE OWNER（唯一工作区授权入口），再要求
 * {@code cloud_backup} 权益为 ACTIVE。路径中的 workspaceId 只是资源标识，绝不作为授权凭据。
 */
@Service
public class BackupAccessGuard {

    public static final String FEATURE = "cloud_backup";
    public static final String ENTITLEMENT_REQUIRED = "entitlement_required";

    private final WorkspaceService workspaceService;
    private final EntitlementRepository entitlements;
    private final AuditService auditService;

    public BackupAccessGuard(WorkspaceService workspaceService,
            EntitlementRepository entitlements, AuditService auditService) {
        this.workspaceService = workspaceService;
        this.entitlements = entitlements;
        this.auditService = auditService;
    }

    public Workspace requireOwner(Account account, UUID workspaceId) {
        Workspace workspace = workspaceService.requireOwner(account, workspaceId);
        String status = entitlements.findStatus(workspaceId, FEATURE);
        if (!"ACTIVE".equals(status)) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("reason", ENTITLEMENT_REQUIRED);
            detail.put("feature", FEATURE);
            auditService.recordDenied(account, "backup.access", "workspace",
                    workspaceId.toString(), workspaceId, detail);
            throw new ApiException(HttpStatus.FORBIDDEN, ENTITLEMENT_REQUIRED,
                    "Cloud backup is not enabled for this workspace");
        }
        return workspace;
    }
}