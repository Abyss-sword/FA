package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.AuditQueryService;
import com.fitnessanalyzer.cloud.web.dto.AuditDtos.AuditEventResponse;
import com.fitnessanalyzer.cloud.web.dto.PagedResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/accounts/me/audit")
public class AuditController {

    private final AccountService accountService;
    private final AuditQueryService auditQueryService;

    public AuditController(AccountService accountService, AuditQueryService auditQueryService) {
        this.accountService = accountService;
        this.auditQueryService = auditQueryService;
    }

    @GetMapping
    public PagedResponse<AuditEventResponse> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        Account account = accountService.authenticate(jwt);
        return auditQueryService.page(account, limit, offset);
    }
}
