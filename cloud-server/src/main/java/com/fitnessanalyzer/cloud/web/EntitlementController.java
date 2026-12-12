package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.EntitlementService;
import com.fitnessanalyzer.cloud.web.dto.EntitlementDtos.EntitlementResponse;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/workspaces/{workspaceId}/entitlements")
public class EntitlementController {

    private final AccountService accountService;
    private final EntitlementService entitlementService;

    public EntitlementController(AccountService accountService,
            EntitlementService entitlementService) {
        this.accountService = accountService;
        this.entitlementService = entitlementService;
    }

    @GetMapping
    public List<EntitlementResponse> list(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId) {
        Account account = accountService.authenticate(jwt);
        return entitlementService.list(account, workspaceId).stream()
                .map(EntitlementResponse::from)
                .toList();
    }
}
