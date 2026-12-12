package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.config.DeviceSessionProperties;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.Device;
import com.fitnessanalyzer.cloud.domain.DeviceSession;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.repository.DeviceRepository;
import com.fitnessanalyzer.cloud.repository.DeviceSessionRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.DeviceDtos.RegisterDeviceRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Device bootstrap binds the verified identity tuple; revocation uses a durable outbox. */
@Service
public class DeviceService {

    private static final Set<String> PLATFORMS =
            Set.of("WINDOWS", "MACOS", "LINUX", "ANDROID", "IOS", "BROWSER", "OTHER");

    private final DeviceRepository repository;
    private final DeviceSessionRepository sessions;
    private final WorkspaceService workspaceService;
    private final AuditService auditService;
    private final KeycloakAdminClient keycloakAdmin;
    private final DeviceSessionProperties sessionProperties;
    private final com.fitnessanalyzer.cloud.repository.IdpSessionGuardRepository guards;
    private final DeviceRevocationService revocations;

    public DeviceService(DeviceRepository repository, DeviceSessionRepository sessions,
            WorkspaceService workspaceService, AuditService auditService,
            KeycloakAdminClient keycloakAdmin, DeviceSessionProperties sessionProperties,
            com.fitnessanalyzer.cloud.repository.IdpSessionGuardRepository guards,
            DeviceRevocationService revocations) {
        this.repository = repository;
        this.sessions = sessions;
        this.workspaceService = workspaceService;
        this.auditService = auditService;
        this.keycloakAdmin = keycloakAdmin;
        this.sessionProperties = sessionProperties;
        this.guards = guards;
        this.revocations = revocations;
    }

    public List<Device> list(Account account, UUID workspaceId) {
        workspaceService.requireMember(account, workspaceId);
        return repository.listByWorkspace(workspaceId);
    }

