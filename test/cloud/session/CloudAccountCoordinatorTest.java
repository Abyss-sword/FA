package cloud.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.CloudTokens;
import application.cloud.api.CloudApiErrorCode;
import application.cloud.oidc.AccountKeys;
import application.cloud.oidc.OidcCancelledException;
import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudAccountCoordinator.BindingState;
import application.cloud.session.CloudAccountCoordinator.RestoreStatus;
import application.cloud.session.CloudSessionManager;
import application.cloud.session.CloudSessionState;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import cloud.support.FakeCloudApiServer;
import cloud.support.FakeIdpServer;
import cloud.support.FreePorts;
import cloud.support.InMemoryTokenStore;
import cloud.support.OidcTestFixtures;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;

/**
 * CloudAccountCoordinator 单测：真实 CloudSessionManager + 假 IdP + 假 Cloud API + 临时身份库。
 * 不依赖系统浏览器（注入 OidcTestFixtures.autoApproveBrowser），不接触真实 %APPDATA%，不访问公网。
 */
class CloudAccountCoordinatorTest {

    @TempDir
    Path root;

    private FakeIdpServer idp;
    private FakeCloudApiServer cloud;
    private InMemoryTokenStore store;
    private OidcSettings settings;
    private WorkspaceRegistry registry;
    private CloudSessionManager session;
    private CloudAccountCoordinator coordinator;
    private LocalWorkspace workspace;

