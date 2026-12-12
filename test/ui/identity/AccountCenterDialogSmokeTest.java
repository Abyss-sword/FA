package ui.identity;

import application.identity.AccountIdentity;
import application.identity.DeviceIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.identity.IdentityDatabase;
import util.LanguageManager;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 账号中心冒烟测试：真实临时身份库 + 真实 Dialog（不显示），检查当前工作区信息、工作区管理、
 * 本地账号绑定、授权/设备/云服务说明与切换按钮禁用态。
 */
class AccountCenterDialogSmokeTest {

    private static boolean fxReady;
    private static Path dataDir;

    @TempDir
    Path root;

    @BeforeAll
    static void setUp() throws Exception {
        dataDir = Files.createTempDirectory("fa-identity-ui-center-");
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
    @DisplayName("账号中心：当前信息/工作区/本地账号/授权/设备/云服务说明完整")
    void showsAllSections() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        WorkspaceRegistry registry = registry();
        AccountIdentity account = registry.createLocalAccount("测试用户");
        LocalWorkspace current = WorkspaceBootstrap.createDefaultWorkspace(
                registry, account, "主工作区");
        WorkspaceBootstrap.recordBusinessSchema(registry, current, 20);
        registry.setActiveWorkspace(current.id());
        LocalWorkspace second = WorkspaceBootstrap.createDefaultWorkspace(
                registry, null, "第二工作区");
        LocalWorkspace storedCurrent = registry.findWorkspace(current.id()).orElseThrow();

        IdentityUiFxSupport.onFx(() -> {
            Dialog<AccountCenterDialog.Request> dialog = AccountCenterDialog.createDialog(
                    null, registry, account, storedCurrent);
            DialogPane pane = dialog.getDialogPane();
            LanguageManager lang = LanguageManager.getInstance();
            assertEquals(lang.getString("account.center.title"), dialog.getTitle());
            assertNull(pane.getHeaderText(),
                    "账号中心改用分区导航与页面内标题，不再显示长标题栏说明");
            Node content = pane.getContent();
            assertNotNull(content);
            javafx.scene.control.TabPane navigation = (javafx.scene.control.TabPane)
                    IdentityUiFxSupport.findById(content, "account-center-navigation");
            assertNotNull(navigation, "账号中心必须是分区导航，不是长滚动页面");
            assertEquals(7, navigation.getTabs().size(), "账号中心应有 7 个分区");
            String[] navKeys = {"account.nav.overview", "account.nav.profile",
                    "account.nav.security", "account.nav.data", "account.nav.features",
                    "account.nav.advanced", "account.nav.cloudBackup"};
            for (int i = 0; i < navKeys.length; i++) {
                assertEquals(lang.getString(navKeys[i]), navigation.getTabs().get(i).getText(),
                        "分区导航文案必须与 i18n 一致（第 " + (i + 1) + " 段）");
            }
            assertNotNull(IdentityUiFxSupport.findById(content, CloudBackupPage.ID_STATUS),
                    "第 7 个分区必须是可用的云备份页");

            Label currentName = (Label) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_CURRENT_NAME);
            assertNotNull(currentName);
            assertEquals(IdentityDialogSupport.message("account.center.current.name",
                    storedCurrent.displayName()), currentName.getText());

            Label currentDirectory = (Label) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_CURRENT_DIRECTORY);
            assertNotNull(currentDirectory);
            assertEquals(IdentityDialogSupport.message("account.center.current.directory",
                    storedCurrent.directory()), currentDirectory.getText());

            Label currentSchema = (Label) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_CURRENT_SCHEMA);
            assertNotNull(currentSchema);
            assertEquals(IdentityDialogSupport.message("account.center.current.schema", 20),
                    currentSchema.getText());

