package com.fitnessanalyzer.cloud.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fitnessanalyzer.cloud.config.JwtValidationSupport;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Unit tests for the JWT validator chain used by the running server: signature, issuer,
 * audience, exp/nbf and subject. No external IdP or network is involved.
 */
class JwtValidationTest {

    private static final String ISSUER = "http://127.0.0.1:8180/realms/fitnessanalyzer";
    private static final String AUDIENCE = "fitnessanalyzer-cloud-api";

    private static KeyPair keyPair;
    private static KeyPair otherKeyPair;
    private static JwtEncoder encoder;
    private static JwtEncoder otherEncoder;
    private static JwtDecoder decoder;

    @BeforeAll
    static void setUpKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        otherKeyPair = generator.generateKeyPair();
        encoder = encoderFor(keyPair, "test-key");
        otherEncoder = encoderFor(otherKeyPair, "other-key");

        NimbusJwtDecoder nimbus = NimbusJwtDecoder.withPublicKey((RSAPublicKey) keyPair.getPublic()).build();
        nimbus.setJwtValidator(JwtValidationSupport.validators(ISSUER, AUDIENCE));
        decoder = nimbus;
    }

    @Test
    void validTokenIsAccepted() {
        Jwt jwt = decoder.decode(token(encoder, "test-key", claims -> claims
                .issuer(ISSUER)
                .subject("user-a")
                .audience(List.of(AUDIENCE))
                .issuedAt(Instant.now().minusSeconds(5))
                .expiresAt(Instant.now().plusSeconds(300))));
        assertThat(jwt.getSubject()).isEqualTo("user-a");
        assertThat(jwt.getAudience()).contains(AUDIENCE);
        assertThat(jwt.getClaimAsString("iss")).isEqualTo(ISSUER);
    }

    @Test
    void missingAudienceIsRejected() {
        String token = token(encoder, "test-key", claims -> claims
                .issuer(ISSUER)
                .subject("user-a")
                .issuedAt(Instant.now().minusSeconds(5))
                .expiresAt(Instant.now().plusSeconds(300)));
        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("audience");
    }

    @Test
    void wrongAudienceIsRejected() {
        String token = token(encoder, "test-key", claims -> claims
                .issuer(ISSUER)
                .subject("user-a")
                .audience(List.of("some-other-api"))
                .issuedAt(Instant.now().minusSeconds(5))
                .expiresAt(Instant.now().plusSeconds(300)));
        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("audience");
    }

    @Test
    void wrongIssuerIsRejected() {
        String token = token(encoder, "test-key", claims -> claims
                .issuer("http://127.0.0.1:9999/realms/evil")
                .subject("user-a")
                .audience(List.of(AUDIENCE))
                .issuedAt(Instant.now().minusSeconds(5))
                .expiresAt(Instant.now().plusSeconds(300)));
        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("iss claim");
    }

    @Test
    void expiredTokenIsRejected() {
        String token = token(encoder, "test-key", claims -> claims
                .issuer(ISSUER)
                .subject("user-a")
                .audience(List.of(AUDIENCE))
                .issuedAt(Instant.now().minusSeconds(1200))
                .expiresAt(Instant.now().minusSeconds(600)));
        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("exp");
    }

    @Test
    void notYetValidTokenIsRejected() {
        String token = token(encoder, "test-key", claims -> claims
                .issuer(ISSUER)
                .subject("user-a")
                .audience(List.of(AUDIENCE))
                .issuedAt(Instant.now())
                .notBefore(Instant.now().plusSeconds(600))
                .expiresAt(Instant.now().plusSeconds(1200)));
        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("before");
    }

    @Test
    void tokenSignedByAnotherKeyIsRejected() {
        String token = token(otherEncoder, "other-key", claims -> claims
                .issuer(ISSUER)
                .subject("user-a")
                .audience(List.of(AUDIENCE))
                .issuedAt(Instant.now().minusSeconds(5))
                .expiresAt(Instant.now().plusSeconds(300)));
        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(org.springframework.security.oauth2.jwt.JwtException.class);
    }

    @Test
    void tokenWithoutSubjectIsRejected() {
        String token = token(encoder, "test-key", claims -> claims
                .issuer(ISSUER)
                .id(UUID.randomUUID().toString())
                .audience(List.of(AUDIENCE))
                .issuedAt(Instant.now().minusSeconds(5))
                .expiresAt(Instant.now().plusSeconds(300)));
        assertThatThrownBy(() -> decoder.decode(token))
                .isInstanceOf(JwtValidationException.class)
                .hasMessageContaining("subject");
    }

    @Test
    void productionSupportRejectsBlankIssuer() {
        assertThatThrownBy(() -> JwtValidationSupport.validators(" ", AUDIENCE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @FunctionalInterface
    private interface ClaimsCustomizer {
        JwtClaimsSet.Builder apply(JwtClaimsSet.Builder builder);
    }

    private static String token(JwtEncoder jwtEncoder, String keyId, ClaimsCustomizer customizer) {
        JwtClaimsSet.Builder builder = JwtClaimsSet.builder();
        JwtClaimsSet claims = customizer.apply(builder).build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private static JwtEncoder encoderFor(KeyPair pair, String keyId) {
        RSAKey rsaKey = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .keyID(keyId)
                .algorithm(com.nimbusds.jose.JWSAlgorithm.RS256)
                .build();
        JWKSource<SecurityContext> source = new ImmutableJWKSet<>(new JWKSet(rsaKey));
        return new NimbusJwtEncoder(source);
    }
}