    @BeforeEach
    void setUp() {
        idp = FakeIdpServer.start();
        cloud = FakeCloudApiServer.start();
        store = new InMemoryTokenStore();
        settings = settingsFor(idp, cloud.baseUri());
        registry = registry(root);
        workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null, "云测试工作区");
        session = newManager();
        coordinator = new CloudAccountCoordinator(registry, session, store);
    }

    @AfterEach
    void tearDown() {
        if (coordinator != null) {
            coordinator.close();
        }
        if (cloud != null) {
            cloud.close();
        }
        if (idp != null) {
            idp.close();
        }
    }

    @Test
    void signInOnlyAuthenticatesAndLeavesWorkspaceOwnershipUntouched() {
        CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudAccountSnapshot> result =
                coordinator.signInForWorkspace(workspace, OidcTestFixtures.autoApproveBrowser());
        assertTrue(result.isSuccess(), "登录应成功: " + result.code());

        CloudAccountCoordinator.CloudAccountSnapshot snapshot = result.value();
        assertEquals(CloudSessionState.AUTHENTICATED, snapshot.sessionState());
        assertTrue(snapshot.signedIn());
        assertEquals(BindingState.NOT_BOUND, snapshot.bindingState(),
                "登录只认证，不得自动绑定工作区");
        assertEquals(0, snapshot.boundCloudAccountCount());
        assertTrue(snapshot.boundAccounts().isEmpty());
        assertEquals(idp.issuer(), snapshot.issuer());
        assertEquals("t***@example.test", snapshot.maskedEmail());
        assertEquals("Test User", snapshot.displayName());
        assertEquals(AccountKeys.derive(idp.issuer(), "user-123"), snapshot.accountKey());
        assertFalse(snapshot.toString().contains("test@example.test"), "快照不得包含邮箱原文");

        assertTrue(registry.listAccountsForWorkspace(workspace.id()).isEmpty(),
                "登录不得写 account_workspace_binding");
        List<AccountIdentity> accounts = registry.listAccounts();
        assertEquals(1, accounts.size(), "登录仍应创建/复用 CLOUD 账号记录");
        AccountIdentity account = accounts.get(0);
        assertTrue(account.cloud());
        assertEquals("user-123", account.externalSubject());
        assertEquals(idp.issuer(), account.issuer());
        assertEquals("test@example.test", account.email());
        assertEquals(1, store.snapshot().size());

        CloudTokens tokens = store.snapshot().values().iterator().next();
        assertFalse(snapshot.toString().contains(tokens.accessToken()));
        assertFalse(snapshot.toString().contains(tokens.refreshToken()));
        assertNull(snapshot.sessionErrorCode());

        CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudAccountSnapshot> bound =
                coordinator.bindWorkspaceToAccount(workspace, true);
        assertTrue(bound.isSuccess(), "显式确认绑定应成功: " + bound.code());
        CloudAccountCoordinator.CloudAccountSnapshot boundSnapshot = bound.value();
        assertEquals(BindingState.BOUND, boundSnapshot.bindingState());
        assertEquals(1, boundSnapshot.boundCloudAccountCount());
        assertEquals(account.id(), boundSnapshot.boundAccount().accountId());
        assertEquals("T***", boundSnapshot.boundAccount().maskedDisplayName(),
                "绑定账号显示名必须脱敏");
        assertEquals("t***@example.test", boundSnapshot.boundAccount().maskedEmail());
        assertTrue(boundSnapshot.boundAccount().currentSessionAccount());
        assertTrue(boundSnapshot.boundAccountMatchesSession());
        assertFalse(boundSnapshot.toString().contains("test@example.test"));
        assertFalse(boundSnapshot.toString().contains("Test User"),
                "快照 toString 不应输出绑定账号完整显示名");
    }

    @Test
    void bindWorkspaceIsIdempotentAndReturnsBusinessFields() {
        signIn();
        cloud.route("POST", "/v1/workspaces", request -> FakeCloudApiServer.Response.json(201,
                "{\"id\":\"ws-cloud-1\",\"clientWorkspaceId\":\"" + workspace.id()
                        + "\",\"displayName\":\"云测试工作区\",\"schemaVersion\":"
                        + Database.SCHEMA_VERSION + ",\"state\":\"ACTIVE\",\"role\":\"OWNER\","
                        + "\"createdAt\":\"2026-12-05T00:00:00Z\",\"updatedAt\":\"2026-12-05T00:00:00Z\"}"));

        CloudAccountCoordinator.Result<?> first = coordinator.bindWorkspace(workspace);
        CloudAccountCoordinator.Result<?> second = coordinator.bindWorkspace(workspace);
        assertTrue(first.isSuccess());
        assertTrue(second.isSuccess());
        assertEquals("ws-cloud-1", ((application.cloud.api.CloudWorkspace) first.value()).id());
        assertEquals(2, cloud.requests().size());
        String body = cloud.requests().get(0).body();
        assertTrue(body.contains("\"clientWorkspaceId\":\"" + workspace.id() + "\""));
        assertTrue(body.contains("\"schemaVersion\":" + Database.SCHEMA_VERSION));

        CloudAccountCoordinator.CloudAccountSnapshot snapshot = coordinator.snapshot(workspace);
        assertNotNull(snapshot.workspaceBinding());
        assertEquals("ws-cloud-1", snapshot.workspaceBinding().workspaceId());
        assertEquals(workspace.id(), snapshot.workspaceBinding().clientWorkspaceId());
        assertEquals("ACTIVE", snapshot.workspaceBinding().state());
    }

    @Test
    void refreshWorkspaceBindingMatchesClientWorkspaceId() {
        signIn();
        cloud.route("GET", "/v1/workspaces", request -> FakeCloudApiServer.Response.json(200,
                "{\"items\":[{\"id\":\"ws-other\",\"clientWorkspaceId\":\"ws-other-local\","
                        + "\"displayName\":\"Other\",\"schemaVersion\":20,\"state\":\"ACTIVE\"},"
                        + "{\"id\":\"ws-target\",\"clientWorkspaceId\":\"" + workspace.id()
                        + "\",\"displayName\":\"Target\",\"schemaVersion\":20,\"state\":\"ACTIVE\"}]}"));
        CloudAccountCoordinator.Result<?> result = coordinator.refreshWorkspaceBinding(workspace);
        assertTrue(result.isSuccess());
        assertEquals("ws-target",
                ((application.cloud.api.CloudWorkspace) result.value()).id());
        assertEquals("ws-target", coordinator.snapshot(workspace).workspaceBinding().workspaceId());
    }

    @Test
    void restoreUsesDerivedAccountKeyAndNeverStoresTokensInIdentityDb() throws Exception {
        signIn();
        bindExplicitly();
        CloudTokens tokens = store.snapshot().values().iterator().next();
        byte[] identityDb = Files.readAllBytes(root.resolve("identity.db"));
        String identityText = new String(identityDb, StandardCharsets.ISO_8859_1);
        assertFalse(identityText.contains(tokens.accessToken()), "identity.db 不得含 access token");
        assertFalse(identityText.contains(tokens.refreshToken()), "identity.db 不得含 refresh token");

        CloudSessionManager restoredSession = newManager();
        CloudAccountCoordinator restored = new CloudAccountCoordinator(registry, restoredSession, store);
        try {
            CloudAccountCoordinator.RestoreOutcome outcome = restored.restoreForWorkspace(workspace);
            assertEquals(RestoreStatus.RESTORED, outcome.status());
            assertNull(outcome.code());
            CloudAccountCoordinator.CloudAccountSnapshot snapshot = outcome.snapshot();
            assertEquals(CloudSessionState.AUTHENTICATED, snapshot.sessionState());
            assertTrue(snapshot.signedIn());
            assertEquals(AccountKeys.derive(idp.issuer(), "user-123"), snapshot.accountKey());
            assertTrue(store.loadCount() >= 1);
        } finally {
            restored.close();
        }
    }

    @Test
    void restoreWithoutBindingStaysLocalOnly() {
        CloudAccountCoordinator.RestoreOutcome outcome = coordinator.restoreForWorkspace(workspace);
        assertEquals(RestoreStatus.LOCAL_ONLY, outcome.status());
        assertEquals(CloudAccountCoordinator.CODE_NOT_BOUND, outcome.code());
        assertEquals(CloudSessionState.LOCAL, outcome.snapshot().sessionState());
        assertFalse(outcome.snapshot().configured() && outcome.snapshot().signedIn());
    }

    @Test
    void restoreWithTwoBoundCloudAccountsIsAmbiguous() {
        AccountIdentity first = registry.createAccount(AccountIdentity.KIND_CLOUD, "First",
                "first@example.test", "sub-1", idp.issuer());
        AccountIdentity second = registry.createAccount(AccountIdentity.KIND_CLOUD, "Second",
                "second@example.test", "sub-2", idp.issuer());
        registry.bind(first.id(), workspace.id(), "OWNER");
        registry.bind(second.id(), workspace.id(), "OWNER");

        CloudAccountCoordinator.RestoreOutcome outcome = coordinator.restoreForWorkspace(workspace);
        assertEquals(RestoreStatus.AMBIGUOUS, outcome.status());
        assertEquals(CloudAccountCoordinator.CODE_AMBIGUOUS_CLOUD_ACCOUNT, outcome.code());
        assertEquals(BindingState.AMBIGUOUS, outcome.snapshot().bindingState());
        assertEquals(0, store.loadCount());
    }

    @Test
    void apiFailureMapsToOfflineStateWithoutThrowingOrDeletingTokens() {
        signIn();
        bindExplicitly();
        cloud.close();
        CloudAccountCoordinator.Result<java.util.List<application.cloud.api.CloudDevice>> devices =
                coordinator.listDevices(workspace);
        assertTrue(devices.isFailure());
        assertEquals(CloudApiErrorCode.NETWORK_ERROR.name(), devices.code());
        assertEquals(CloudSessionState.OFFLINE_SESSION, coordinator.snapshot(workspace).sessionState());
        assertEquals(1, store.snapshot().size(), "网络故障不得删除本地令牌");
        assertEquals(1, registry.listAccountsForWorkspace(workspace.id()).size(),
                "网络故障不得影响本地绑定");
    }

    @Test
    void localOnlyCoordinatorNeverThrowsAndReportsNotConfigured() {
        CloudSessionManager localSession = CloudSessionManager.localOnly(new InMemoryTokenStore());
        CloudAccountCoordinator local = new CloudAccountCoordinator(registry, localSession);
        try {
            assertFalse(local.isConfigured());
            assertFalse(local.snapshot(workspace).configured());
            CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudAccountSnapshot> signIn =
                    local.signInForWorkspace(workspace);
            assertTrue(signIn.isFailure());
            assertEquals(CloudAccountCoordinator.CODE_CLOUD_NOT_CONFIGURED, signIn.code());
            assertEquals(CloudAccountCoordinator.CODE_CLOUD_NOT_CONFIGURED,
                    local.refreshSession(workspace).code());
            assertEquals(CloudAccountCoordinator.CODE_CLOUD_NOT_CONFIGURED,
                    local.bindWorkspace(workspace).code());
            assertEquals(CloudAccountCoordinator.CODE_CLOUD_NOT_CONFIGURED,
                    local.listDevices(workspace).code());
            assertEquals(RestoreStatus.NOT_CONFIGURED,
                    local.restoreForWorkspace(workspace).status());
        } finally {
            local.close();
        }
    }

    @Test
    void cancelledSignInMapsToCancelledAndLeavesNoCloudAccount() {
        CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudAccountSnapshot> result =
                coordinator.signInForWorkspace(workspace, authorizationUri -> {
                    throw new OidcCancelledException("用户取消");
                });
        assertTrue(result.isFailure());
        assertEquals("CANCELLED", result.code());
        assertEquals(CloudSessionState.LOCAL, coordinator.snapshot(workspace).sessionState());
        assertTrue(registry.listAccountsForWorkspace(workspace.id()).isEmpty());
    }

    @Test
    void signOutClearsSessionButKeepsLocalCloudBinding() {
        signIn();
        bindExplicitly();
        CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudAccountSnapshot> result =
                coordinator.signOut(workspace);
        assertTrue(result.isSuccess());
        CloudAccountCoordinator.CloudAccountSnapshot snapshot = coordinator.snapshot(workspace);
        assertEquals(CloudSessionState.LOCAL, snapshot.sessionState());
        assertFalse(snapshot.signedIn());
        assertEquals(BindingState.BOUND, snapshot.bindingState());
        assertEquals(0, store.snapshot().size());
        assertEquals(1, registry.listAccountsForWorkspace(workspace.id()).size());
    }

    @Test
    void devicesAndEntitlementsUseCloudWorkspaceId() {
        signIn();
        bindWorkspace();
        cloud.route("GET", "/v1/workspaces/ws-cloud-1/devices", request ->
                FakeCloudApiServer.Response.json(200,
                        "{\"items\":[{\"id\":\"dev-1\",\"workspaceId\":\"ws-cloud-1\","
                                + "\"name\":\"PC\",\"platform\":\"WINDOWS\",\"state\":\"ACTIVE\"}]}"));
        cloud.route("POST", "/v1/workspaces/ws-cloud-1/devices", request ->
                FakeCloudApiServer.Response.json(201,
                        "{\"id\":\"dev-2\",\"workspaceId\":\"ws-cloud-1\",\"name\":\"本机设备\","
                                + "\"platform\":\"WINDOWS\",\"state\":\"ACTIVE\"}"));
        cloud.route("DELETE", "/v1/workspaces/ws-cloud-1/devices/dev-2", request ->
                FakeCloudApiServer.Response.empty(204));
        cloud.route("GET", "/v1/workspaces/ws-cloud-1/entitlements", request ->
                FakeCloudApiServer.Response.json(200,
                        "{\"items\":[{\"feature\":\"local_core\",\"status\":\"ACTIVE\","
                                + "\"source\":\"LOCAL_DEFAULT\"},"
                                + "{\"feature\":\"cloud_sync\",\"status\":\"NOT_CONNECTED\","
                                + "\"source\":\"LOCAL_DEFAULT\"}]}"));

        var devices = coordinator.listDevices(workspace);
        assertTrue(devices.isSuccess());
        assertEquals("PC", devices.value().get(0).name());

        var registered = coordinator.registerLocalDevice(workspace, "本机设备", "WINDOWS");
        assertTrue(registered.isSuccess());
        assertEquals("dev-2", registered.value().id());

        assertTrue(coordinator.revokeDevice(workspace, "dev-2").isSuccess());

        var entitlements = coordinator.listEntitlements(workspace);
        assertTrue(entitlements.isSuccess());
        assertEquals(2, entitlements.value().size());
        assertEquals("local_core", entitlements.value().get(0).feature());
        assertEquals("ACTIVE", entitlements.value().get(0).status());
        assertEquals("NOT_CONNECTED", entitlements.value().get(1).status());
    }

    @Test
    void accountProfileAndDisplayNameUpdate() {
        signIn();
        cloud.route("GET", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(200,
                "{\"id\":\"acc-1\",\"email\":\"test@example.test\",\"displayName\":\"Test User\","
                        + "\"status\":\"ACTIVE\"}"));
        cloud.route("PATCH", "/v1/accounts/me", request -> FakeCloudApiServer.Response.json(200,
                "{\"id\":\"acc-1\",\"displayName\":\"New Name\",\"status\":\"ACTIVE\"}"));
        var account = coordinator.account();
        assertTrue(account.isSuccess());
        assertEquals("acc-1", account.value().id());
        var updated = coordinator.updateDisplayName("New Name");
        assertTrue(updated.isSuccess());
        assertEquals("New Name", updated.value().displayName());
        assertTrue(cloud.lastRequest().body().contains("\"displayName\":\"New Name\""));
        assertTrue(coordinator.updateDisplayName("   ").isFailure());
    }

    @Test
    void unbindCloudAccountRemovesLocalBindingAndKeepsWorkspace() {
        signIn();
        bindExplicitly();
        assertTrue(coordinator.unbindWorkspaceAccount(workspace, true).isSuccess());
        assertEquals(BindingState.NOT_BOUND, coordinator.snapshot(workspace).bindingState());
        assertTrue(registry.findWorkspace(workspace.id()).isPresent(), "不得删除本地工作区");
    }

    @Test
    void maskEmailKeepsDomainButHidesLocalPart() {
        assertEquals("t***@example.test", CloudAccountCoordinator.maskEmail("test@example.test"));
        assertEquals("a***", CloudAccountCoordinator.maskEmail("abc"));
        assertEquals("", CloudAccountCoordinator.maskEmail(null));
        assertEquals("", CloudAccountCoordinator.maskEmail(" "));
    }

    private void signIn() {
        CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudAccountSnapshot> result =
                coordinator.signInForWorkspace(workspace, OidcTestFixtures.autoApproveBrowser());
        assertTrue(result.isSuccess(), "登录应成功: " + result.code());
    }

    private void bindExplicitly() {
        CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudAccountSnapshot> bound =
                coordinator.bindWorkspaceToAccount(workspace, true);
        assertTrue(bound.isSuccess(), "显式绑定应成功: " + bound.code());
    }

    private void bindWorkspace() {
        cloud.route("POST", "/v1/workspaces", request -> FakeCloudApiServer.Response.json(201,
                "{\"id\":\"ws-cloud-1\",\"clientWorkspaceId\":\"" + workspace.id()
                        + "\",\"displayName\":\"云测试工作区\",\"schemaVersion\":20,"
                        + "\"state\":\"ACTIVE\",\"role\":\"OWNER\"}"));
        assertTrue(coordinator.bindWorkspace(workspace).isSuccess());
    }

    private CloudSessionManager newManager() {
        return new CloudSessionManager(settings,
                new OidcClient(settings, HttpClient.newHttpClient(), Clock.systemUTC()),
                store, Clock.systemUTC());
    }

    private static WorkspaceRegistry registry(Path root) {
        storage.identity.IdentityDatabase database =
                new storage.identity.IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        return new WorkspaceRegistry(database, root);
    }

    private static OidcSettings settingsFor(FakeIdpServer idp, URI cloudBase) {
        int redirectPort = FreePorts.freePort();
        return new OidcSettings(
                idp.issuerUri(),
                "fitnessanalyzer-desktop",
                URI.create("http://127.0.0.1:" + redirectPort + "/callback"),
                URI.create("http://127.0.0.1:" + redirectPort + "/logout"),
                List.of("openid", "profile", "email"),
                cloudBase,
                "fitnessanalyzer-cloud-api",
                Duration.ofSeconds(3),
                Duration.ofSeconds(8),
                2,
                Duration.ofMinutes(5));
    }
}
