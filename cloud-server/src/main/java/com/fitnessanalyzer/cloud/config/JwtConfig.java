package com.fitnessanalyzer.cloud.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Configures signature/JWKS based JWT decoding without performing network I/O at startup.
 *
 * <p>The JWK set is fetched lazily on the first token validation and cached by the underlying
 * {@code RemoteJWKSet}; the service can start even while the local IdP is temporarily down.
 * Issuer, audience, exp and nbf are enforced by {@link JwtValidationSupport}.</p>
 */
@Configuration
@EnableConfigurationProperties(CloudAuthProperties.class)
public class JwtConfig {

    @Bean
    public JwtDecoder jwtDecoder(CloudAuthProperties properties) {
        String jwkSetUri = properties.resolvedJwkSetUri();
        if (jwkSetUri.isBlank() || !jwkSetUri.startsWith("http")) {
            throw new IllegalStateException("fa.cloud jwk-set-uri must be an absolute http(s) URL");
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
        decoder.setJwtValidator(JwtValidationSupport.validators(
                properties.normalizedIssuer(), properties.getAudience()));
        return decoder;
    }
}
