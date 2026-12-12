package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.RegisterResult;
import com.fitnessanalyzer.cloud.service.WorkspaceService;
import com.fitnessanalyzer.cloud.web.dto.WorkspaceDtos.RegisterWorkspaceRequest;
import com.fitnessanalyzer.cloud.web.dto.WorkspaceDtos.WorkspaceResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/workspaces")
public class WorkspaceController {

    private final AccountService accountService;
    private final WorkspaceService workspaceService;

    public WorkspaceController(AccountService accountService, WorkspaceService workspaceService) {
        this.accountService = accountService;
        this.workspaceService = workspaceService;
    }

    @GetMapping
    public List<WorkspaceResponse> list(@AuthenticationPrincipal Jwt jwt) {
        Account account = accountService.authenticate(jwt);
        return workspaceService.list(account).stream().map(WorkspaceResponse::from).toList();
    }

    /**
     * Registers the local workspace binding. 201 on first creation, 200 when the same owner
     * registers the same clientWorkspaceId again (idempotent); 409 if another account owns it.
     */
    @PostMapping
    public ResponseEntity<WorkspaceResponse> register(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody RegisterWorkspaceRequest request) {
        Account account = accountService.authenticate(jwt);
        RegisterResult result = workspaceService.register(account, request);
        WorkspaceResponse body = WorkspaceResponse.from(result.workspace());
        if (result.created()) {
            return ResponseEntity.status(HttpStatus.CREATED)
                    .location(URI.create("/v1/workspaces/" + result.workspace().id()))
                    .body(body);
        }
        return ResponseEntity.ok(body);
    }

    @GetMapping("/{workspaceId}")
    public WorkspaceResponse get(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId) {
        Account account = accountService.authenticate(jwt);
        Workspace workspace = workspaceService.get(account, workspaceId);
        return WorkspaceResponse.from(workspace);
    }

    /** Owner-only local unbind: soft-deletes the cloud binding, never local data. */
    @DeleteMapping("/{workspaceId}/binding")
    public ResponseEntity<Void> unbind(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId) {
        Account account = accountService.authenticate(jwt);
        workspaceService.unbind(account, workspaceId);
        return ResponseEntity.noContent().build();
    }
}
