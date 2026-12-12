package com.fitnessanalyzer.cloud.web.dto;

import com.fitnessanalyzer.cloud.domain.Entitlement;
import java.time.Instant;
import java.util.UUID;

/** Entitlement response payload. */
public final class EntitlementDtos {

    private EntitlementDtos() {
    }

    public record EntitlementResponse(
            UUID id,
            String feature,
            String status,
            String source,
            Instant updatedAt) {

        public static EntitlementResponse from(Entitlement entitlement) {
            return new EntitlementResponse(entitlement.id(), entitlement.feature(),
                    entitlement.status(), entitlement.source(), entitlement.updatedAt());
        }
    }
}
