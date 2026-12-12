package e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import application.cloud.oidc.AuthorizationResult;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudAccountCoordinator.BindingState;
import application.cloud.session.CloudSessionManager;
import cloud.support.InMemoryTokenStore;
import e2e.support.CloudHttp;
import e2e.support.E2EContext;
import e2e.support.LocalWorkspaceFixture;
import e2e.support.RealBrowserLauncher;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
 * 3.4-C 账号/工作区归属：两账号真实浏览器登录、各自云工作区、跨账号 403、抢注 409，
 * 以及本地 identity.db 归属不被其他账号登录静默改写（ownership 新 API）。
 *
 * <p>运行条件 {@code FA_E2E=1} 且 Cloud Server 已部署 3.4-C V2（设备会话/X-Device-Key）。
 * 未部署时整类跳过并给出明确提示。所有账号均为真实 Keycloak 账号；令牌只在内存。</p>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RealAccountOwnershipE2ETest {

    private static final String USER_A = env("FA_E2E_USER_A", "fa.test.a@fitnessanalyzer.example");
    private static final String PASSWORD_A = env("FA_E2E_PASSWORD_A", "FaTestA!2345");
    private static final String USER_B = env("FA_E2E_USER_B", "fa.test.b@fitnessanalyzer.example");
    private static final String PASSWORD_B = env("FA_E2E_PASSWORD_B", "FaTestB!2345");
    private static final String CLOUD = System.getenv().getOrDefault("FA_CLOUD_API_BASE_URI", "http://127.0.0.1:8081");

    private static E2EContext ctx;
    private static CloudHttp http;
    private static AuthorizationResult authA;
    private static AuthorizationResult authB;
    private static WorkspaceRef workspaceA;
    private static WorkspaceRef workspaceB;
    private static String deviceKeyA;
    private static String deviceKeyB;

    @BeforeAll
    static void requireRealEnvironment() {
        assumeTrue("1".equals(System.getenv("FA_E2E")), "FA_E2E != 1，跳过真实账号归属验收");
        ctx = E2EContext.get();
        http = new CloudHttp();
        assumeTrue(cloudHealth(), "Cloud Server 8081 不可用，跳过账号归属验收");

        authA = browserLogin(USER_A, PASSWORD_A, "ownership-account-a");
        workspaceA = registerWorkspace(authA, "e2e-c-own-a-" + UUID.randomUUID().toString().substring(0, 8),
                "E2E 账号 A 工作区");
        deviceKeyA = UUID.randomUUID().toString();
        CloudHttp.Response deviceA = registerDevice(authA, workspaceA.id, deviceKeyA, "E2E A 设备");
        if (!deviceA.body().contains("deviceKey")) {
            E2EContext.evidence("cloud-v2", "not-deployed: GET /health=200 but device registration"
                    + " response has no deviceKey; skip ownership acceptance until device-session restarts 8081");
        }
        assumeTrue(deviceA.body().contains("deviceKey"),
                "Cloud Server 8081 仍是旧版（无 DeviceSession/DeviceKey），跳过 3.4-C 账号归属验收；"
                        + "请在 device-session 部署新 jar 后重跑");

        authB = browserLogin(USER_B, PASSWORD_B, "ownership-account-b");
        workspaceB = registerWorkspace(authB, "e2e-c-own-b-" + UUID.randomUUID().toString().substring(0, 8),
                "E2E 账号 B 工作区");
        deviceKeyB = UUID.randomUUID().toString();
        CloudHttp.Response deviceB = registerDevice(authB, workspaceB.id, deviceKeyB, "E2E B 设备");
        assertEquals(201, deviceB.status(), "账号 B 设备登记必须成功");
        E2EContext.evidence("ownership-setup", "accountA=" + E2EContext.maskedEmail(USER_A)
                + " accountB=" + E2EContext.maskedEmail(USER_B)
                + " workspaceA=" + workspaceA.id + " workspaceB=" + workspaceB.id
                + " separateWorkspaces=" + (!workspaceA.id.equals(workspaceB.id)));
    }

    @Test
    @Order(1)
    @DisplayName("A/B 真实浏览器登录后各自绑定独立云工作区")
    void accountsBindSeparateCloudWorkspaces() {
        CloudHttp.Response listA = http.get(CLOUD, "/v1/workspaces", token(authA), null);
        CloudHttp.Response listB = http.get(CLOUD, "/v1/workspaces", token(authB), null);
        assertEquals(200, listA.status());
        assertEquals(200, listB.status());
        List<String> idsA = workspaceIds(listA);
        List<String> idsB = workspaceIds(listB);
        assertTrue(idsA.contains(workspaceA.id), "账号 A 的工作区列表必须包含 A 的绑定");
        assertTrue(idsB.contains(workspaceB.id), "账号 B 的工作区列表必须包含 B 的绑定");
        assertFalse(idsA.contains(workspaceB.id), "账号 A 不得看到账号 B 的工作区");
        assertFalse(idsB.contains(workspaceA.id), "账号 B 不得看到账号 A 的工作区");

        CloudHttp.Response getA = http.get(CLOUD, "/v1/workspaces/" + workspaceA.id, token(authA), deviceKeyA);
        assertEquals(200, getA.status(), "A 带自己的设备头访问自己的工作区必须 200");
        assertEquals("OWNER", String.valueOf(getA.jsonObject().get("role")),
                "A 必须是其工作区 OWNER");
        E2EContext.evidence("ownership-binding", "A.workspaces=" + idsA.size() + " B.workspaces=" + idsB.size()
                + " sameWorkspace=false A.getOwnWorkspace=200 A.role=OWNER");
    }

    @Test
    @Order(2)
    @DisplayName("跨账号 GET workspace/device/entitlement/解绑均 403；B 抢注 A workspace 409；A 归属不变")
    void crossAccountAccessIsForbiddenAndOwnershipUnchanged() {
        String wsA = workspaceA.id;
        String tokenB = token(authB);

        assertEquals(403, http.get(CLOUD, "/v1/workspaces/" + wsA, tokenB, null).status(),
                "B 读取 A 的工作区必须 403");
        assertEquals(403, http.get(CLOUD, "/v1/workspaces/" + wsA + "/devices", tokenB, deviceKeyA).status(),
                "B 用 A 的设备键读取设备列表必须 403");
        assertEquals(403, http.get(CLOUD, "/v1/workspaces/" + wsA + "/entitlements", tokenB, deviceKeyB).status(),
                "B 读取 A 的权益必须 403");
        assertEquals(403, http.delete(CLOUD, "/v1/workspaces/" + wsA + "/binding", tokenB, null).status(),
                "B 解绑 A 的工作区必须 403");

        CloudHttp.Response steal = http.post(CLOUD, "/v1/workspaces", tokenB, null,
                "{\"clientWorkspaceId\":\"" + CloudHttp.jsonEscape(workspaceA.clientWorkspaceId)
                        + "\",\"displayName\":\"hijack\",\"schemaVersion\":1}");
        assertEquals(409, steal.status(), "B 用相同 clientWorkspaceId 抢注 A 的工作区必须 409");

        // A 的归属没有任何变化：仍可读工作区/设备/权益，refresh 也仍然有效。
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + wsA, token(authA), deviceKeyA).status(),
                "跨账号尝试后 A 仍可读取自己的工作区");
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + wsA + "/devices", token(authA), deviceKeyA).status(),
                "跨账号尝试后 A 仍可读取设备列表");
        assertEquals(200, http.get(CLOUD, "/v1/workspaces/" + wsA + "/entitlements", token(authA), deviceKeyA).status(),
                "跨账号尝试后 A 仍可读取权益");
        CloudHttp.Refreshed refreshed = http.refresh(ctx.settings.issuer(),
                ctx.settings.clientId(), authA.tokens().refreshToken());
        assertEquals(200, refreshed.status(), "A 的 refresh_token 不得被 B 的操作影响");

        List<String> idsA = workspaceIds(http.get(CLOUD, "/v1/workspaces", token(authA), null));
        assertTrue(idsA.contains(wsA), "A 的工作区归属必须保持不变");
        E2EContext.evidence("cross-account", "B.getWorkspaceA=403 B.getDevicesA=403 B.getEntitlementsA=403 "
                + "B.unbindA=403 B.steal=A409 A.after=200 A.refresh=200 ownershipUnchanged=true");
    }

    @Test
    @Order(3)
    @DisplayName("本地归属：B 登录只认证不改 A 的 CLOUD owner；绑定冲突需显式转移")
    void localCloudOwnershipIsNotSilentlyTransferredByLogin(@TempDir Path tempDir) {
        try (LocalWorkspaceFixture fixture = LocalWorkspaceFixture.create(tempDir)) {
            var workspace = fixture.workspaceA;

            InMemoryTokenStore storeA = new InMemoryTokenStore();
            CloudAccountCoordinator coordinatorA = new CloudAccountCoordinator(fixture.registry,
                    CloudSessionManager.configured(ctx.settings, storeA), storeA);
            var loginA = coordinatorA.signInForWorkspace(workspace,
                    new RealBrowserLauncher(USER_A, PASSWORD_A, "ownership-local-a"));
            assertTrue(loginA.isSuccess(), "账号 A 真实登录必须成功：" + loginA.code());
            assertEquals(BindingState.NOT_BOUND, loginA.value().bindingState(), "登录本身不得自动绑定");

            var bindA = coordinatorA.bindWorkspaceToAccount(workspace, true);
            assertTrue(bindA.isSuccess(), "A 显式绑定必须成功：" + bindA.code());
            assertEquals(BindingState.BOUND, bindA.value().bindingState());
            String boundAccountIdA = bindA.value().boundAccount().accountId();
            assertNotNull(boundAccountIdA);
            assertTrue(coordinatorA.signOut(workspace).isSuccess(), "A 登出只清会话，不清本地绑定");

            InMemoryTokenStore storeB = new InMemoryTokenStore();
            CloudAccountCoordinator coordinatorB = new CloudAccountCoordinator(fixture.registry,
                    CloudSessionManager.configured(ctx.settings, storeB), storeB);
            var loginB = coordinatorB.signInForWorkspace(workspace,
                    new RealBrowserLauncher(USER_B, PASSWORD_B, "ownership-local-b"));
            assertTrue(loginB.isSuccess(), "账号 B 真实登录必须成功：" + loginB.code());
            assertEquals(BindingState.BOUND, loginB.value().bindingState(),
                    "B 登录不得静默解绑/改写 A 的本地归属");
            assertEquals(boundAccountIdA, loginB.value().boundAccount().accountId(),
                    "登录后工作区仍必须绑定 A");
            assertFalse(loginB.value().boundAccountMatchesSession(),
                    "B 只是登录，不得被当成已绑定的 owner");

            var bindB = coordinatorB.bindWorkspaceToAccount(workspace, true);
            assertTrue(bindB.isFailure(), "B 不能静默抢绑已属于 A 的工作区");
            assertEquals(CloudAccountCoordinator.CODE_WORKSPACE_BOUND_TO_OTHER, bindB.code());
            assertNotNull(bindB.owner(), "冲突结果必须携带现 owner 的脱敏摘要供用户确认");
            assertEquals(boundAccountIdA, coordinatorB.snapshot(workspace).boundAccount().accountId(),
                    "失败后本地归属必须仍是 A");

            var transfer = coordinatorB.transferWorkspaceOwnership(workspace, true);
            assertTrue(transfer.isFailure());assertEquals("OWNER_AUTHORIZATION_REQUIRED",transfer.code());
            assertEquals(boundAccountIdA,coordinatorB.snapshot(workspace).boundAccount().accountId());
            E2EContext.evidence("local-ownership", "A.login=ok A.explicitBind=ok A.signOutKeepsBinding=true "
                    + "B.login=ok B.implicitTransfer=false B.bindConflict="
                    + CloudAccountCoordinator.CODE_WORKSPACE_BOUND_TO_OTHER
                    + " B.explicitTransfer=OWNER_AUTHORIZATION_REQUIRED");
        }
    }

    private static AuthorizationResult browserLogin(String user, String password, String label) {
        AtomicReference<AuthorizationResult> result = new AtomicReference<>();
        AtomicReference<RealBrowserLauncher> launcher = new AtomicReference<>();
        E2EContext.retryPortUnavailable(() -> {
            RealBrowserLauncher current = new RealBrowserLauncher(user, password, label);
            launcher.set(current);
            CloudSessionManager manager = CloudSessionManager.configured(ctx.settings, new InMemoryTokenStore());
            result.set(manager.signIn(current));
            return manager;
        });
        RealBrowserLauncher.Run run = launcher.get().run();
        assertNotNull(run);
        assertTrue(run.ok(), "真实浏览器登录必须成功：" + run.error());
        assertTrue(run.externalProcessObserved(), "必须观察到外部真实浏览器进程");
        return result.get();
    }

    private static WorkspaceRef registerWorkspace(AuthorizationResult auth, String clientWorkspaceId,
                                                  String displayName) {
        CloudHttp.Response response = http.post(CLOUD, "/v1/workspaces", token(auth), null,
                "{\"clientWorkspaceId\":\"" + CloudHttp.jsonEscape(clientWorkspaceId)
                        + "\",\"displayName\":\"" + CloudHttp.jsonEscape(displayName)
                        + "\",\"schemaVersion\":1}");
        assertTrue(response.status() == 201 || response.status() == 200,
                "工作区登记必须成功，实际 HTTP " + response.status());
        Map<String, Object> body = response.jsonObject();
        String id = String.valueOf(body.get("id"));
        assertNotNull(id);
        return new WorkspaceRef(id, clientWorkspaceId, String.valueOf(body.get("role")));
    }

    private static CloudHttp.Response registerDevice(AuthorizationResult auth, String workspaceId,
                                                      String deviceKey, String name) {
        return http.post(CLOUD, "/v1/workspaces/" + workspaceId + "/devices", token(auth), null,
                "{\"deviceKey\":\"" + deviceKey + "\",\"name\":\"" + CloudHttp.jsonEscape(name)
                        + "\",\"platform\":\"WINDOWS\"}");
    }

    private static List<String> workspaceIds(CloudHttp.Response response) {
        return response.jsonArray().stream()
                .map(item -> String.valueOf(util.SimpleJson.asObject(item).get("id")))
                .toList();
    }

    private static String token(AuthorizationResult auth) {
        return auth.tokens().accessToken();
    }

    private static boolean cloudHealth() {
        try {
            CloudHttp.Response response = http.get(CLOUD, "/health", null, null);
            return response.status() == 200;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private record WorkspaceRef(String id, String clientWorkspaceId, String role) {
    }
}
