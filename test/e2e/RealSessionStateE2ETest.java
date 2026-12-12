package e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import application.cloud.CloudTokens;
import application.cloud.api.CloudApiErrorCode;
import application.cloud.api.CloudApiResult;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.CloudAuthException;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudSessionManager;
import application.cloud.session.CloudSessionState;
import cloud.support.InMemoryTokenStore;
import e2e.support.E2EContext;
import e2e.support.LocalWorkspaceFixture;
import e2e.support.RealBrowserLauncher;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

/**
 * 3.4-C 会话状态机（不依赖 Cloud Server V2）：
 * refresh 被 IdP 拒绝 → EXPIRED 且删除令牌；IdP/Cloud API 不可达 → OFFLINE_SESSION 且本地训练/
 * 照片/Agent 记忆/草稿仍可读。使用真实 Keycloak 签发/校验的令牌，不 mock IdP。
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RealSessionStateE2ETest {

    private static final String USER_A = env("FA_E2E_USER_A", "fa.test.a@fitnessanalyzer.example");
    private static final String PASSWORD_A = env("FA_E2E_PASSWORD_A", "FaTestA!2345");

    private static E2EContext ctx;
    private static AuthorizationResult login;

    @BeforeAll
    static void requireRealEnvironment() {
        assumeTrue("1".equals(System.getenv("FA_E2E")), "FA_E2E != 1，跳过真实会话状态验收");
        ctx = E2EContext.get();
        AtomicReference<AuthorizationResult> result = new AtomicReference<>();
        AtomicReference<RealBrowserLauncher> launcher = new AtomicReference<>();
        E2EContext.retryPortUnavailable(() -> {
            RealBrowserLauncher current = new RealBrowserLauncher(USER_A, PASSWORD_A, "session-state");
            launcher.set(current);
            CloudSessionManager manager = CloudSessionManager.configured(ctx.settings, new InMemoryTokenStore());
            result.set(manager.signIn(current));
            return manager;
        });
        login = result.get();
        assertNotNull(login, "真实浏览器登录必须返回授权结果");
        assertTrue(launcher.get().run().ok(), "真实浏览器登录必须成功");
    }

    @Test
    @Order(1)
    @DisplayName("refresh 被 IdP 拒绝 → EXPIRED，删除令牌并拒绝 API 取令牌")
    void invalidRefreshMovesSessionToExpired() {
        InMemoryTokenStore store = new InMemoryTokenStore();
        CloudTokens tampered = new CloudTokens(login.tokens().accessToken(),
                "invalid-refresh-" + UUID.randomUUID(), login.tokens().idToken(), "Bearer",
                login.tokens().expiresAtEpochSeconds(), login.tokens().scope());
        store.save(login.accountKey(), tampered);
        CloudSessionManager manager = CloudSessionManager.configured(ctx.settings, store);
        manager.restore(login.accountKey());
        assertEquals(CloudSessionState.AUTHENTICATED, manager.state());

        assertThrows(CloudAuthException.class, manager::refreshNow,
                "refresh_token 被拒绝时刷新必须失败");
        assertEquals(CloudSessionState.EXPIRED, manager.state(), "刷新失败必须进入 EXPIRED");
        assertFalse(manager.snapshot().hasRefreshToken(), "EXPIRED 后不得保留 refresh_token");
        CloudAuthException notAuthenticated = assertThrows(CloudAuthException.class,
                () -> manager.acquire(false));
        assertEquals(CloudAuthErrorCode.NOT_AUTHENTICATED, notAuthenticated.code());
        E2EContext.evidence("session-expired", "refreshRejected=invalid_grant state=EXPIRED "
                + "refreshTokenDeleted=true acquire=NOT_AUTHENTICATED maskedUser="
                + E2EContext.maskedEmail(USER_A));
    }

    @Test
    @Order(2)
    @DisplayName("IdP/Cloud API 不可达 → OFFLINE_SESSION；本地训练/照片/记忆/草稿仍可读")
    void offlineSessionKeepsLocalDataReadable(@TempDir Path tempDir) {
        OidcSettings offlineSettings = new OidcSettings(
                URI.create("http://127.0.0.1:59998/realms/fitnessanalyzer"),
                ctx.settings.clientId(), ctx.settings.redirectUri(), ctx.settings.postLogoutRedirectUri(),
                ctx.settings.scopes(), URI.create("http://127.0.0.1:59999"),
                ctx.settings.cloudApiAudience(), Duration.ofSeconds(3), Duration.ofSeconds(30), 1,
                Duration.ofSeconds(60));
        InMemoryTokenStore store = new InMemoryTokenStore();
        store.save(login.accountKey(), login.tokens());
        CloudSessionManager manager = CloudSessionManager.configured(offlineSettings, store);
        manager.restore(login.accountKey());
        assertEquals(CloudSessionState.OFFLINE_SESSION, manager.state(),
                "IdP 不可达时必须进入 OFFLINE_SESSION");
        assertTrue(manager.snapshot().hasRefreshToken(), "离线状态必须保留 refresh_token 以便恢复");
        CloudApiResult<?> call = manager.cloudApiClient().account();
        assertTrue(call.isFailure(), "Cloud API 不可达时必须返回失败结果");
        assertEquals(CloudApiErrorCode.NETWORK_ERROR, call.error().code());
        assertEquals(CloudSessionState.OFFLINE_SESSION, manager.state());

        try (LocalWorkspaceFixture fixture = LocalWorkspaceFixture.create(tempDir)) {
            assertNotNull(fixture.readTraining("A"), "离线时本地训练记录必须可读");
            assertEquals("photo-A", fixture.readPhoto("A"), "离线时本地照片必须可读");
            assertEquals("记忆-A", fixture.readMemory("A"), "离线时 Agent 记忆必须可读");
            assertEquals("ADD_SET", fixture.readProposalKind("A"), "离线时提案必须可读");
            assertTrue(fixture.readDraftTag("A").contains("A"), "离线时草稿必须可读");
        }
        E2EContext.evidence("session-offline", "idpUnreachable=OFFLINE_SESSION refreshKept=true "
                + "cloudApi=NETWORK_ERROR localTraining/photo/memory/proposal/draft=readable");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
