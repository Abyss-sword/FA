package ui.identity;

import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 首启本地模式/工作区选择对话框冒烟测试：构造真实 Dialog 与真实临时身份库，检查关键控件、
 * 文案与禁用态；不显示窗口、不点击完整流程、不访问网络。
 */
class WorkspaceLaunchDialogSmokeTest {

    private static boolean fxReady;
    private static Path dataDir;

    @TempDir
    Path root;

    @BeforeAll
    static void setUp() throws Exception {
        dataDir = Files.createTempDirectory("fa-identity-ui-launch-");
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
    @DisplayName("多个工作区时：列表选中、进入可用、关键文案标注本地环境")
    void buildsWithWorkspaceAndLocalAccount() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        WorkspaceRegistry registry = registry();
        LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null, "工作区 A");
        WorkspaceBootstrap.createDefaultWorkspace(registry, null, "工作区 B");
        registry.setActiveWorkspace(workspace.id());
        AccountIdentity account = registry.createLocalAccount("测试用户");

        Dialog<WorkspaceLaunchDialog.Choice> dialog = IdentityUiFxSupport.onFx(
                () -> WorkspaceLaunchDialog.createDialog(null, registry));
        DialogPane pane = dialog.getDialogPane();
        LanguageManager lang = LanguageManager.getInstance();

        assertEquals(lang.getString("workspace.launch.title"), dialog.getTitle());
        assertEquals(lang.getString("workspace.launch.header"), pane.getHeaderText());
        assertNotNull(pane.getContent(), "对话框必须有内容区");

        Node content = pane.getContent();
        @SuppressWarnings("unchecked")
        ListView<LocalWorkspace> workspaceList = (ListView<LocalWorkspace>)
                IdentityUiFxSupport.findById(content, WorkspaceLaunchDialog.ID_WORKSPACE_LIST);
        assertNotNull(workspaceList, "多个工作区时必须存在工作区列表");
        assertEquals(2, workspaceList.getItems().size(), "已有多个工作区时才展示选择与管理");
        assertNotNull(workspaceList.getSelectionModel().getSelectedItem(), "应默认选中当前工作区");
        assertEquals(workspace.id(), workspaceList.getSelectionModel().getSelectedItem().id());

        @SuppressWarnings("unchecked")
        ComboBox<AccountIdentity> accountBox = (ComboBox<AccountIdentity>)
                IdentityUiFxSupport.findById(content, WorkspaceLaunchDialog.ID_ACCOUNT_BOX);
        assertNotNull(accountBox, "必须存在本地账号选择框");
        assertEquals(2, accountBox.getItems().size(), "第一项为「不绑定」，其后为本地账号");
        assertNull(accountBox.getItems().get(0));
        assertEquals(account.id(), accountBox.getItems().get(1).id());
        assertNull(accountBox.getValue(), "默认不绑定本地账号");
        assertTrue(accountBox.getItems().get(1).local());

        Button enter = dialogButton(pane, lang.getString("workspace.launch.enter"));
        assertNotNull(enter, "必须有「进入所选工作区」按钮");
        assertFalse(enter.isDisabled(), "已选中工作区时进入按钮应可用");
        assertTrue(enter.getMinWidth() >= 90, "按钮最小宽度至少 90px");

        Button exit = dialogButton(pane, lang.getString("workspace.launch.exit"));
        assertNotNull(exit, "必须有「退出应用」按钮");
        assertTrue(exit.getMinWidth() >= 90);

        Button newWorkspace = (Button) IdentityUiFxSupport.findById(
                content, WorkspaceLaunchDialog.ID_NEW_WORKSPACE);
        assertNotNull(newWorkspace);
        assertEquals(lang.getString("workspace.launch.new"), newWorkspace.getText());
        assertFalse(newWorkspace.isDisabled());
        assertTrue(newWorkspace.getMinWidth() >= 90);

        Button newAccount = (Button) IdentityUiFxSupport.findById(
                content, WorkspaceLaunchDialog.ID_ACCOUNT_CREATE);
        assertNotNull(newAccount);
        assertEquals(lang.getString("workspace.launch.account.create"), newAccount.getText());
        assertFalse(newAccount.isDisabled());

        CheckBox bindWorkspace = (CheckBox) IdentityUiFxSupport.findById(
                content, WorkspaceLaunchDialog.ID_ACCOUNT_BIND_WORKSPACE);
        assertNotNull(bindWorkspace);
        assertTrue(bindWorkspace.isSelected(), "新建账号时默认同时新建绑定工作区");

