package e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import application.cloud.CloudTokens;
import application.cloud.oidc.AuthorizationResult;
import application.cloud.oidc.JwksClient;
import application.cloud.oidc.OidcProviderMetadata;
import application.cloud.session.CloudSessionManager;
import application.cloud.session.CloudSessionSnapshot;
import application.cloud.session.CloudSessionState;
import cloud.support.InMemoryTokenStore;
import e2e.support.E2EContext;
import e2e.support.RealBrowserLauncher;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * 3.4-C P0：真实系统浏览器（外部 Chrome/Edge 进程）完成真实 Keycloak 授权码 + PKCE 登录。
 *
 * <p>禁止 mock IdP：令牌由本机 Keycloak 8180 通过授权码签发，并复用生产 JwtVerifier 校验
 * issuer/audience/签名/有效期/nonce。浏览器由 Node + playwright-core 通过 CDP 驱动真实的
 * Chrome/Edge 可执行文件；Java 侧在登录过程中观察 node 的真实浏览器子进程（PID/命令行）。
 * 运行条件 {@code FA_E2E=1}。</p>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RealBrowserIdentityE2ETest {

    private static final String USER_A = env("FA_E2E_USER_A", "fa.test.a@fitnessanalyzer.example");
    private static final String PASSWORD_A = env("FA_E2E_PASSWORD_A", "FaTestA!2345");
    private static final String USER_B = env("FA_E2E_USER_B", "fa.test.b@fitnessanalyzer.example");
    private static final String PASSWORD_B = env("FA_E2E_PASSWORD_B", "FaTestB!2345");

    private static E2EContext ctx;
    private static String accountKeyA;

    @BeforeAll
    static void requireEnvironment() {
        assumeTrue("1".equals(System.getenv("FA_E2E")), "FA_E2E != 1，跳过真实浏览器端到端验收");
        ctx = E2EContext.get();
        E2EContext.evidence("env", "issuer=" + ctx.settings.issuer()
                + " browserDriver=external-chrome-edge-cdp"
                + " userA=" + E2EContext.maskedEmail(USER_A)
                + " userB=" + E2EContext.maskedEmail(USER_B));
    }

    @Test
    @Order(1)
    @DisplayName("真实 Keycloak discovery/JWKS 来自 8180（非 mock）")
    void realKeycloakIsNotMocked() {
        OidcProviderMetadata metadata = ctx.oidc.metadata();
        assertEquals(ctx.settings.issuer().toString(), metadata.issuer().toString());
        assertEquals("127.0.0.1", metadata.authorizationEndpoint().getHost());
        assertEquals(8180, metadata.authorizationEndpoint().getPort());
        JwksClient jwks = new JwksClient(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10)).build(), Duration.ofSeconds(10), 2);
        JwksClient.JwkSet keys = jwks.fetch(metadata.jwksUri());
        assertFalse(keys.keys().isEmpty(), "真实 Keycloak JWKS 必须非空");
        E2EContext.evidence("discovery", "issuer=" + metadata.issuer() + " authorizationHost="
                + metadata.authorizationEndpoint().getHost() + ":" + metadata.authorizationEndpoint().getPort()
                + " jwksKeys=" + keys.keys().size());
    }

    @Test
    @Order(2)
    @DisplayName("账号 A：外部真实 Chrome 打开 Keycloak 登录页→填表→loopback 回调→AUTHENTICATED")
    void accountASignsInThroughRealBrowser() {
        InMemoryTokenStore store = new InMemoryTokenStore();
        RealBrowserLauncher launcher = new RealBrowserLauncher(USER_A, PASSWORD_A, "account-a");
        AtomicReference<AuthorizationResult> resultRef = new AtomicReference<>();
        CloudSessionManager session = E2EContext.retryPortUnavailable(() -> {
            CloudSessionManager manager = CloudSessionManager.configured(ctx.settings, store);
            resultRef.set(manager.signIn(launcher));
            return manager;
        });
        AuthorizationResult result = resultRef.get();
        assertNotNull(result, "真实浏览器登录必须返回授权结果");

        CloudSessionSnapshot snapshot = session.snapshot();
        assertEquals(CloudSessionState.AUTHENTICATED, snapshot.state());
        assertEquals(ctx.settings.issuer().toString(), result.issuer());
        assertEquals(result.accountKey(), snapshot.accountKey());
        assertEquals(USER_A, result.email(), "ID Token email 必须等于账号 A");
        assertTrue(snapshot.hasRefreshToken(), "登录后必须持有 refresh_token");
        assertTrue(result.subject() != null && !result.subject().isBlank(), "真实 Keycloak subject 非空");
        assertBrowserEvidence(launcher.run(), "A");

        CloudTokens tokens = store.load(result.accountKey())
                .orElseThrow(() -> new IllegalStateException("TokenStore 缺少账号 A 的令牌"));
        var access = ctx.oidc.verifyAccessToken(tokens.accessToken());
        assertTrue(access.audience().contains(ctx.settings.cloudApiAudience()),
                "access token aud 必须含 " + ctx.settings.cloudApiAudience());
        assertEquals(ctx.settings.clientId(), access.authorizedParty(), "azp 必须是桌面 public client");
        assertEquals(result.subject(), access.subject(), "ID token 与 access token 的 sub 必须一致");

        accountKeyA = result.accountKey();
        E2EContext.evidence("signin-A", "state=AUTHENTICATED accountKeyDerived=true emailVerified=true"
                + " audContainsCloud=" + access.audience().contains(ctx.settings.cloudApiAudience())
                + " azpMatch=true hasRefresh=true user=" + E2EContext.maskedEmail(USER_A));
    }

    @Test
    @Order(3)
    @DisplayName("账号 B：第二个独立真实浏览器会话；A/B 账号键不同且互不覆盖")
    void accountBSignsInWithSecondRealBrowser() {
        assumeTrue(accountKeyA != null, "账号 A 必须先完成真实浏览器登录");
        InMemoryTokenStore store = new InMemoryTokenStore();
        RealBrowserLauncher launcher = new RealBrowserLauncher(USER_B, PASSWORD_B, "account-b");
        AtomicReference<AuthorizationResult> resultRef = new AtomicReference<>();
        CloudSessionManager session = E2EContext.retryPortUnavailable(() -> {
            CloudSessionManager manager = CloudSessionManager.configured(ctx.settings, store);
            resultRef.set(manager.signIn(launcher));
            return manager;
        });
        AuthorizationResult result = resultRef.get();
        assertNotNull(result);

        CloudSessionSnapshot snapshot = session.snapshot();
        assertEquals(CloudSessionState.AUTHENTICATED, snapshot.state());
        assertEquals(USER_B, result.email(), "ID Token email 必须等于账号 B");
        assertNotEquals(accountKeyA, result.accountKey(), "A/B 必须映射到不同云账号键");
        assertBrowserEvidence(launcher.run(), "B");

        E2EContext.evidence("signin-B", "state=AUTHENTICATED separateAccount=true accountKeyDiffers=true"
                + " user=" + E2EContext.maskedEmail(USER_B));
    }

    private static void assertBrowserEvidence(RealBrowserLauncher.Run run, String accountLabel) {
        assertNotNull(run, "必须记录真实浏览器运行证据");
        assertTrue(run.ok(), "真实浏览器登录必须成功：" + run.error());
        assertTrue(run.browserLaunched(), "必须启动真实浏览器进程");
        assertTrue(run.devtoolsReady(), "真实浏览器必须通过 CDP 暴露 DevTools");
        assertTrue(run.loginPageLoaded(), "必须加载真实 Keycloak 登录页");
        assertTrue(run.loginSubmitted(), "必须提交真实登录表单");
        assertTrue(run.callbackReached(), "真实浏览器必须到达 loopback 回调");
        assertTrue(run.externalProcessObserved(), "Java 必须观察到外部浏览器进程（非内嵌 WebView）");
        assertTrue(run.observedPid() > 0L, "观察到的浏览器 PID 必须为正");
        String lowerCommand = run.observedCommand().toLowerCase(Locale.ROOT);
        assertTrue(lowerCommand.contains("chrome.exe") || lowerCommand.contains("msedge.exe"),
                "观察到的进程必须是 Chrome/Edge 可执行文件");
        String exe = run.executablePath().toLowerCase(Locale.ROOT);
        assertTrue(exe.endsWith("chrome.exe") || exe.endsWith("msedge.exe"),
                "浏览器可执行文件必须是系统 Chrome/Edge：" + run.executablePath());
        assertTrue(Files.isRegularFile(java.nio.file.Path.of(run.executablePath())),
                "浏览器可执行文件必须真实存在");
        String product = run.product() == null ? "" : run.product().toLowerCase(Locale.ROOT);
        assertTrue(product.contains("chrome") || product.contains("edge")
                        || run.product().matches(".*\\d+\\.\\d+\\.\\d+\\.\\d+.*"),
                "CDP 报告的浏览器类型必须是 Chrome/Edge：" + run.product());
        assertNotNull(run.finalUrl(), "必须记录脱敏后的回调地址");
        assertTrue(run.finalUrl().startsWith("http://127.0.0.1:49213/callback"),
                "必须回调本机 loopback：" + run.finalUrl());
        assertNotNull(run.loginScreenshot(), "必须保留 Keycloak 登录页截图");
        assertNotNull(run.callbackScreenshot(), "必须保留回调完成截图");
        assertTrue(sizeOf(run.loginScreenshot()) > 1000L, "登录页截图必须非空");
        assertTrue(sizeOf(run.callbackScreenshot()) > 500L, "回调截图必须非空");
        E2EContext.evidence("browser-" + accountLabel, run.summary());
    }

    private static long sizeOf(java.nio.file.Path path) {
        try {
            return Files.size(path);
        } catch (java.io.IOException e) {
            return -1L;
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
