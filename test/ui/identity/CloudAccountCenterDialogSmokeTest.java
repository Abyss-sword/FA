package ui.identity;

import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudSessionManager;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import cloud.support.FakeCloudApiServer;
import cloud.support.FakeIdpServer;
import cloud.support.FreePorts;
import cloud.support.InMemoryTokenStore;
import cloud.support.OidcTestFixtures;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.identity.IdentityDatabase;
import util.LanguageManager;
import util.StoragePaths;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 账号中心云入口冒烟测试：本地模式文案、有 coordinator 但未登录的云入口/禁用态，
 * 以及已登录后的后台进度与云数据加载。不显示窗口、不点击完整浏览器流程、不访问公网。
 */
class CloudAccountCenterDialogSmokeTest {

    private static boolean fxReady;
    private static Path dataDir;

    @TempDir
    Path root;

    @BeforeAll
    static void setUp() throws Exception {
        dataDir = Files.createTempDirectory("fa-cloud-ui-center-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        fxReady = IdentityUiFxSupport.startToolkit();
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
    }

    @Test
    @DisplayName("无 coordinator：保持本地模式云服务说明，不显示云登录入口")
    void withoutCoordinatorKeepsLocalCloudMessage() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        WorkspaceRegistry registry = registry();
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null, "本地工作区");
        LanguageManager lang = LanguageManager.getInstance();

