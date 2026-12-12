package cloud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import application.cloud.oidc.AccountKeys;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.JwksClient;
import application.cloud.oidc.OidcAuthorization;
import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcProviderMetadata;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudSessionManager;
import application.cloud.session.CloudSessionState;
import cloud.support.InMemoryTokenStore;
import cloud.support.ScriptedBrowser;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * 真实 Keycloak 集成测试（本地环境）。
 *
 * <p>默认跳过；设置 {@code FA_OIDC_IT=1} 且本地 Keycloak 已启动时运行。
 * 若要跑完整登录流程，另需 {@code FA_OIDC_IT_USERNAME}/{@code FA_OIDC_IT_PASSWORD}。</p>
 */
@Tag("integration")
class KeycloakIntegrationTest {

    private static OidcSettings settings;

    @BeforeAll
    static void checkEnvironment() {
        assumeTrue("1".equals(System.getenv("FA_OIDC_IT")), "FA_OIDC_IT != 1，跳过真实 Keycloak 集成测试");
        settings = OidcSettings.fromEnvironment();
        assertNotNull(settings);
    }

    @Test
    void discoveryAndJwksAreReachable() {
        OidcClient client = new OidcClient(settings);
        OidcProviderMetadata metadata = client.metadata();
        assertEquals(settings.issuer().toString(), metadata.issuer().toString());
        assertNotNull(metadata.authorizationEndpoint());
        assertNotNull(metadata.tokenEndpoint());
        assertNotNull(metadata.jwksUri());
        assertTrue(metadata.idTokenSigningAlgs().isEmpty() || metadata.idTokenSigningAlgs().contains("RS256"));

        JwksClient jwksClient = new JwksClient(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10)).build(), Duration.ofSeconds(10), 2);
        JwksClient.JwkSet keys = jwksClient.fetch(metadata.jwksUri());
        assertFalse(keys.keys().isEmpty());
    }

    @Test
    void authorizationUrlContainsPkceStateAndNonce() {
        // 参数构造不需要真实 49213 端口；用空闲端口避免与并行 e2e 代理冲突。
        int freePort = cloud.support.FreePorts.freePort();
        OidcSettings paramSettings = new OidcSettings(settings.issuer(), settings.clientId(),
                java.net.URI.create("http://127.0.0.1:" + freePort + "/callback"),
                java.net.URI.create("http://127.0.0.1:" + freePort + "/logout"),
                settings.scopes(), settings.cloudApiBaseUri(), settings.cloudApiAudience(),
                settings.httpTimeout(), settings.loopbackTimeout(), settings.discoveryMaxAttempts(),
                settings.jwksCacheTtl());
        OidcClient client = new OidcClient(paramSettings);
        try (OidcAuthorization authorization = client.startAuthorization()) {
            Map<String, String> query = params(authorization.authorizationUri().getRawQuery());
            assertEquals("code", query.get("response_type"));
            assertEquals(settings.clientId(), query.get("client_id"));
            assertEquals(paramSettings.redirectUri().toString(), query.get("redirect_uri"));
            assertTrue(query.get("scope").contains("openid"));
            assertEquals("S256", query.get("code_challenge_method"));
            assertNotNull(query.get("code_challenge"));
            assertEquals(43, query.get("code_challenge").length());
            assertNotNull(query.get("state"));
            assertNotNull(query.get("nonce"));
            assertFalse(query.get("state").equals(query.get("nonce")));
        }
    }

    @Test
    void realLoginWithScriptedBrowser() {
        String username = System.getenv("FA_OIDC_IT_USERNAME");
        String password = System.getenv("FA_OIDC_IT_PASSWORD");
        assumeTrue(username != null && !username.isBlank() && password != null && !password.isBlank(),
                "未提供 FA_OIDC_IT_USERNAME/FA_OIDC_IT_PASSWORD，跳过真实登录");
        assumeTrue(portFree(settings.redirectUri().getPort()),
                "loopback 回调端口被并行 e2e 代理占用，跳过真实登录");

        OidcClient client = new OidcClient(settings);
        ScriptedBrowser browser = new ScriptedBrowser(username, password);
        try (OidcAuthorization authorization = client.startAuthorization()) {
            authorization.openInBrowser(browser);
            AuthorizationResult result = authorization.awaitResult();
            assertEquals(settings.issuer().toString(), result.issuer());
            assertNotNull(result.subject());
            assertEquals(AccountKeys.derive(settings.issuer().toString(), result.subject()), result.accountKey());
            assertNotNull(result.tokens().accessToken());
            assertFalse(result.tokens().accessToken().isBlank());
            // 服务端 aud 必须包含 fitnessanalyzer-cloud-api。
            List<String> audience = client.verifyAccessToken(result.tokens().accessToken()).audience();
            assertTrue(audience.contains(settings.cloudApiAudience()));

            // 真实 refresh 轮换 + 撤销 + end_session URL（不打开浏览器）。
            assertNotNull(result.tokens().refreshToken());
            OidcClient.RefreshResult refreshed = client.refresh(result.tokens().refreshToken(),
                    result.tokens().idToken());
            assertNotNull(refreshed.tokens().accessToken());
            assertFalse(refreshed.tokens().accessToken().equals(result.tokens().accessToken()));
            assertNotNull(refreshed.tokens().refreshToken());
            assertTrue(client.verifyAccessToken(refreshed.tokens().accessToken()).audience()
                    .contains(settings.cloudApiAudience()));
            assertTrue(client.revoke(refreshed.tokens().refreshToken()));
            assertNotNull(client.endSessionUri(refreshed.tokens().idToken()));
        }
    }

    @Test
    void realSessionManagerSignsInRefreshesAndSignsOut() {
        String username = System.getenv("FA_OIDC_IT_USERNAME");
        String password = System.getenv("FA_OIDC_IT_PASSWORD");
        assumeTrue(username != null && !username.isBlank() && password != null && !password.isBlank(),
                "未提供 FA_OIDC_IT_USERNAME/FA_OIDC_IT_PASSWORD，跳过真实会话测试");
        assumeTrue(portFree(settings.redirectUri().getPort()),
                "loopback 回调端口被并行 e2e 代理占用，跳过真实会话测试");

        InMemoryTokenStore store = new InMemoryTokenStore();
        CloudSessionManager manager = new CloudSessionManager(settings,
                new OidcClient(settings), store, java.time.Clock.systemUTC());
        var result = manager.signIn(new ScriptedBrowser(username, password));
        assertEquals(CloudSessionState.AUTHENTICATED, manager.snapshot().state());
        assertNotNull(store.snapshot().get(result.accountKey()));
        assertEquals(64, manager.snapshot().accountKey().length());

        // 强制刷新一次，真实 Keycloak 轮换 refresh_token。
        String oldAccess = store.snapshot().get(result.accountKey()).accessToken();
        manager.refresh();
        String newAccess = store.snapshot().get(result.accountKey()).accessToken();
        assertFalse(oldAccess.equals(newAccess));

        var signOut = manager.signOut(false);
        assertTrue(signOut.tokensDeleted());
        assertEquals(CloudSessionState.LOCAL, manager.snapshot().state());
        assertTrue(store.snapshot().isEmpty());
    }

    @Test
    void realRegistrationFlowWhenExplicitlyEnabled() {
        assumeTrue("1".equals(System.getenv("FA_OIDC_IT_REGISTER")),
                "未设置 FA_OIDC_IT_REGISTER=1，跳过真实注册流程");
        assumeTrue(portFree(settings.redirectUri().getPort()),
                "loopback 回调端口被占用，跳过真实注册流程");
        String suffix = Long.toString(System.currentTimeMillis());
        String email = "oidc.it." + suffix + "@fitnessanalyzer.example";
        String username = "oidc.it." + suffix;
        ScriptedBrowser browser = new ScriptedBrowser(username, "RegTest!2345", email, "Oidc", "Integration");
        OidcClient client = new OidcClient(settings);
        try (OidcAuthorization authorization = client.startAuthorization()) {
            browser.register(authorization.authorizationUri());
            AuthorizationResult result = authorization.awaitResult();
            assertEquals(settings.issuer().toString(), result.issuer());
            assertNotNull(result.subject());
            assertEquals(email, result.email());
        }
    }

    private static boolean portFree(int port) {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(port, 1,
                java.net.InetAddress.getByAddress(new byte[]{127, 0, 0, 1}))) {
            socket.setReuseAddress(true);
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static Map<String, String> params(String rawQuery) {
        return cloud.support.FakeIdpServer.queryOf(java.net.URI.create("http://x/?" + (rawQuery == null ? "" : rawQuery)));
    }
}
