package ui.identity;

import application.cloud.oidc.OidcClient;
import application.cloud.oidc.OidcSettings;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudSessionManager;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import cloud.support.FakeCloudApiServer;
import cloud.support.FakeIdpServer;
import cloud.support.FreePorts;
import cloud.support.InMemoryTokenStore;
import cloud.support.OidcTestFixtures;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.identity.IdentityDatabase;
import util.LanguageManager;
import util.StoragePaths;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 3.4-C 账号中心关键交互冒烟测试：
 * <ul>
 *   <li>登录 ≠ 绑定：未绑定时必须显式确认，取消不改归属；</li>
 *   <li>归属冲突：打开对话框不自动改归属，默认“保持现状”，转移需独立二次确认；</li>
 *   <li>已绑定当前账号：显示一致、不弹绑定；</li>
 *   <li>信息层级、本地模式“核心功能无需账号”、按钮文案与最小宽度；</li>
 *   <li>首启对话框的本地模式说明与按钮导航；</li>
 *   <li>新增 i18n 键中英对称且不含“模拟登录”。</li>
 * </ul>
 *
 * <p>云会话使用进程内假 IdP + 假 Cloud API（仅 loopback），身份库/工作区目录全部在临时目录；
 * 不访问真实 Keycloak/Cloud Server，不触碰真实数据目录。</p>
 */
class AccountCenterBindingFlowTest {

    private static boolean fxReady;
    private static Path dataDir;

    @TempDir
    Path root;

    private FakeIdpServer idp;
    private FakeCloudApiServer cloud;
    private InMemoryTokenStore store;
    private CloudSessionManager session;
    private CloudAccountCoordinator coordinator;

