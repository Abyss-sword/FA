package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Entitlement;
import com.fitnessanalyzer.cloud.repository.EntitlementRepository;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Workspace-scoped entitlement query. Cloud features default to NOT_CONNECTED. */
@Service
public class EntitlementService {

    private final EntitlementRepository repository;
    private final WorkspaceService workspaceService;

    public EntitlementService(EntitlementRepository repository, WorkspaceService workspaceService) {
        this.repository = repository;
        this.workspaceService = workspaceService;
    }

    public List<Entitlement> list(Account account, UUID workspaceId) {
        workspaceService.requireMember(account, workspaceId);
        return repository.listByWorkspace(workspaceId);
    }
}
