package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.oidc.AccountKeys;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.JwtVerifier;
import application.cloud.oidc.OidcAuthorization;
import application.cloud.oidc.OidcAuthorizationException;
import application.cloud.oidc.OidcCancelledException;
import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcNetworkException;
import application.cloud.oidc.OidcSettings;
import application.cloud.oidc.OidcTimeoutException;
import application.cloud.oidc.OidcTokenException;
import cloud.support.FakeIdpServer;
import cloud.support.FreePorts;
import cloud.support.OidcTestFixtures;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OidcAuthorizationFlowTest {

    private FakeIdpServer idp;
    private OidcSettings settings;
    private OidcClient client;

    @BeforeEach
    void setUp() {
        idp = FakeIdpServer.start();
        settings = OidcTestFixtures.settingsFor(idp);
        client = new OidcClient(settings, HttpClient.newHttpClient(), Clock.systemUTC());
    }

    @AfterEach
    void tearDown() {
        idp.close();
    }

    @Test
    void completesAuthorizationCodePkceFlow() {
        AuthorizationResult result;
        try (OidcAuthorization authorization = client.startAuthorization()) {
            authorization.openInBrowser(OidcTestFixtures.autoApproveBrowser());
            result = authorization.awaitResult();
        }
        assertEquals(idp.issuer(), result.issuer());
        assertEquals("user-123", result.subject());
        assertEquals("test@example.test", result.email());
        assertEquals("Test User", result.displayName());
        assertEquals(AccountKeys.derive(idp.issuer(), "user-123"), result.accountKey());
        assertNotNull(result.tokens().accessToken());
        assertNotNull(result.tokens().refreshToken());
        assertNotNull(result.tokens().idToken());
        assertEquals("Bearer", result.tokens().tokenType());
        assertTrue(result.tokens().expiresAtEpochSeconds() > System.currentTimeMillis() / 1000);
        assertFalse(result.toString().contains(result.tokens().accessToken()));

        assertEquals(1, idp.authorizeRequests().size());
        FakeIdpServer.AuthorizeRequest authorize = idp.authorizeRequests().get(0);
        assertEquals("code", authorize.responseType());
        assertEquals("fitnessanalyzer-desktop", authorize.clientId());
        assertEquals(settings.redirectUri().toString(), authorize.redirectUri());
        assertTrue(authorize.scope().contains("openid"));
        assertTrue(authorize.scope().contains("profile"));
        assertTrue(authorize.scope().contains("email"));
        assertEquals("S256", authorize.codeChallengeMethod());
        assertEquals(43, authorize.codeChallenge().length());
        assertNotNull(authorize.state());
        assertNotNull(authorize.nonce());

        FakeIdpServer.TokenRequest tokenRequest = idp.tokenRequestsList().get(0);
        assertEquals("authorization_code", tokenRequest.grantType());
        assertEquals("fitnessanalyzer-desktop", tokenRequest.clientId());
        assertEquals(settings.redirectUri().toString(), tokenRequest.redirectUri());
        assertEquals(application.cloud.oidc.Pkce.challengeS256(tokenRequest.codeVerifier()),
                authorize.codeChallenge());
        assertEquals(1, idp.discoveryRequests());
        assertTrue(idp.jwksRequests() >= 1);
    }

    @Test
    void verifiesAccessTokenAfterLogin() {
        AuthorizationResult result = login();
        JwtVerifier.VerifiedJwt verified = client.verifyAccessToken(result.tokens().accessToken());
        assertEquals("user-123", verified.subject());
        assertEquals(List.of("fitnessanalyzer-cloud-api"), verified.audience());
    }

    @Test
    void rejectsIdTokenWithWrongNonce() {
        idp.setIdTokenNonceOverride("attacker-nonce");
        assertThrows(JwtVerifier.ValidationException.class, this::login);
    }

    @Test
    void rejectsAccessTokenWithWrongAudience() {
        idp.setAccessTokenAudience("other-api");
        JwtVerifier.ValidationException exception = assertThrows(JwtVerifier.ValidationException.class,
                this::login);
        assertEquals(JwtVerifier.Failure.AUDIENCE_MISMATCH, exception.failure());
    }

    @Test
    void cancelUnblocksFlow() {
        try (OidcAuthorization authorization = client.startAuthorization()) {
            authorization.openInBrowser(OidcTestFixtures.noopBrowser());
            client.cancelAuthorization();
            assertThrows(OidcCancelledException.class, authorization::awaitResult);
        }
    }

    @Test
    void timeoutUnblocksFlow() {
        OidcSettings shortTimeout = new OidcSettings(idp.issuerUri(), "fitnessanalyzer-desktop",
                settings.redirectUri(), settings.postLogoutRedirectUri(), List.of("openid", "profile", "email"),
                settings.cloudApiBaseUri(), settings.cloudApiAudience(), Duration.ofSeconds(2),
                Duration.ofMillis(300), 2, Duration.ofMinutes(5));
        OidcClient shortClient = new OidcClient(shortTimeout, HttpClient.newHttpClient(), Clock.systemUTC());
        try (OidcAuthorization authorization = shortClient.startAuthorization()) {
            authorization.openInBrowser(OidcTestFixtures.noopBrowser());
            assertThrows(OidcTimeoutException.class, authorization::awaitResult);
        }
    }

    @Test
    void providerErrorCallbackFailsWithAuthorizationDenied() {
        URI errorCallback = URI.create(settings.redirectUri() + "?error=access_denied");
        try (OidcAuthorization authorization = client.startAuthorization()) {
            authorization.openInBrowser(uri -> get(errorCallback));
            OidcAuthorizationException exception = assertThrows(OidcAuthorizationException.class,
                    authorization::awaitResult);
            assertEquals(CloudAuthErrorCode.AUTHORIZATION_DENIED, exception.code());
            assertEquals("access_denied", exception.providerError());
        }
    }

    @Test
    void browserFailureClosesLoopbackAndPropagates() {
        OidcAuthorization authorization = client.startAuthorization();
        OidcAuthorizationException exception = assertThrows(OidcAuthorizationException.class,
                () -> authorization.openInBrowser(uri -> {
                    throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE, "no browser");
                }));
        assertEquals(CloudAuthErrorCode.BROWSER_UNAVAILABLE, exception.code());
        authorization.close();
    }

    @Test
    void tokenEndpointFailureIsClassified() {
        idp.setTokenEndpointStatus(503);
        assertThrows(OidcTokenException.class, this::login);
    }

    @Test
    void discoveryFailureIsClassified() {
        idp.close();
        assertThrows(OidcNetworkException.class, client::startAuthorization);
    }

    @Test
    void stateAndNonceAreFreshForEachFlow() {
        FakeIdpServer.AuthorizeRequest first;
        try (OidcAuthorization authorization = client.startAuthorization()) {
            first = queryAuthorize(authorization);
        }
        FakeIdpServer.AuthorizeRequest second;
        try (OidcAuthorization authorization = client.startAuthorization()) {
            second = queryAuthorize(authorization);
        }
        assertNotEquals(first.state(), second.state());
        assertNotEquals(first.nonce(), second.nonce());
        assertNotEquals(first.codeChallenge(), second.codeChallenge());
    }

    private AuthorizationResult login() {
        try (OidcAuthorization authorization = client.startAuthorization()) {
            authorization.openInBrowser(OidcTestFixtures.autoApproveBrowser());
            return authorization.awaitResult();
        }
    }

    private static FakeIdpServer.AuthorizeRequest queryAuthorize(OidcAuthorization authorization) {
        Map<String, String> query = FakeIdpServer.queryOf(authorization.authorizationUri());
        return new FakeIdpServer.AuthorizeRequest(query.get("response_type"), query.get("client_id"),
                query.get("redirect_uri"), query.get("scope"), query.get("state"), query.get("nonce"),
                query.get("code_challenge"), query.get("code_challenge_method"));
    }

    private static void get(URI uri) {
        try {
            HttpClient.newHttpClient().send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                    .GET().build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception e) {
            throw new IllegalStateException("回调请求失败", e);
        }
    }
}