        IdentityUiFxSupport.onFx(() -> {
            Dialog<AccountCenterDialog.Request> dialog = AccountCenterDialog.createDialog(
                    null, registry, null, workspace);
            Node content = dialog.getDialogPane().getContent();
            Label cloudMessage = (Label) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_CLOUD_MESSAGE);
            assertNotNull(cloudMessage);
            assertEquals(lang.getString("account.center.cloud.message"), cloudMessage.getText());
            assertTrue(cloudMessage.getText().contains("本地模式"));
            assertTrue(cloudMessage.getText().contains("核心功能无需账号"));
            assertNull(IdentityUiFxSupport.findById(content, AccountCenterDialog.ID_CLOUD_STATUS));
            assertNull(IdentityUiFxSupport.findById(content, AccountCenterDialog.ID_CLOUD_SIGN_IN));
            return null;
        });
    }

    @Test
    @DisplayName("有 coordinator 未登录：云入口可见、状态/文案正确、需要会话的按钮禁用")
    void configuredButSignedOutShowsCloudEntryAndDisabledStates() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        WorkspaceRegistry registry = registry();
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null, "云工作区");
        CloudAccountCoordinator coordinator = new CloudAccountCoordinator(registry,
                configuredSession(URI.create("http://127.0.0.1:8081"), new InMemoryTokenStore()));
        LanguageManager lang = LanguageManager.getInstance();
        try {
            IdentityUiFxSupport.onFx(() -> {
                Dialog<AccountCenterDialog.Request> dialog = AccountCenterDialog.createDialog(
                        null, registry, null, workspace, coordinator);
                Node content = dialog.getDialogPane().getContent();

                Label status = (Label) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_STATUS);
                assertNotNull(status);
                assertEquals(lang.getString("cloud.status.local"), status.getText());

                Label identity = (Label) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_IDENTITY);
                assertNotNull(identity);
                assertEquals(lang.getString("cloud.identity.none"), identity.getText());

                Label binding = (Label) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_ACCOUNT_BINDING);
                assertNotNull(binding);
                assertEquals(lang.getString("cloud.identity.unbound"), binding.getText());

                Label workspaceStatus = (Label) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_WORKSPACE_STATUS);
                assertNotNull(workspaceStatus);
                assertEquals(lang.getString("cloud.workspace.not_connected"),
                        workspaceStatus.getText());

                Button signIn = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_SIGN_IN);
                Button register = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_REGISTER);
                Button refresh = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_REFRESH);
                Button signOut = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_SIGN_OUT);
                Button cancel = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_CANCEL);
                Button bindWorkspace = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_BIND_WORKSPACE);
                Button bindAccount = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_BIND_ACCOUNT);
                assertNotNull(signIn);
                assertNotNull(register);
                assertNotNull(refresh);
                assertNotNull(signOut);
                assertNotNull(cancel);
                assertNotNull(bindWorkspace);
                assertNotNull(bindAccount);
                assertEquals(lang.getString("cloud.action.sign_in"), signIn.getText());
                assertFalse(signIn.isDisabled(), "未登录时登录按钮应可用");
                assertFalse(register.isDisabled(), "未登录时注册按钮应可用");
                assertTrue(refresh.isDisabled(), "未登录时刷新会话应禁用");
                assertTrue(signOut.isDisabled(), "未登录时登出应禁用");
                assertTrue(cancel.isDisabled(), "没有进行中的登录时取消应禁用");
                assertTrue(bindWorkspace.isDisabled(), "未登录时不能绑定云工作区");
                assertTrue(bindAccount.isDisabled(), "未登录时不能绑定云账号");
                assertTrue(signIn.getMinWidth() >= 90);

                @SuppressWarnings("unchecked")
                ListView<?> devices = (ListView<?>) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_DEVICE_LIST);
                assertNotNull(devices);
                assertTrue(devices.getItems().isEmpty());

                Node entitlementBox = IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_ENTITLEMENT_BOX);
                assertNotNull(entitlementBox);
                assertTrue(IdentityUiFxSupport.labelTexts(entitlementBox)
                        .contains(lang.getString("cloud.entitlement.empty")));
                return null;
            });
        } finally {
            coordinator.close();
        }
    }

    @Test
    @DisplayName("已登录：打开对话框显示后台进度与禁用态，完成后加载云工作区/设备/权益")
    void signedInLoadsCloudDataWithProgressState() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        FakeIdpServer idp = FakeIdpServer.start();
        FakeCloudApiServer cloud = FakeCloudApiServer.start();
        InMemoryTokenStore store = new InMemoryTokenStore();
        OidcSettings settings = settingsFor(idp, cloud.baseUri());
        CloudSessionManager session = new CloudSessionManager(settings,
                new OidcClient(settings, HttpClient.newHttpClient(), Clock.systemUTC()),
                store, Clock.systemUTC());
        WorkspaceRegistry registry = registry();
        CloudAccountCoordinator coordinator = new CloudAccountCoordinator(registry, session, store);
        try {
            LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null, "云工作区");
            assertTrue(session.signIn(OidcTestFixtures.autoApproveBrowser()).accountKey() != null);

            cloud.route("GET", "/v1/workspaces", request -> {
                sleep(400);
                return FakeCloudApiServer.Response.json(200,
                        "{\"items\":[{\"id\":\"ws-cloud-ui\",\"clientWorkspaceId\":\""
                                + workspace.id() + "\",\"displayName\":\"云工作区\","
                                + "\"schemaVersion\":20,\"state\":\"ACTIVE\",\"role\":\"OWNER\"}]}");
            });
            java.util.concurrent.atomic.AtomicReference<String> deviceRegistrationBody =
                    new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.atomic.AtomicReference<String> deviceKeyHeader =
                    new java.util.concurrent.atomic.AtomicReference<>();
            cloud.route("POST", "/v1/workspaces/ws-cloud-ui/devices", request -> {
                // device-session 契约：登记端点用请求体里的 deviceKey 建立会话，
                // 后续工作区端点才用 X-Device-Key 头。
                deviceRegistrationBody.set(request.body());
                String body = request.body() == null ? "" : request.body();
                int key = body.indexOf("\"deviceKey\":\"");
                String deviceKey = key < 0 ? null : body.substring(key + 13, body.indexOf('"', key + 13));
                return FakeCloudApiServer.Response.json(201,
                        "{\"id\":\"dev-ui\",\"deviceKey\":\"" + (deviceKey == null ? "" : deviceKey)
                                + "\",\"sessionId\":\"sid-ui\",\"workspaceId\":\"ws-cloud-ui\","
                                + "\"name\":\"PC\",\"platform\":\"WINDOWS\",\"state\":\"ACTIVE\"}");
            });
            cloud.route("GET", "/v1/workspaces/ws-cloud-ui/devices", request -> {
                deviceKeyHeader.set(request.deviceKey());
                return FakeCloudApiServer.Response.json(200,
                        "{\"items\":[{\"id\":\"dev-ui\",\"workspaceId\":\"ws-cloud-ui\","
                                + "\"name\":\"PC\",\"platform\":\"WINDOWS\",\"state\":\"ACTIVE\"}]}");
            });
            cloud.route("GET", "/v1/workspaces/ws-cloud-ui/entitlements", request ->
                    FakeCloudApiServer.Response.json(200,
                            "{\"items\":[{\"feature\":\"local_core\",\"status\":\"ACTIVE\","
                                    + "\"source\":\"LOCAL_DEFAULT\"},"
                                    + "{\"feature\":\"cloud_sync\",\"status\":\"NOT_CONNECTED\","
                                    + "\"source\":\"LOCAL_DEFAULT\"}]}"));
            cloud.route("GET", "/v1/accounts/me", request ->
                    FakeCloudApiServer.Response.json(200,
                            "{\"id\":\"acc-ui\",\"displayName\":\"UI User\",\"status\":\"ACTIVE\"}"));

            Dialog<AccountCenterDialog.Request> dialog = IdentityUiFxSupport.onFx(() -> {
                Dialog<AccountCenterDialog.Request> created = AccountCenterDialog.createDialog(
                        null, registry, null, workspace, coordinator);
                Node content = created.getDialogPane().getContent();
                Label progress = (Label) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_PROGRESS);
                Label status = (Label) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_STATUS);
                Button signOut = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_SIGN_OUT);
                Button refresh = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_REFRESH);
                assertNotNull(progress);
                assertNotNull(status);
                assertNotNull(signOut);
                assertNotNull(refresh);
                assertEquals(LanguageManager.getInstance().getString(
                        "cloud.status.authenticated"), status.getText());
                assertTrue(progress.isManaged(), "云数据加载中应显示进度");
                assertTrue(progress.isVisible(), "云数据加载中应显示进度");
                assertEquals(LanguageManager.getInstance().getString(
                        "cloud.progress.refresh_workspace"), progress.getText());
                assertTrue(signOut.isDisabled(), "加载中云操作按钮应禁用");
                assertTrue(refresh.isDisabled(), "加载中刷新会话应禁用");
                return created;
            });

            Node content = IdentityUiFxSupport.onFx(() -> dialog.getDialogPane().getContent());
            Label progress = (Label) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_CLOUD_PROGRESS);
            awaitCloudIdle(progress);

            IdentityUiFxSupport.onFx(() -> {
                assertFalse(progress.isManaged(), "云计算完成后应隐藏进度");
                Label workspaceId = (Label) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_WORKSPACE_ID);
                assertNotNull(workspaceId);
                assertTrue(workspaceId.isManaged());
                assertTrue(workspaceId.getText().contains("ws-cloud-ui"));
                @SuppressWarnings("unchecked")
                ListView<?> devices = (ListView<?>) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_DEVICE_LIST);
                assertNotNull(devices);
                assertEquals(1, devices.getItems().size());
                String registration = deviceRegistrationBody.get();
                assertNotNull(registration, "工作区首次读取必须自动登记本机设备");
                assertTrue(registration.contains("\"deviceKey\""),
                        "设备登记请求体必须包含稳定 deviceKey，实际=" + registration);
                assertNotNull(deviceKeyHeader.get(),
                        "设备列表请求必须发送 X-Device-Key（device-session 新契约）");
                VBox entitlementBox = (VBox) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_ENTITLEMENT_BOX);
                assertNotNull(entitlementBox);
                assertEquals(2, entitlementBox.getChildren().size());
                Button signOut = (Button) IdentityUiFxSupport.findById(
                        content, AccountCenterDialog.ID_CLOUD_SIGN_OUT);
                assertFalse(signOut.isDisabled(), "加载完成后登出按钮应可用");
                return null;
            });
        } finally {
            coordinator.close();
            cloud.close();
            idp.close();
        }
    }

    private static void awaitCloudIdle(Label progress) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline) {
            Boolean managed = IdentityUiFxSupport.onFx(progress::isManaged);
            if (!managed) {
                return;
            }
            Thread.sleep(100L);
        }
        throw new AssertionError("云数据加载超时");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private WorkspaceRegistry registry() {
        IdentityDatabase database = new IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        return new WorkspaceRegistry(database, root);
    }

    private static CloudSessionManager configuredSession(URI cloudBase, InMemoryTokenStore store) {
        OidcSettings settings = new OidcSettings(
                URI.create("http://127.0.0.1:8180/realms/fitnessanalyzer"),
                "fitnessanalyzer-desktop",
                URI.create("http://127.0.0.1:49213/callback"),
                URI.create("http://127.0.0.1:49213/logout"),
                List.of("openid", "profile", "email"),
                cloudBase,
                "fitnessanalyzer-cloud-api",
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                1,
                Duration.ofMinutes(1));
        return new CloudSessionManager(settings,
                new OidcClient(settings, HttpClient.newHttpClient(), Clock.systemUTC()),
                store, Clock.systemUTC());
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
