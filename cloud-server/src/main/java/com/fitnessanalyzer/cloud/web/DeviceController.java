package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Device;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.DeviceService;
import com.fitnessanalyzer.cloud.service.IdpSession;
import com.fitnessanalyzer.cloud.web.dto.DeviceDtos.DeviceRegistrationResponse;
import com.fitnessanalyzer.cloud.web.dto.DeviceDtos.DeviceResponse;
import com.fitnessanalyzer.cloud.web.dto.DeviceDtos.RegisterDeviceRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Instant;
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

/**
 * Device management endpoints.
 *
 * <p>Registration and revocation are deliberately exempt from the per-request
 * {@code X-Device-Key} guard: registration is the bootstrap that creates the first
 * session, and revocation must stay possible after the device (or its workspace
 * binding) was revoked so retries are idempotent. Every other workspace-scoped
 * endpoint is guarded by {@link DeviceSessionInterceptor}.</p>
 */
@RestController
@RequestMapping("/v1/workspaces/{workspaceId}/devices")
public class DeviceController {

    private final AccountService accountService;
    private final DeviceService deviceService;

    public DeviceController(AccountService accountService, DeviceService deviceService) {
        this.accountService = accountService;
        this.deviceService = deviceService;
    }

    @GetMapping
    public List<DeviceResponse> list(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId) {
        Account account = accountService.authenticate(jwt);
        return deviceService.list(account, workspaceId).stream().map(DeviceResponse::from).toList();
    }

    /**
     * Registers (or idempotently re-returns) the device and its IdP-backed session.
     * 201 when a device/session row is created (or a revoked device is reactivated by a
     * fresh login), 200 for a repeated registration of the same login.
     */
    @PostMapping
    public ResponseEntity<DeviceRegistrationResponse> register(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @Valid @RequestBody RegisterDeviceRequest request) {
        Account account = accountService.authenticate(jwt);
        DeviceService.Registration registration = deviceService.register(account, workspaceId,
                request, IdpSession.from(jwt));
        DeviceRegistrationResponse body = DeviceRegistrationResponse.from(registration.device(),
                registration.session(), registration.deviceCreated(), registration.sessionCreated(),
                registration.deviceReactivated());
        HttpStatus status = registration.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status)
                .location(URI.create("/v1/workspaces/" + workspaceId + "/devices/"
                        + registration.device().id()))
                .body(body);
    }

    /**
     * Revokes the device and terminates every IdP session it owns. 204 on success
     * (repeat calls are idempotent); 503 {@code device_revoke_failed} when the IdP
     * admin call fails, in which case nothing is marked revoked.
     */
    @DeleteMapping("/{deviceId}")
    public ResponseEntity<Void> revoke(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @PathVariable UUID deviceId) {
        Account account = accountService.authenticate(jwt);
        deviceService.revoke(account, workspaceId, deviceId);
        return ResponseEntity.noContent().build();
    }

}
