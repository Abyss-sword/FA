package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.AccountLifecycleService;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
public class AccountLifecycleController {
    private final AccountService accounts;
    private final AccountLifecycleService lifecycle;
    private final com.fitnessanalyzer.cloud.service.DeviceRevocationService revocations;
    public AccountLifecycleController(AccountService accounts,AccountLifecycleService lifecycle,
            com.fitnessanalyzer.cloud.service.DeviceRevocationService revocations) {
        this.accounts=accounts;this.lifecycle=lifecycle;
        this.revocations=revocations;
    }
    @GetMapping("/v1/accounts/me/export")
    public ResponseEntity<?> export(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().header("Cache-Control","no-store")
            .header("Content-Disposition","attachment; filename=fitnessanalyzer-account.json")
            .body(lifecycle.export(accounts.authenticate(jwt),jwt));
    }
    @PostMapping("/v1/accounts/me/deletion")
    public ResponseEntity<?> delete(@AuthenticationPrincipal Jwt jwt,@RequestBody Map<String,String> body) {
        if(!"DELETE".equals(body.get("confirmation"))) throw ApiException.validation("Type DELETE to confirm cloud account deletion");
        UUID receipt=lifecycle.request(accounts.authenticate(jwt),jwt,"DELETE_USER");
        return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of(
            "receipt",receipt,"statusUrl","/account-deletions/"+receipt,
            "status",lifecycle.status(receipt),"localTrainingData","unchanged"));
    }
    @GetMapping("/account-deletions/{receipt}")
    public ResponseEntity<?> status(@PathVariable UUID receipt) {
        return ResponseEntity.ok().header("Cache-Control","no-store").body(lifecycle.status(receipt));
    }
    @PostMapping("/v1/accounts/me/sessions/logout-all")
    public ResponseEntity<?> logoutAll(@AuthenticationPrincipal Jwt jwt) {
        UUID receipt=lifecycle.request(accounts.authenticate(jwt),jwt,"LOGOUT_ALL");
        return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of("receipt",receipt,"status",lifecycle.status(receipt)));
    }
    @PostMapping("/v1/accounts/me/sessions/current")
    public ResponseEntity<?> logoutCurrent(@AuthenticationPrincipal Jwt jwt) {
        revocations.revokeCurrent(accounts.authenticate(jwt),com.fitnessanalyzer.cloud.service.IdpSession.from(jwt));
        return ResponseEntity.accepted().header("Cache-Control","no-store").body(Map.of("access","revoked","idpRevocation","durable-retry"));
    }
}
