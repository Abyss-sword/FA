package cloud;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import application.cloud.oidc.JwtVerifier;
import cloud.support.TestRsaKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JwtVerifierTest {

    private static final String ISSUER = "http://127.0.0.1:8180/realms/fitnessanalyzer";
    private static final String CLIENT_ID = "fitnessanalyzer-desktop";
    private static final String NONCE = "nonce-abc";
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private static final TestRsaKey KEY = new TestRsaKey("key-1");
    private static final TestRsaKey OTHER_KEY = new TestRsaKey("key-2");

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JwtVerifier verifier = new JwtVerifier(keyId -> {
        if ("key-1".equals(keyId)) {
            return KEY.publicKey();
        }
        throw new JwtVerifier.ValidationException(JwtVerifier.Failure.UNKNOWN_KID, "unknown kid");
    }, clock, Duration.ofSeconds(60));

    private final JwtVerifier.Expectations idToken = JwtVerifier.Expectations.idToken(ISSUER, CLIENT_ID, NONCE);

    @Test
    void acceptsValidIdToken() {
        String token = KEY.sign(idClaims());
        JwtVerifier.VerifiedJwt verified = verifier.verify(token, idToken);
        assertEquals("user-123", verified.subject());
        assertEquals(ISSUER, verified.issuer());
        assertEquals(List.of(CLIENT_ID), verified.audience());
        assertEquals(NONCE, verified.nonce());
        assertNotNull(verified.expiresAt());
        assertFalse(verified.toString().contains(token));
    }

    @Test
    void acceptsNullOptionalClaims() {
        Map<String, Object> claims = idClaims();
        claims.put("email", null);
        assertDoesNotThrow(() -> verifier.verify(KEY.sign(claims), idToken));
    }

    @Test
    void acceptsAudienceAsString() {
        Map<String, Object> claims = idClaims();
        claims.remove("aud");
        claims.put("aud", CLIENT_ID);
        assertDoesNotThrow(() -> verifier.verify(KEY.sign(claims), idToken));
    }

    @Test
    void rejectsAlgNone() {
        String token = TestRsaKey.unsignedJwt(header("none"), idClaims()) + "AA";
        assertFailure(token, JwtVerifier.Failure.UNSUPPORTED_ALGORITHM);
    }

    @Test
    void rejectsHs256() {
        String token = TestRsaKey.unsignedJwt(header("HS256"), idClaims()) + "AA";
        assertFailure(token, JwtVerifier.Failure.UNSUPPORTED_ALGORITHM);
    }

    @Test
    void rejectsUnknownKid() {
        String token = OTHER_KEY.sign(idClaims());
        assertFailure(token, JwtVerifier.Failure.UNKNOWN_KID);
    }

    @Test
    void rejectsSignatureFromDifferentKeyWithSameKid() {
        String token = OTHER_KEY.sign(Map.of("kid", "key-1"), idClaims());
        assertFailure(token, JwtVerifier.Failure.SIGNATURE_INVALID);
    }

    @Test
    void rejectsWrongIssuer() {
        Map<String, Object> claims = idClaims();
        claims.put("iss", "http://evil.example/realms/fitnessanalyzer");
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.ISSUER_MISMATCH);
    }

    @Test
    void rejectsWrongAudience() {
        Map<String, Object> claims = idClaims();
        claims.put("aud", List.of("some-other-client"));
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.AUDIENCE_MISMATCH);
    }

    @Test
    void rejectsWrongAuthorizedParty() {
        Map<String, Object> claims = idClaims();
        claims.put("azp", "another-client");
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.AUTHORIZED_PARTY_MISMATCH);
    }

    @Test
    void rejectsExpiredBeyondSkew() {
        Map<String, Object> claims = idClaims();
        claims.put("exp", NOW.getEpochSecond() - 61);
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.TOKEN_EXPIRED);
    }

    @Test
    void acceptsExpiredWithinSkew() {
        Map<String, Object> claims = idClaims();
        claims.put("exp", NOW.getEpochSecond() - 30);
        assertDoesNotThrow(() -> verifier.verify(KEY.sign(claims), idToken));
    }

    @Test
    void rejectsIssuedAtInFutureBeyondSkew() {
        Map<String, Object> claims = idClaims();
        claims.put("iat", NOW.getEpochSecond() + 61);
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.TOKEN_NOT_YET_VALID);
    }

    @Test
    void rejectsNotBeforeInFuture() {
        Map<String, Object> claims = idClaims();
        claims.put("nbf", NOW.getEpochSecond() + 61);
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.TOKEN_NOT_YET_VALID);
    }

    @Test
    void rejectsNonceMismatch() {
        Map<String, Object> claims = idClaims();
        claims.put("nonce", "different-nonce");
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.NONCE_MISMATCH);
    }

    @Test
    void rejectsMissingNonceWhenRequired() {
        Map<String, Object> claims = idClaims();
        claims.remove("nonce");
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.NONCE_MISMATCH);
    }

    @Test
    void rejectsMissingSubject() {
        Map<String, Object> claims = idClaims();
        claims.remove("sub");
        assertFailure(KEY.sign(claims), JwtVerifier.Failure.MISSING_CLAIM);
    }

    @Test
    void rejectsMalformedTokens() {
        assertFailure("not-a-jwt", JwtVerifier.Failure.MALFORMED);
        assertFailure("a.b", JwtVerifier.Failure.MALFORMED);
        assertFailure("!!.$$.%%", JwtVerifier.Failure.MALFORMED);
    }

    @Test
    void accessTokenExpectationsRequireCloudAudience() {
        Map<String, Object> claims = idClaims();
        claims.put("aud", List.of("fitnessanalyzer-cloud-api"));
        JwtVerifier.VerifiedJwt verified = verifier.verify(KEY.sign(claims),
                JwtVerifier.Expectations.accessToken(ISSUER, "fitnessanalyzer-cloud-api", CLIENT_ID));
        assertEquals("user-123", verified.subject());
    }

    private void assertFailure(String token, JwtVerifier.Failure expected) {
        JwtVerifier.ValidationException exception = assertThrows(JwtVerifier.ValidationException.class,
                () -> verifier.verify(token, idToken));
        assertEquals(expected, exception.failure());
    }

    private static Map<String, Object> header(String alg) {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", alg);
        header.put("kid", "key-1");
        header.put("typ", "JWT");
        return header;
    }

    private Map<String, Object> idClaims() {
        long now = NOW.getEpochSecond();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("sub", "user-123");
        claims.put("aud", List.of(CLIENT_ID));
        claims.put("azp", CLIENT_ID);
        claims.put("iat", now - 5);
        claims.put("exp", now + 300);
        claims.put("nonce", NONCE);
        claims.put("email", "user@example.test");
        return claims;
    }
}
