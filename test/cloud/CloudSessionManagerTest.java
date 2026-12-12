package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.CloudTokens;
import application.cloud.api.CloudApiClient;
import application.cloud.oidc.AccountKeys;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.CloudAuthException;
import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcConfigurationException;
import application.cloud.oidc.OidcNetworkException;
import application.cloud.oidc.OidcSettings;
import application.cloud.oidc.OidcTokenException;
import application.cloud.session.CloudSessionException;
import application.cloud.session.CloudSessionManager;
import application.cloud.session.CloudSessionSnapshot;
import application.cloud.session.CloudSessionState;
import application.cloud.session.SignOutResult;
import cloud.support.FakeIdpServer;
import cloud.support.InMemoryTokenStore;
import cloud.support.OidcTestFixtures;
import java.net.http.HttpClient;
import java.time.Clock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CloudSessionManagerTest {

    private FakeIdpServer idp;
    private OidcSettings settings;
    private InMemoryTokenStore store;
    private CloudSessionManager manager;

    @BeforeEach
    void setUp() {
        idp = FakeIdpServer.start();
        settings = OidcTestFixtures.settingsFor(idp);
        store = new InMemoryTokenStore();
        manager = newManager();
    }

    @AfterEach
    void tearDown() {
        idp.close();
    }

    @Test
    void signInPersistsTokensOnlyThroughStoreAndExposesRedactedSnapshot() {
        AuthorizationResult result = signIn();
        CloudTokens saved = store.snapshot().get(result.accountKey());
        assertNotNull(saved);
        assertEquals(result.tokens().accessToken(), saved.accessToken());
        assertEquals(1, store.saveCount());

        CloudSessionSnapshot snapshot = manager.snapshot();
        assertEquals(CloudSessionState.AUTHENTICATED, snapshot.state());
        assertEquals("user-123", snapshot.subject());
        assertEquals("test@example.test", snapshot.email());
        assertEquals("Test User", snapshot.displayName());
        assertEquals(AccountKeys.derive(idp.issuer(), "user-123"), snapshot.accountKey());
        assertTrue(snapshot.hasRefreshToken());
        assertTrue(snapshot.expiresAtEpochSeconds() > 0);
        assertNull(snapshot.lastErrorCode());
        assertFalse(snapshot.toString().contains(saved.accessToken()));
        assertFalse(snapshot.toString().contains(saved.refreshToken()));
        assertFalse(snapshot.toString().contains(saved.idToken()));
    }

    @Test
    void restoreLoadsStoredTokensAndVerifiesThem() {
        AuthorizationResult result = signIn();
        CloudSessionManager restored = newManager();
        restored.restore(result.accountKey());
        assertEquals(CloudSessionState.AUTHENTICATED, restored.snapshot().state());
        assertEquals("user-123", restored.snapshot().subject());
        assertTrue(store.loadCount() >= 1);
    }

    @Test
    void acquireReturnsCachedTokenUntilExpiryOrForcedRefresh() {
        signIn();
        CloudApiClient.Lease first = manager.acquire(false);
        CloudApiClient.Lease second = manager.acquire(false);
        assertEquals(first.accessToken(), second.accessToken());
        assertEquals(1, store.saveCount());

        CloudApiClient.Lease refreshed = manager.acquire(true);
        assertNotEquals(first.accessToken(), refreshed.accessToken());
        assertEquals(2, store.saveCount());
        CloudTokens stored = store.snapshot().values().iterator().next();
        assertEquals(refreshed.accessToken(), stored.accessToken());
        assertNotNull(first.accountKey());
        assertTrue(idp.tokenRequestsList().stream()
                .anyMatch(request -> "refresh_token".equals(request.grantType())));
    }

    @Test
    void refreshInvalidGrantExpiresSessionAndDeletesTokens() {
        signIn();
        idp.setRefreshInvalidGrant(true);
        OidcTokenException exception = assertThrows(OidcTokenException.class, () -> manager.acquire(true));
        assertEquals(OidcTokenException.Reason.INVALID_GRANT, exception.reason());
        assertEquals(CloudSessionState.EXPIRED, manager.snapshot().state());
        assertEquals(0, store.snapshot().size());
        assertFalse(manager.snapshot().hasRefreshToken());
        assertEquals(CloudAuthErrorCode.INVALID_GRANT.name(), manager.snapshot().lastErrorCode());
    }

    @Test
    void refreshNetworkFailureMarksServiceUnavailableButKeepsLocalTokens() {
        signIn();
        idp.close();
        assertThrows(OidcNetworkException.class, () -> manager.acquire(true));
        assertEquals(CloudSessionState.SERVICE_UNAVAILABLE, manager.snapshot().state());
        assertEquals(1, store.snapshot().size());
        assertNotNull(store.snapshot().values().iterator().next().refreshToken());
    }

    @Test
    void restoreWhileIdpUnavailableBecomesOfflineSession() {
        AuthorizationResult result = signIn();
        idp.close();
        CloudSessionManager restored = newManager();
        restored.restore(result.accountKey());
        assertEquals(CloudSessionState.OFFLINE_SESSION, restored.snapshot().state());
        assertEquals(CloudAuthErrorCode.NETWORK.name(), restored.snapshot().lastErrorCode());
    }

    @Test
    void signOutRevokesAndDeletesTokens() {
        AuthorizationResult result = signIn();
        String refreshToken = store.snapshot().get(result.accountKey()).refreshToken();
        SignOutResult signOut = manager.signOut(false);
        assertTrue(signOut.tokensDeleted());
        assertTrue(signOut.revoked());
        assertFalse(signOut.endSessionOpened());
        assertNull(signOut.errorCode());
        assertEquals(1, idp.revocationRequests());
        assertTrue(idp.revokedTokens().contains(refreshToken));
        assertEquals(0, store.snapshot().size());
        assertEquals(CloudSessionState.LOCAL, manager.snapshot().state());
        assertFalse(manager.snapshot().hasSession());
    }

    @Test
    void signOutStillDeletesLocalTokensWhenIdpUnavailable() {
        signIn();
        idp.close();
        SignOutResult signOut = manager.signOut(false);
        assertTrue(signOut.tokensDeleted());
        assertFalse(signOut.revoked());
        assertEquals(CloudAuthErrorCode.NETWORK.name(), signOut.errorCode());
        assertEquals(CloudSessionState.LOCAL, manager.snapshot().state());
        assertEquals(0, store.snapshot().size());
    }

    @Test
    void refreshWithoutRefreshTokenExpiresSession() {
        AuthorizationResult result = signIn();
        CloudTokens original = store.snapshot().get(result.accountKey());
        store.save(result.accountKey(), new CloudTokens(original.accessToken(), null, original.idToken(),
                "Bearer", original.expiresAtEpochSeconds(), original.scope()));
        manager.restore(result.accountKey());
        assertEquals(CloudSessionState.AUTHENTICATED, manager.snapshot().state());
        assertThrows(CloudSessionException.class, () -> manager.acquire(true));
        assertEquals(CloudSessionState.EXPIRED, manager.snapshot().state());
        assertEquals(0, store.snapshot().size());
    }

    @Test
    void unavailableStoreFailsSignInWithoutOpeningBrowser() {
        store.setAvailable(false);
        CloudAuthException exception = assertThrows(CloudAuthException.class, this::signIn);
        assertEquals(CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE, exception.code());
        assertEquals(CloudSessionState.SERVICE_UNAVAILABLE, manager.snapshot().state());
        assertEquals(CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE.name(), manager.snapshot().lastErrorCode());
        assertEquals(0, idp.authorizeRequests().size());
    }

    @Test
    void signInTimeoutRecordsServiceUnavailableState() {
        OidcSettings shortTimeout = new OidcSettings(settings.issuer(), settings.clientId(),
                settings.redirectUri(), settings.postLogoutRedirectUri(),
                java.util.List.of("openid", "profile", "email"), settings.cloudApiBaseUri(),
                settings.cloudApiAudience(), java.time.Duration.ofSeconds(2),
                java.time.Duration.ofMillis(250), 2, java.time.Duration.ofMinutes(5));
        CloudSessionManager shortManager = new CloudSessionManager(shortTimeout,
                new OidcClient(shortTimeout, HttpClient.newHttpClient(), Clock.systemUTC()),
                store, Clock.systemUTC());
        assertThrows(application.cloud.oidc.OidcTimeoutException.class,
                () -> shortManager.signIn(OidcTestFixtures.noopBrowser()));
        assertEquals(CloudSessionState.SERVICE_UNAVAILABLE, shortManager.snapshot().state());
        assertEquals(CloudAuthErrorCode.TIMEOUT.name(), shortManager.snapshot().lastErrorCode());
    }

    @Test
    void cloudApiNetworkUnavailableMarksOfflineWithoutDeletingTokens() {
        signIn();
        manager.onCloudUnavailable(application.cloud.api.CloudApiErrorCode.NETWORK_ERROR);
        assertEquals(CloudSessionState.OFFLINE_SESSION, manager.snapshot().state());
        assertEquals(1, store.snapshot().size());
        manager.onCloudUnavailable(application.cloud.api.CloudApiErrorCode.SERVICE_UNAVAILABLE);
        assertEquals(CloudSessionState.SERVICE_UNAVAILABLE, manager.snapshot().state());
    }

    @Test
    void storeSaveFailureFailsClosed() {
        store.setSaveFailure(new RuntimeException("disk full"));
        CloudAuthException exception = assertThrows(CloudAuthException.class, this::signIn);
        assertEquals(CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE, exception.code());
        assertEquals(CloudSessionState.SERVICE_UNAVAILABLE, manager.snapshot().state());
        assertEquals(0, store.snapshot().size());
    }

    @Test
    void signOutReportsStoreFailureInsteadOfSilentlyKeepingTokens() {
        signIn();
        store.setDeleteFailure(new RuntimeException("store locked"));
        SignOutResult signOut = manager.signOut(false);
        assertFalse(signOut.tokensDeleted());
        assertEquals(CloudSessionState.LOCAL, manager.snapshot().state());
        assertEquals(CloudAuthErrorCode.TOKEN_STORE_UNAVAILABLE.name(), signOut.errorCode());
        assertEquals(1, store.snapshot().size());
    }

    @Test
    void localOnlyManagerStaysLocalAndRejectsSignIn() {
        CloudSessionManager local = CloudSessionManager.localOnly(store);
        assertEquals(CloudSessionState.LOCAL, local.snapshot().state());
        assertThrows(OidcConfigurationException.class, local::signIn);
        assertThrows(OidcConfigurationException.class, () -> local.acquire(false));
    }

    private AuthorizationResult signIn() {
        return manager.signIn(OidcTestFixtures.autoApproveBrowser());
    }

    private CloudSessionManager newManager() {
        return new CloudSessionManager(settings,
                new OidcClient(settings, HttpClient.newHttpClient(), Clock.systemUTC()),
                store, Clock.systemUTC());
    }
}