    /**
     * Idempotent device + session registration. The stable device key identifies the
     * device; the validated JWT supplies the IdP session id and subject.
     */
    @Transactional
    public Registration register(Account account, UUID workspaceId, RegisterDeviceRequest request,
            IdpSession idpSession) {
        Workspace workspace = workspaceService.requireMember(account, workspaceId);
        if (idpSession == null || !idpSession.complete()) {
            throw ApiException.unauthenticated(
                    "The token is missing the session id (sid), subject or expiry required to register a device");
        }
        String deviceKey = validateDeviceKey(request.deviceKey());
        guards.lockAccount(account.id());
        guards.bind(account.id(), idpSession, deviceKey);
        String name = validateName(request.name());
        String platform = validatePlatform(request.platform());
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(sessionProperties.validatedTtlSeconds());

        UUID candidateId = UUID.randomUUID();
        boolean deviceCreated = repository.insertIfAbsent(candidateId, workspace.id(), account.id(),
                deviceKey, name, platform) > 0;
        Device device = repository.findByAccountAndDeviceKey(account.id(), workspace.id(), deviceKey)
                .orElseThrow(() -> new IllegalStateException("device registration lost its row"));

        boolean deviceReactivated = false;
        if (!deviceCreated) {
            if (!device.workspaceId().equals(workspace.id())) {
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("reason", "device_in_other_workspace");
                auditService.recordDenied(account, "device.register", "device",
                        device.id().toString(), workspace.id(), detail);
                throw ApiException.conflict("device_in_other_workspace",
                        "This deviceKey is already registered in another workspace");
            }
            if (!"ACTIVE".equals(device.state())) {
                boolean revokedSidReplayed = sessions.findByDeviceAndSid(device.id(),
                        idpSession.idpSid()).filter(session -> !session.active()).isPresent();
                if (revokedSidReplayed) {
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("reason", revokedSidReplayed
                            ? "revoked_session_replay" : "device_revoked");
                    auditService.recordDenied(account, "device.register", "device",
                            device.id().toString(), workspace.id(), detail);
                    throw ApiException.conflict("device_revoked",
                            "This device was revoked; sign in again before registering it");
                }
                if (repository.reactivate(device.id(), workspace.id(), name, platform) == 0) {
                    throw ApiException.conflict("device_revoked", "This device is revoked");
                }
                device = repository.findByIdAndWorkspace(device.id(), workspace.id())
                        .orElseThrow(() -> ApiException.notFound("Device not found"));
                deviceReactivated = true;
            } else if (!name.equals(device.name()) || !platform.equals(device.platform())) {
                repository.updateMetadata(device.id(), name, platform);
                device = repository.findByIdAndWorkspace(device.id(), workspace.id())
                        .orElseThrow(() -> ApiException.notFound("Device not found"));
            }
        }

        boolean sessionCreated = sessions.insertIfAbsent(UUID.randomUUID(), device.id(),
                account.id(), workspace.id(), idpSession.idpSid(), idpSession.subject(), idpSession.issuer(),
                expiresAt) > 0;
        DeviceSession session = sessions.findByDeviceAndSid(device.id(), idpSession.idpSid())
                .orElseThrow(() -> new IllegalStateException("device session lost its row"));
        if (!"ACTIVE".equals(session.state())) {
            throw ApiException.conflict("device_revoked", "This device session was revoked");
        }
        if (!sessionCreated) {
            sessions.touch(session.id(), expiresAt);
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("created", deviceCreated);
        detail.put("reactivated", deviceReactivated);
        detail.put("sessionCreated", sessionCreated);
        detail.put("platform", platform);
        auditService.recordSuccess(account, "device.register", "device",
                device.id().toString(), workspace.id(), detail);
        return new Registration(device, session, deviceCreated, sessionCreated, deviceReactivated);
    }

    /** Local denial commits before any IdP call; retries resume the durable outbox. */
    public Device revoke(Account account, UUID workspaceId, UUID deviceId) {
        workspaceService.requireOwner(account, workspaceId);
        boolean transitioned = revocations.begin(account,workspaceId,deviceId);
        revocations.process(deviceId);
        Device device = repository.findByIdAndWorkspace(deviceId,workspaceId)
                .orElseThrow(() -> ApiException.notFound("Device not found"));
        if (!transitioned && !"REVOKED".equals(device.state())) {
            // 并发幂等重试：另一个请求已取得收敛所有权并正在调用 IdP。短暂等待其完成后
            // 返回 204；只有确实超过等待窗口仍停在 REVOKING 时才维持 fail-closed 503。
            device = awaitRevocation(workspaceId, deviceId, device);
        }
        if (!"REVOKED".equals(device.state())) {
            throw ApiException.dependencyUnavailable(ApiException.DEVICE_REVOKE_FAILED,
                "Device access is blocked. Identity provider revocation is pending and will retry.");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("state","REVOKED");
        detail.put("idempotent",!transitioned);
        auditService.recordSuccess(account,"device.revoke","device",deviceId.toString(),workspaceId,detail);
        return device;
    }

    /** 有界等待：最多约 2 秒，避免并发重复撤销把正在进行的 IdP 调用误报成失败。 */
    private Device awaitRevocation(UUID workspaceId, UUID deviceId, Device initial) {
        Device current = initial;
        for (int attempt = 0; attempt < 40 && !"REVOKED".equals(current.state()); attempt++) {
            try {
                Thread.sleep(50L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
            current = repository.findByIdAndWorkspace(deviceId, workspaceId).orElse(current);
        }
        return current;
    }

    private static String validateDeviceKey(String value) {
        String key = value == null ? "" : value.trim();
        if (!key.matches("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")) {
            throw ApiException.validation("deviceKey must be a stable UUID generated by the client");
        }
        return key.toLowerCase(Locale.ROOT);
    }

    private static String validateName(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 120) {
            throw ApiException.validation("name must be 1-120 characters");
        }
        return trimmed;
    }

    private static String validatePlatform(String value) {
        String platform = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!PLATFORMS.contains(platform)) {
            throw ApiException.validation(
                    "platform must be one of WINDOWS, MACOS, LINUX, ANDROID, IOS, BROWSER, OTHER");
        }
        return platform;
    }

    /** Registration outcome returned to the controller for status-code selection. */
    public record Registration(Device device, DeviceSession session, boolean deviceCreated,
            boolean sessionCreated, boolean deviceReactivated) {

        public boolean created() {
            return deviceCreated || sessionCreated || deviceReactivated;
        }
    }
}