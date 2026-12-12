package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.BackupSettingsService;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.PolicyResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.QuotaResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.UpdatePolicyRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 工作区备份配额与保留策略（OWNER + cloud_backup 权益）。 */
@RestController
@RequestMapping("/v1/workspaces/{workspaceId}")
public class BackupSettingsController {

    private final AccountService accountService;
    private final BackupSettingsService settingsService;

    public BackupSettingsController(AccountService accountService,
            BackupSettingsService settingsService) {
        this.accountService = accountService;
        this.settingsService = settingsService;
    }

    @GetMapping("/backup-quota")
    public QuotaResponse quota(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID workspaceId) {
        Account account = accountService.authenticate(jwt);
        return settingsService.quota(account, workspaceId);
    }

    @GetMapping("/backups/policy")
    public PolicyResponse policy(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId) {
        Account account = accountService.authenticate(jwt);
        return settingsService.policy(account, workspaceId);
    }

    @PutMapping("/backups/policy")
    public PolicyResponse updatePolicy(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @Valid @RequestBody UpdatePolicyRequest body) {
        Account account = accountService.authenticate(jwt);
        return settingsService.updatePolicy(account, workspaceId, body);
    }
}
