package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.SyncService;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.AckRequest;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.AckResponse;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.ChangesResponse;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.PushRequest;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.PushResponse;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.StateResponse;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 3.5-B Lite 同步 REST（/v1/workspaces/{workspaceId}/sync/**）。
 *
 * <p>workspaceId 只是资源标识；授权由 {@link SyncService} 按 OWNER membership 解析，
 * 设备会话由 {@link com.fitnessanalyzer.cloud.config.DeviceSessionInterceptor} 强校验。
 * deviceId 必须等于 X-Device-Key，否则 403 {@code device_mismatch}。</p>
 */
@RestController
@RequestMapping("/v1/workspaces/{workspaceId}/sync")
public class SyncController {

    private final AccountService accountService;
    private final SyncService syncService;

    public SyncController(AccountService accountService, SyncService syncService) {
        this.accountService = accountService;
        this.syncService = syncService;
    }

    @PostMapping("/push")
    public PushResponse push(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID workspaceId,
            @RequestHeader(value = "X-Device-Key", required = false) String deviceKey,
            @RequestBody(required = false) PushRequest body) {
        Account account = accountService.authenticate(jwt);
        return syncService.push(account, workspaceId, deviceKey, body);
    }

    @GetMapping("/changes")
    public ChangesResponse changes(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId,
            @RequestHeader(value = "X-Device-Key", required = false) String deviceKey,
            @RequestParam(required = false) Long afterSeq,
            @RequestParam(required = false) Integer limit) {
        Account account = accountService.authenticate(jwt);
        return syncService.changes(account, workspaceId, deviceKey, afterSeq, limit);
    }

    @PostMapping("/ack")
    public AckResponse ack(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID workspaceId,
            @RequestHeader(value = "X-Device-Key", required = false) String deviceKey,
            @RequestBody(required = false) AckRequest body) {
        Account account = accountService.authenticate(jwt);
        return syncService.ack(account, workspaceId, deviceKey, body == null ? null : body.cursor());
    }

    @GetMapping("/state")
    public StateResponse state(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID workspaceId,
            @RequestHeader(value = "X-Device-Key", required = false) String deviceKey) {
        Account account = accountService.authenticate(jwt);
        return syncService.state(account, workspaceId, deviceKey);
    }
}
