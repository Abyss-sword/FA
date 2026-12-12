package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.web.dto.AccountDtos.AccountResponse;
import com.fitnessanalyzer.cloud.web.dto.AccountDtos.UpdateAccountRequest;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/accounts/me")
public class AccountController {

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @GetMapping
    public AccountResponse me(@AuthenticationPrincipal Jwt jwt) {
        return AccountResponse.from(accountService.authenticate(jwt));
    }

    @PatchMapping
    public AccountResponse update(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody UpdateAccountRequest request) {
        Account account = accountService.authenticate(jwt);
        return AccountResponse.from(accountService.updateProfile(account, request));
    }
}
