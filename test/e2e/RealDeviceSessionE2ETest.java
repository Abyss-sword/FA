package e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import cloud.support.InMemoryTokenStore;
import e2e.support.CloudHttp;
import e2e.support.E2EContext;
import e2e.support.LocalWorkspaceFixture;
import e2e.support.RealBrowserLauncher;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

/**
 * 3.4-C 同账号多设备与真实撤销：两个独立真实浏览器会话 → 两个 Keycloak sid/DeviceSession；
 * 撤销 A1 只终止 A1（refresh invalid_grant、API 403），A2 仍 200；重复撤销幂等；
 * 并发撤销/刷新互不串；撤销后进入 EXPIRED，IdP/Cloud 不可达时进入 OFFLINE 且本地数据可读。
 *
 * <p>要求 {@code FA_E2E=1} 且 Cloud Server 已部署 3.4-C V2；否则整类跳过。</p>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RealDeviceSessionE2ETest {

    private static final String USER_A = env("FA_E2E_USER_A", "fa.test.a@fitnessanalyzer.example");
    private static final String PASSWORD_A = env("FA_E2E_PASSWORD_A", "FaTestA!2345");
    private static final String CLOUD = System.getenv().getOrDefault("FA_CLOUD_API_BASE_URI", "http://127.0.0.1:8081");

    private static E2EContext ctx;
    private static CloudHttp http;
    private static Login loginA1;
    private static Login loginA2;
    private static String workspaceId;
    private static String deviceKey1;
    private static String deviceKey2;
    private static String deviceId1;
    private static String deviceId2;
    private static String sessionId1;
    private static String sessionId2;
    private static String accessA1;
    private static String refreshA1;
    private static String accessA2;
    private static String refreshA2;

    @BeforeAll
    static void requireRealEnvironment() {
        assumeTrue("1".equals(System.getenv("FA_E2E")), "FA_E2E != 1，跳过真实设备会话验收");
        ctx = E2EContext.get();
        http = new CloudHttp();
        assumeTrue(cloudHealth(), "Cloud Server 8081 不可用，跳过设备会话验收");

        loginA1 = browserLogin("device-session-a1");
        accessA1 = loginA1.auth().tokens().accessToken();
        refreshA1 = loginA1.auth().tokens().refreshToken();
        String clientWorkspaceId = "e2e-c-dev-" + UUID.randomUUID().toString().substring(0, 8);
        CloudHttp.Response workspace = http.post(CLOUD, "/v1/workspaces", accessA1, null,
                "{\"clientWorkspaceId\":\"" + clientWorkspaceId + "\",\"displayName\":\"E2E 设备会话工作区\","
                        + "\"schemaVersion\":1}");
        assertTrue(workspace.status() == 201 || workspace.status() == 200,
                "工作区登记失败，HTTP " + workspace.status());
        workspaceId = String.valueOf(workspace.jsonObject().get("id"));

        deviceKey1 = UUID.randomUUID().toString();
        CloudHttp.Response device1 = registerDevice(loginA1.auth(), deviceKey1, "E2E 设备 A1");
        if (!(device1.body().contains("deviceKey") && device1.body().contains("sessionId"))) {
            E2EContext.evidence("cloud-v2", "not-deployed: device registration response has no"
                    + " deviceKey/sessionId; skip device-session acceptance until 8081 is restarted");
        }
        assumeTrue(device1.body().contains("deviceKey") && device1.body().contains("sessionId"),
                "Cloud Server 8081 仍是旧版（无 DeviceSession），跳过 3.4-C 设备会话验收；"
                        + "请在 device-session 部署新 jar 后重跑");
        assertEquals(201, device1.status(), "A1 设备登记必须 201");
        Map<String, Object> body1 = device1.jsonObject();
        deviceId1 = String.valueOf(body1.get("deviceId"));
        sessionId1 = String.valueOf(body1.get("sessionId"));
        assertNotNull(deviceId1);
        assertNotNull(sessionId1);

        loginA2 = browserLogin("device-session-a2");
        accessA2 = loginA2.auth().tokens().accessToken();
        refreshA2 = loginA2.auth().tokens().refreshToken();
        assertNotEquals(accessA1, accessA2, "两个独立登录必须产生不同令牌");
        deviceKey2 = UUID.randomUUID().toString();
        CloudHttp.Response device2 = registerDevice(loginA2.auth(), deviceKey2, "E2E 设备 A2");
        assertEquals(201, device2.status(), "A2 设备登记必须 201（同账号第二个登录）");
        Map<String, Object> body2 = device2.jsonObject();
        deviceId2 = String.valueOf(body2.get("deviceId"));
        sessionId2 = String.valueOf(body2.get("sessionId"));
        assertNotEquals(deviceId1, deviceId2, "两个独立设备必须有不同的稳定 deviceId");
        assertNotEquals(sessionId1, sessionId2, "两个独立登录必须登记两个不同 sid 的 DeviceSession");
        E2EContext.evidence("device-setup", "account=" + E2EContext.maskedEmail(USER_A)
                + " workspace=" + workspaceId + " device1=" + deviceId1 + " device2=" + deviceId2
                + " distinctSessions=true");
    }

    @Test
    @Order(1)
    @DisplayName("同一账号两个独立登录（两个 sid）登记的 DeviceSession 均可用")
    void bothRealSessionsAreAuthorized() {
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/devices",
                accessA1, deviceKey1).status(), "A1 设备会话必须可用");
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/devices",
                accessA2, deviceKey2).status(), "A2 设备会话必须可用");
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + workspaceId,
                accessA1, deviceKey1).status(), "A1 读取工作区必须 200");
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/entitlements",
                accessA2, deviceKey2).status(), "A2 读取权益必须 200");
        List<Map<String, Object>> devices = deviceList(loginA2.auth(), deviceKey2);
        assertTrue(devices.stream().anyMatch(d -> deviceId1.equals(String.valueOf(d.get("id")))),
                "设备列表必须包含 A1");
        assertTrue(devices.stream().anyMatch(d -> deviceId2.equals(String.valueOf(d.get("id")))),
                "设备列表必须包含 A2");
        E2EContext.evidence("device-two-sessions", "A1.get=200 A2.get=200 A1.workspace=200 "
                + "A2.entitlements=200 deviceCount=" + devices.size());
    }

    @Test
    @Order(2)
    @DisplayName("撤销 A1：A1 refresh invalid_grant + API 403；A2 仍 200；重复撤销幂等")
    void revokingA1TerminatesOnlyA1() {
        assertEquals(204, http.delete(CLOUD, "/v1/workspaces/" + workspaceId + "/devices/" + deviceId1,
                accessA2, null).status(), "撤销 A1 必须 204");

        assertEquals(403, http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/devices",
                accessA1, deviceKey1).status(), "撤销后 A1 的 API 必须 403");
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/devices",
                accessA2, deviceKey2).status(), "A2 不受 A1 撤销影响，必须仍 200");

        CloudHttp.Refreshed a1 = http.refresh(ctx.settings.issuer(), ctx.settings.clientId(), refreshA1);
        assertEquals(400, a1.status(), "撤销后 A1 refresh_token 必须被 Keycloak 拒绝");
        assertEquals("invalid_grant", a1.errorCode(), "A1 refresh 错误必须为 invalid_grant");
        CloudHttp.Refreshed a2 = http.refresh(ctx.settings.issuer(), ctx.settings.clientId(), refreshA2);
        assertEquals(200, a2.status(), "A2 refresh_token 必须仍然有效");
        assertFalse(a2.accessToken().isBlank());
        accessA2 = a2.accessToken();
        refreshA2 = a2.refreshToken();

        List<Map<String, Object>> devices = deviceList(loginA2.auth(), deviceKey2);
        assertTrue(devices.stream().anyMatch(d -> deviceId1.equals(String.valueOf(d.get("id")))
                && "REVOKED".equals(String.valueOf(d.get("state")))), "A1 设备必须为 REVOKED");
        assertTrue(devices.stream().anyMatch(d -> deviceId2.equals(String.valueOf(d.get("id")))
                && "ACTIVE".equals(String.valueOf(d.get("state")))), "A2 设备必须仍 ACTIVE");

        assertEquals(204, http.delete(CLOUD, "/v1/workspaces/" + workspaceId + "/devices/" + deviceId1,
                accessA2, null).status(), "重复撤销必须幂等 204");
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/devices",
                accessA2, deviceKey2).status(), "重复撤销后 A2 仍可用");
        E2EContext.evidence("device-revoke", "A1.revoke=204 A1.api=403 A1.refresh=400/invalid_grant "
                + "A2.api=200 A2.refresh=200 A1.state=REVOKED A2.state=ACTIVE repeatRevoke=204");
    }

    @Test
    @Order(3)
    @DisplayName("并发撤销/刷新互不串：2 线程 × 多次断言，A1 保持撤销、A2 保持可用")
    void concurrentRevokeAndRefreshDoNotCross() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<List<Integer>> revokes = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                List<Integer> statuses = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    statuses.add(http.delete(CLOUD, "/v1/workspaces/" + workspaceId + "/devices/" + deviceId1,
                            accessA2, null).status());
                }
                return statuses;
            });
            AtomicReference<String> rotatingRefresh = new AtomicReference<>(refreshA2);
            AtomicReference<String> rotatingAccess = new AtomicReference<>(accessA2);
            Future<List<Integer>> refreshes = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                List<Integer> statuses = new ArrayList<>();
                for (int i = 0; i < 5; i++) {
                    CloudHttp.Refreshed refreshed = http.refresh(ctx.settings.issuer(),
                            ctx.settings.clientId(), rotatingRefresh.get());
                    statuses.add(refreshed.status());
                    if (refreshed.status() == 200) {
                        rotatingRefresh.set(refreshed.refreshToken());
                        rotatingAccess.set(refreshed.accessToken());
                    }
                }
                return statuses;
            });
            start.countDown();
            List<Integer> revokeStatuses = revokes.get(60, TimeUnit.SECONDS);
            List<Integer> refreshStatuses = refreshes.get(60, TimeUnit.SECONDS);
            accessA2 = rotatingAccess.get();
            refreshA2 = rotatingRefresh.get();
            assertEquals(List.of(204, 204, 204, 204, 204), revokeStatuses, "并发重复撤销必须全部幂等 204");
            assertEquals(List.of(200, 200, 200, 200, 200), refreshStatuses, "A2 并发刷新必须全部 200");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(403, http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/devices",
                accessA1, deviceKey1).status(), "并发后 A1 仍然 403");
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/devices",
                accessA2, deviceKey2).status(), "并发后 A2 仍然 200");
        CloudHttp.Refreshed a1 = http.refresh(ctx.settings.issuer(), ctx.settings.clientId(), refreshA1);
        assertEquals(400, a1.status(), "并发后 A1 refresh 仍然 invalid_grant");
        E2EContext.evidence("device-concurrency", "threads=2 revoke5=204x5 refresh5=200x5 "
                + "after.A1=403 after.A2=200 after.A1.refresh=400");
    }

    @Test
    @Order(4)
    @DisplayName("撤销后 refresh 失败进入 EXPIRED；IdP/Cloud 不可达进入 OFFLINE 且本地数据仍可读")
    void sessionStatesAndLocalDataWhileCloudUnavailable(@TempDir Path tempDir) {
        InMemoryTokenStore store = new InMemoryTokenStore();
        store.save(loginA1.auth().accountKey(), loginA1.auth().tokens());
        CloudSessionManager expired = CloudSessionManager.configured(ctx.settings, store);
        expired.restore(loginA1.auth().accountKey());
        assertThrows(CloudAuthException.class, expired::refreshNow,
                "已撤销会话刷新必须失败（invalid_grant）");
        assertEquals(application.cloud.session.CloudSessionState.EXPIRED, expired.state(),
                "刷新失败必须进入 EXPIRED");
        assertFalse(expired.snapshot().hasRefreshToken(), "EXPIRED 后不得保留 refresh_token");
        CloudAuthException notAuthenticated = assertThrows(CloudAuthException.class,
                () -> expired.acquire(false), "EXPIRED 会话不得再取到 access token");
        assertEquals(CloudAuthErrorCode.NOT_AUTHENTICATED, notAuthenticated.code());

        OidcSettings offlineSettings = new OidcSettings(
                URI.create("http://127.0.0.1:59998/realms/fitnessanalyzer"),
                ctx.settings.clientId(), ctx.settings.redirectUri(), ctx.settings.postLogoutRedirectUri(),
                ctx.settings.scopes(), URI.create("http://127.0.0.1:59999"),
                ctx.settings.cloudApiAudience(), Duration.ofSeconds(3), Duration.ofSeconds(30), 1,
                Duration.ofSeconds(60));
        InMemoryTokenStore offlineStore = new InMemoryTokenStore();
        CloudTokens latestTokens = new CloudTokens(accessA2, refreshA2,
                loginA2.auth().tokens().idToken(), "Bearer",
                loginA2.auth().tokens().expiresAtEpochSeconds(), loginA2.auth().tokens().scope());
        offlineStore.save(loginA2.auth().accountKey(), latestTokens);
        CloudSessionManager offline = CloudSessionManager.configured(offlineSettings, offlineStore);
        offline.restore(loginA2.auth().accountKey());
        assertEquals(application.cloud.session.CloudSessionState.OFFLINE_SESSION, offline.state(),
                "IdP 不可达时必须进入 OFFLINE_SESSION 而不是删除本地数据");
        assertTrue(offline.snapshot().hasRefreshToken(), "离线状态保留 refresh_token 以便恢复");
        CloudApiResult<?> account = offline.cloudApiClient().account();
        assertTrue(account.isFailure(), "Cloud API 不可达时必须返回失败结果");
        assertEquals(CloudApiErrorCode.NETWORK_ERROR, account.error().code());
        assertEquals(application.cloud.session.CloudSessionState.OFFLINE_SESSION, offline.state());

        try (LocalWorkspaceFixture fixture = LocalWorkspaceFixture.create(tempDir)) {
            assertNotNull(fixture.readTraining("A"), "Cloud API/IdP 不可用时本地训练记录必须可读");
            assertEquals("photo-A", fixture.readPhoto("A"), "本地照片必须可读");
            assertEquals("记忆-A", fixture.readMemory("A"), "本地 Agent 记忆必须可读");
            assertEquals("ADD_SET", fixture.readProposalKind("A"), "本地方案/提案必须可读");
            assertTrue(fixture.readDraftTag("A").contains("A"), "本地草稿必须可读");
            assertTrue(fixture.trainingExistsInCurrentWorkspace("A"));
        }
        E2EContext.evidence("offline-state", "revokedRefresh=EXPIRED/tokensDeleted=true "
                + "idpUnreachable=OFFLINE_SESSION/refreshKept=true cloudApi=NETWORK_ERROR "
                + "localTraining/photo/memory/proposal/draft=readable");
    }

    private static Login browserLogin(String label) {
        AtomicReference<AuthorizationResult> result = new AtomicReference<>();
        AtomicReference<RealBrowserLauncher> launcher = new AtomicReference<>();
        E2EContext.retryPortUnavailable(() -> {
            RealBrowserLauncher current = new RealBrowserLauncher(USER_A, PASSWORD_A, label);
            launcher.set(current);
            CloudSessionManager manager = CloudSessionManager.configured(ctx.settings, new InMemoryTokenStore());
            result.set(manager.signIn(current));
            return manager;
        });
        RealBrowserLauncher.Run run = launcher.get().run();
        assertNotNull(run);
        assertTrue(run.ok(), "真实浏览器登录必须成功：" + run.error());
        assertTrue(run.externalProcessObserved(), "必须观察到外部真实浏览器进程");
        return new Login(result.get(), launcher.get().run());
    }

    private static CloudHttp.Response registerDevice(AuthorizationResult auth, String deviceKey, String name) {
        return http.post(CLOUD, "/v1/workspaces/" + workspaceId + "/devices", token(auth), null,
                "{\"deviceKey\":\"" + deviceKey + "\",\"name\":\"" + CloudHttp.jsonEscape(name)
                        + "\",\"platform\":\"WINDOWS\"}");
    }

    private static List<Map<String, Object>> deviceList(AuthorizationResult auth, String deviceKey) {
        CloudHttp.Response response = http.get(CLOUD, "/v1/workspaces/" + workspaceId + "/devices",
                token(auth), deviceKey);
        assertEquals(200, response.status());
        return response.jsonArray().stream().map(util.SimpleJson::asObject).toList();
    }

    private static String token(AuthorizationResult auth) {
        return auth.tokens().accessToken();
    }

    private static boolean cloudHealth() {
        try {
            return http.get(CLOUD, "/health", null, null).status() == 200;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private record Login(AuthorizationResult auth, RealBrowserLauncher.Run run) {
    }
}