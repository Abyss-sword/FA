package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.config.DeviceSessionProperties;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.DeviceSession;
import com.fitnessanalyzer.cloud.domain.Workspace;
import com.fitnessanalyzer.cloud.repository.DeviceSessionRepository;
import com.fitnessanalyzer.cloud.repository.WorkspaceRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Enforces the per-request device-session requirement for workspace-scoped APIs.
 *
 * <p>Resolution uses only the JWT-derived FA account, the workspace id from the path
 * and the stable {@code X-Device-Key} header. The client cannot pass an account id
 * and cannot reuse another account's device key. A missing, revoked or idle-expired
 * session is a 403 {@code device_not_active}; other devices of the same account are
 * unaffected.</p>
 */
@Service
public class DeviceSessionService {

    public static final String DEVICE_KEY_HEADER = "X-Device-Key";

    private final DeviceSessionRepository sessions;
    private final WorkspaceRepository workspaces;
    private final AuditService auditService;
    private final DeviceSessionProperties properties;

    public DeviceSessionService(DeviceSessionRepository sessions, WorkspaceRepository workspaces,
            AuditService auditService, DeviceSessionProperties properties) {
        this.sessions = sessions;
        this.workspaces = workspaces;
        this.auditService = auditService;
        this.properties = properties;
    }

    /**
     * Returns the active session and slides its idle expiry, or throws 403.
     *
     * <p>Returns {@code null} only when the workspace itself is missing or no longer
     * ACTIVE: revocation has already removed access, so the controller/service layer
     * keeps the existing 404 contract instead of masking it with a device error.</p>
     */
    public DeviceSession enforce(Account account, UUID workspaceId, String deviceKey, IdpSession idp) {
        if (deviceKey == null || deviceKey.isBlank() || idp == null || !idp.complete()) {
            deny(account, workspaceId, "missing_header");
            throw ApiException.deviceNotActive();
        }
        String normalized = deviceKey.trim();
        Optional<DeviceSession> active = sessions.findActiveByIdentity(
                account.id(), workspaceId, normalized.toLowerCase(java.util.Locale.ROOT),
                idp.issuer(), idp.subject(), idp.idpSid());
        if (active.isPresent()) {
            DeviceSession session = active.get();
            sessions.touch(session.id(),
                    Instant.now().plusSeconds(properties.validatedTtlSeconds()));
            return session;
        }
        Optional<Workspace> workspace = workspaces.findById(workspaceId);
        if (workspace.isEmpty() || !workspace.get().active()) {
            return null;
        }
        deny(account, workspaceId, "not_active");
        throw ApiException.deviceNotActive();
    }

    private void deny(Account account, UUID workspaceId, String reason) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("reason", reason);
        auditService.recordDenied(account, "device.session.check", "workspace",
                workspaceId == null ? null : workspaceId.toString(), workspaceId, detail);
    }
}
