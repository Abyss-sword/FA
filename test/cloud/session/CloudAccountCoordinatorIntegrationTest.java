package cloud.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import application.cloud.api.CloudApiClient;
import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudAccountCoordinator.BindingState;
import application.cloud.session.CloudSessionManager;
import application.cloud.session.CloudSessionState;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import cloud.support.InMemoryTokenStore;
import cloud.support.ScriptedBrowser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import storage.Database;
import storage.identity.IdentityDatabase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 真实 Keycloak + Cloud Server 集成测试（本地 3.4-B 环境）。
 *
 * <p>默认跳过：需要 {@code FA_OIDC_IT=1}、{@code FA_CLOUD_IT=1}、
 * {@code FA_OIDC_IT_USERNAME}/{@code FA_OIDC_IT_PASSWORD} 与空闲的固定回调端口 49213。
 * 测试结束会解绑云工作区并登出，不删除任何本地/云端业务数据。</p>
 */
@Tag("integration")
class CloudAccountCoordinatorIntegrationTest {

    @TempDir
    Path root;

    @Test
    void realSignInBindDevicesEntitlementsAndUnbind() throws Exception {
        assumeTrue("1".equals(System.getenv("FA_OIDC_IT")),
                "FA_OIDC_IT != 1，跳过真实 OIDC 集成测试");
        assumeTrue("1".equals(System.getenv("FA_CLOUD_IT")),
                "FA_CLOUD_IT != 1，跳过真实 Cloud Server 集成测试");
        String username = System.getenv("FA_OIDC_IT_USERNAME");
        String password = System.getenv("FA_OIDC_IT_PASSWORD");
        assumeTrue(username != null && !username.isBlank() && password != null && !password.isBlank(),
                "未提供 FA_OIDC_IT_USERNAME/FA_OIDC_IT_PASSWORD");
        OidcSettings settings = OidcSettings.fromEnvironment();
        assumeTrue(portFree(settings.redirectUri().getPort()),
                "loopback 回调端口被并行 e2e 代理占用，跳过");
        assumeTrue(cloudReachable(settings),
                "Cloud Server 不可达，跳过");

        IdentityDatabase database = new IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        WorkspaceRegistry registry = new WorkspaceRegistry(database, root);
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "Cloud IT Workspace");
        InMemoryTokenStore store = new InMemoryTokenStore();
        CloudSessionManager session = new CloudSessionManager(settings,
                new OidcClient(settings), store, Clock.systemUTC());
        CloudAccountCoordinator coordinator = new CloudAccountCoordinator(registry, session, store);
        boolean bound = false;
        String cloudWorkspaceId = null;
        CloudApiClient direct = null;
        CloudApiClient secondClient = null;
        String deviceKey = java.util.UUID.randomUUID().toString();
        try {
            var signIn = coordinator.signInForWorkspace(workspace,
                    new ScriptedBrowser(username, password));
            assertTrue(signIn.isSuccess(), "真实登录应成功: " + signIn.code());
            var snapshot = signIn.value();
            assertEquals(CloudSessionState.AUTHENTICATED, snapshot.sessionState());
            assertEquals(BindingState.NOT_BOUND, snapshot.bindingState(),
                    "登录只认证，不得自动绑定工作区");
            assertTrue(snapshot.maskedEmail().contains("***@"), "UI 快照只暴露脱敏邮箱");

            var explicitBind = coordinator.bindWorkspaceToAccount(workspace, true);
            assertTrue(explicitBind.isSuccess(), "显式绑定云账号: " + explicitBind.code());
            assertEquals(BindingState.BOUND, explicitBind.value().bindingState());
            assertTrue(explicitBind.value().boundAccount().maskedEmail().contains("***@"),
                    "绑定账号邮箱必须脱敏");

            var boundWorkspace = coordinator.bindWorkspace(workspace);
            assertTrue(boundWorkspace.isSuccess(), "绑定云工作区: " + boundWorkspace.code());
            bound = true;
            assertNotNull(boundWorkspace.value().id());
            assertEquals(workspace.id(), boundWorkspace.value().clientWorkspaceId());
            assertEquals(Database.SCHEMA_VERSION, boundWorkspace.value().schemaVersion());

            // 3.4-C: workspace-scoped Cloud API calls require the stable X-Device-Key.
            // Coordinator/UI wiring is handled by the Lead, so this integration test uses
            // the production CloudApiClient directly with an injected device key.
            cloudWorkspaceId = boundWorkspace.value().id();
            direct = session.cloudApiClient().withDeviceKey(deviceKey);
            var device = direct.registerDevice(cloudWorkspaceId, deviceKey,
                    "3.4-B CI Device", "WINDOWS");
            assertTrue(device.isSuccess(), "登记设备: " + device.error());
            String deviceId = device.value().id();
            assertNotNull(deviceId);
            assertEquals(deviceKey, device.value().deviceKey());
            assertNotNull(device.value().sessionId());
            var devices = direct.listDevices(cloudWorkspaceId);
            assertTrue(devices.isSuccess(), "设备列表: " + devices.error());
            assertTrue(devices.value().stream().anyMatch(d -> d.id().equals(deviceId)));

            var entitlements = direct.listEntitlements(cloudWorkspaceId);
            assertTrue(entitlements.isSuccess(), "权益: " + entitlements.error());
            assertEquals(4, entitlements.value().size());
            assertTrue(entitlements.value().stream().anyMatch(e ->
                    "local_core".equals(e.feature()) && "ACTIVE".equals(e.status())));
            assertTrue(entitlements.value().stream().anyMatch(e ->
                    "cloud_sync".equals(e.feature()) && "NOT_CONNECTED".equals(e.status())));

            // Account-level calls work before the device revocation terminates the Keycloak
            // session that the coordinator's access token belongs to.
            var account = coordinator.account();
            assertTrue(account.isSuccess());
            assertNotNull(account.value().id());
            assertTrue(coordinator.refreshSession(workspace).isSuccess());

            assertTrue(direct.revokeDevice(cloudWorkspaceId, deviceId).isSuccess());
            // Unbind is workspace-scoped too: use a second active device after revoking the first.
            String secondDeviceKey = java.util.UUID.randomUUID().toString();
            secondClient = session.cloudApiClient().withDeviceKey(secondDeviceKey);
            assertTrue(secondClient.registerDevice(cloudWorkspaceId, secondDeviceKey,
                    "3.4-B CI Device 2", "WINDOWS").isSuccess());

            assertTrue(secondClient.unbindWorkspace(cloudWorkspaceId).isSuccess());
            bound = false;
            // The coordinator clears its local cached workspace mapping in its own unbind
            // path (device-header wiring is handled by the Lead); assert the cloud binding
            // itself is gone, which is the observable contract here.
            var afterUnbind = secondClient.getWorkspace(cloudWorkspaceId);
            assertTrue(afterUnbind.isFailure());
            assertEquals(404, afterUnbind.httpStatus());
        } finally {
            if (bound) {
                if (secondClient != null && cloudWorkspaceId != null) {
                    secondClient.unbindWorkspace(cloudWorkspaceId);
                } else if (direct != null && cloudWorkspaceId != null) {
                    direct.unbindWorkspace(cloudWorkspaceId);
                } else {
                    coordinator.unbindWorkspace(workspace);
                }
            }
            coordinator.signOut(workspace);
            coordinator.close();
        }
        assertEquals(CloudSessionState.LOCAL, coordinator.snapshot(workspace).sessionState());
        assertEquals(BindingState.BOUND, coordinator.snapshot(workspace).bindingState(),
                "登出后本地云账号绑定保留，便于下次恢复");
        assertEquals(0, store.snapshot().size());
    }

    @Test
    void realAccountSwitchDoesNotStealOwnershipUntilExplicitTransfer() throws Exception {
        assumeTrue("1".equals(System.getenv("FA_OIDC_IT")),
                "FA_OIDC_IT != 1，跳过真实 OIDC 集成测试");
        String usernameA = System.getenv("FA_OIDC_IT_USERNAME");
        String passwordA = System.getenv("FA_OIDC_IT_PASSWORD");
        String usernameB = System.getenv("FA_OIDC_IT_USERNAME_B");
        String passwordB = System.getenv("FA_OIDC_IT_PASSWORD_B");
        assumeTrue(usernameA != null && !usernameA.isBlank() && passwordA != null && !passwordA.isBlank(),
                "未提供 FA_OIDC_IT_USERNAME/FA_OIDC_IT_PASSWORD");
        assumeTrue(usernameB != null && !usernameB.isBlank() && passwordB != null && !passwordB.isBlank(),
                "未提供第二账号 FA_OIDC_IT_USERNAME_B/FA_OIDC_IT_PASSWORD_B");
        OidcSettings settings = OidcSettings.fromEnvironment();
        assumeTrue(portFree(settings.redirectUri().getPort()),
                "loopback 回调端口被并行 e2e 代理占用，跳过");

        IdentityDatabase database = new IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        WorkspaceRegistry registry = new WorkspaceRegistry(database, root);
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "Ownership IT Workspace");
        InMemoryTokenStore store = new InMemoryTokenStore();
        CloudSessionManager session = new CloudSessionManager(settings,
                new OidcClient(settings), store, Clock.systemUTC());
        CloudAccountCoordinator coordinator = new CloudAccountCoordinator(registry, session, store);
        try {
            assertTrue(coordinator.signInForWorkspace(workspace,
                    new ScriptedBrowser(usernameA, passwordA)).isSuccess(), "账号 A 真实登录失败");
            var bindA = coordinator.bindWorkspaceToAccount(workspace, true);
            assertTrue(bindA.isSuccess(), "账号 A 显式绑定失败: " + bindA.code());
            assertEquals(1, registry.cloudAccountOwners(workspace.id()).size());
            String ownerA = registry.cloudAccountOwners(workspace.id()).get(0).id();

            var signB = coordinator.signInForWorkspace(workspace,
                    new ScriptedBrowser(usernameB, passwordB));
            assertTrue(signB.isSuccess(), "账号 B 真实登录失败: " + signB.code());
            var snapshot = coordinator.snapshot(workspace);
            assertEquals(BindingState.BOUND, snapshot.bindingState(),
                    "B 登录只认证，不能改变 A 的归属");
            assertNotNull(snapshot.boundAccount(), "快照必须返回现 owner");
            assertEquals(ownerA, snapshot.boundAccount().accountId());
            assertFalse(snapshot.boundAccountMatchesSession(), "现 owner 不是刚登录的 B");
            assertEquals(1, registry.cloudAccountOwners(workspace.id()).size());
            assertEquals(ownerA, registry.cloudAccountOwners(workspace.id()).get(0).id());

            var conflict = coordinator.bindWorkspaceToAccount(workspace, true);
            assertTrue(conflict.isFailure(), "B 不能静默覆盖 A 的归属");
            assertEquals(CloudAccountCoordinator.CODE_WORKSPACE_BOUND_TO_OTHER, conflict.code());
            assertNotNull(conflict.owner());
            assertEquals(ownerA, conflict.owner().accountId());
            assertEquals(ownerA, registry.cloudAccountOwners(workspace.id()).get(0).id(),
                    "失败后必须保留原归属");

            var transferred = coordinator.transferWorkspaceOwnership(workspace, true);
            assertTrue(transferred.isSuccess(), "显式转移应成功: " + transferred.code());
            assertEquals(1, registry.cloudAccountOwners(workspace.id()).size());
            assertFalse(ownerA.equals(registry.cloudAccountOwners(workspace.id()).get(0).id()),
                    "转移后 owner 必须换成 B");
            assertTrue(transferred.value().boundAccountMatchesSession());
            assertTrue(registry.findAccount(ownerA).isPresent(), "转移不得删除原账号");
        } finally {
            coordinator.signOut(workspace);
            coordinator.close();
        }
    }

    private static boolean portFree(int port) {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(port, 1,
                java.net.InetAddress.getByAddress(new byte[]{127, 0, 0, 1}))) {
            socket.setReuseAddress(true);
            return true;
        } catch (java.io.IOException busy) {
            return false;
        }
    }

    private static boolean cloudReachable(OidcSettings settings) {
        String base = settings.cloudApiBaseUri().toString();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        try {
            HttpResponse<String> response = HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(2))
                    .build()
                    .send(HttpRequest.newBuilder(URI.create(base + "/health"))
                            .timeout(java.time.Duration.ofSeconds(2)).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200;
        } catch (Exception unreachable) {
            return false;
        }
    }
}