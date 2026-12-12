package com.fitnessanalyzer.cloud.web.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fitnessanalyzer.cloud.domain.Account;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

/** Account request/response payloads. Identity fields are never accepted from a request body. */
public final class AccountDtos {

    private AccountDtos() {
    }

    public record AccountResponse(
            UUID id,
            String email,
            String displayName,
            String status,
            String locale,
            String timezone,
            Instant createdAt,
            Instant updatedAt) {

        public static AccountResponse from(Account account) {
            return new AccountResponse(account.id(), account.email(), account.displayName(),
                    account.status(), account.locale(), account.timezone(),
                    account.createdAt(), account.updatedAt());
        }
    }

    /**
     * PATCH payload: only null means "leave unchanged". Any accountId/role/workspaceId field sent
     * by a caller is ignored (unknown properties are ignored by configuration).
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UpdateAccountRequest(
            @Size(max = 200, message = "displayName must be at most 200 characters")
            String displayName,
            @Size(max = 35, message = "locale must be at most 35 characters")
            String locale,
            @Size(max = 64, message = "timezone must be at most 64 characters")
            String timezone) {
    }
}