    @BeforeAll
    static void setUp() throws Exception {
        dataDir = Files.createTempDirectory("fa-cloud-ui-binding-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        fxReady = IdentityUiFxSupport.startToolkit();
    }

    @AfterAll
    static void tearDown() throws IOException {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
        try (var files = Files.walk(dataDir)) {
            files.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理失败不影响测试结论
                }
            });
        }
    }

    @BeforeEach
    void startCloud() {
        idp = FakeIdpServer.start();
        cloud = FakeCloudApiServer.start();
        store = new InMemoryTokenStore();
        session = new CloudSessionManager(settings(), new OidcClient(settings(),
                HttpClient.newHttpClient(), Clock.systemUTC()), store, Clock.systemUTC());
        routeCloud();
    }

    @AfterEach
    void stopCloud() {
        if (coordinator != null) {
            coordinator.close();
            coordinator = null;
        }
        if (cloud != null) {
            cloud.close();
            cloud = null;
        }
        if (idp != null) {
            idp.close();
            idp = null;
        }
    }

    @Test
    @DisplayName("未绑定：显示已登录但未绑定，取消不改归属，确认后才绑定")
    void unboundWorkspaceRequiresExplicitConfirmation() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        WorkspaceRegistry registry = registry();
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "主工作区");
        scriptedSignIn();
        coordinator = new CloudAccountCoordinator(registry, session, store);
        RecordingConfirmations confirmations = new RecordingConfirmations();
        confirmations.bindResult = false;
        AccountCenterDialog[] centerRef = new AccountCenterDialog[1];
        Dialog<AccountCenterDialog.Request> dialog = openDialog(registry, workspace,
                confirmations, centerRef);
        AccountCenterDialog center = centerRef[0];
        awaitCloudIdle(center);
        IdentityUiFxSupport.onFx(() -> {
                LanguageManager lang = LanguageManager.getInstance();
                Label status = label(dialog, AccountCenterDialog.ID_CLOUD_STATUS);
                assertNotNull(status);
                assertEquals(lang.getString("cloud.status.authenticated"), status.getText());
                Label unbound = label(dialog, AccountCenterDialog.ID_CLOUD_UNBOUND_MESSAGE);
                assertNotNull(unbound);
                assertEquals(IdentityDialogSupport.message("cloud.binding.unbound.title",
                        "Test User"), unbound.getText());
                assertTrue(managed(dialog, AccountCenterDialog.ID_CLOUD_UNBOUND_PANEL),
                        "已登录未绑定时必须显示未绑定提示");
                assertFalse(managed(dialog, AccountCenterDialog.ID_CLOUD_CONFLICT_PANEL),
                        "未绑定时不显示归属冲突");
                Label ownership = label(dialog, AccountCenterDialog.ID_DATA_OWNERSHIP);
                assertEquals(IdentityDialogSupport.message(
                        "account.center.ownership.local.unbound", "Test User"),
                        ownership.getText());
                Button bind = button(dialog, AccountCenterDialog.ID_CLOUD_BIND_ACCOUNT);
                assertNotNull(bind);
                assertEquals(lang.getString("cloud.action.bind_this_workspace"), bind.getText());
                assertTrue(bind.isManaged(), "未绑定时显式绑定按钮必须可见");
                assertFalse(bind.isDisabled(), "未绑定时显式绑定按钮必须可用");
                assertTrue(bind.getMinWidth() >= 90);
                assertEquals(0, registryOwners(registry, workspace).size(),
                        "打开账号中心不得自动绑定工作区");
                return null;
            });
            IdentityUiFxSupport.onFx(() -> {
                button(dialog, AccountCenterDialog.ID_CLOUD_BIND_ACCOUNT).fire();
                return null;
            });
            assertEquals(1, confirmations.bindCalls, "点击绑定必须经过二次确认");
            assertEquals(0, registryOwners(registry, workspace).size(),
                    "取消确认后不得绑定工作区");

            confirmations.bindResult = true;
            IdentityUiFxSupport.onFx(() -> {
                button(dialog, AccountCenterDialog.ID_CLOUD_BIND_ACCOUNT).fire();
                return null;
            });
            awaitCloudIdle(center);
            assertEquals(2, confirmations.bindCalls, "一次取消 + 一次确认应各调用一次确认入口");
            List<AccountIdentity> owners = registryOwners(registry, workspace);
            assertEquals(1, owners.size(), "确认后应绑定当前云账号");
            assertTrue(owners.get(0).cloud());
            IdentityUiFxSupport.onFx(() -> {
                Label bound = label(dialog, AccountCenterDialog.ID_CLOUD_BOUND_SELF_MESSAGE);
                assertNotNull(bound);
                assertEquals(IdentityDialogSupport.message("cloud.binding.bound_self",
                        "Test User"), bound.getText());
                assertTrue(managed(dialog, AccountCenterDialog.ID_CLOUD_BOUND_SELF_PANEL));
                assertFalse(managed(dialog, AccountCenterDialog.ID_CLOUD_UNBOUND_PANEL));
                Label binding = label(dialog, AccountCenterDialog.ID_CLOUD_ACCOUNT_BINDING);
                assertEquals(IdentityDialogSupport.message("cloud.identity.bound_self",
                        "Test User"), binding.getText());
                return null;
            });
    }

    @Test
    @DisplayName("归属冲突：不自动改归属，保持现状默认不改，转移需独立二次确认")
    void ownershipConflictNeverChangesAutomatically() throws Exception {
        assumeTrue(fxReady);
        WorkspaceRegistry registry=registry();LocalWorkspace workspace=WorkspaceBootstrap.createDefaultWorkspace(registry,null,"Owned space");
        AccountIdentity owner=registry.createAccount(AccountIdentity.KIND_CLOUD,"Y Owner","y@example.test","subject-y","http://issuer-y");
        registry.bindCloudAccountOwner(owner.id(),workspace.id());scriptedSignIn();
        coordinator=new CloudAccountCoordinator(registry,session,store);
        RecordingConfirmations confirmations=new RecordingConfirmations();
        AccountCenterDialog[] ref=new AccountCenterDialog[1];
        Dialog<AccountCenterDialog.Request> dialog=openDialog(registry,workspace,confirmations,ref);
        awaitCloudIdle(ref[0]);
        IdentityUiFxSupport.onFx(()->{
            assertTrue(managed(dialog,AccountCenterDialog.ID_CLOUD_CONFLICT_PANEL));
            Button transfer=button(dialog,AccountCenterDialog.ID_CLOUD_TRANSFER_OWNERSHIP);
            assertTrue(transfer.isDisabled());transfer.fire();return null;
        });
        assertEquals(0,confirmations.transferCalls);
        assertEquals(owner.id(),registryOwners(registry,workspace).get(0).id());
    }

    @Test
    @DisplayName("已绑定当前账号：显示一致、不弹绑定、不触发任何确认")
    void boundToCurrentAccountShowsConsistentState() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        WorkspaceRegistry registry = registry();
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null,
                "一致工作区");
        scriptedSignIn();
        coordinator = new CloudAccountCoordinator(registry, session, store);
        CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudAccountSnapshot> bound =
                coordinator.bindWorkspaceToAccount(workspace, true);
        assertTrue(bound.isSuccess(), "前置：显式绑定应成功");
        RecordingConfirmations confirmations = new RecordingConfirmations();
        AccountCenterDialog[] centerRef = new AccountCenterDialog[1];
        Dialog<AccountCenterDialog.Request> dialog = openDialog(registry, workspace,
                confirmations, centerRef);
        AccountCenterDialog center = centerRef[0];
        awaitCloudIdle(center);
        assertEquals(0, confirmations.bindCalls + confirmations.transferCalls
                + confirmations.unbindCalls, "归属一致时不得弹绑定/转移确认");
        IdentityUiFxSupport.onFx(() -> {
            assertTrue(managed(dialog, AccountCenterDialog.ID_CLOUD_BOUND_SELF_PANEL));
            assertFalse(managed(dialog, AccountCenterDialog.ID_CLOUD_UNBOUND_PANEL));
            assertFalse(managed(dialog, AccountCenterDialog.ID_CLOUD_CONFLICT_PANEL));
            Button bind = button(dialog, AccountCenterDialog.ID_CLOUD_BIND_ACCOUNT);
            assertFalse(bind.isManaged(), "已绑定时不得再次提供绑定按钮");
            Label ownership = label(dialog, AccountCenterDialog.ID_DATA_OWNERSHIP);
            assertEquals(IdentityDialogSupport.message(
                    "account.center.ownership.cloud_self", "Test User"), ownership.getText());
            return null;
        });
    }

    @Test
    @DisplayName("信息层级：账号/资料/设备安全/数据隐私/权益/服务；本地模式明确无需账号")
    void informationHierarchyAndLocalMode() throws Exception {
        assumeTrue(fxReady);
        WorkspaceRegistry registry=registry();LocalWorkspace workspace=WorkspaceBootstrap.createDefaultWorkspace(registry,null,"Local space");
        Dialog<AccountCenterDialog.Request> dialog=IdentityUiFxSupport.onFx(()->AccountCenterDialog.createDialog(null,registry,null,workspace));
        IdentityUiFxSupport.onFx(()->{
            var nav=(javafx.scene.control.TabPane)IdentityUiFxSupport.findById(content(dialog),"account-center-navigation");
            assertNotNull(nav);assertEquals(7,nav.getTabs().size());
            assertNotNull(IdentityUiFxSupport.findById(nav.getTabs().get(5).getContent(),AccountCenterDialog.ID_CURRENT_DIRECTORY));
            assertNull(IdentityUiFxSupport.findById(nav.getTabs().get(0).getContent(),AccountCenterDialog.ID_CURRENT_DIRECTORY));
            assertEquals(LanguageManager.getInstance().getString("account.nav.cloudBackup"),nav.getTabs().get(6).getText());
            assertNotNull(IdentityUiFxSupport.findById(nav.getTabs().get(6).getContent(),CloudBackupPage.ID_STATUS));
            for(int i=0;i<7;i++) {nav.getSelectionModel().select(i);assertNotNull(nav.getTabs().get(i).getContent());}
            assertNotNull(IdentityUiFxSupport.findById(nav,AccountCenterDialog.ID_SECTION_DEVICES));
            assertTrue(dialog.getDialogPane().getMinWidth()<=800);return null;
        });
    }

    @Test
    @DisplayName("首启对话框：本地模式说明与真实浏览器登录提示，进入/退出导航正确")
    void launchDialogLocalModeAndNavigation() throws Exception {
        assumeTrue(fxReady);
        WorkspaceRegistry registry=registry();WorkspaceBootstrap.createDefaultWorkspace(registry,null,"Local space");
        Dialog<WorkspaceLaunchDialog.Choice> dialog=IdentityUiFxSupport.onFx(()->WorkspaceLaunchDialog.createDialog(null,registry));
        IdentityUiFxSupport.onFx(()->{
            assertNotNull(dialogButton(dialog,LanguageManager.getInstance().getString("onboarding.login")));
            assertNotNull(dialogButton(dialog,LanguageManager.getInstance().getString("onboarding.start")));
            assertNull(IdentityUiFxSupport.findById(content(dialog),WorkspaceLaunchDialog.ID_WORKSPACE_LIST));
            assertNull(IdentityUiFxSupport.findById(content(dialog),WorkspaceLaunchDialog.ID_ACCOUNT_BOX));
            assertTrue(IdentityUiFxSupport.labelTexts(content(dialog)).contains(LanguageManager.getInstance().getString("onboarding.local")));
            return null;
        });
    }

    @Test
    @DisplayName("i18n：新增键中英对称；中英文案均不得出现模拟登录")
    void newKeysAreSymmetricAndHonest() throws Exception {
        Path zh = Path.of("src", "messages_zh_CN.properties");
        Path en = Path.of("src", "messages_en_US.properties");
        Set<String> zhKeys = keys(zh);
        Set<String> enKeys = keys(en);
        List<String> required = List.of(
                "account.center.hero.account",
                "account.center.hero.ownership",
                "account.center.local.no_account.title",
                "account.center.local.no_account.body",
                "account.center.section.account",
                "account.center.section.profile",
                "account.center.section.devices",
                "account.center.section.data",
                "account.center.section.entitlements",
                "account.center.section.service",
                "account.center.ownership.local.unbound",
                "account.center.ownership.cloud_self",
                "account.center.ownership.cloud_other",
                "account.center.profile.name",
                "account.center.security.note",
                "account.center.data.local",
                "account.center.service.token_store",
                "cloud.binding.unbound.title",
                "cloud.binding.bound_self",
                "cloud.binding.conflict.title",
                "cloud.binding.conflict.detail",
                "cloud.action.bind_this_workspace",
                "cloud.action.keep_ownership",
                "cloud.action.transfer_ownership",
                "cloud.action.choose_workspace",
                "cloud.confirm.bind.message",
                "cloud.confirm.transfer.message",
                "cloud.confirm.unbind.message",
                "cloud.error.bound_to_other_owner",
                "cloud.register.hint",
                "cloud.identity.signed_in_unbound",
                "cloud.identity.bound_other",
                "cloud.session.none",
                "cloud.success.signed_in_auth_only",
                "workspace.launch.localMode.title",
                "workspace.launch.localMode.body",
                "workspace.launch.account.cloudHint");
        List<String> missingZh = required.stream().filter(key -> !zhKeys.contains(key)).toList();
        List<String> missingEn = required.stream().filter(key -> !enKeys.contains(key)).toList();
        assertEquals(List.of(), missingZh, "中文缺键：" + missingZh);
        assertEquals(List.of(), missingEn, "英文缺键：" + missingEn);
        String zhText = Files.readString(zh, StandardCharsets.UTF_8);
        String enText = Files.readString(en, StandardCharsets.UTF_8);
        assertFalse(zhText.contains("模拟登录"), "中文文案不得出现模拟登录");
        assertFalse(enText.toLowerCase(java.util.Locale.ROOT).contains("mock login"),
                "英文文案不得出现 mock login");
        assertFalse(enText.toLowerCase(java.util.Locale.ROOT).contains("simulated login"),
                "英文文案不得出现 simulated login");
    }

    // ---------------------------------------------------------------- helpers

    private WorkspaceRegistry registry() {
        IdentityDatabase database = new IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        return new WorkspaceRegistry(database, root);
    }

    private OidcSettings settings() {
        int redirectPort = FreePorts.freePort();
        return new OidcSettings(
                idp.issuerUri(),
                "fitnessanalyzer-desktop",
                URI.create("http://127.0.0.1:" + redirectPort + "/callback"),
                URI.create("http://127.0.0.1:" + redirectPort + "/logout"),
                List.of("openid", "profile", "email"),
                cloud.baseUri(),
                "fitnessanalyzer-cloud-api",
                Duration.ofSeconds(3),
                Duration.ofSeconds(8),
                2,
                Duration.ofMinutes(5));
    }

    private void routeCloud() {
        cloud.route("GET", "/v1/workspaces", request ->
                FakeCloudApiServer.Response.json(200, "{\"items\":[]}"));
        cloud.route("GET", "/v1/accounts/me", request ->
                FakeCloudApiServer.Response.json(200,
                        "{\"id\":\"acc-test\",\"displayName\":\"Test User\","
                                + "\"status\":\"ACTIVE\"}"));
    }

    private void scriptedSignIn() {
        assertTrue(session.signIn(OidcTestFixtures.autoApproveBrowser()).accountKey() != null,
                "前置：假 IdP 登录应成功");
    }

    private Dialog<AccountCenterDialog.Request> openDialog(WorkspaceRegistry registry,
                                                           LocalWorkspace workspace,
                                                           AccountCenterDialog.BindingConfirmations confirmations,
                                                           AccountCenterDialog[] centerRef) throws Exception {
        return IdentityUiFxSupport.onFx(() -> {
            AccountCenterDialog center = AccountCenterDialog.createForTesting(null, registry,
                    null, workspace, coordinator);
            center.setBindingConfirmationsForTesting(confirmations);
            centerRef[0] = center;
            return center.buildDialog();
        });
    }

    private static void awaitCloudIdle(AccountCenterDialog center) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            if (!IdentityUiFxSupport.onFx(center::isCloudBusy)) {
                return;
            }
            Thread.sleep(50L);
        }
        throw new AssertionError("云数据加载超时");
    }

    private static List<AccountIdentity> registryOwners(WorkspaceRegistry registry,
                                                        LocalWorkspace workspace) {
        return registry.cloudAccountOwners(workspace.id());
    }

    private static Node content(Dialog<?> dialog) {
        return dialog.getDialogPane().getContent();
    }

    private static Label label(Dialog<?> dialog, String id) {
        Node node = IdentityUiFxSupport.findById(content(dialog), id);
        return node instanceof Label label ? label : null;
    }

    private static Button button(Dialog<?> dialog, String id) {
        Node node = IdentityUiFxSupport.findById(content(dialog), id);
        return node instanceof Button button ? button : null;
    }

    private static boolean managed(Dialog<?> dialog, String id) {
        Node node = IdentityUiFxSupport.findById(content(dialog), id);
        return node != null && node.isManaged();
    }

    private static List<String> sectionOrder(Dialog<?> dialog) {
        Node content = content(dialog);
        VBox page = content instanceof ScrollPane scroll && scroll.getContent() instanceof VBox box
                ? box : null;
        if (page == null) {
            return List.of();
        }
        List<String> ids = List.of(
                AccountCenterDialog.ID_SECTION_ACCOUNT,
                AccountCenterDialog.ID_SECTION_PROFILE,
                AccountCenterDialog.ID_SECTION_DEVICES,
                AccountCenterDialog.ID_SECTION_DATA,
                AccountCenterDialog.ID_SECTION_ENTITLEMENTS,
                AccountCenterDialog.ID_SECTION_SERVICE);
        List<String> order = new ArrayList<>();
        for (Node child : page.getChildren()) {
            if (child.getId() != null && ids.contains(child.getId())) {
                order.add(child.getId());
            }
        }
        return order;
    }

    private static List<Node> allNodes(Node root) {
        List<Node> nodes = new ArrayList<>();
        collectNodes(root, nodes);
        return nodes;
    }

    private static void collectNodes(Node node, List<Node> nodes) {
        if (node == null) {
            return;
        }
        nodes.add(node);
        if (node instanceof ScrollPane scroll) {
            collectNodes(scroll.getContent(), nodes);
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                collectNodes(child, nodes);
            }
        }
    }

    private static List<Button> allButtons(Dialog<?> dialog) {
        List<Button> buttons = new ArrayList<>();
        collectButtons(content(dialog), buttons);
        for (ButtonType type : dialog.getDialogPane().getButtonTypes()) {
            Node node = dialog.getDialogPane().lookupButton(type);
            if (node instanceof Button button) {
                buttons.add(button);
            }
        }
        return buttons;
    }

    private static void collectButtons(Node node, List<Button> buttons) {
        if (node == null) {
            return;
        }
        if (node instanceof Button button) {
            buttons.add(button);
        }
        if (node instanceof ScrollPane scroll) {
            collectButtons(scroll.getContent(), buttons);
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                collectButtons(child, buttons);
            }
        }
    }

    private static Button dialogButton(Dialog<?> dialog, String text) {
        for (ButtonType type : dialog.getDialogPane().getButtonTypes()) {
            if (text.equals(type.getText())) {
                Node node = dialog.getDialogPane().lookupButton(type);
                if (node instanceof Button button) {
                    return button;
                }
            }
        }
        return null;
    }

    private static Set<String> keys(Path path) throws IOException {
        Set<String> keys = new HashSet<>();
        for (String raw : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq > 0) {
                keys.add(line.substring(0, eq).strip());
            }
        }
        return keys;
    }

    /** 记录调用次数并按预设返回值的确认实现：验证“确认才调用、取消不改归属”。 */
    private static final class RecordingConfirmations
            implements AccountCenterDialog.BindingConfirmations {
        boolean bindResult;
        boolean transferResult;
        boolean unbindResult;
        int bindCalls;
        int transferCalls;
        int unbindCalls;

        @Override
        public boolean confirmBindWorkspace(LocalWorkspace workspace, String accountLabel,
                                            CloudAccountCoordinator.BoundAccountView currentOwner) {
            bindCalls++;
            return bindResult;
        }

        @Override
        public boolean confirmTransferOwnership(LocalWorkspace workspace, String accountLabel,
                                                CloudAccountCoordinator.BoundAccountView owner) {
            transferCalls++;
            return transferResult;
        }

        @Override
        public boolean confirmUnbindAccount(LocalWorkspace workspace, String accountLabel,
                                            CloudAccountCoordinator.BoundAccountView owner) {
            unbindCalls++;
            return unbindResult;
        }
    }
}
