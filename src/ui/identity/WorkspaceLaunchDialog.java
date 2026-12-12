package ui.identity;

import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import util.LanguageManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 本地模式首启/工作区选择对话框。
 *
 * <p>只展示本机工作区与本机账号：不连接云端、不发起网络请求，也不把本地账号表述为真实云登录。
 * 返回 {@link Choice}：进入某个本地工作区、可选携带本地账号；或退出应用。</p>
 */
public final class WorkspaceLaunchDialog {
    private static volatile boolean signInRequested;
    private static volatile boolean launchShown;
    public static boolean wasShown() { return launchShown; }
    public static boolean consumeSignInRequest() {
        boolean value=signInRequested; signInRequested=false; return value;
    }

    /** 用户选择结果：workspace 为空且 exit=true 表示退出；否则进入所选工作区。 */
    public record Choice(LocalWorkspace workspace, AccountIdentity account, boolean exit) {
    }

    static final String ID_WORKSPACE_LIST = "workspace-launch-workspace-list";
    static final String ID_ACCOUNT_BOX = "workspace-launch-account-box";
    static final String ID_ACCOUNT_CREATE = "workspace-launch-account-create";
    static final String ID_ACCOUNT_BIND_WORKSPACE = "workspace-launch-account-bind-workspace";
    static final String ID_ENTER = "workspace-launch-enter";
    static final String ID_EXIT = "workspace-launch-exit";
    static final String ID_WORKSPACE_INFO = "workspace-launch-workspace-info";
    static final String ID_ERROR = "workspace-launch-error";
    static final String ID_NEW_WORKSPACE = "workspace-launch-new-workspace";
    static final String ID_LOCAL_MODE_CALLOUT = "workspace-launch-local-mode";
    static final String ID_CLOUD_HINT = "workspace-launch-cloud-hint";

    private final Window owner;
    private final WorkspaceRegistry registry;
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private ListView<LocalWorkspace> workspaceList;
    private ComboBox<AccountIdentity> accountBox;
    private CheckBox bindWorkspaceCheck;
    private Label workspaceInfo;
    private Label errorLabel;
    private Dialog<Choice> dialog;
    private ButtonType enterType;
    private ButtonType exitType;
    private String loadError;

