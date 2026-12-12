package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One identity-provider login session bound to a registered device.
 *
 * <p>{@code idpSid} is taken from the validated JWT {@code sid} claim (Keycloak
 * session id) and is the handle used to terminate the session through the IdP
 * admin API. {@code subject} is the IdP subject of the same token. Neither value
 * is ever accepted from a client request body.</p>
 *
 * <p>{@code expiresAt} is an idle deadline: every successfully authenticated
 * workspace request slides it forward, so a session only expires after a period
 * of inactivity (see {@code fa.device-session.ttl-seconds}).</p>
 */
public record DeviceSession(
        UUID id,
        UUID deviceId,
        UUID accountId,
        UUID workspaceId,
        String issuer,
        String idpSid,
        String subject,
        String state,
        Instant createdAt,
        Instant lastSeenAt,
        Instant expiresAt,
        Instant revokedAt,
        String reason) {

    public boolean active() {
        return "ACTIVE".equals(state);
    }
}
