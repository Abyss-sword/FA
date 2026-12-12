package com.fitnessanalyzer.cloud.service;

import java.time.Instant;

/**
 * Identity-provider session facts required to register a device session.
 *
 * <p>All fields are taken from the validated access token on the server; nothing
 * here may come from a request body. {@code sid} is the IdP session id used to
 * terminate the session on revocation; {@code subject} is the IdP user id used by
 * the admin API.</p>
 */
public record IdpSession(String issuer, String idpSid, String subject, Instant tokenExpiresAt) {

    public boolean complete() {
        return issuer != null && !issuer.isBlank()
                && idpSid != null && !idpSid.isBlank()
                && subject != null && !subject.isBlank()
                && tokenExpiresAt != null;
    }

    public static IdpSession from(org.springframework.security.oauth2.jwt.Jwt jwt) {
        return new IdpSession(jwt.getClaimAsString("iss"), jwt.getClaimAsString("sid"),
                jwt.getSubject(), jwt.getExpiresAt());
    }
}
