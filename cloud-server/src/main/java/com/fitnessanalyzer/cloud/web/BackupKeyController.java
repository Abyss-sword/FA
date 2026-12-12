package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.BackupKeyService;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CreateKeyEnvelopeRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.KeyEnvelopeList;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.KeyEnvelopeResponse;
import jakarta.validation.Valid;
import java.net.URI;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 工作区恢复密钥信封（客户端加密；服务端无法解密）。 */
@RestController
@RequestMapping("/v1/workspaces/{workspaceId}/backup-keys")
public class BackupKeyController {

    private final AccountService accountService;
    private final BackupKeyService backupKeyService;

    public BackupKeyController(AccountService accountService, BackupKeyService backupKeyService) {
        this.accountService = accountService;
        this.backupKeyService = backupKeyService;
    }

    @GetMapping
    public KeyEnvelopeList list(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID workspaceId) {
        Account account = accountService.authenticate(jwt);
        return new KeyEnvelopeList(backupKeyService.list(account, workspaceId));
    }

    @PostMapping
    public ResponseEntity<KeyEnvelopeResponse> create(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @Valid @RequestBody CreateKeyEnvelopeRequest body) {
        Account account = accountService.authenticate(jwt);
        KeyEnvelopeResponse created = backupKeyService.create(account, workspaceId, body);
        return ResponseEntity.status(HttpStatus.CREATED)
                .location(URI.create("/v1/workspaces/" + workspaceId + "/backup-keys/"
                        + created.envelopeId()))
                .body(created);
    }

    @DeleteMapping("/{envelopeId}")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @PathVariable UUID envelopeId,
            @RequestParam(name = "force", defaultValue = "false") boolean force) {
        Account account = accountService.authenticate(jwt);
        backupKeyService.revoke(account, workspaceId, envelopeId, force);
        return ResponseEntity.noContent().build();
    }
}
