package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A device registered against one workspace. Revocation stops cloud access only.
 *
 * <p>{@code deviceKey} is a client-generated stable identifier (UUID) that lets the
 * server recognize the same physical device across requests and logins. It is
 * unique per account and is never accepted from a request as identity: the
 * caller is still authenticated by a validated JWT.</p>
 */
public record Device(
        UUID id,
        UUID workspaceId,
        UUID accountId,
        String deviceKey,
        String name,
        String platform,
        String state,
        Instant createdAt,
        Instant revokedAt) {
}
