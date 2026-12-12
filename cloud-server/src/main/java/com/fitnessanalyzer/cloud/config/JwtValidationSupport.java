package com.fitnessanalyzer.cloud.config;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;

/**
 * Builds the single validator chain used by the running server and by unit tests:
 * signature (decoder), issuer, exp/nbf (with clock skew), audience and subject.
 */
public final class JwtValidationSupport {

    private JwtValidationSupport() {
    }

    public static OAuth2TokenValidator<Jwt> validators(String issuerUri, String requiredAudience) {
        String issuer = normalizeIssuer(issuerUri);
        if (issuer.isBlank()) {
            throw new IllegalArgumentException("issuer must not be blank");
        }
        return new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new JwtAudienceValidator(requiredAudience),
                new JwtSubjectValidator());
    }

    public static String normalizeIssuer(String issuerUri) {
        if (issuerUri == null) {
            return "";
        }
        String value = issuerUri.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }
}