    private WorkspaceLaunchDialog(Window owner, WorkspaceRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("WorkspaceRegistry 不能为 null");
        }
        this.owner = owner;
        this.registry = registry;
    }

    /** 显示首启/工作区选择对话框；owner 允许为空。 */
    public static Choice show(Window owner, WorkspaceRegistry registry) {
        WorkspaceLaunchDialog launcher = new WorkspaceLaunchDialog(owner, registry);
        return launcher.buildDialog().showAndWait()
                .orElseGet(() -> new Choice(null, null, true));
    }

    /** 构造但不显示对话框；供 UI 冒烟测试检查控件与文案。 */
    static Dialog<Choice> createDialog(Window owner, WorkspaceRegistry registry) {
        return new WorkspaceLaunchDialog(owner, registry).buildDialog();
    }

    private Dialog<Choice> buildDialog() {
        launchShown=true;
        // 没有工作区或只有一个工作区时不展示存储模型，只给「登录/注册」与「直接开始使用」；
        // 有多个工作区才进入空间选择与管理。
        if (loadActiveWorkspaces().size() <= 1) return buildWelcome();
        dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("workspace.launch.title"));
        dialog.setHeaderText(languageManager.getString("workspace.launch.header"));
        dialog.setResizable(true);
        IdentityDialogSupport.prepare(dialog, owner);

        VBox content = new VBox(10);
        content.setPadding(new Insets(16, 22, 10, 22));
        content.setPrefWidth(640);

        Label description = new Label(languageManager.getString("workspace.launch.description"));
        description.setWrapText(true);
        description.setMaxWidth(Double.MAX_VALUE);
        description.getStyleClass().add("label-info");

        VBox localModeCallout = new VBox(4);
        localModeCallout.setId(ID_LOCAL_MODE_CALLOUT);
        localModeCallout.getStyleClass().addAll("content-callout", "content-callout-info");
        localModeCallout.setMaxWidth(Double.MAX_VALUE);
        Label localModeTitle = new Label(languageManager.getString(
                "workspace.launch.localMode.title"));
        localModeTitle.getStyleClass().add("content-callout-title");
        Label localModeBody = new Label(languageManager.getString(
                "workspace.launch.localMode.body"));
        localModeBody.setWrapText(true);
        localModeBody.setMaxWidth(Double.MAX_VALUE);
        localModeBody.getStyleClass().add("label-info");
        localModeCallout.getChildren().addAll(localModeTitle, localModeBody);

        Label workspaceTitle = sectionTitle("workspace.launch.section.workspace");
        workspaceList = new ListView<>(FXCollections.observableArrayList(loadActiveWorkspaces()));
        workspaceList.setId(ID_WORKSPACE_LIST);
        workspaceList.setPrefHeight(130);
        workspaceList.setMinHeight(100);
        workspaceList.setCellFactory(list -> workspaceCell());
        workspaceList.setPlaceholder(placeholder("workspace.launch.empty", 280));
        workspaceList.getSelectionModel().selectedItemProperty().addListener(
                (obs, oldValue, newValue) -> updateWorkspaceInfo(newValue));
        Button newWorkspaceButton = IdentityDialogSupport.actionButton(
                "workspace.launch.new", "modern-button", "button-default");
        newWorkspaceButton.setId(ID_NEW_WORKSPACE);
        newWorkspaceButton.setOnAction(event -> createWorkspace());
        FlowPane workspaceActions = new FlowPane(8, 8, newWorkspaceButton);
        workspaceActions.setAlignment(Pos.CENTER_LEFT);

        workspaceInfo = new Label();
        workspaceInfo.setId(ID_WORKSPACE_INFO);
        workspaceInfo.setWrapText(true);
        workspaceInfo.setMaxWidth(Double.MAX_VALUE);
        workspaceInfo.getStyleClass().add("label-info");

        Label accountTitle = sectionTitle("workspace.launch.section.account");
        Label accountHint = new Label(languageManager.getString("workspace.launch.account.hint"));
        accountHint.setWrapText(true);
        accountHint.setMaxWidth(Double.MAX_VALUE);
        accountHint.getStyleClass().add("label-info");
        Label cloudHint = new Label(languageManager.getString("workspace.launch.account.cloudHint"));
        cloudHint.setId(ID_CLOUD_HINT);
        cloudHint.setWrapText(true);
        cloudHint.setMaxWidth(Double.MAX_VALUE);
        cloudHint.getStyleClass().add("label-info");

        accountBox = new ComboBox<>(FXCollections.observableArrayList(loadAccountChoices()));
        accountBox.setId(ID_ACCOUNT_BOX);
        accountBox.setMaxWidth(Double.MAX_VALUE);
        accountBox.setCellFactory(list -> accountCell());
        accountBox.setButtonCell(accountCell());
        accountBox.setValue(null);

        Button createAccountButton = IdentityDialogSupport.actionButton(
                "workspace.launch.account.create", "modern-button", "button-default");
        createAccountButton.setId(ID_ACCOUNT_CREATE);
        createAccountButton.setOnAction(event -> createLocalAccount());
        FlowPane accountActions = new FlowPane(8, 8, createAccountButton);
        accountActions.setAlignment(Pos.CENTER_LEFT);

        bindWorkspaceCheck = new CheckBox(languageManager.getString(
                "workspace.launch.account.bindWorkspace"));
        bindWorkspaceCheck.setId(ID_ACCOUNT_BIND_WORKSPACE);
        bindWorkspaceCheck.setSelected(true);

        errorLabel = new Label();
        errorLabel.setId(ID_ERROR);
        errorLabel.setWrapText(true);
        errorLabel.setMaxWidth(Double.MAX_VALUE);
        errorLabel.getStyleClass().add("field-error-text");
        errorLabel.setVisible(false);
        errorLabel.setManaged(false);

        HBox.setHgrow(accountBox, Priority.ALWAYS);
        content.getChildren().addAll(description, localModeCallout,
                workspaceTitle, workspaceList, workspaceActions, workspaceInfo,
                new javafx.scene.control.Separator(),
                accountTitle, accountHint, cloudHint, accountBox, accountActions,
                bindWorkspaceCheck, errorLabel);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().setPrefWidth(680);

        enterType = new ButtonType(languageManager.getString("workspace.launch.enter"),
                ButtonBar.ButtonData.OTHER);
        exitType = new ButtonType(languageManager.getString("workspace.launch.exit"),
                ButtonBar.ButtonData.OTHER);
        dialog.getDialogPane().getButtonTypes().addAll(enterType, exitType);
        Button enterButton = dialog.getDialogPane().lookupButton(enterType) instanceof Button button
                ? button : null;
        if (enterButton != null) {
            enterButton.setId(ID_ENTER);
            enterButton.setDefaultButton(true);
            enterButton.setMinWidth(90);
            enterButton.disableProperty().bind(
                    workspaceList.getSelectionModel().selectedItemProperty().isNull());
        }
        Button exitButton = dialog.getDialogPane().lookupButton(exitType) instanceof Button button
                ? button : null;
        if (exitButton != null) {
            exitButton.setId(ID_EXIT);
            exitButton.setMinWidth(90);
        }
        dialog.getDialogPane().addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ESCAPE) {
                exitWithoutWorkspace();
                event.consume();
            }
        });
        dialog.setResultConverter(button -> {
            if (button == enterType) {
                LocalWorkspace selected = workspaceList.getSelectionModel().getSelectedItem();
                return selected == null ? null : new Choice(selected, accountBox.getValue(), false);
            }
            if (button == exitType) {
                return new Choice(null, accountBox.getValue(), true);
            }
            return null;
        });

        selectInitialWorkspace();
        if (loadError != null) {
            showErrorLabel(IdentityDialogSupport.message("workspace.launch.error.registry", loadError));
        }
        return dialog;
    }

    private void selectInitialWorkspace() {
        if (workspaceList.getItems().isEmpty()) {
            updateWorkspaceInfo(null);
            return;
        }
        LocalWorkspace target = null;
        try {
            Optional<LocalWorkspace> active = registry.activeWorkspace();
            if (active.isPresent()) {
                target = findById(workspaceList.getItems(), active.get().id());
            }
        } catch (RuntimeException ignored) {
            // 读取当前工作区失败时退回第一条，不阻塞首启界面
        }
        workspaceList.getSelectionModel().select(target == null
                ? workspaceList.getItems().get(0) : target);
    }

    private void updateWorkspaceInfo(LocalWorkspace workspace) {
        if (workspaceInfo == null) {
            return;
        }
        if (workspace == null) {
            workspaceInfo.setText("");
            return;
        }
        workspaceInfo.setText(workspace.displayName());
    }

    /** First use presents product choices; the storage model remains an implementation detail. */
    private Dialog<Choice> buildWelcome() {
        dialog=new Dialog<>();
        dialog.setTitle("FitnessAnalyzer");
        dialog.setResizable(true);
        IdentityDialogSupport.prepare(dialog,owner);
        Label mark=new Label("FA"); mark.getStyleClass().add("identity-welcome-mark");
        mark.setStyle("-fx-font-size: 28px; -fx-font-weight: bold; -fx-text-fill: -theme-accent;");
        Label title=new Label(languageManager.getString("onboarding.title"));
        title.getStyleClass().add("identity-welcome-title"); title.setWrapText(true);
        title.setStyle("-fx-font-size: 30px; -fx-font-weight: bold;");
        Label body=new Label(languageManager.getString("onboarding.body"));
        body.getStyleClass().add("label-info"); body.setWrapText(true); body.setMaxWidth(440);
        body.setStyle("-fx-font-size: 16px;");
        Label local=new Label(languageManager.getString("onboarding.local"));
        local.getStyleClass().add("label-info"); local.setWrapText(true); local.setMaxWidth(440);
        local.setStyle("-fx-font-size: 14px;");
        errorLabel=new Label(); errorLabel.setId(ID_ERROR);errorLabel.setWrapText(true);
        errorLabel.getStyleClass().add("field-error-text");
        VBox content=new VBox(20,mark,title,body,local,errorLabel);
        content.setPadding(new Insets(32,36,24,36));content.setPrefWidth(530);
        content.setAlignment(Pos.CENTER_LEFT);
        // 首启卡片在 800×600 下有大量空白留在下半屏：外框铺满对话框，内容块垂直居中。
        javafx.scene.layout.StackPane frame=new javafx.scene.layout.StackPane(content);
        frame.setAlignment(Pos.CENTER_LEFT);
        frame.getStyleClass().add("identity-welcome");
        dialog.getDialogPane().setContent(frame);
        dialog.getDialogPane().setPrefWidth(550);
        ButtonType login=new ButtonType(languageManager.getString("onboarding.login"),ButtonBar.ButtonData.OTHER);
        enterType=new ButtonType(languageManager.getString("onboarding.start"),ButtonBar.ButtonData.OTHER);
        exitType=new ButtonType(languageManager.getString("workspace.launch.exit"),ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(login,enterType,exitType);
        ((Button)dialog.getDialogPane().lookupButton(login)).setId("workspace-launch-login");
        ((Button)dialog.getDialogPane().lookupButton(enterType)).setId(ID_ENTER);
        ((Button)dialog.getDialogPane().lookupButton(enterType)).setDefaultButton(true);
        ((Button)dialog.getDialogPane().lookupButton(exitType)).setId(ID_EXIT);
        for(ButtonType action:List.of(login,enterType)) {
            Button button=(Button)dialog.getDialogPane().lookupButton(action);
            button.setMinWidth(150);
            button.addEventFilter(javafx.event.ActionEvent.ACTION,event->{
                try {
                    List<LocalWorkspace> spaces=loadActiveWorkspaces();
                    LocalWorkspace workspace=spaces.isEmpty()?WorkspaceBootstrap.createDefaultWorkspace(
                            registry,null,languageManager.getString("workspace.new.defaultName")):spaces.get(0);
                    signInRequested=action==login;
                    dialog.setResult(new Choice(workspace,null,false));
                } catch(RuntimeException failure) {
                    errorLabel.setText(languageManager.getString("onboarding.error"));event.consume();
                }
            });
        }
        dialog.setResultConverter(action -> action==exitType ? new Choice(null,null,true) : dialog.getResult());
        return dialog;
    }

    private void createWorkspace() {
        String name = IdentityDialogSupport.promptName(owner,
                "workspace.new.title", "workspace.new.header",
                languageManager.getString("workspace.new.defaultName"), "workspace.name.empty");
        if (name == null) {
            return;
        }
        if (name.isBlank()) {
            name = languageManager.getString("workspace.new.defaultName");
        }
        try {
            LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(registry, null, name);
            refreshWorkspaceList(workspace.id());
        } catch (RuntimeException failure) {
            IdentityDialogSupport.showError(owner, "account.center.error.title",
                    "account.center.error.message", messageOf(failure));
        }
    }

    private void createLocalAccount() {
        String name = IdentityDialogSupport.promptName(owner,
                "workspace.launch.account.prompt.title", "workspace.launch.account.prompt.header",
                languageManager.getString("workspace.launch.account.defaultName"), null);
        if (name == null) {
            return;
        }
        try {
            AccountIdentity account = registry.createLocalAccount(name);
            refreshAccountChoices(account.id());
            if (bindWorkspaceCheck != null && bindWorkspaceCheck.isSelected()) {
                String workspaceName = name.isBlank()
                        ? languageManager.getString("workspace.new.defaultName") : name;
                LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(
                        registry, account, workspaceName);
                refreshWorkspaceList(workspace.id());
            }
        } catch (RuntimeException failure) {
            IdentityDialogSupport.showError(owner, "account.center.error.title",
                    "account.center.error.message", messageOf(failure));
        }
    }

    private void refreshWorkspaceList(String preferredId) {
        List<LocalWorkspace> workspaces = loadActiveWorkspaces();
        workspaceList.getItems().setAll(workspaces);
        LocalWorkspace target = findById(workspaces, preferredId);
        if (target == null) {
            LocalWorkspace selected = workspaceList.getSelectionModel().getSelectedItem();
            target = selected == null ? null : findById(workspaces, selected.id());
        }
        if (target == null && !workspaces.isEmpty()) {
            target = workspaces.get(0);
        }
        workspaceList.getSelectionModel().select(target);
        updateWorkspaceInfo(target);
    }

    private void refreshAccountChoices(String preferredAccountId) {
        accountBox.getItems().setAll(loadAccountChoices());
        AccountIdentity target = null;
        for (AccountIdentity account : accountBox.getItems()) {
            if (account != null && account.id().equals(preferredAccountId)) {
                target = account;
                break;
            }
        }
        accountBox.setValue(target);
    }

    private List<LocalWorkspace> loadActiveWorkspaces() {
        try {
            return registry.listActiveWorkspaces();
        } catch (RuntimeException failure) {
            loadError = messageOf(failure);
            return new ArrayList<>();
        }
    }

    private List<AccountIdentity> loadAccountChoices() {
        List<AccountIdentity> choices = new ArrayList<>();
        choices.add(null);
        try {
            for (AccountIdentity account : registry.listAccounts()) {
                if (account.local()) {
                    choices.add(account);
                }
            }
        } catch (RuntimeException failure) {
            loadError = messageOf(failure);
        }
        return choices;
    }

    private void exitWithoutWorkspace() {
        if (dialog == null) {
            return;
        }
        Node exitNode = dialog.getDialogPane().lookupButton(exitType);
        if (exitNode instanceof Button button) {
            button.fire();
        } else {
            dialog.setResult(new Choice(null, accountBox == null ? null : accountBox.getValue(), true));
            dialog.close();
        }
    }

    private ListCell<LocalWorkspace> workspaceCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(LocalWorkspace workspace, boolean empty) {
                super.updateItem(workspace, empty);
                if (empty || workspace == null) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                String lastOpened = workspace.lastOpenedAt() == null
                        || workspace.lastOpenedAt().isBlank()
                        ? languageManager.getString("workspace.launch.lastOpened.never")
                        : IdentityDialogSupport.message("workspace.launch.lastOpened.value",
                        IdentityDialogSupport.formatTimestamp(workspace.lastOpenedAt()));
                setText(workspace.displayName() + "  ·  " + lastOpened);
                setTooltip(new Tooltip(workspace.directory() == null
                        ? "" : workspace.directory().toString()));
            }
        };
    }

    private ListCell<AccountIdentity> accountCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(AccountIdentity account, boolean empty) {
                super.updateItem(account, empty);
                if (empty) {
                    setText(null);
                    return;
                }
                if (account == null) {
                    setText(languageManager.getString("workspace.launch.account.none"));
                    return;
                }
                setText(account.displayName() + "  ·  "
                        + languageManager.getString("workspace.launch.account.localTag"));
            }
        };
    }

    private Label sectionTitle(String key) {
        Label label = new Label(languageManager.getString(key));
        label.getStyleClass().add("label-bold-13");
        return label;
    }

    private Label placeholder(String key, double width) {
        Label label = new Label(languageManager.getString(key));
        label.setWrapText(true);
        label.setMaxWidth(width);
        label.getStyleClass().add("label-info");
        return label;
    }

    private void showErrorLabel(String message) {
        errorLabel.setText(message);
        errorLabel.setVisible(true);
        errorLabel.setManaged(true);
    }

    private static LocalWorkspace findById(List<LocalWorkspace> workspaces, String id) {
        if (id == null) {
            return null;
        }
        for (LocalWorkspace workspace : workspaces) {
            if (id.equals(workspace.id())) {
                return workspace;
            }
        }
        return null;
    }

    private static String messageOf(RuntimeException failure) {
        return failure == null || failure.getMessage() == null
                ? "unknown error" : failure.getMessage();
    }
}