            Label lastOpened = (Label) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_CURRENT_LAST_OPENED);
            assertNotNull(lastOpened);
            assertTrue(lastOpened.getText().contains("最近打开"),
                    "应显示最近打开时间，实际=" + lastOpened.getText());

            @SuppressWarnings("unchecked")
            ListView<LocalWorkspace> workspaceList = (ListView<LocalWorkspace>)
                    IdentityUiFxSupport.findById(content, AccountCenterDialog.ID_WORKSPACE_LIST);
            assertNotNull(workspaceList);
            assertEquals(2, workspaceList.getItems().size());
            assertEquals(storedCurrent.id(),
                    workspaceList.getSelectionModel().getSelectedItem().id());

            Button switchButton = dialogButton(pane,
                    lang.getString("account.center.workspace.switch"));
            assertNotNull(switchButton);
            assertTrue(switchButton.isDisabled(), "选中当前工作区时切换按钮应禁用");
            assertTrue(switchButton.getMinWidth() >= 90);
            workspaceList.getSelectionModel().select(
                    workspaceList.getItems().stream()
                            .filter(workspace -> workspace.id().equals(second.id()))
                            .findFirst().orElseThrow());
            assertFalse(switchButton.isDisabled(), "选中其他工作区时切换按钮应可用");

            @SuppressWarnings("unchecked")
            ListView<AccountIdentity> accountList = (ListView<AccountIdentity>)
                    IdentityUiFxSupport.findById(content, AccountCenterDialog.ID_ACCOUNT_LIST);
            assertNotNull(accountList);
            assertEquals(1, accountList.getItems().size());
            assertEquals(account.id(), accountList.getItems().get(0).id());
            assertEquals(account.id(), accountList.getSelectionModel().getSelectedItem().id());

            Button bind = (Button) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_ACCOUNT_BIND);
            Button unbind = (Button) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_ACCOUNT_UNBIND);
            assertNotNull(bind);
            assertNotNull(unbind);
            assertTrue(bind.isDisabled(), "账号已绑定当前工作区时绑定按钮应禁用");
            assertFalse(unbind.isDisabled(), "已绑定时解除绑定按钮应可用");

            Node entitlementBox = IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_ENTITLEMENT_BOX);
            assertNotNull(entitlementBox);
            List<String> entitlementTexts = IdentityUiFxSupport.labelTexts(entitlementBox);
            assertTrue(entitlementTexts.contains(lang.getString(
                    "account.center.entitlement.local_core")));
            assertTrue(entitlementTexts.contains(lang.getString(
                    "account.center.entitlement.local_agent")));
            assertTrue(entitlementTexts.contains(lang.getString(
                    "account.center.entitlement.cloud_sync")));
            assertTrue(entitlementTexts.contains(lang.getString(
                    "account.center.entitlement.cloud_backup")));
            assertEquals(2, Collections.frequency(entitlementTexts,
                    lang.getString("account.center.entitlement.available")),
                    "local_core/local_agent 应显示为可用");
            assertEquals(2, Collections.frequency(entitlementTexts,
                    lang.getString("account.center.entitlement.unavailable")),
                    "cloud_sync/cloud_backup 应显示为不可用");
            assertEquals(2, Collections.frequency(entitlementTexts,
                    lang.getString("account.center.entitlement.not_connected")),
                    "云功能来源应为 NOT_CONNECTED");

            @SuppressWarnings("unchecked")
            ListView<DeviceIdentity> deviceList = (ListView<DeviceIdentity>)
                    IdentityUiFxSupport.findById(content, AccountCenterDialog.ID_DEVICE_LIST);
            assertNotNull(deviceList);
            assertEquals(1, deviceList.getItems().size());
            Button revoke = (Button) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_DEVICE_REVOKE);
            assertNotNull(revoke);
            assertFalse(revoke.isDisabled(), "选中未注销设备时注销按钮应可用");

            Label cloudMessage = (Label) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_CLOUD_MESSAGE);
            assertNotNull(cloudMessage);
            assertEquals(lang.getString("account.center.cloud.message"), cloudMessage.getText());
            assertTrue(cloudMessage.getText().contains("核心功能无需账号"),
                    "本地模式必须明确核心功能无需账号，实际=" + cloudMessage.getText());
            assertTrue(cloudMessage.getText().contains("云服务未连接"));

            Button newWorkspace = (Button) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_WORKSPACE_NEW);
            Button rename = (Button) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_WORKSPACE_RENAME);
            Button archive = (Button) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_WORKSPACE_ARCHIVE);
            assertNotNull(newWorkspace);
            assertNotNull(rename);
            assertNotNull(archive);
            assertTrue(newWorkspace.getMinWidth() >= 90);
            assertTrue(rename.getMinWidth() >= 90);
            assertTrue(archive.getMinWidth() >= 90);
            assertFalse(archive.isDisabled(), "选中使用中的工作区时归档可用（点击后二次确认）");

            AccountCenterDialog.Request request = new AccountCenterDialog.Request(second, account);
            assertEquals(second, request.switchTo());
            assertEquals(account, request.account());
            AccountCenterDialog.Request closeRequest = new AccountCenterDialog.Request(null, account);
            assertNull(closeRequest.switchTo());
            return null;
        });
    }

    @Test
    @DisplayName("没有当前工作区/账号时：显示空状态且不抛异常")
    void buildsWithoutCurrentWorkspace() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        WorkspaceRegistry registry = registry();

        IdentityUiFxSupport.onFx(() -> {
            Dialog<AccountCenterDialog.Request> dialog = AccountCenterDialog.createDialog(
                    null, registry, null, null);
            DialogPane pane = dialog.getDialogPane();
            LanguageManager lang = LanguageManager.getInstance();
            Node content = pane.getContent();

            Label currentName = (Label) IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_CURRENT_NAME);
            assertNotNull(currentName);
            assertEquals(lang.getString("account.center.current.none"), currentName.getText());

            Node entitlementBox = IdentityUiFxSupport.findById(
                    content, AccountCenterDialog.ID_ENTITLEMENT_BOX);
            assertNotNull(entitlementBox);
            assertTrue(IdentityUiFxSupport.labelTexts(entitlementBox).contains(
                    lang.getString("account.center.entitlement.empty")));

            @SuppressWarnings("unchecked")
            ListView<AccountIdentity> accountList = (ListView<AccountIdentity>)
                    IdentityUiFxSupport.findById(content, AccountCenterDialog.ID_ACCOUNT_LIST);
            assertNotNull(accountList);
            assertTrue(accountList.getItems().isEmpty());

            Button switchButton = dialogButton(pane,
                    lang.getString("account.center.workspace.switch"));
            assertNotNull(switchButton);
            assertTrue(switchButton.isDisabled());

            @SuppressWarnings("unchecked")
            ListView<LocalWorkspace> workspaceList = (ListView<LocalWorkspace>)
                    IdentityUiFxSupport.findById(content, AccountCenterDialog.ID_WORKSPACE_LIST);
            assertNotNull(workspaceList);
            assertTrue(workspaceList.getItems().isEmpty());
            return null;
        });
    }

    private WorkspaceRegistry registry() {
        IdentityDatabase database = new IdentityDatabase(root.resolve("identity.db"));
        database.initialize();
        return new WorkspaceRegistry(database, root);
    }

    private static Button dialogButton(DialogPane pane, String text) {
        for (ButtonType type : pane.getButtonTypes()) {
            if (text.equals(type.getText())) {
                return pane.lookupButton(type) instanceof Button button ? button : null;
            }
        }
        return null;
    }
}