        List<String> labelTexts = IdentityUiFxSupport.labelTexts(content);
        assertTrue(labelTexts.contains(lang.getString("workspace.launch.description")));
        assertTrue(labelTexts.contains(lang.getString("workspace.launch.account.hint")));
        assertTrue(labelTexts.contains(lang.getString("workspace.launch.localMode.title")),
                "首启必须明确核心功能无需账号");
        assertTrue(labelTexts.stream().anyMatch(text -> text.contains("系统浏览器")),
                "必须说明云账号通过系统浏览器登录，不能暗示模拟登录");
        Node cloudHint = IdentityUiFxSupport.findById(
                content, WorkspaceLaunchDialog.ID_CLOUD_HINT);
        assertNotNull(cloudHint, "必须提供云账号登录说明");
        assertFalse(labelTexts.stream().anyMatch(text -> text.contains("模拟登录")),
                "不得出现模拟登录字样");

        WorkspaceLaunchDialog.Choice enterChoice = new WorkspaceLaunchDialog.Choice(
                workspace, account, false);
        assertEquals(workspace, enterChoice.workspace());
        assertEquals(account, enterChoice.account());
        assertFalse(enterChoice.exit());
        WorkspaceLaunchDialog.Choice exitChoice = new WorkspaceLaunchDialog.Choice(null, null, true);
        assertTrue(exitChoice.exit());
        assertNull(exitChoice.workspace());
    }

    @Test
    @DisplayName("没有任何工作区时：首启只给登录/注册与直接开始使用，开始会建出默认工作区")
    void emptyRegistryShowsFirstRunChoices() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        WorkspaceRegistry registry = registry();
        LanguageManager lang = LanguageManager.getInstance();

        Dialog<WorkspaceLaunchDialog.Choice> dialog = IdentityUiFxSupport.onFx(
                () -> WorkspaceLaunchDialog.createDialog(null, registry));
        DialogPane pane = dialog.getDialogPane();
        Node content = pane.getContent();
        assertNotNull(content, "首启页面必须有内容区");
        assertEquals("FitnessAnalyzer", dialog.getTitle());
        String header = pane.getHeaderText();
        assertTrue(header == null || "FitnessAnalyzer".equals(header),
                "首启不再使用长标题栏说明，信息层级改由页面主体承担，实际=" + header);

        List<String> labelTexts = IdentityUiFxSupport.labelTexts(content);
        assertTrue(labelTexts.contains(lang.getString("onboarding.title")),
                "首启必须给出明确的产品标题，实际=" + labelTexts);
        assertTrue(labelTexts.contains(lang.getString("onboarding.body")));
        assertTrue(labelTexts.contains(lang.getString("onboarding.local")),
                "首启必须明确训练数据保存在本机、无需账号");
        assertFalse(labelTexts.stream().anyMatch(text -> text.contains("workspace")
                        || text.contains("issuer") || text.contains("provider")),
                "首启不得让新用户先理解 workspace/issuer/provider 等技术概念");

        Button login = dialogButton(pane, lang.getString("onboarding.login"));
        assertNotNull(login, "首启必须提供登录/注册入口");
        assertEquals("workspace-launch-login", login.getId());
        assertTrue(login.getMinWidth() >= 150, "首启按钮不得被压窄");

        Button start = dialogButton(pane, lang.getString("onboarding.start"));
        assertNotNull(start, "首启必须提供「直接开始使用」");
        assertEquals(WorkspaceLaunchDialog.ID_ENTER, start.getId());
        assertTrue(start.isDefaultButton(), "「直接开始使用」是首启默认动作");
        assertEquals(lang.getString("onboarding.start"), start.getText(),
                "按钮文案不得被通用对话框逻辑改成「确定」");
        assertFalse(start.isDisabled(), "没有工作区时也要能直接开始使用");

        Button exit = dialogButton(pane, lang.getString("workspace.launch.exit"));
        assertNotNull(exit, "即使没有工作区也应允许退出应用");
        assertFalse(exit.isDisabled());

        IdentityUiFxSupport.onFx(() -> {
            start.fire();
            return null;
        });
        WorkspaceLaunchDialog.Choice choice = dialog.getResult();
        assertNotNull(choice, "点「直接开始使用」必须产生结果");
        assertFalse(choice.exit());
        assertNotNull(choice.workspace(), "首启必须自动建出一个可用的本地工作区");
        assertTrue(registry.listWorkspaces().stream()
                        .anyMatch(space -> space.id().equals(choice.workspace().id())),
                "新建的工作区必须写进身份库");
        assertFalse(WorkspaceLaunchDialog.consumeSignInRequest(),
                "直接开始使用不得触发账号登录");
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
