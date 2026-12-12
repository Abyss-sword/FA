package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.backup.BackupProperties;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.BackupQuota;
import com.fitnessanalyzer.cloud.domain.BackupRetentionPolicy;
import com.fitnessanalyzer.cloud.repository.BackupManifestRepository;
import com.fitnessanalyzer.cloud.repository.BackupPolicyRepository;
import com.fitnessanalyzer.cloud.repository.BackupQuotaRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.PolicyResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.QuotaResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.UpdatePolicyRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 备份配额与保留策略。默认行在首次访问时创建，查询本身幂等。 */
@Service
public class BackupSettingsService {

    private final BackupAccessGuard accessGuard;
    private final BackupQuotaRepository quotas;
    private final BackupPolicyRepository policies;
    private final BackupManifestRepository manifests;
    private final AuditService auditService;
    private final BackupProperties properties;

    public BackupSettingsService(BackupAccessGuard accessGuard, BackupQuotaRepository quotas,
            BackupPolicyRepository policies, BackupManifestRepository manifests,
            AuditService auditService, BackupProperties properties) {
        this.accessGuard = accessGuard;
        this.quotas = quotas;
        this.policies = policies;
        this.manifests = manifests;
        this.auditService = auditService;
        this.properties = properties;
    }

    public QuotaResponse quota(Account account, UUID workspaceId) {
        accessGuard.requireOwner(account, workspaceId);
        ensureDefaults(workspaceId);
        BackupQuota quota = quotas.find(workspaceId).orElse(defaultQuota(workspaceId));
        BackupRetentionPolicy policy = policies.find(workspaceId)
                .orElse(defaultPolicy(workspaceId));
        long backupCount = manifests.countCommitted(workspaceId);
        long remaining = Math.max(0L, quota.quotaBytes() - quota.usedBytes());
        return new QuotaResponse(quota.usedBytes(), quota.quotaBytes(), remaining, backupCount,
                policy.maxVersions(), policy.maxBytes(), policy.keepDays());
    }

    public PolicyResponse policy(Account account, UUID workspaceId) {
        accessGuard.requireOwner(account, workspaceId);
        ensureDefaults(workspaceId);
        BackupRetentionPolicy policy = policies.find(workspaceId)
                .orElse(defaultPolicy(workspaceId));
        return new PolicyResponse(policy.maxVersions(), policy.maxBytes(), policy.keepDays());
    }

    @Transactional
    public PolicyResponse updatePolicy(Account account, UUID workspaceId,
            UpdatePolicyRequest request) {
        accessGuard.requireOwner(account, workspaceId);
        if (request == null || request.maxVersions() == null || request.keepDays() == null
                || request.maxBytes() == null) {
            throw ApiException.validation("maxVersions, keepDays and maxBytes are required");
        }
        if (request.maxVersions() < 1 || request.maxVersions() > 200) {
            throw ApiException.validation("maxVersions must be between 1 and 200");
        }
        if (request.keepDays() < 1 || request.keepDays() > 3650) {
            throw ApiException.validation("keepDays must be between 1 and 3650");
        }
        if (request.maxBytes() <= 0 || request.maxBytes() > BackupProperties.MAX_POLICY_BYTES) {
            throw ApiException.validation("maxBytes must be positive and at most 100 GiB");
        }
        ensureDefaults(workspaceId);
        policies.update(workspaceId, request.maxVersions(), request.maxBytes(), request.keepDays());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("maxVersions", request.maxVersions());
        detail.put("maxBytes", request.maxBytes());
        detail.put("keepDays", request.keepDays());
        auditService.recordSuccess(account, "backup.policy.update", "workspace",
                workspaceId.toString(), workspaceId, detail);
        return new PolicyResponse(request.maxVersions(), request.maxBytes(), request.keepDays());
    }

    private void ensureDefaults(UUID workspaceId) {
        quotas.ensure(workspaceId, properties.getDefaultQuotaBytes());
        policies.ensure(workspaceId);
    }

    private BackupQuota defaultQuota(UUID workspaceId) {
        return new BackupQuota(workspaceId, 0, properties.getDefaultQuotaBytes(), 1, Instant.now());
    }

    private static BackupRetentionPolicy defaultPolicy(UUID workspaceId) {
        return new BackupRetentionPolicy(workspaceId, 10, 1_073_741_824L, 90, Instant.now());
    }
}
