package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.oidc.JwksClient;
import application.cloud.oidc.JwtVerifier;
import application.cloud.oidc.OidcDiscoveryClient;
import application.cloud.oidc.OidcDiscoveryException;
import application.cloud.oidc.OidcProviderMetadata;
import application.cloud.oidc.OidcSettings;
import cloud.support.FakeIdpServer;
import cloud.support.Json;
import cloud.support.MutableClock;
import cloud.support.OidcTestFixtures;
import cloud.support.TestRsaKey;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DiscoveryAndJwksTest {

    private FakeIdpServer idp;
    private OidcSettings settings;
    private OidcDiscoveryClient discoveryClient;

    @BeforeEach
    void setUp() {
        idp = FakeIdpServer.start();
        settings = OidcTestFixtures.settingsFor(idp);
        discoveryClient = new OidcDiscoveryClient(HttpClient.newHttpClient(), Duration.ofSeconds(2), 2);
    }

    @AfterEach
    void tearDown() {
        idp.close();
    }

    @Test
    void discoversEndpointsFromWellKnownDocument() {
        OidcProviderMetadata metadata = discoveryClient.discover(settings);
        assertEquals(idp.issuer(), metadata.issuer().toString());
        assertEquals(idp.issuer() + "/authorize", metadata.authorizationEndpoint().toString());
        assertEquals(idp.issuer() + "/token", metadata.tokenEndpoint().toString());
        assertEquals(idp.issuer() + "/jwks", metadata.jwksUri().toString());
        assertEquals(idp.issuer() + "/logout", metadata.endSessionEndpoint().toString());
        assertEquals(idp.issuer() + "/revoke", metadata.revocationEndpoint().toString());
        assertTrue(metadata.idTokenSigningAlgs().contains("RS256"));
        assertTrue(metadata.codeChallengeMethods().contains("S256"));
    }

    @Test
    void retriesTransientDiscoveryFailure() {
        idp.setDiscoveryFailures(1);
        OidcProviderMetadata metadata = discoveryClient.discover(settings);
        assertNotNull(metadata);
        assertEquals(2, idp.discoveryRequests());
    }

    @Test
    void rejectsIssuerMismatch() {
        idp.setDiscoveryIssuerOverride("http://127.0.0.1:1/realms/other");
        assertThrows(OidcDiscoveryException.class, () -> discoveryClient.discover(settings));
    }

    @Test
    void rejectsMissingRequiredEndpoint() {
        idp.removeDiscoveryField("jwks_uri");
        assertThrows(OidcDiscoveryException.class, () -> discoveryClient.discover(settings));
    }

    @Test
    void rejectsIdpWithoutRs256() {
        idp.setDiscoveryOverride("id_token_signing_alg_values_supported", List.of("ES256"));
        assertThrows(OidcDiscoveryException.class, () -> discoveryClient.discover(settings));
    }

    @Test
    void rejectsIdpWithoutPkceS256() {
        idp.setDiscoveryOverride("code_challenge_methods_supported", List.of("plain"));
        assertThrows(OidcDiscoveryException.class, () -> discoveryClient.discover(settings));
    }

    @Test
    void jwksFetchesRsaKeys() {
        JwksClient client = new JwksClient(HttpClient.newHttpClient(), Duration.ofSeconds(2), 2);
        JwksClient.JwkSet set = client.fetch(idp.jwksUri());
        assertEquals(1, set.keys().size());
        assertNotNull(set.keys().get("test-key-1"));
    }

    @Test
    void cachingProviderRefreshesOnlyWhenStaleOrKidUnknown() {
        JwksClient client = new JwksClient(HttpClient.newHttpClient(), Duration.ofSeconds(2), 2);
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        JwksClient.CachingProvider provider = new JwksClient.CachingProvider(client, idp.jwksUri(),
                Duration.ofMinutes(5), clock);
        provider.resolve("test-key-1");
        assertEquals(1, idp.jwksRequests());
        provider.resolve("test-key-1");
        assertEquals(1, idp.jwksRequests());
        clock.advance(Duration.ofMinutes(6));
        provider.resolve("test-key-1");
        assertEquals(2, idp.jwksRequests());
        JwtVerifier.ValidationException unknown = assertThrows(JwtVerifier.ValidationException.class,
                () -> provider.resolve("missing-kid"));
        assertEquals(JwtVerifier.Failure.UNKNOWN_KID, unknown.failure());
    }

    @Test
    void jwksParseRejectsInvalidDocuments() {
        assertThrows(OidcDiscoveryException.class, () -> JwksClient.parse("not-json"));
        assertThrows(OidcDiscoveryException.class, () -> JwksClient.parse("{\"keys\":[]}"));
        Map<String, Object> jwk = new TestRsaKey("dup").jwkMap();
        String duplicate = Json.object(Map.of("keys", List.of(jwk, jwk)));
        assertThrows(OidcDiscoveryException.class, () -> JwksClient.parse(duplicate));
        Map<String, Object> wrongAlg = new LinkedHashMap<>(new TestRsaKey("x").jwkMap());
        wrongAlg.put("alg", "ES256");
        String onlyWrongAlg = Json.object(Map.of("keys", List.of(wrongAlg)));
        assertThrows(OidcDiscoveryException.class, () -> JwksClient.parse(onlyWrongAlg));
    }
}
