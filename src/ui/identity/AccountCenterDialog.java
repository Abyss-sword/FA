package ui.identity;

import application.cloud.api.CloudAccount;
import application.cloud.api.CloudDevice;
import application.cloud.api.CloudEntitlement;
import application.cloud.api.CloudWorkspace;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudSessionState;
import application.identity.AccountBindingService;
import application.identity.AccountIdentity;
import application.identity.DeviceIdentity;
import application.identity.Entitlement;
import application.identity.EntitlementService;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceRegistry;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import ui.DialogButtons;
import ui.Toast;
import util.LanguageManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 账号中心：云账号状态、当前工作区与数据归属的统一入口。
 *
 * <p><b>信息层级</b>（自上而下）：</p>
 * <ol>
 *   <li>顶部三卡：云账号状态、当前工作区、数据归属（本地/云账号）；</li>
 *   <li>核心功能无需账号的本地模式说明；</li>
 *   <li>账号与绑定（登录 ≠ 绑定；未绑定显式确认、归属冲突保持现状/转移/选择工作区）；</li>
 *   <li>资料（云账号资料 + 本机身份）；</li>
 *   <li>设备与安全（云会话状态、本机设备、云端设备撤销）；</li>
 *   <li>数据与隐私（本机数据、云端元数据、工作区与数据目录）；</li>
 *   <li>权益；</li>
 *   <li>服务（云服务信息、云端工作区映射）。</li>
 * </ol>
 *
 * <p><b>安全语义</b>：登录只认证身份（{@link CloudAccountCoordinator#signInForWorkspace}），
 * 不写也不删工作区归属。绑定、解除本机绑定、转移归属都经过二次确认，且归属冲突时默认
 * 保持现状；本类不会自动解绑或改绑任何工作区。所有云操作失败都只显示脱敏错误，
 * 不弹出令牌、完整邮箱或 subject。</p>
 */
public final class AccountCenterDialog {

    /** 关闭对话框时 switchTo 为空；account 为当前选中的本地账号（没有则为传入账号）。 */
    public record Request(LocalWorkspace switchTo, AccountIdentity account) {
    }

    // ---------------------------------------------------------------- 控件 id（冒烟测试/视觉审查依赖）

    static final String ID_CURRENT_NAME = "account-center-current-name";
    static final String ID_CURRENT_DIRECTORY = "account-center-current-directory";
    static final String ID_CURRENT_SCHEMA = "account-center-current-schema";
    static final String ID_CURRENT_LAST_OPENED = "account-center-current-last-opened";
    static final String ID_CURRENT_STATE = "account-center-current-state";
    static final String ID_WORKSPACE_LIST = "account-center-workspace-list";
    static final String ID_WORKSPACE_NEW = "account-center-workspace-new";
    static final String ID_WORKSPACE_RENAME = "account-center-workspace-rename";
    static final String ID_WORKSPACE_ARCHIVE = "account-center-workspace-archive";
    static final String ID_WORKSPACE_SWITCH = "account-center-workspace-switch";
    static final String ID_ACCOUNT_LIST = "account-center-account-list";
    static final String ID_ACCOUNT_CREATE = "account-center-account-create";
    static final String ID_ACCOUNT_BIND = "account-center-account-bind";
    static final String ID_ACCOUNT_UNBIND = "account-center-account-unbind";
    static final String ID_ENTITLEMENT_BOX = "account-center-entitlement-box";
    static final String ID_DEVICE_LIST = "account-center-device-list";
    static final String ID_DEVICE_REVOKE = "account-center-device-revoke";
    static final String ID_CLOUD_MESSAGE = "account-center-cloud-message";
    static final String ID_CLOUD_STATUS = "account-center-cloud-status";
    static final String ID_CLOUD_IDENTITY = "account-center-cloud-identity";
    static final String ID_CLOUD_ACCOUNT_META = "account-center-cloud-account-meta";
    static final String ID_CLOUD_PROGRESS = "account-center-cloud-progress";
    static final String ID_CLOUD_ERROR = "account-center-cloud-error";
    static final String ID_CLOUD_ACCOUNT_BINDING = "account-center-cloud-account-binding";
    static final String ID_CLOUD_SIGN_IN = "account-center-cloud-sign-in";
    static final String ID_CLOUD_REGISTER = "account-center-cloud-register";
    static final String ID_CLOUD_REFRESH = "account-center-cloud-refresh";
    static final String ID_CLOUD_SIGN_OUT = "account-center-cloud-sign-out";
    static final String ID_CLOUD_CANCEL = "account-center-cloud-cancel";
    static final String ID_CLOUD_BIND_ACCOUNT = "account-center-cloud-bind-account";
    static final String ID_CLOUD_UNBIND_ACCOUNT = "account-center-cloud-unbind-account";
    static final String ID_CLOUD_BIND_WORKSPACE = "account-center-cloud-bind-workspace";
    static final String ID_CLOUD_UNBIND_WORKSPACE = "account-center-cloud-unbind-workspace";
    static final String ID_CLOUD_REFRESH_WORKSPACE = "account-center-cloud-refresh-workspace";
    static final String ID_CLOUD_WORKSPACE_STATUS = "account-center-cloud-workspace-status";
    static final String ID_CLOUD_WORKSPACE_ID = "account-center-cloud-workspace-id";
    static final String ID_CLOUD_DEVICE_LIST = "account-center-cloud-device-list";
    static final String ID_CLOUD_DEVICE_REGISTER = "account-center-cloud-device-register";
    static final String ID_CLOUD_DEVICE_REVOKE = "account-center-cloud-device-revoke";
    static final String ID_CLOUD_ENTITLEMENT_BOX = "account-center-cloud-entitlement-box";
    static final String ID_CLOUD_EDIT_DISPLAY_NAME = "account-center-cloud-edit-display-name";
    static final String ID_CLOSE = "account-center-close";
    static final String ID_ERROR = "account-center-error";

    /** 顶部摘要：账号状态/当前工作区/数据归属。 */
    static final String ID_LOCAL_ACCOUNT_STATUS = "account-center-local-account-status";
    static final String ID_DATA_OWNERSHIP = "account-center-data-ownership";
    static final String ID_DATA_OWNERSHIP_DETAIL = "account-center-data-ownership-detail";
    static final String ID_LOCAL_MODE_NOTE = "account-center-local-mode-note";

    /** 分区容器：信息层级测试按这些 id 断言顺序。 */
    static final String ID_SECTION_ACCOUNT = "account-center-section-account";
    static final String ID_SECTION_PROFILE = "account-center-section-profile";
    static final String ID_SECTION_DEVICES = "account-center-section-devices";
    static final String ID_SECTION_DATA = "account-center-section-data";
    static final String ID_SECTION_ENTITLEMENTS = "account-center-section-entitlements";
    static final String ID_SECTION_SERVICE = "account-center-section-service";

    /** 登录 ≠ 绑定：未绑定提示、绑定冲突面板与显式操作。 */
    static final String ID_CLOUD_SIGNED_OUT_PANEL = "account-center-cloud-signed-out";
    static final String ID_CLOUD_SIGNED_OUT_MESSAGE = "account-center-cloud-signed-out-message";
    static final String ID_CLOUD_UNBOUND_PANEL = "account-center-cloud-unbound";
    static final String ID_CLOUD_UNBOUND_MESSAGE = "account-center-cloud-unbound-message";
    static final String ID_CLOUD_BOUND_SELF_PANEL = "account-center-cloud-bound-self";
    static final String ID_CLOUD_BOUND_SELF_MESSAGE = "account-center-cloud-bound-self-message";
    static final String ID_CLOUD_CONFLICT_PANEL = "account-center-cloud-conflict";
    static final String ID_CLOUD_CONFLICT_MESSAGE = "account-center-cloud-conflict-message";
    static final String ID_CLOUD_KEEP_OWNERSHIP = "account-center-cloud-keep-ownership";
    static final String ID_CLOUD_TRANSFER_OWNERSHIP = "account-center-cloud-transfer-ownership";
    static final String ID_CLOUD_CHOOSE_WORKSPACE = "account-center-cloud-choose-workspace";
    static final String ID_CLOUD_REGISTER_HINT = "account-center-cloud-register-hint";
    static final String ID_CLOUD_SESSION_STATE = "account-center-cloud-session-state";
    static final String ID_CLOUD_PROFILE_NAME = "account-center-cloud-profile-name";
    static final String ID_CLOUD_PROFILE_EMAIL = "account-center-cloud-profile-email";
    static final String ID_CLOUD_PROFILE_ISSUER = "account-center-cloud-profile-issuer";
    static final String ID_CLOUD_PROFILE_HINT = "account-center-cloud-profile-hint";
    static final String ID_CLOUD_SERVICE_ISSUER = "account-center-cloud-service-issuer";
    static final String ID_CLOUD_SERVICE_TOKEN_STORE = "account-center-cloud-service-token-store";
    static final String ID_DATA_LOCAL = "account-center-data-local";
    static final String ID_DATA_CLOUD = "account-center-data-cloud";
    static final String ID_WORKSPACE_SWITCH_HINT = "account-center-workspace-switch-hint";

    private static final List<String> ENTITLEMENT_FEATURES = List.of(
            Entitlement.FEATURE_LOCAL_CORE,
            Entitlement.FEATURE_LOCAL_AGENT,
            Entitlement.FEATURE_CLOUD_SYNC,
            Entitlement.FEATURE_CLOUD_BACKUP);

    /**
     * 归属相关操作的二次确认入口。生产实现弹出默认焦点在“取消/保持”的确认框；
     * 测试注入返回固定值的实现，验证“确认才调用、取消不改归属”。
     */
    interface BindingConfirmations {
        boolean confirmBindWorkspace(LocalWorkspace workspace, String accountLabel,
                                     CloudAccountCoordinator.BoundAccountView currentOwner);

        boolean confirmTransferOwnership(LocalWorkspace workspace, String accountLabel,
                                         CloudAccountCoordinator.BoundAccountView owner);

        boolean confirmUnbindAccount(LocalWorkspace workspace, String accountLabel,
                                     CloudAccountCoordinator.BoundAccountView owner);
    }

    private final Window owner;
    private final WorkspaceRegistry registry;
    private final AccountBindingService bindingService;
    private final EntitlementService entitlementService;
    private final CloudAccountCoordinator cloudCoordinator;
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final ObjectProperty<LocalWorkspace> currentWorkspace = new SimpleObjectProperty<>();

    private AccountIdentity currentAccount;
    private Dialog<Request> dialog;
    private ScrollPane pageScroll;
    private ListView<LocalWorkspace> workspaceList;
    private ListView<AccountIdentity> accountList;
    private ListView<DeviceIdentity> deviceList;
    private VBox entitlementBox;
    private Label currentNameValue;
    private Label currentDirectoryValue;
    private Label currentSchemaValue;
    private Label currentLastOpenedValue;
    private Label currentStateValue;
    private Label errorLabel;
    private Button switchButton;
    private Button renameButton;
    private Button archiveButton;
    private Button bindButton;
    private Button unbindButton;
    private Button revokeButton;
    private ButtonType switchType;
    private ButtonType closeType;
    private Set<String> boundAccountIds = Set.of();

    private Label ownershipValueLabel;
    private Label ownershipDetailLabel;
    private Label localModeNoteTitle;
    private Label localModeNoteBody;

    private Label cloudStatusLabel;
    private Label cloudIdentityLabel;
    private Label cloudAccountMetaLabel;
    private Label cloudProgressLabel;
    private Label cloudErrorLabel;
    private Label cloudAccountBindingLabel;
    private Label cloudWorkspaceStatusLabel;
    private Label cloudWorkspaceIdLabel;
    private Label cloudSessionStateLabel;
    private Label cloudRegisterHint;
    private Label cloudSignedOutMessage;
    private Label cloudUnboundMessage;
    private Label cloudBoundSelfMessage;
    private Label cloudConflictMessage;
    private Label cloudProfileNameLabel;
    private Label cloudProfileEmailLabel;
    private Label cloudProfileIssuerLabel;
    private Label cloudProfileHintLabel;
    private Label cloudServiceIssuerLabel;
    private Label cloudServiceTokenStoreLabel;
    private Label dataLocalLabel;
    private Label dataCloudLabel;
    private ListView<CloudDevice> cloudDeviceList;
    private VBox cloudEntitlementBox;
    private VBox cloudSignedOutPanel;
    private VBox cloudUnboundPanel;
    private VBox cloudBoundSelfPanel;
    private VBox cloudConflictPanel;
    private Button cloudSignInButton;
    private Button cloudRegisterButton;
    private Button cloudRefreshButton;
    private Button cloudSignOutButton;
    private Button cloudCancelButton;
    private Button cloudBindAccountButton;
    private Button cloudUnbindAccountButton;
    private Button cloudBindWorkspaceButton;
    private Button cloudUnbindWorkspaceButton;
    private Button cloudRefreshWorkspaceButton;
    private Button cloudRegisterDeviceButton;
    private Button cloudRevokeDeviceButton;
    private Button cloudEditDisplayNameButton;
    private Button cloudKeepOwnershipButton;
    private Button cloudTransferOwnershipButton;
    private Button cloudChooseWorkspaceButton;
    private CloudAccountCoordinator.CloudAccountSnapshot cloudSnapshot;
    private List<CloudDevice> cloudDevices = List.of();
    private List<CloudEntitlement> cloudEntitlements = List.of();
    private String cloudAccountDisplayName;
    private boolean cloudBusy;
    private boolean cloudSignInRunning;
    private BindingConfirmations bindingConfirmations;
    private CloudBackupPage cloudBackupPage;

    private AccountCenterDialog(Window owner, WorkspaceRegistry registry,
                                AccountIdentity currentAccount, LocalWorkspace currentWorkspace) {
        this(owner, registry, currentAccount, currentWorkspace, null);
    }

    private AccountCenterDialog(Window owner, WorkspaceRegistry registry,
                                AccountIdentity currentAccount, LocalWorkspace currentWorkspace,
                                CloudAccountCoordinator cloudCoordinator) {
        if (registry == null) {
            throw new IllegalArgumentException("WorkspaceRegistry 不能为 null");
        }
        this.owner = owner;
        this.registry = registry;
        this.currentAccount = currentAccount;
        this.currentWorkspace.set(currentWorkspace);
        this.bindingService = new AccountBindingService(registry);
        this.entitlementService = new EntitlementService(registry);
        this.cloudCoordinator = cloudCoordinator;
        this.bindingConfirmations = new DefaultBindingConfirmations();
    }

    /** 显示账号中心（本地模式）；owner 允许为空。 */
    public static Request show(Window owner, WorkspaceRegistry registry,
                               AccountIdentity currentAccount, LocalWorkspace currentWorkspace) {
        return show(owner, registry, currentAccount, currentWorkspace, null);
    }

    /**
     * 显示账号中心（可选云账号）。
     *
     * @param cloudCoordinator 为 null 或未配置 OIDC 时保持纯本地模式，不显示云登录入口
     */
    public static Request show(Window owner, WorkspaceRegistry registry,
                               AccountIdentity currentAccount, LocalWorkspace currentWorkspace,
                               CloudAccountCoordinator cloudCoordinator) {
        AccountCenterDialog center = new AccountCenterDialog(owner, registry,
                currentAccount, currentWorkspace, cloudCoordinator);
        return center.buildDialog().showAndWait()
                .orElseGet(() -> new Request(null, currentAccount));
    }

    public static void showSignIn(Window owner, WorkspaceRegistry registry,
            AccountIdentity account, LocalWorkspace workspace, CloudAccountCoordinator coordinator) {
        AccountCenterDialog center=new AccountCenterDialog(owner,registry,account,workspace,coordinator);
        var dialog=center.buildDialog();
        dialog.setOnShown(event -> javafx.application.Platform.runLater(()->center.startCloudSignIn(false)));
        dialog.showAndWait();
    }

    /** 构造但不显示对话框；供 UI 冒烟测试检查控件与文案。 */
    static Dialog<Request> createDialog(Window owner, WorkspaceRegistry registry,
                                        AccountIdentity currentAccount,
                                        LocalWorkspace currentWorkspace) {
        return createDialog(owner, registry, currentAccount, currentWorkspace, null);
    }

    /** 构造但不显示对话框（可选云协调器）；供 UI 冒烟测试检查控件与文案。 */
    static Dialog<Request> createDialog(Window owner, WorkspaceRegistry registry,
                                        AccountIdentity currentAccount,
                                        LocalWorkspace currentWorkspace,
                                        CloudAccountCoordinator cloudCoordinator) {
        return createForTesting(owner, registry, currentAccount, currentWorkspace, cloudCoordinator)
                .buildDialog();
    }

    /** 供测试注入确认结果并检查后台任务状态。 */
    static AccountCenterDialog createForTesting(Window owner, WorkspaceRegistry registry,
                                                AccountIdentity currentAccount,
                                                LocalWorkspace currentWorkspace,
                                                CloudAccountCoordinator cloudCoordinator) {
        return new AccountCenterDialog(owner, registry, currentAccount, currentWorkspace,
                cloudCoordinator);
    }

    void setBindingConfirmationsForTesting(BindingConfirmations confirmations) {
        this.bindingConfirmations = confirmations == null
                ? new DefaultBindingConfirmations() : confirmations;
    }

    boolean isCloudBusy() {
        return cloudBusy;
    }

    Dialog<Request> buildDialog() {
        dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("account.center.title"));
        dialog.setHeaderText(languageManager.getString("account.center.header"));
        dialog.setResizable(true);
        IdentityDialogSupport.prepare(dialog, owner);

        VBox page = new VBox(14);
        page.setPadding(new Insets(16, 22, 16, 22));
        page.setFillWidth(true);

        Label description = wrapLabel("account.center.description", "label-info");
        errorLabel = new Label();
        errorLabel.setId(ID_ERROR);
        errorLabel.getStyleClass().add("field-error-text");
        errorLabel.setWrapText(true);
        errorLabel.setMaxWidth(Double.MAX_VALUE);
        setRowVisible(errorLabel, false);

        Node hero=buildHeroRow();
        Node accountPage=buildAccountBindingCard();
        Node profile=buildProfileCard();
        Node security=buildSecurityCard();
        Node data=buildDataCard();
        Node entitlements=buildEntitlementCard();
        Node service=buildServiceCard();
        VBox advanced=new VBox(12,service,currentDirectoryValue,currentSchemaValue);
        if(cloudProfileIssuerLabel!=null) advanced.getChildren().addAll(cloudProfileIssuerLabel,cloudAccountMetaLabel);
        String[] keys={"account.nav.overview","account.nav.profile","account.nav.security",
                "account.nav.data","account.nav.features","account.nav.advanced"};
        Node[] sections={new VBox(14,accountPage,hero),profile,security,data,entitlements,advanced};
        javafx.scene.control.TabPane tabs=new javafx.scene.control.TabPane();
        tabs.setId("account-center-navigation");
        tabs.setTabClosingPolicy(javafx.scene.control.TabPane.TabClosingPolicy.UNAVAILABLE);
        for(int i=0;i<sections.length;i++) {
            VBox body=new VBox(12,sections[i]); body.setPadding(new Insets(16));
            ScrollPane scroll=new ScrollPane(body);scroll.setFitToWidth(true);
            scroll.setPrefViewportWidth(690);scroll.setPrefViewportHeight(390);
            tabs.getTabs().add(new javafx.scene.control.Tab(languageManager.getString(keys[i]),scroll));
            if(i==0) pageScroll=scroll;
        }
        cloudBackupPage = CloudBackupPage.create(owner, registry, currentWorkspace.get(),
                cloudCoordinator);
        VBox cloudBackupBody = new VBox(12, cloudBackupPage);
        cloudBackupBody.setPadding(new Insets(16));
        ScrollPane cloudBackupScroll = new ScrollPane(cloudBackupBody);
        cloudBackupScroll.setFitToWidth(true);
        cloudBackupScroll.setPrefViewportWidth(690);
        cloudBackupScroll.setPrefViewportHeight(390);
        javafx.scene.control.Tab cloudBackupTab = new javafx.scene.control.Tab(
                languageManager.getString("account.nav.cloudBackup"), cloudBackupScroll);
        cloudBackupTab.setOnSelectionChanged(event -> {
            if (cloudBackupTab.isSelected() && cloudBackupPage != null) {
                cloudBackupPage.refreshAsync();
            }
        });
        tabs.getTabs().add(cloudBackupTab);
        page.getChildren().addAll(errorLabel,tabs);
        VBox.setVgrow(tabs,Priority.ALWAYS);
        page.setPadding(new Insets(8));
        dialog.getDialogPane().setContent(page);
        dialog.getDialogPane().setPrefWidth(740);
        dialog.getDialogPane().setMinWidth(640);
        dialog.setHeaderText(null);

        switchType = new ButtonType(languageManager.getString("account.center.workspace.switch"),
                ButtonBar.ButtonData.OTHER);
        closeType = DialogButtons.close();
        dialog.getDialogPane().getButtonTypes().addAll(switchType, closeType);
        switchButton = lookupButton(switchType);
        if (switchButton != null) {
            switchButton.setId(ID_WORKSPACE_SWITCH);
            switchButton.setDefaultButton(true);
            switchButton.setMinWidth(90);
            switchButton.disableProperty().bind(Bindings.createBooleanBinding(() -> {
                LocalWorkspace selected = workspaceList.getSelectionModel().getSelectedItem();
                LocalWorkspace current = currentWorkspace.get();
                return selected == null || !selected.active()
                        || (current != null && selected.id().equals(current.id()));
            }, workspaceList.getSelectionModel().selectedItemProperty(), currentWorkspace));
        }
        Button closeButton = lookupButton(closeType);
        if (closeButton != null) {
            closeButton.setId(ID_CLOSE);
            closeButton.setMinWidth(90);
        }
        dialog.setResultConverter(button -> {
            if (button == switchType) {
                LocalWorkspace target = workspaceList.getSelectionModel().getSelectedItem();
                return target == null ? null : new Request(target, selectedAccount());
            }
            if (button == closeType) {
                AccountIdentity account = selectedAccount();
                return new Request(null, account == null ? currentAccount : account);
            }
            return null;
        });

        dialog.setOnHiding(event -> {
            if (cloudBackupPage != null) {
                cloudBackupPage.dispose();
            }
        });

        refreshWorkspaceList(currentWorkspace.get() == null ? null : currentWorkspace.get().id());
        refreshCurrentInfo();
        refreshEntitlements();
        refreshAccountList(currentAccount == null ? null : currentAccount.id());
        refreshDevices(null);
        if (cloudCoordinator != null && cloudCoordinator.isConfigured()) {
            refreshCloudUi();
            refreshCloudDataOnOpen();
        } else {
            refreshLocalOnlySummary();
        }
        return dialog;
    }

    // ---------------------------------------------------------------- 顶部摘要

    private Node buildHeroRow() {
        VBox accountCard = heroCard("account.center.hero.account");
        if (cloudCoordinator != null && cloudCoordinator.isConfigured()) {
            cloudStatusLabel = new Label();
            cloudStatusLabel.setId(ID_CLOUD_STATUS);
            cloudStatusLabel.setWrapText(true);
            cloudStatusLabel.setMaxWidth(Double.MAX_VALUE);
            cloudStatusLabel.getStyleClass().add("label-bold-13");
            cloudIdentityLabel = new Label();
            cloudIdentityLabel.setId(ID_CLOUD_IDENTITY);
            cloudIdentityLabel.setWrapText(true);
            cloudIdentityLabel.setMaxWidth(Double.MAX_VALUE);
            cloudIdentityLabel.getStyleClass().add("label-info");
            accountCard.getChildren().addAll(cloudStatusLabel, cloudIdentityLabel);
        } else {
            Label localStatus = new Label(languageManager.getString(
                    "account.center.hero.local.status"));
            localStatus.setId(ID_LOCAL_ACCOUNT_STATUS);
            localStatus.getStyleClass().add("label-bold-13");
            localStatus.setWrapText(true);
            accountCard.getChildren().addAll(localStatus,
                    wrapLabel("account.center.hero.local.detail", "label-info"));
        }

        VBox workspaceCard = heroCard("account.center.hero.workspace");
        currentNameValue = valueLabel(ID_CURRENT_NAME);
        currentDirectoryValue = valueLabel(ID_CURRENT_DIRECTORY);
        currentDirectoryValue.setWrapText(true);
        currentDirectoryValue.getStyleClass().remove("label-bold-13");
        currentDirectoryValue.getStyleClass().add("label-info");
        currentSchemaValue = valueLabel(ID_CURRENT_SCHEMA);
        currentSchemaValue.getStyleClass().remove("label-bold-13");
        currentSchemaValue.getStyleClass().add("label-info");
        currentLastOpenedValue = valueLabel(ID_CURRENT_LAST_OPENED);
        currentLastOpenedValue.getStyleClass().remove("label-bold-13");
        currentLastOpenedValue.getStyleClass().add("label-info");
        currentStateValue = new Label();
        currentStateValue.setId(ID_CURRENT_STATE);
        currentStateValue.getStyleClass().add("label-info");
        currentStateValue.setWrapText(true);
        workspaceCard.getChildren().addAll(currentNameValue, currentStateValue,
                currentLastOpenedValue);

        VBox ownershipCard = heroCard("account.center.hero.ownership");
        ownershipValueLabel = new Label();
        ownershipValueLabel.setId(ID_DATA_OWNERSHIP);
        ownershipValueLabel.setWrapText(true);
        ownershipValueLabel.setMaxWidth(Double.MAX_VALUE);
        ownershipValueLabel.getStyleClass().add("label-bold-13");
        ownershipDetailLabel = new Label();
        ownershipDetailLabel.setId(ID_DATA_OWNERSHIP_DETAIL);
        ownershipDetailLabel.setWrapText(true);
        ownershipDetailLabel.setMaxWidth(Double.MAX_VALUE);
        ownershipDetailLabel.getStyleClass().add("label-info");
        ownershipCard.getChildren().addAll(ownershipValueLabel, ownershipDetailLabel);
        if (cloudCoordinator != null && cloudCoordinator.isConfigured()) {
            cloudAccountBindingLabel = new Label();
            cloudAccountBindingLabel.setId(ID_CLOUD_ACCOUNT_BINDING);
            cloudAccountBindingLabel.setWrapText(true);
            cloudAccountBindingLabel.setMaxWidth(Double.MAX_VALUE);
            cloudAccountBindingLabel.getStyleClass().add("v2-faint");
            ownershipCard.getChildren().add(cloudAccountBindingLabel);
        }

        HBox row = new HBox(12);
        row.setFillHeight(true);
        for (VBox card : List.of(accountCard, workspaceCard, ownershipCard)) {
            card.setMaxWidth(Double.MAX_VALUE);
            card.setPrefWidth(280);
            HBox.setHgrow(card, Priority.ALWAYS);
        }
        row.getChildren().addAll(accountCard, workspaceCard, ownershipCard);
        return row;
    }

    private Node buildLocalModeCallout() {
        VBox box = new VBox(4);
        box.setId(ID_LOCAL_MODE_NOTE);
        box.getStyleClass().addAll("content-callout", "content-callout-info");
        box.setMaxWidth(Double.MAX_VALUE);
        localModeNoteTitle = new Label(languageManager.getString(
                "account.center.local.no_account.title"));
        localModeNoteTitle.getStyleClass().add("content-callout-title");
        localModeNoteBody = wrapLabel("account.center.local.no_account.body", "label-info");
        box.getChildren().addAll(localModeNoteTitle, localModeNoteBody);
        return box;
    }

    // ---------------------------------------------------------------- 账号与绑定

    private Node buildAccountBindingCard() {
        if (cloudCoordinator == null || !cloudCoordinator.isConfigured()) {
            return card("account.center.section.account", ID_SECTION_ACCOUNT,
                    wrapLabel("account.center.account.localOnly", "label-info"));
        }

        Label sessionTitle = sectionTitle("account.center.account.session.title");
        cloudSignInButton = IdentityDialogSupport.actionButton("cloud.action.sign_in",
                "modern-button", "button-default");
        cloudSignInButton.setId(ID_CLOUD_SIGN_IN);
        cloudSignInButton.setOnAction(event -> startCloudSignIn(false));
        cloudRegisterButton = IdentityDialogSupport.actionButton("cloud.action.register",
                "modern-button", "button-default");
        cloudRegisterButton.setId(ID_CLOUD_REGISTER);
        cloudRegisterButton.setOnAction(event -> startCloudSignIn(true));
        cloudRefreshButton = IdentityDialogSupport.actionButton("cloud.action.refresh",
                "modern-button", "button-default");
        cloudRefreshButton.setId(ID_CLOUD_REFRESH);
        cloudRefreshButton.setOnAction(event -> refreshCloudSession());
        cloudSignOutButton = IdentityDialogSupport.actionButton("cloud.action.sign_out",
                "modern-button", "button-danger");
        cloudSignOutButton.setId(ID_CLOUD_SIGN_OUT);
        cloudSignOutButton.setOnAction(event -> signOutCloud());
        cloudCancelButton = IdentityDialogSupport.actionButton("cloud.action.cancel",
                "modern-button", "button-default");
        cloudCancelButton.setId(ID_CLOUD_CANCEL);
        cloudCancelButton.setOnAction(event -> cancelCloudSignIn());
        FlowPane sessionActions = new FlowPane(8, 8, cloudSignInButton, cloudRegisterButton,
                cloudRefreshButton, cloudSignOutButton, cloudCancelButton);
        sessionActions.setAlignment(Pos.CENTER_LEFT);

        cloudRegisterHint = wrapLabel("cloud.register.hint", "label-info");
        cloudRegisterHint.setId(ID_CLOUD_REGISTER_HINT);

        cloudProgressLabel = new Label();
        cloudProgressLabel.setId(ID_CLOUD_PROGRESS);
        cloudProgressLabel.setWrapText(true);
        cloudProgressLabel.setMaxWidth(Double.MAX_VALUE);
        cloudProgressLabel.getStyleClass().add("label-info");
        setRowVisible(cloudProgressLabel, false);

        cloudErrorLabel = new Label();
        cloudErrorLabel.setId(ID_CLOUD_ERROR);
        cloudErrorLabel.setWrapText(true);
        cloudErrorLabel.setMaxWidth(Double.MAX_VALUE);
        cloudErrorLabel.getStyleClass().add("field-error-text");
        setRowVisible(cloudErrorLabel, false);

        cloudSignedOutMessage = wrapLabel("cloud.binding.signed_out", "label-info");
        cloudSignedOutMessage.setId(ID_CLOUD_SIGNED_OUT_MESSAGE);
        cloudSignedOutPanel = new VBox(cloudSignedOutMessage);
        cloudSignedOutPanel.setId(ID_CLOUD_SIGNED_OUT_PANEL);

        cloudUnboundMessage = new Label();
        cloudUnboundMessage.setId(ID_CLOUD_UNBOUND_MESSAGE);
        cloudUnboundMessage.setWrapText(true);
        cloudUnboundMessage.setMaxWidth(Double.MAX_VALUE);
        cloudUnboundMessage.getStyleClass().add("label-bold-13");
        VBox unboundPanel = new VBox(6, cloudUnboundMessage,
                wrapLabel("cloud.binding.unbound.detail", "label-info"));
        unboundPanel.setId(ID_CLOUD_UNBOUND_PANEL);
        cloudUnboundPanel = unboundPanel;

        cloudBoundSelfMessage = new Label();
        cloudBoundSelfMessage.setId(ID_CLOUD_BOUND_SELF_MESSAGE);
        cloudBoundSelfMessage.setWrapText(true);
        cloudBoundSelfMessage.setMaxWidth(Double.MAX_VALUE);
        cloudBoundSelfMessage.getStyleClass().add("label-success-small");
        VBox boundSelfPanel = new VBox(6, cloudBoundSelfMessage,
                wrapLabel("cloud.binding.bound_self.detail", "label-info"));
        boundSelfPanel.setId(ID_CLOUD_BOUND_SELF_PANEL);
        cloudBoundSelfPanel = boundSelfPanel;

        cloudConflictMessage = new Label();
        cloudConflictMessage.setId(ID_CLOUD_CONFLICT_MESSAGE);
        cloudConflictMessage.setWrapText(true);
        cloudConflictMessage.setMaxWidth(Double.MAX_VALUE);
        cloudConflictMessage.getStyleClass().addAll("label-bold-13", "label-danger");
        cloudKeepOwnershipButton = IdentityDialogSupport.actionButton(
                "cloud.action.keep_ownership", "modern-button", "button-primary");
        cloudKeepOwnershipButton.setId(ID_CLOUD_KEEP_OWNERSHIP);
        cloudKeepOwnershipButton.setOnAction(event -> keepCurrentOwnership());
        cloudTransferOwnershipButton = IdentityDialogSupport.actionButton(
                "cloud.action.transfer_ownership", "modern-button", "button-danger");
        cloudTransferOwnershipButton.setId(ID_CLOUD_TRANSFER_OWNERSHIP);
        cloudTransferOwnershipButton.setOnAction(event -> transferWorkspaceOwnership());
        cloudChooseWorkspaceButton = IdentityDialogSupport.actionButton(
                "cloud.action.choose_workspace", "modern-button", "button-default");
        cloudChooseWorkspaceButton.setId(ID_CLOUD_CHOOSE_WORKSPACE);
        cloudChooseWorkspaceButton.setOnAction(event -> chooseOrCreateWorkspace());
        FlowPane conflictActions = new FlowPane(8, 8, cloudKeepOwnershipButton,
                cloudTransferOwnershipButton, cloudChooseWorkspaceButton);
        conflictActions.setAlignment(Pos.CENTER_LEFT);
        cloudConflictPanel = new VBox(8, cloudConflictMessage,
                wrapLabel("cloud.binding.conflict.detail", "label-info"), conflictActions);
        cloudConflictPanel.setId(ID_CLOUD_CONFLICT_PANEL);
        cloudConflictPanel.getStyleClass().add("fa-inline-error");
        cloudConflictPanel.setMaxWidth(Double.MAX_VALUE);

        cloudBindAccountButton = IdentityDialogSupport.actionButton(
                "cloud.action.bind_account_signed_out", "modern-button", "button-primary");
        cloudBindAccountButton.setId(ID_CLOUD_BIND_ACCOUNT);
        cloudBindAccountButton.setOnAction(event -> bindCurrentCloudAccount());
        cloudUnbindAccountButton = IdentityDialogSupport.actionButton(
                "cloud.action.unbind_account", "modern-button", "button-default");
        cloudUnbindAccountButton.setId(ID_CLOUD_UNBIND_ACCOUNT);
        cloudUnbindAccountButton.setOnAction(event -> unbindCurrentCloudAccount());
        FlowPane bindingActions = new FlowPane(8, 8, cloudBindAccountButton,
                cloudUnbindAccountButton);
        bindingActions.setAlignment(Pos.CENTER_LEFT);

        Label bindingTitle = sectionTitle("account.center.account.binding.title");
        return card("account.center.section.account", ID_SECTION_ACCOUNT,
                sessionTitle, sessionActions, cloudRegisterHint,
                cloudProgressLabel, cloudErrorLabel,
                bindingTitle, cloudSignedOutPanel, cloudUnboundPanel, cloudBoundSelfPanel,
                cloudConflictPanel, bindingActions);
    }

    // ---------------------------------------------------------------- 资料

    private Node buildProfileCard() {
        VBox content = new VBox(8);
        if (cloudCoordinator != null && cloudCoordinator.isConfigured()) {
            cloudProfileNameLabel = new Label();
            cloudProfileNameLabel.setId(ID_CLOUD_PROFILE_NAME);
            cloudProfileNameLabel.setWrapText(true);
            cloudProfileNameLabel.setMaxWidth(Double.MAX_VALUE);
            cloudProfileNameLabel.getStyleClass().add("label-bold-13");
            cloudProfileEmailLabel = new Label();
            cloudProfileEmailLabel.setId(ID_CLOUD_PROFILE_EMAIL);
            cloudProfileEmailLabel.setWrapText(true);
            cloudProfileEmailLabel.setMaxWidth(Double.MAX_VALUE);
            cloudProfileEmailLabel.getStyleClass().add("label-info");
            cloudProfileIssuerLabel = new Label();
            cloudProfileIssuerLabel.setId(ID_CLOUD_PROFILE_ISSUER);
            cloudProfileIssuerLabel.setWrapText(true);
            cloudProfileIssuerLabel.setMaxWidth(Double.MAX_VALUE);
            cloudProfileIssuerLabel.getStyleClass().add("label-info");
            cloudProfileHintLabel = wrapLabel("account.center.profile.signed_out", "label-info");
            cloudProfileHintLabel.setId(ID_CLOUD_PROFILE_HINT);
            cloudAccountMetaLabel = new Label();
            cloudAccountMetaLabel.setId(ID_CLOUD_ACCOUNT_META);
            cloudAccountMetaLabel.setWrapText(true);
            cloudAccountMetaLabel.setMaxWidth(Double.MAX_VALUE);
            cloudAccountMetaLabel.getStyleClass().add("v2-faint");
            cloudEditDisplayNameButton = IdentityDialogSupport.actionButton(
                    "cloud.action.edit_display_name", "modern-button", "button-default");
            cloudEditDisplayNameButton.setId(ID_CLOUD_EDIT_DISPLAY_NAME);
            cloudEditDisplayNameButton.setOnAction(event -> editCloudDisplayName());
            content.getChildren().addAll(sectionTitle("account.center.profile.cloud.title"),
                    cloudProfileHintLabel, cloudProfileNameLabel, cloudProfileEmailLabel,
                    cloudEditDisplayNameButton);
        } else {
            content.getChildren().add(wrapLabel("account.center.profile.cloud.unconfigured",
                    "label-info"));
        }

        content.getChildren().addAll(sectionTitle("account.center.profile.local.title"),
                wrapLabel("account.center.profile.local.hint", "label-info"));

        accountList = new ListView<>();
        accountList.setId(ID_ACCOUNT_LIST);
        accountList.setPrefHeight(130);
        accountList.setMinHeight(110);
        accountList.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(AccountIdentity account, boolean empty) {
                super.updateItem(account, empty);
                if (empty || account == null) {
                    setText(null);
                    return;
                }
                StringBuilder text = new StringBuilder(account.displayName());
                text.append("  ·  ").append(languageManager.getString(
                        "account.center.account.localTag"));
                if (boundAccountIds.contains(account.id())) {
                    text.append("  ·  ").append(languageManager.getString(
                            "account.center.account.boundTag"));
                }
                if (currentAccount != null && account.id().equals(currentAccount.id())) {
                    text.append("  ·  ").append(languageManager.getString(
                            "account.center.account.currentTag"));
                }
                setText(text.toString());
            }
        });
        accountList.setPlaceholder(placeholder("account.center.account.none"));
        accountList.getSelectionModel().selectedItemProperty().addListener(
                (obs, oldValue, newValue) -> updateAccountButtons());

        Button createButton = IdentityDialogSupport.actionButton(
                "account.center.account.create", "modern-button", "button-default");
        createButton.setId(ID_ACCOUNT_CREATE);
        createButton.setOnAction(event -> createAccount());
        bindButton = IdentityDialogSupport.actionButton("account.center.account.bind",
                "modern-button", "button-default");
        bindButton.setId(ID_ACCOUNT_BIND);
        bindButton.setOnAction(event -> bindAccount());
        unbindButton = IdentityDialogSupport.actionButton("account.center.account.unbind",
                "modern-button", "button-default");
        unbindButton.setId(ID_ACCOUNT_UNBIND);
        unbindButton.setOnAction(event -> unbindAccount());
        FlowPane actions = new FlowPane(8, 8, createButton, bindButton, unbindButton);
        actions.setAlignment(Pos.CENTER_LEFT);
        Label selectHint = wrapLabel("account.center.account.selectHint", "label-info");
        content.getChildren().addAll(accountList, actions, selectHint);
        return card("account.center.section.profile", ID_SECTION_PROFILE, content);
    }

    // ---------------------------------------------------------------- 设备与安全

    private Node buildSecurityCard() {
        VBox content = new VBox(8);
        if (cloudCoordinator != null && cloudCoordinator.isConfigured()) {
            cloudSessionStateLabel = new Label();
            cloudSessionStateLabel.setId(ID_CLOUD_SESSION_STATE);
            cloudSessionStateLabel.setWrapText(true);
            cloudSessionStateLabel.setMaxWidth(Double.MAX_VALUE);
            cloudSessionStateLabel.getStyleClass().add("label-info");
            content.getChildren().addAll(sectionTitle("account.center.security.session.title"),
                    cloudSessionStateLabel);
        }

        content.getChildren().addAll(sectionTitle("account.center.device.title"),
                wrapLabel("account.center.device.hint", "label-info"));
        deviceList = new ListView<>();
        deviceList.setId(ID_DEVICE_LIST);
        deviceList.setPrefHeight(120);
        deviceList.setMinHeight(96);
        deviceList.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(DeviceIdentity device, boolean empty) {
                super.updateItem(device, empty);
                if (empty || device == null) {
                    setText(null);
                    return;
                }
                String platform = device.platform() == null || device.platform().isBlank()
                        ? languageManager.getString("account.center.device.unknownPlatform")
                        : device.platform();
                String lastSeen = device.lastSeenAt() == null || device.lastSeenAt().isBlank()
                        ? languageManager.getString("account.center.device.lastSeen.never")
                        : IdentityDialogSupport.formatTimestamp(device.lastSeenAt());
                String text = IdentityDialogSupport.message("account.center.device.cell",
                        device.name(), platform, lastSeen);
                if (device.revoked()) {
                    text += "  ·  " + languageManager.getString(
                            "account.center.device.revoked");
                }
                setText(text);
            }
        });
        deviceList.setPlaceholder(placeholder("account.center.device.empty"));
        revokeButton = IdentityDialogSupport.actionButton("account.center.device.revoke",
                "modern-button", "button-danger");
        revokeButton.setId(ID_DEVICE_REVOKE);
        revokeButton.setOnAction(event -> revokeDevice());
        revokeButton.disableProperty().bind(Bindings.createBooleanBinding(() -> {
            DeviceIdentity selected = deviceList.getSelectionModel().getSelectedItem();
            return selected == null || selected.revoked();
        }, deviceList.getSelectionModel().selectedItemProperty()));
        FlowPane actions = new FlowPane(8, 8, revokeButton);
        actions.setAlignment(Pos.CENTER_LEFT);
        content.getChildren().addAll(deviceList, actions);

        if (cloudCoordinator != null && cloudCoordinator.isConfigured()) {
            content.getChildren().add(sectionTitle("cloud.device.title"));
            cloudDeviceList = new ListView<>();
            cloudDeviceList.setId(ID_CLOUD_DEVICE_LIST);
            cloudDeviceList.setPrefHeight(120);
            cloudDeviceList.setMinHeight(96);
            cloudDeviceList.setCellFactory(list -> new ListCell<>() {
                @Override
                protected void updateItem(CloudDevice device, boolean empty) {
                    super.updateItem(device, empty);
                    if (empty || device == null) {
                        setText(null);
                        return;
                    }
                    String platform = device.platform() == null || device.platform().isBlank()
                            ? languageManager.getString("cloud.device.unknown_platform")
                            : device.platform();
                    String state = device.state() == null ? "" : device.state();
                    String text = IdentityDialogSupport.message("cloud.device.cell",
                            device.name(), platform, state);
                    if ("REVOKED".equalsIgnoreCase(state)) {
                        text += "  ·  " + languageManager.getString("cloud.device.revoked");
                    }
                    setText(text);
                }
            });
            cloudDeviceList.setPlaceholder(placeholder("cloud.device.empty"));
            cloudDeviceList.getSelectionModel().selectedItemProperty().addListener(
                    (obs, oldValue, newValue) -> updateCloudButtons());
            cloudRegisterDeviceButton = IdentityDialogSupport.actionButton(
                    "cloud.action.register_device", "modern-button", "button-default");
            cloudRegisterDeviceButton.setId(ID_CLOUD_DEVICE_REGISTER);
            cloudRegisterDeviceButton.setOnAction(event -> registerCloudDevice());
            cloudRevokeDeviceButton = IdentityDialogSupport.actionButton(
                    "cloud.action.revoke_device", "modern-button", "button-danger");
            cloudRevokeDeviceButton.setId(ID_CLOUD_DEVICE_REVOKE);
            cloudRevokeDeviceButton.setOnAction(event -> revokeCloudDevice());
            FlowPane deviceActions = new FlowPane(8, 8, cloudRegisterDeviceButton,
                    cloudRevokeDeviceButton);
            deviceActions.setAlignment(Pos.CENTER_LEFT);
            content.getChildren().addAll(cloudDeviceList, deviceActions);
        }

        content.getChildren().add(wrapLabel("account.center.security.note", "label-info"));
        if(cloudCoordinator!=null && cloudCoordinator.isConfigured()) {
            Button all=IdentityDialogSupport.actionButton("account.lifecycle.logoutAll","modern-button","button-default");
            all.setOnAction(event->runSensitiveAccountAction("logoutAll"));
            Button sso=IdentityDialogSupport.actionButton("account.lifecycle.sso","modern-button","button-default");
            sso.setOnAction(event->runCloudTask("cloud.progress.sign_in",false,()->{
                cloudCoordinator.logoutSso();return CloudAccountCoordinator.Result.success((String)null);
            },result->refreshCloudUi()));
            content.getChildren().addAll(wrapLabel("account.lifecycle.logoutHelp","label-info"),new FlowPane(8,8,all,sso));
        }
        return card("account.center.section.devices", ID_SECTION_DEVICES, content);
    }

    // ---------------------------------------------------------------- 数据与隐私

    private Node buildDataCard() {
        dataLocalLabel = new Label();
        dataLocalLabel.setId(ID_DATA_LOCAL);
        dataLocalLabel.setWrapText(true);
        dataLocalLabel.setMaxWidth(Double.MAX_VALUE);
        dataLocalLabel.getStyleClass().add("label-info");
        dataCloudLabel = new Label();
        dataCloudLabel.setId(ID_DATA_CLOUD);
        dataCloudLabel.setWrapText(true);
        dataCloudLabel.setMaxWidth(Double.MAX_VALUE);
        dataCloudLabel.getStyleClass().add("label-info");

        workspaceList = new ListView<>();
        workspaceList.setId(ID_WORKSPACE_LIST);
        workspaceList.setPrefHeight(150);
        workspaceList.setMinHeight(120);
        workspaceList.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(LocalWorkspace workspace, boolean empty) {
                super.updateItem(workspace, empty);
                if (empty || workspace == null) {
                    setText(null);
                    setTooltip(null);
                    return;
                }
                String state = workspaceStateText(workspace);
                String lastOpened = workspace.lastOpenedAt() == null
                        || workspace.lastOpenedAt().isBlank()
                        ? languageManager.getString("workspace.launch.lastOpened.never")
                        : IdentityDialogSupport.message("account.center.workspace.lastOpened",
                        IdentityDialogSupport.formatTimestamp(workspace.lastOpenedAt()));
                setText(IdentityDialogSupport.message("account.center.workspace.cell",
                        workspace.displayName(), state) + "  ·  " + lastOpened);
                setTooltip(new Tooltip(workspace.directory() == null
                        ? "" : workspace.directory().toString()));
            }
        });
        workspaceList.setPlaceholder(placeholder("account.center.workspace.empty"));

        Button newButton = IdentityDialogSupport.actionButton("account.center.workspace.new",
                "modern-button", "button-default");
        newButton.setId(ID_WORKSPACE_NEW);
        newButton.setOnAction(event -> createWorkspace());
        renameButton = IdentityDialogSupport.actionButton("account.center.workspace.rename",
                "modern-button", "button-default");
        renameButton.setId(ID_WORKSPACE_RENAME);
        renameButton.setOnAction(event -> renameWorkspace());
        renameButton.disableProperty().bind(
                workspaceList.getSelectionModel().selectedItemProperty().isNull());
        archiveButton = IdentityDialogSupport.actionButton("account.center.workspace.archive",
                "modern-button", "button-danger");
        archiveButton.setId(ID_WORKSPACE_ARCHIVE);
        archiveButton.setOnAction(event -> archiveWorkspace());
        archiveButton.disableProperty().bind(Bindings.createBooleanBinding(() -> {
            LocalWorkspace selected = workspaceList.getSelectionModel().getSelectedItem();
            return selected == null || !selected.active();
        }, workspaceList.getSelectionModel().selectedItemProperty()));
        FlowPane workspaceActions = new FlowPane(8, 8, newButton, renameButton, archiveButton);
        workspaceActions.setAlignment(Pos.CENTER_LEFT);
        Label switchHint = wrapLabel("account.center.data.workspace.note", "label-info");
        switchHint.setId(ID_WORKSPACE_SWITCH_HINT);

        Label currentTitle = sectionTitle("account.center.data.current.title");
        VBox lifecycle=new VBox(10);
        if(cloudCoordinator!=null && cloudCoordinator.isConfigured()) {
            Button export=IdentityDialogSupport.actionButton("account.lifecycle.export","modern-button","button-default");
            export.setId("account-center-export");export.setOnAction(event->runSensitiveAccountAction("export"));
            Button delete=IdentityDialogSupport.actionButton("account.lifecycle.delete","modern-button","button-danger");
            delete.setId("account-center-delete");delete.setOnAction(event->runSensitiveAccountAction("delete"));
            lifecycle.getChildren().addAll(wrapLabel("account.lifecycle.localSafe","label-info"),new FlowPane(8,8,export,delete));
        }
        return card("account.center.section.data", ID_SECTION_DATA,
                wrapLabel("account.center.data.hint", "label-info"),
                dataLocalLabel, dataCloudLabel, currentTitle,
                sectionTitle("account.center.data.workspace.title"),
                switchHint, workspaceList, workspaceActions,lifecycle);
    }

    private void runSensitiveAccountAction(String operation) {
        if(cloudCoordinator==null) return;
        LocalWorkspace workspace=currentWorkspace.get();
        String expected=cloudCoordinator.snapshot(workspace).accountKey();
        if(expected==null) { startCloudSignIn(false);return; }
        if("delete".equals(operation)) {
            javafx.scene.control.TextInputDialog confirm=new javafx.scene.control.TextInputDialog();
            IdentityDialogSupport.prepare(confirm,owner);
            confirm.setTitle(languageManager.getString("account.lifecycle.delete"));
            confirm.setHeaderText(languageManager.getString("account.lifecycle.deleteConfirm"));
            if(!"DELETE".equals(confirm.showAndWait().orElse(""))) return;
        }
        runCloudTask("cloud.progress.sign_in",true,()->{
            var authenticated=cloudCoordinator.signInForWorkspace(workspace);
            if(authenticated.isFailure()) return CloudAccountCoordinator.Result.<String>failure(authenticated.code(),authenticated.message());
            if(!expected.equals(authenticated.value().accountKey()))
                return CloudAccountCoordinator.Result.<String>failure("ACCOUNT_CHANGED","Account changed during reauthentication");
            return switch(operation) {
                case "export" -> cloudCoordinator.exportAccountMetadata();
                case "delete" -> cloudCoordinator.deleteCloudAccount();
                default -> cloudCoordinator.logoutAllSessions();
            };
        },result->{
            if("export".equals(operation)) {
                javafx.stage.FileChooser chooser=new javafx.stage.FileChooser();
                chooser.setInitialFileName("fitnessanalyzer-account.json");
                var target=chooser.showSaveDialog(owner);
                if(target!=null) try { java.nio.file.Files.writeString(target.toPath(),result.value(),java.nio.charset.StandardCharsets.UTF_8); }
                catch(java.io.IOException failure) { showCloudError("EXPORT_WRITE_FAILED"); }
            } else if("delete".equals(operation)) {
                javafx.scene.control.Alert status=new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION);
                IdentityDialogSupport.prepare(status,owner);
                status.setHeaderText(languageManager.getString("account.lifecycle.deletionStatus"));
                status.setContentText(result.value());status.showAndWait();
            }
            refreshCloudUi();
        });
    }

    // ---------------------------------------------------------------- 权益

    private Node buildEntitlementCard() {
        VBox content = new VBox(8);
        content.getChildren().addAll(sectionTitle("account.center.entitlement.local.title"),
                wrapLabel("account.center.entitlement.hint", "label-info"));
        entitlementBox = new VBox(6);
        entitlementBox.setId(ID_ENTITLEMENT_BOX);
        content.getChildren().add(entitlementBox);
        if (cloudCoordinator != null && cloudCoordinator.isConfigured()) {
            content.getChildren().add(sectionTitle("account.center.entitlement.cloud.title"));
            cloudEntitlementBox = new VBox(6);
            cloudEntitlementBox.setId(ID_CLOUD_ENTITLEMENT_BOX);
            content.getChildren().add(cloudEntitlementBox);
        }
        return card("account.center.section.entitlements", ID_SECTION_ENTITLEMENTS, content);
    }

    // ---------------------------------------------------------------- 服务

    private Node buildServiceCard() {
        if (cloudCoordinator == null || !cloudCoordinator.isConfigured()) {
            Label message = new Label(languageManager.getString(
                    "account.center.cloud.message"));
            message.setId(ID_CLOUD_MESSAGE);
            message.setWrapText(true);
            message.setMaxWidth(Double.MAX_VALUE);
            message.getStyleClass().add("label-bold-13");
            return card("account.center.section.service", ID_SECTION_SERVICE,
                    message, wrapLabel("account.center.cloud.detail", "label-info"));
        }

        cloudServiceIssuerLabel = new Label();
        cloudServiceIssuerLabel.setId(ID_CLOUD_SERVICE_ISSUER);
        cloudServiceIssuerLabel.setWrapText(true);
        cloudServiceIssuerLabel.setMaxWidth(Double.MAX_VALUE);
        cloudServiceIssuerLabel.getStyleClass().add("label-info");
        cloudServiceTokenStoreLabel = wrapLabel("account.center.service.token_store",
                "label-info");
        cloudServiceTokenStoreLabel.setId(ID_CLOUD_SERVICE_TOKEN_STORE);

        cloudWorkspaceStatusLabel = new Label();
        cloudWorkspaceStatusLabel.setId(ID_CLOUD_WORKSPACE_STATUS);
        cloudWorkspaceStatusLabel.setWrapText(true);
        cloudWorkspaceStatusLabel.setMaxWidth(Double.MAX_VALUE);
        cloudWorkspaceStatusLabel.getStyleClass().add("label-bold-13");
        cloudWorkspaceIdLabel = new Label();
        cloudWorkspaceIdLabel.setId(ID_CLOUD_WORKSPACE_ID);
        cloudWorkspaceIdLabel.setWrapText(true);
        cloudWorkspaceIdLabel.setMaxWidth(Double.MAX_VALUE);
        cloudWorkspaceIdLabel.getStyleClass().add("label-info");
        cloudBindWorkspaceButton = IdentityDialogSupport.actionButton(
                "cloud.action.bind_workspace", "modern-button", "button-default");
        cloudBindWorkspaceButton.setId(ID_CLOUD_BIND_WORKSPACE);
        cloudBindWorkspaceButton.setOnAction(event -> bindCloudWorkspace());
        cloudUnbindWorkspaceButton = IdentityDialogSupport.actionButton(
                "cloud.action.unbind_workspace", "modern-button", "button-default");
        cloudUnbindWorkspaceButton.setId(ID_CLOUD_UNBIND_WORKSPACE);
        cloudUnbindWorkspaceButton.setOnAction(event -> unbindCloudWorkspace());
        cloudRefreshWorkspaceButton = IdentityDialogSupport.actionButton(
                "cloud.action.refresh_workspace", "modern-button", "button-default");
        cloudRefreshWorkspaceButton.setId(ID_CLOUD_REFRESH_WORKSPACE);
        cloudRefreshWorkspaceButton.setOnAction(event -> refreshCloudWorkspace());
        FlowPane workspaceActions = new FlowPane(8, 8, cloudBindWorkspaceButton,
                cloudUnbindWorkspaceButton, cloudRefreshWorkspaceButton);
        workspaceActions.setAlignment(Pos.CENTER_LEFT);

        return card("account.center.section.service", ID_SECTION_SERVICE,
                cloudServiceIssuerLabel, cloudServiceTokenStoreLabel,
                sectionTitle("account.center.service.workspace.title"),
                wrapLabel("cloud.workspace.hint", "label-info"),
                cloudWorkspaceStatusLabel, cloudWorkspaceIdLabel, workspaceActions,
                wrapLabel("account.center.service.note", "label-info"));
    }

    // ---------------------------------------------------------------- 简单布局/文案工具

    private VBox heroCard(String titleKey) {
        Label title = new Label(languageManager.getString(titleKey));
        title.getStyleClass().add("v2-card-title");
        VBox card = new VBox(6);
        card.getStyleClass().add("v2-card-hero");
        card.setMaxWidth(Double.MAX_VALUE);
        card.getChildren().add(title);
        return card;
    }

    private Label sectionTitle(String key) {
        Label label = new Label(languageManager.getString(key));
        label.getStyleClass().add("v2-h3");
        return label;
    }

    private VBox card(String titleKey, String id, Node... children) {
        Label title = new Label(languageManager.getString(titleKey));
        title.getStyleClass().add("v2-h3");
        VBox card = new VBox(8);
        card.getStyleClass().add("v2-card");
        if (id != null) {
            card.setId(id);
        }
        card.getChildren().add(title);
        card.getChildren().addAll(children);
        card.setMaxWidth(Double.MAX_VALUE);
        return card;
    }

    private Label valueLabel(String id) {
        Label label = new Label();
        label.setId(id);
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        label.getStyleClass().add("label-bold-13");
        return label;
    }

    private Label wrapLabel(String key, String styleClass) {
        Label label = new Label(languageManager.getString(key));
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        if (styleClass != null) {
            label.getStyleClass().add(styleClass);
        }
        return label;
    }

    private Label placeholder(String key) {
        Label label = new Label(languageManager.getString(key));
        label.setWrapText(true);
        label.getStyleClass().add("label-info");
        return label;
    }

    private Button lookupButton(ButtonType type) {
        if (type == null) {
            return null;
        }
        Node node = dialog.getDialogPane().lookupButton(type);
        return node instanceof Button button ? button : null;
    }

    private AccountIdentity selectedAccount() {
        return accountList == null ? null : accountList.getSelectionModel().getSelectedItem();
    }

    private static LocalWorkspace findWorkspaceById(List<LocalWorkspace> workspaces, String id) {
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

    private static AccountIdentity findAccountById(List<AccountIdentity> accounts, String id) {
        if (id == null) {
            return null;
        }
        for (AccountIdentity account : accounts) {
            if (id.equals(account.id())) {
                return account;
            }
        }
        return null;
    }

    private static void setRowVisible(Node node, boolean visible) {
        if (node == null) {
            return;
        }
        node.setVisible(visible);
        node.setManaged(visible);
    }

    // ---------------------------------------------------------------- 当前工作区

    private void refreshCurrentInfo() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (workspace != null) {
            try {
                LocalWorkspace stored = registry.findWorkspace(workspace.id()).orElse(workspace);
                currentWorkspace.set(stored);
                workspace = stored;
            } catch (RuntimeException failure) {
                showLoadError(failure);
            }
        }
        if (workspace == null) {
            currentNameValue.setText(languageManager.getString("account.center.current.none"));
            setRowVisible(currentDirectoryValue, false);
            setRowVisible(currentSchemaValue, false);
            setRowVisible(currentLastOpenedValue, false);
            return;
        }
        currentNameValue.setText(IdentityDialogSupport.message("account.center.current.name",
                workspace.displayName()));
        currentStateValue.setText(workspaceStateText(workspace));
        currentDirectoryValue.setText(IdentityDialogSupport.message(
                "account.center.current.directory", workspace.directory()));
        currentDirectoryValue.setTooltip(workspace.directory() == null
                ? null : new Tooltip(workspace.directory().toString()));
        currentSchemaValue.setText(IdentityDialogSupport.message(
                "account.center.current.schema", workspace.businessSchemaVersion()));
        currentLastOpenedValue.setText(workspace.lastOpenedAt() == null
                || workspace.lastOpenedAt().isBlank()
                ? languageManager.getString("account.center.current.neverOpened")
                : IdentityDialogSupport.message("account.center.current.lastOpened",
                IdentityDialogSupport.formatTimestamp(workspace.lastOpenedAt())));
        setRowVisible(currentDirectoryValue, true);
        setRowVisible(currentSchemaValue, true);
        setRowVisible(currentLastOpenedValue, true);
    }

    private void refreshLocalOnlySummary() {
        ownershipValueLabel.setText(languageManager.getString("account.center.ownership.local"));
        ownershipDetailLabel.setText(languageManager.getString(
                "account.center.ownership.local.detail"));
    }

    private void refreshStaticDataLabels() {
        if (dataLocalLabel != null) {
            dataLocalLabel.setText(languageManager.getString("account.center.data.local"));
        }
        if (dataCloudLabel != null) {
            dataCloudLabel.setText(languageManager.getString("account.center.data.cloud"));
        }
    }

    // ---------------------------------------------------------------- 工作区

    private void refreshWorkspaceList(String preferredId) {
        List<LocalWorkspace> workspaces;
        try {
            workspaces = registry.listWorkspaces();
        } catch (RuntimeException failure) {
            workspaces = new ArrayList<>();
            showLoadError(failure);
        }
        workspaceList.getItems().setAll(workspaces);
        LocalWorkspace target = findWorkspaceById(workspaces, preferredId);
        if (target == null) {
            target = findWorkspaceById(workspaces,
                    currentWorkspace.get() == null ? null : currentWorkspace.get().id());
        }
        if (target == null && !workspaces.isEmpty()) {
            target = workspaces.get(0);
        }
        workspaceList.getSelectionModel().select(target);
    }

    private void createWorkspace() {
        String name = IdentityDialogSupport.promptName(owner, "workspace.new.title",
                "workspace.new.header",
                languageManager.getString("workspace.new.defaultName"), "workspace.name.empty");
        if (name == null) {
            return;
        }
        if (name.isBlank()) {
            name = languageManager.getString("workspace.new.defaultName");
        }
        try {
            LocalWorkspace workspace = WorkspaceBootstrap.createDefaultWorkspace(
                    registry, selectedAccount(), name);
            refreshWorkspaceList(workspace.id());
            toastSuccess("account.center.workspace.created", workspace.displayName());
        } catch (RuntimeException failure) {
            toastError(failure);
        }
    }

    private void renameWorkspace() {
        LocalWorkspace selected = workspaceList.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return;
        }
        String name = IdentityDialogSupport.promptName(owner, "workspace.rename.title",
                "workspace.rename.header", selected.displayName(), "workspace.name.empty");
        if (name == null) {
            return;
        }
        try {
            registry.renameWorkspace(selected.id(), name);
            refreshCurrentInfo();
            refreshWorkspaceList(selected.id());
            toastSuccess("account.center.workspace.renamed", name);
        } catch (RuntimeException failure) {
            toastError(failure);
        }
    }

    private void archiveWorkspace() {
        LocalWorkspace selected = workspaceList.getSelectionModel().getSelectedItem();
        if (selected == null || !selected.active()) {
            return;
        }
        boolean confirmed = IdentityDialogSupport.confirm(owner,
                "account.center.workspace.archive.confirm.title",
                "account.center.workspace.archive.confirm.message", selected.displayName());
        if (!confirmed) {
            return;
        }
        try {
            registry.archiveWorkspace(selected.id());
            refreshCurrentInfo();
            refreshWorkspaceList(selected.id());
            toastSuccess("account.center.workspace.archivedToast", selected.displayName());
        } catch (RuntimeException failure) {
            toastError(failure);
        }
    }

    // ---------------------------------------------------------------- 本机身份

    private void refreshAccountList(String preferredId) {
        List<AccountIdentity> locals = new ArrayList<>();
        try {
            for (AccountIdentity account : registry.listAccounts()) {
                if (account.local()) {
                    locals.add(account);
                }
            }
        } catch (RuntimeException failure) {
            showLoadError(failure);
        }
        Set<String> bound = new LinkedHashSet<>();
        LocalWorkspace workspace = currentWorkspace.get();
        if (workspace != null) {
            try {
                for (AccountIdentity account : bindingService.accountsFor(workspace)) {
                    bound.add(account.id());
                }
            } catch (RuntimeException failure) {
                showLoadError(failure);
            }
        }
        boundAccountIds = bound;
        accountList.getItems().setAll(locals);
        AccountIdentity target = findAccountById(locals, preferredId);
        if (target == null && currentAccount != null) {
            target = findAccountById(locals, currentAccount.id());
        }
        accountList.getSelectionModel().select(target);
        accountList.refresh();
        updateAccountButtons();
    }

    private void updateAccountButtons() {
        if (bindButton == null || unbindButton == null) {
            return;
        }
        AccountIdentity selected = selectedAccount();
        boolean hasWorkspace = currentWorkspace.get() != null;
        bindButton.setDisable(selected == null || !hasWorkspace
                || boundAccountIds.contains(selected.id()));
        unbindButton.setDisable(selected == null || !hasWorkspace
                || !boundAccountIds.contains(selected.id()));
    }

    private void createAccount() {
        String name = IdentityDialogSupport.promptName(owner, "account.center.account.prompt.title",
                "account.center.account.prompt.header",
                languageManager.getString("workspace.launch.account.defaultName"), null);
        if (name == null) {
            return;
        }
        try {
            AccountIdentity account = registry.createLocalAccount(name);
            refreshAccountList(account.id());
            toastSuccess("account.center.account.created", account.displayName());
        } catch (RuntimeException failure) {
            toastError(failure);
        }
    }

    private void bindAccount() {
        AccountIdentity account = selectedAccount();
        LocalWorkspace workspace = currentWorkspace.get();
        if (account == null || workspace == null) {
            return;
        }
        try {
            bindingService.bind(account, workspace);
            refreshAccountList(account.id());
            toastSuccess("account.center.account.boundToast", account.displayName());
        } catch (RuntimeException failure) {
            toastError(failure);
        }
    }

    private void unbindAccount() {
        AccountIdentity account = selectedAccount();
        LocalWorkspace workspace = currentWorkspace.get();
        if (account == null || workspace == null) {
            return;
        }
        try {
            bindingService.unbind(account.id(), workspace.id());
            refreshAccountList(account.id());
            toastSuccess("account.center.account.unboundToast", account.displayName());
        } catch (RuntimeException failure) {
            toastError(failure);
        }
    }

    // ---------------------------------------------------------------- 本机权益

    private void refreshEntitlements() {
        entitlementBox.getChildren().clear();
        LocalWorkspace workspace = currentWorkspace.get();
        List<Entitlement> entitlements = new ArrayList<>();
        if (workspace != null) {
            try {
                entitlements = entitlementService.list(workspace.id());
                if (entitlements.isEmpty()) {
                    entitlements = entitlementService.ensureLocalDefaults(workspace, currentAccount);
                }
            } catch (RuntimeException failure) {
                showLoadError(failure);
            }
        }
        if (workspace == null || entitlements.isEmpty()) {
            entitlementBox.getChildren().add(placeholder("account.center.entitlement.empty"));
            return;
        }
        Map<String, Entitlement> byFeature = new LinkedHashMap<>();
        for (Entitlement entitlement : entitlements) {
            byFeature.put(entitlement.feature(), entitlement);
        }
        for (String feature : ENTITLEMENT_FEATURES) {
            entitlementBox.getChildren().add(entitlementRow(feature, byFeature.get(feature)));
        }
    }

    private Node entitlementRow(String feature, Entitlement entitlement) {
        Label name = new Label(languageManager.getString("account.center.entitlement." + feature));
        name.getStyleClass().add("label-bold-13");
        name.setMinWidth(Region.USE_PREF_SIZE);
        Label status;
        Label source = new Label();
        source.getStyleClass().add("label-info");
        if (entitlement == null) {
            status = new Label(languageManager.getString(
                    "account.center.entitlement.unknown"));
            status.getStyleClass().add("label-info");
        } else {
            boolean available = entitlement.active();
            status = new Label(languageManager.getString(available
                    ? "account.center.entitlement.available"
                    : "account.center.entitlement.unavailable"));
            status.getStyleClass().add(available ? "label-success-small" : "label-danger");
            String entitlementSource = entitlement.source();
            if ("NOT_CONNECTED".equalsIgnoreCase(entitlementSource)) {
                source.setText(languageManager.getString(
                        "account.center.entitlement.not_connected"));
            } else {
                source.setText(entitlementSource == null ? "" : entitlementSource);
            }
        }
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(10, name, spacer, status, source);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    // ---------------------------------------------------------------- 本机设备

    private void refreshDevices(String preferredId) {
        List<DeviceIdentity> devices = new ArrayList<>();
        LocalWorkspace workspace = currentWorkspace.get();
        if (workspace != null) {
            try {
                devices = registry.listDevices(workspace.id());
            } catch (RuntimeException failure) {
                showLoadError(failure);
            }
        }
        deviceList.getItems().setAll(devices);
        DeviceIdentity target = null;
        for (DeviceIdentity device : devices) {
            if (preferredId != null && device.id().equals(preferredId)) {
                target = device;
                break;
            }
        }
        if (target == null && !devices.isEmpty()) {
            target = devices.get(0);
        }
        deviceList.getSelectionModel().select(target);
    }

    private void revokeDevice() {
        DeviceIdentity selected = deviceList.getSelectionModel().getSelectedItem();
        if (selected == null || selected.revoked()) {
            return;
        }
        boolean confirmed = IdentityDialogSupport.confirm(owner,
                "account.center.device.revoke.confirm.title",
                "account.center.device.revoke.confirm.message", selected.name());
        if (!confirmed) {
            return;
        }
        try {
            registry.revokeDevice(selected.id());
            refreshDevices(selected.id());
            toastSuccess("account.center.device.revokedToast", selected.name());
        } catch (RuntimeException failure) {
            toastError(failure);
        }
    }

    // ---------------------------------------------------------------- 云账号状态与归属

    private void refreshCloudUi() {
        if (cloudCoordinator == null || !cloudCoordinator.isConfigured()
                || cloudStatusLabel == null) {
            return;
        }
        CloudAccountCoordinator.CloudAccountSnapshot snapshot =
                cloudCoordinator.snapshot(currentWorkspace.get());
        cloudSnapshot = snapshot;
        CloudSessionState state = snapshot.sessionState();
        String statusKey = "cloud.status." + state.name().toLowerCase(Locale.ROOT);
        cloudStatusLabel.setText(languageManager.getString(statusKey));
        cloudStatusLabel.getStyleClass().removeAll("label-info", "label-success-small",
                "label-warning-small", "label-danger");
        cloudStatusLabel.getStyleClass().add(cloudStatusStyle(state));

        String displayName = currentDisplayName(snapshot);
        boolean showIdentity = snapshot.signedIn() || state == CloudSessionState.EXPIRED;
        if (showIdentity) {
            String email = snapshot.maskedEmail() == null || snapshot.maskedEmail().isBlank()
                    ? "-" : snapshot.maskedEmail();
            String issuer = snapshot.issuer() == null || snapshot.issuer().isBlank()
                    ? "-" : snapshot.issuer();
            cloudIdentityLabel.setText(displayName + " · " + email);
        } else {
            cloudIdentityLabel.setText(languageManager.getString("cloud.identity.none"));
        }
        boolean hasAccountKey = snapshot.accountKey() != null
                && !snapshot.accountKey().isBlank();
        if (hasAccountKey) {
            cloudAccountMetaLabel.setText(IdentityDialogSupport.message(
                    "cloud.identity.account_key", shortAccountKey(snapshot.accountKey())));
        }
        setRowVisible(cloudAccountMetaLabel, hasAccountKey);

        cloudAccountBindingLabel.setText(cloudBindingText(snapshot));
        refreshOwnership(snapshot);
        refreshCloudProfile(snapshot);
        refreshCloudSessionState(snapshot);
        refreshCloudWorkspaceLabel(snapshot);
        refreshCloudDeviceList();
        refreshCloudEntitlementBox();
        applyCloudPanelVisibility(snapshot);
        updateCloudButtons();
        refreshStaticDataLabels();
    }

    private void refreshOwnership(CloudAccountCoordinator.CloudAccountSnapshot snapshot) {
        if (snapshot == null) {
            refreshLocalOnlySummary();
            return;
        }
        String current = currentDisplayName(snapshot);
        CloudAccountCoordinator.BoundAccountView owner = snapshot.boundAccount();
        if (snapshot.signedIn()) {
            if (snapshot.bindingState() == CloudAccountCoordinator.BindingState.NOT_BOUND) {
                ownershipValueLabel.setText(languageManager.getString(
                        "account.center.ownership.local.unbound"));
                ownershipDetailLabel.setText(IdentityDialogSupport.message(
                        "account.center.ownership.local.unbound.detail", current));
                return;
            }
            if (owner != null && owner.currentSessionAccount()) {
                ownershipValueLabel.setText(IdentityDialogSupport.message(
                        "account.center.ownership.cloud_self", current));
                ownershipDetailLabel.setText(languageManager.getString(
                        "account.center.ownership.cloud_self.detail"));
                return;
            }
            if (owner != null) {
                ownershipValueLabel.setText(IdentityDialogSupport.message(
                        "account.center.ownership.cloud_other", accountLabel(owner)));
                ownershipDetailLabel.setText(IdentityDialogSupport.message(
                        "account.center.ownership.cloud_other.detail", current));
                return;
            }
            if (snapshot.bindingState() == CloudAccountCoordinator.BindingState.AMBIGUOUS) {
                ownershipValueLabel.setText(languageManager.getString(
                        "account.center.ownership.ambiguous"));
                ownershipDetailLabel.setText(languageManager.getString(
                        "account.center.ownership.ambiguous.detail"));
                return;
            }
            ownershipValueLabel.setText(languageManager.getString(
                    "account.center.ownership.error"));
            ownershipDetailLabel.setText(languageManager.getString(
                    "account.center.ownership.error.detail"));
            return;
        }
        if (!snapshot.boundAccounts().isEmpty()) {
            ownershipValueLabel.setText(IdentityDialogSupport.message(
                    "account.center.ownership.cloud_offline",
                    accountLabel(snapshot.boundAccounts().get(0))));
            ownershipDetailLabel.setText(languageManager.getString(
                    "account.center.ownership.cloud_offline.detail"));
            return;
        }
        if (snapshot.bindingState() == CloudAccountCoordinator.BindingState.AMBIGUOUS) {
            ownershipValueLabel.setText(languageManager.getString(
                    "account.center.ownership.ambiguous"));
            ownershipDetailLabel.setText(languageManager.getString(
                    "account.center.ownership.ambiguous.detail"));
            return;
        }
        refreshLocalOnlySummary();
    }

    private void refreshCloudProfile(CloudAccountCoordinator.CloudAccountSnapshot snapshot) {
        if (cloudProfileNameLabel == null) {
            return;
        }
        boolean signedIn = snapshot.signedIn();
        cloudEditDisplayNameButton.setDisable(cloudBusy || !signedIn);
        setRowVisible(cloudProfileHintLabel, !signedIn);
        setRowVisible(cloudProfileNameLabel, signedIn);
        setRowVisible(cloudProfileEmailLabel, signedIn);
        setRowVisible(cloudProfileIssuerLabel, signedIn);
        if (!signedIn) {
            return;
        }
        String displayName = currentDisplayName(snapshot);
        String email = snapshot.maskedEmail() == null || snapshot.maskedEmail().isBlank()
                ? "-" : snapshot.maskedEmail();
        String issuer = snapshot.issuer() == null || snapshot.issuer().isBlank()
                ? "-" : snapshot.issuer();
        cloudProfileNameLabel.setText(IdentityDialogSupport.message(
                "account.center.profile.name", displayName));
        cloudProfileEmailLabel.setText(IdentityDialogSupport.message(
                "account.center.profile.email", email));
        cloudProfileIssuerLabel.setText(IdentityDialogSupport.message(
                "account.center.profile.issuer", issuer));
    }

    private void refreshCloudSessionState(CloudAccountCoordinator.CloudAccountSnapshot snapshot) {
        if (cloudSessionStateLabel == null) {
            return;
        }
        if (!snapshot.signedIn()) {
            cloudSessionStateLabel.setText(languageManager.getString("cloud.session.none"));
            return;
        }
        String stateText = languageManager.getString("cloud.status."
                + snapshot.sessionState().name().toLowerCase(Locale.ROOT));
        String expiry = snapshot.expiresAtEpochSeconds() > 0
                ? IdentityDialogSupport.formatTimestamp(
                Instant.ofEpochSecond(snapshot.expiresAtEpochSeconds()).toString())
                : "-";
        String refresh = snapshot.hasRefreshToken()
                ? languageManager.getString("account.center.account.session.refreshable")
                : languageManager.getString("account.center.account.session.reauth");
        cloudSessionStateLabel.setText(IdentityDialogSupport.message(
                "account.center.account.session.signed_in", stateText, expiry, refresh));
        if (cloudServiceIssuerLabel != null) {
            String issuer = snapshot.issuer() == null || snapshot.issuer().isBlank()
                    ? "-" : snapshot.issuer();
            cloudServiceIssuerLabel.setText(IdentityDialogSupport.message(
                    "account.center.service.issuer", issuer));
        }
    }

    private void applyCloudPanelVisibility(CloudAccountCoordinator.CloudAccountSnapshot snapshot) {
        boolean signedIn = snapshot.signedIn();
        CloudAccountCoordinator.BoundAccountView owner = snapshot.boundAccount();
        boolean boundSelf = signedIn && owner != null && owner.currentSessionAccount();
        boolean conflict = signedIn && owner != null && !owner.currentSessionAccount();
        boolean unbound = signedIn
                && snapshot.bindingState() == CloudAccountCoordinator.BindingState.NOT_BOUND;
        boolean ambiguous = snapshot.bindingState()
                == CloudAccountCoordinator.BindingState.AMBIGUOUS;
        String current = currentDisplayName(snapshot);

        setRowVisible(cloudSignedOutPanel, !signedIn);
        setRowVisible(cloudUnboundPanel, unbound);
        setRowVisible(cloudBoundSelfPanel, boundSelf);
        setRowVisible(cloudConflictPanel, conflict || ambiguous);
        setRowVisible(cloudBindAccountButton, unbound);
        setRowVisible(cloudUnbindAccountButton, owner != null && !conflict);

        cloudUnboundMessage.setText(IdentityDialogSupport.message(
                "cloud.binding.unbound.title", current));
        cloudBoundSelfMessage.setText(IdentityDialogSupport.message(
                "cloud.binding.bound_self", current));
        if (conflict) {
            cloudConflictMessage.setText(IdentityDialogSupport.message(
                    "cloud.binding.conflict.title", accountLabel(owner), current));
        } else if (ambiguous) {
            cloudConflictMessage.setText(languageManager.getString(
                    "cloud.binding.ambiguous.detail"));
        }
    }

    private String cloudBindingText(CloudAccountCoordinator.CloudAccountSnapshot snapshot) {
        if (snapshot.signedIn()) {
            if (snapshot.bindingState() == CloudAccountCoordinator.BindingState.NOT_BOUND) {
                return IdentityDialogSupport.message("cloud.identity.signed_in_unbound",
                        currentDisplayName(snapshot));
            }
            CloudAccountCoordinator.BoundAccountView owner = snapshot.boundAccount();
            if (owner == null) {
                return languageManager.getString("cloud.identity.ambiguous");
            }
            if (owner.currentSessionAccount()) {
                return IdentityDialogSupport.message("cloud.identity.bound_self",
                        currentDisplayName(snapshot));
            }
            return IdentityDialogSupport.message("cloud.identity.bound_other",
                    accountLabel(owner), currentDisplayName(snapshot));
        }
        if (!snapshot.boundAccounts().isEmpty()) {
            return IdentityDialogSupport.message("cloud.identity.bound_offline",
                    accountLabel(snapshot.boundAccounts().get(0)));
        }
        return switch (snapshot.bindingState()) {
            case BOUND -> IdentityDialogSupport.message("cloud.identity.bound_offline",
                    accountLabel(snapshot.boundAccount()));
            case AMBIGUOUS -> languageManager.getString("cloud.identity.ambiguous");
            case ERROR -> languageManager.getString("cloud.error.identity");
            case NOT_BOUND -> languageManager.getString("cloud.identity.unbound");
        };
    }

    private void refreshCloudWorkspaceLabel(
            CloudAccountCoordinator.CloudAccountSnapshot snapshot) {
        CloudAccountCoordinator.CloudWorkspaceBinding binding = snapshot.workspaceBinding();
        if (binding == null) {
            setRowVisible(cloudWorkspaceIdLabel, false);
            if (snapshot.signedIn()) {
                cloudWorkspaceStatusLabel.setText(languageManager.getString(
                        "cloud.workspace.unknown"));
                cloudWorkspaceStatusLabel.getStyleClass().removeAll("label-bold-13",
                        "label-success-small", "label-warning-small", "label-danger");
                cloudWorkspaceStatusLabel.getStyleClass().add("label-bold-13");
            } else {
                cloudWorkspaceStatusLabel.setText(languageManager.getString(
                        "cloud.workspace.not_connected"));
            }
            return;
        }
        cloudWorkspaceStatusLabel.setText(languageManager.getString("cloud.workspace.bound"));
        cloudWorkspaceIdLabel.setText(IdentityDialogSupport.message("cloud.workspace.id",
                binding.workspaceId()) + "  ·  " + IdentityDialogSupport.message(
                "cloud.workspace.state", binding.state() == null ? "-" : binding.state()));
        setRowVisible(cloudWorkspaceIdLabel, true);
    }

    private void refreshCloudDeviceList() {
        if (cloudDeviceList == null) {
            return;
        }
        cloudDeviceList.getItems().setAll(cloudDevices);
        if (!cloudDevices.isEmpty()) {
            cloudDeviceList.getSelectionModel().select(0);
        }
    }

    private void refreshCloudEntitlementBox() {
        if (cloudEntitlementBox == null) {
            return;
        }
        cloudEntitlementBox.getChildren().clear();
        if (cloudEntitlements.isEmpty()) {
            cloudEntitlementBox.getChildren().add(placeholder("cloud.entitlement.empty"));
            return;
        }
        for (CloudEntitlement entitlement : cloudEntitlements) {
            cloudEntitlementBox.getChildren().add(cloudEntitlementRow(entitlement));
        }
    }

    private Node cloudEntitlementRow(CloudEntitlement entitlement) {
        String feature = entitlement.feature() == null ? "" : entitlement.feature();
        String featureKey = switch (feature) {
            case "local_core", "local_agent", "cloud_sync", "cloud_backup" ->
                    "account.center.entitlement." + feature;
            default -> null;
        };
        Label name = new Label(featureKey == null
                ? feature : languageManager.getString(featureKey));
        name.getStyleClass().add("label-bold-13");
        Label status = new Label(cloudEntitlementStatusText(entitlement.status()));
        boolean active = "ACTIVE".equalsIgnoreCase(entitlement.status());
        status.getStyleClass().add(active ? "label-success-small" : "label-info");
        Label source = new Label(entitlement.source() == null ? "" : entitlement.source());
        source.getStyleClass().add("label-info");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(10, name, spacer, status, source);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private String cloudEntitlementStatusText(String status) {
        if (status == null) {
            return languageManager.getString("account.center.entitlement.unknown");
        }
        return switch (status.toUpperCase(Locale.ROOT)) {
            case "ACTIVE" -> languageManager.getString("account.center.entitlement.available");
            case "NOT_CONNECTED" -> languageManager.getString(
                    "account.center.entitlement.not_connected");
            default -> languageManager.getString("account.center.entitlement.unavailable");
        };
    }

    private static String cloudStatusStyle(CloudSessionState state) {
        return switch (state) {
            case AUTHENTICATED -> "label-success-small";
            case OFFLINE_SESSION, SERVICE_UNAVAILABLE -> "label-warning-small";
            case EXPIRED -> "label-danger";
            case LOCAL -> "label-info";
        };
    }

    private static String shortAccountKey(String accountKey) {
        return accountKey.length() <= 12 ? accountKey : accountKey.substring(0, 12) + "…";
    }

    private String currentDisplayName(CloudAccountCoordinator.CloudAccountSnapshot snapshot) {
        if (snapshot == null) {
            return "-";
        }
        String override = cloudAccountDisplayName;
        if (override != null && !override.isBlank()) {
            return override;
        }
        if (snapshot.displayName() != null && !snapshot.displayName().isBlank()) {
            return snapshot.displayName();
        }
        if (snapshot.maskedEmail() != null && !snapshot.maskedEmail().isBlank()) {
            return snapshot.maskedEmail();
        }
        return "-";
    }

    private String accountLabel(CloudAccountCoordinator.BoundAccountView account) {
        if (account == null) {
            return "-";
        }
        String name = account.maskedDisplayName() == null
                || account.maskedDisplayName().isBlank()
                ? shortAccountId(account.accountId()) : account.maskedDisplayName();
        if (account.maskedEmail() == null || account.maskedEmail().isBlank()) {
            return name;
        }
        return IdentityDialogSupport.message("cloud.account.label", name,
                account.maskedEmail());
    }

    private static String shortAccountId(String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return "-";
        }
        return accountId.length() <= 10 ? accountId : accountId.substring(0, 10) + "…";
    }

    private void updateCloudButtons() {
        if (cloudSignInButton == null) {
            return;
        }
        boolean signedIn = cloudSnapshot != null && cloudSnapshot.signedIn();
        CloudAccountCoordinator.BoundAccountView owner = cloudSnapshot == null
                ? null : cloudSnapshot.boundAccount();
        boolean boundSelf = signedIn && owner != null && owner.currentSessionAccount();
        boolean conflict = signedIn && owner != null && !owner.currentSessionAccount();
        boolean unbound = signedIn && cloudSnapshot != null && cloudSnapshot.bindingState()
                == CloudAccountCoordinator.BindingState.NOT_BOUND;
        boolean boundWorkspace = cloudSnapshot != null
                && cloudSnapshot.workspaceBinding() != null;
        boolean hasWorkspace = currentWorkspace.get() != null;
        CloudDevice selectedDevice = cloudDeviceList == null ? null
                : cloudDeviceList.getSelectionModel().getSelectedItem();
        cloudSignInButton.setDisable(cloudBusy || signedIn);
        cloudRegisterButton.setDisable(cloudBusy || signedIn);
        cloudRefreshButton.setDisable(cloudBusy || !signedIn);
        cloudSignOutButton.setDisable(cloudBusy || !signedIn);
        cloudCancelButton.setDisable(!cloudBusy || !cloudSignInRunning);
        if (cloudEditDisplayNameButton != null) {
            cloudEditDisplayNameButton.setDisable(cloudBusy || !signedIn);
        }
        cloudBindAccountButton.setText(languageManager.getString(signedIn
                ? "cloud.action.bind_this_workspace" : "cloud.action.bind_account_signed_out"));
        cloudBindAccountButton.setDisable(cloudBusy || !signedIn || !hasWorkspace || !unbound);
        cloudUnbindAccountButton.setDisable(cloudBusy || !signedIn || owner == null || conflict);
        if (cloudKeepOwnershipButton != null) {
            cloudKeepOwnershipButton.setDisable(cloudBusy);
        }
        if (cloudTransferOwnershipButton != null) {
            cloudTransferOwnershipButton.setDisable(true);
            cloudTransferOwnershipButton.setTooltip(new Tooltip(languageManager.getString("ownership.transfer.blocked")));
        }
        if (cloudChooseWorkspaceButton != null) {
            cloudChooseWorkspaceButton.setDisable(cloudBusy || !hasWorkspace);
        }
        cloudBindWorkspaceButton.setDisable(cloudBusy || !signedIn || !hasWorkspace);
        cloudUnbindWorkspaceButton.setDisable(cloudBusy || !signedIn || !hasWorkspace
                || !boundWorkspace);
        cloudRefreshWorkspaceButton.setDisable(cloudBusy || !signedIn || !hasWorkspace);
        cloudRegisterDeviceButton.setDisable(cloudBusy || !signedIn || !boundWorkspace);
        cloudRevokeDeviceButton.setDisable(cloudBusy || !signedIn || !boundWorkspace
                || selectedDevice == null
                || "REVOKED".equalsIgnoreCase(selectedDevice.state()));
        if (cloudDeviceList != null) {
            cloudDeviceList.setDisable(cloudBusy);
        }
        if (boundSelf) {
            cloudBindAccountButton.setDisable(true);
        }
    }

    private void setCloudBusy(boolean busy, String progressKey) {
        cloudBusy = busy;
        if (cloudProgressLabel != null) {
            if (busy && progressKey != null) {
                cloudProgressLabel.setText(languageManager.getString(progressKey));
                setRowVisible(cloudProgressLabel, true);
            } else {
                setRowVisible(cloudProgressLabel, false);
            }
        }
        if (busy && cloudErrorLabel != null) {
            setRowVisible(cloudErrorLabel, false);
            cloudErrorLabel.setText("");
        }
        updateCloudButtons();
    }

    private void showCloudError(String code) {
        if (cloudErrorLabel == null) {
            return;
        }
        cloudErrorLabel.setText(cloudErrorText(code));
        setRowVisible(cloudErrorLabel, true);
    }

    private void showCloudError(CloudAccountCoordinator.Result<?> result) {
        if (result != null && result.owner() != null
                && CloudAccountCoordinator.CODE_WORKSPACE_BOUND_TO_OTHER.equals(
                result.code())) {
            if (cloudErrorLabel != null) {
                cloudErrorLabel.setText(IdentityDialogSupport.message(
                        "cloud.error.bound_to_other_owner", accountLabel(result.owner())));
                setRowVisible(cloudErrorLabel, true);
            }
            return;
        }
        showCloudError(result == null ? CloudAccountCoordinator.CODE_CLOUD_ERROR
                : result.code());
    }

    private String cloudErrorText(String code) {
        String key = switch (code == null ? "" : code) {
            case CloudAccountCoordinator.CODE_CLOUD_NOT_CONFIGURED ->
                    "cloud.error.not_configured";
            case CloudAccountCoordinator.CODE_NOT_AUTHENTICATED, "UNAUTHORIZED" ->
                    "cloud.error.not_authenticated";
            case CloudAccountCoordinator.CODE_SESSION_EXPIRED, "TOKEN_EXPIRED" ->
                    "cloud.error.session_expired";
            case CloudAccountCoordinator.CODE_AMBIGUOUS_CLOUD_ACCOUNT -> "cloud.error.ambiguous";
            case CloudAccountCoordinator.CODE_IDENTITY_ERROR -> "cloud.error.identity";
            case CloudAccountCoordinator.CODE_WORKSPACE_REQUIRED,
                 CloudAccountCoordinator.CODE_WORKSPACE_NOT_VERIFIED -> "cloud.error.workspace";
            case CloudAccountCoordinator.CODE_ACCOUNT_KEY_UNAVAILABLE ->
                    "cloud.error.account_key";
            case CloudAccountCoordinator.CODE_WORKSPACE_BOUND_TO_OTHER ->
                    "cloud.error.bound_to_other";
            case CloudAccountCoordinator.CODE_CONFIRMATION_REQUIRED ->
                    "cloud.error.confirmation_required";
            case CloudAccountCoordinator.CODE_NOT_BOUND -> "cloud.error.not_bound";
            case CloudAccountCoordinator.CODE_WORKSPACE_NOT_FOUND ->
                    "cloud.error.workspace_not_found";
            case CloudAccountCoordinator.CODE_ACCOUNT_NOT_FOUND ->
                    "cloud.error.account_not_found";
            case CloudAccountCoordinator.CODE_ACCOUNT_NOT_CLOUD ->
                    "cloud.error.account_not_cloud";
            case CloudAccountCoordinator.CODE_CONCURRENT_BINDING_CONFLICT ->
                    "cloud.error.concurrent_binding";
            case "FORBIDDEN" -> "cloud.error.forbidden";
            case "CONFLICT" -> "cloud.error.conflict";
            case "NOT_FOUND", CloudAccountCoordinator.CODE_CLOUD_WORKSPACE_NOT_BOUND ->
                    "cloud.error.not_found";
            case "NETWORK_ERROR" -> "cloud.error.network";
            case "SERVICE_UNAVAILABLE", "SERVER_ERROR" -> "cloud.error.service_unavailable";
            case "TOKEN_STORE_UNAVAILABLE" -> "cloud.error.token_store";
            case "CONFIGURATION" -> "cloud.error.configuration";
            case "INVALID_RESPONSE" -> "cloud.error.invalid_response";
            case "CANCELLED" -> "cloud.error.cancelled";
            case "TIMEOUT" -> "cloud.error.timeout";
            case "BROWSER_UNAVAILABLE" -> "cloud.error.browser";
            case "RATE_LIMITED" -> "cloud.error.rate_limited";
            default -> "cloud.error.generic";
        };
        if ("cloud.error.generic".equals(key)) {
            return IdentityDialogSupport.message(key, code == null ? "UNKNOWN" : code);
        }
        return languageManager.getString(key);
    }

    // ---------------------------------------------------------------- 云会话动作

    private void startCloudSignIn(boolean register) {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            showCloudError(CloudAccountCoordinator.CODE_WORKSPACE_REQUIRED);
            return;
        }
        String progressKey = register ? "cloud.progress.register" : "cloud.progress.sign_in";
        runCloudTask(progressKey, true,
                () -> cloudCoordinator.signInForWorkspace(workspace),
                result -> {
                    toastMessage("cloud.success.signed_in_auth_only");
                    cloudAccountDisplayName = result.value() == null ? null
                            : result.value().displayName();
                    refreshCloudData();
                });
    }

    private void cancelCloudSignIn() {
        if (cloudCoordinator != null) {
            cloudCoordinator.cancelSignIn();
        }
        if (cloudProgressLabel != null && cloudBusy) {
            cloudProgressLabel.setText(languageManager.getString("cloud.progress.cancelled"));
            setRowVisible(cloudProgressLabel, true);
        }
    }

    private void refreshCloudSession() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        runCloudTask("cloud.progress.refresh", false,
                () -> cloudCoordinator.refreshSession(workspace),
                result -> {
                    toastMessage("cloud.success.session_refreshed");
                    refreshCloudData();
                });
    }

    private void signOutCloud() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        runCloudTask("cloud.progress.sign_out", false,
                () -> cloudCoordinator.signOut(workspace),
                result -> {
                    cloudDevices = List.of();
                    cloudEntitlements = List.of();
                    cloudAccountDisplayName = null;
                    toastMessage("cloud.success.signed_out");
                });
    }

    private void bindCurrentCloudAccount() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        CloudAccountCoordinator.CloudAccountSnapshot snapshot = cloudSnapshot;
        if (snapshot == null || !snapshot.signedIn()) {
            showCloudError(CloudAccountCoordinator.CODE_NOT_AUTHENTICATED);
            return;
        }
        CloudAccountCoordinator.BoundAccountView owner = snapshot.boundAccount();
        if (snapshot.bindingState() == CloudAccountCoordinator.BindingState.BOUND
                && owner != null && owner.currentSessionAccount()) {
            toastMessage("cloud.binding.bound_self.detail");
            return;
        }
        String accountLabel = currentDisplayName(snapshot);
        if (!bindingConfirmations.confirmBindWorkspace(workspace, accountLabel, owner)) {
            return;
        }
        runCloudTask("cloud.progress.bind_account", false,
                () -> cloudCoordinator.bindWorkspaceToAccount(workspace, true),
                result -> {
                    toastMessage("cloud.success.account_bound");
                    refreshCloudData();
                });
    }

    private void keepCurrentOwnership() {
        toastMessage("cloud.conflict.keep.done");
    }

    private void transferWorkspaceOwnership() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        CloudAccountCoordinator.CloudAccountSnapshot snapshot = cloudSnapshot;
        CloudAccountCoordinator.BoundAccountView owner = snapshot == null
                ? null : snapshot.boundAccount();
        if (snapshot == null || !snapshot.signedIn() || owner == null
                || owner.currentSessionAccount()) {
            showCloudError(CloudAccountCoordinator.CODE_NOT_BOUND);
            return;
        }
        if (!bindingConfirmations.confirmTransferOwnership(workspace,
                currentDisplayName(snapshot), owner)) {
            return;
        }
        runCloudTask("cloud.progress.transfer_ownership", false,
                () -> cloudCoordinator.transferWorkspaceOwnership(workspace, true),
                result -> {
                    toastMessage("cloud.success.ownership_transferred");
                    refreshCloudData();
                });
    }

    private void chooseOrCreateWorkspace() {
        if (workspaceList == null) {
            return;
        }
        if (workspaceList.getItems().isEmpty()) {
            createWorkspace();
            return;
        }
        workspaceList.requestFocus();
        toastMessage("cloud.conflict.workspace_hint");
    }

    private void unbindCurrentCloudAccount() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        CloudAccountCoordinator.CloudAccountSnapshot snapshot = cloudSnapshot;
        CloudAccountCoordinator.BoundAccountView owner = snapshot == null
                ? null : snapshot.boundAccount();
        if (owner == null) {
            showCloudError(CloudAccountCoordinator.CODE_NOT_BOUND);
            return;
        }
        if (!bindingConfirmations.confirmUnbindAccount(workspace,
                currentDisplayName(snapshot), owner)) {
            return;
        }
        runCloudTask("cloud.progress.unbind_account", false,
                () -> cloudCoordinator.unbindWorkspaceAccount(workspace, true),
                result -> {
                    toastMessage("cloud.success.account_unbound");
                    cloudDevices = List.of();
                    cloudEntitlements = List.of();
                    refreshCloudData();
                });
    }

    // ---------------------------------------------------------------- 云工作区/设备/资料

    private void bindCloudWorkspace() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        runCloudTask("cloud.progress.bind_workspace", false,
                () -> cloudCoordinator.bindWorkspace(workspace),
                result -> {
                    toastMessage("cloud.success.workspace_bound");
                    refreshCloudData();
                });
    }

    private void unbindCloudWorkspace() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        runCloudTask("cloud.progress.unbind_workspace", false,
                () -> cloudCoordinator.unbindWorkspace(workspace),
                result -> {
                    if (result.code() != null
                            && CloudAccountCoordinator.CODE_CLOUD_WORKSPACE_NOT_BOUND
                            .equals(result.code())) {
                        toastMessage("cloud.workspace.not_bound_toast");
                    } else {
                        toastMessage("cloud.success.workspace_unbound");
                    }
                    cloudDevices = List.of();
                    cloudEntitlements = List.of();
                });
    }

    private void refreshCloudWorkspace() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        runCloudTask("cloud.progress.refresh_workspace", false,
                () -> cloudCoordinator.refreshWorkspaceBinding(workspace),
                result -> refreshCloudData());
    }

    private void registerCloudDevice() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        String name = languageManager.getString("cloud.device.default_name");
        runCloudTask("cloud.progress.device", false,
                () -> cloudCoordinator.registerLocalDevice(workspace, name, "WINDOWS"),
                result -> {
                    toastMessage("cloud.success.device_registered");
                    refreshCloudData();
                });
    }

    private void revokeCloudDevice() {
        LocalWorkspace workspace = currentWorkspace.get();
        CloudDevice selected = cloudDeviceList == null ? null
                : cloudDeviceList.getSelectionModel().getSelectedItem();
        if (cloudCoordinator == null || workspace == null || selected == null) {
            return;
        }
        boolean confirmed = IdentityDialogSupport.confirm(owner,
                "cloud.device.revoke_confirm_title",
                "cloud.device.revoke_confirm_message", selected.name());
        if (!confirmed) {
            return;
        }
        runCloudTask("cloud.progress.revoke_device", false,
                () -> cloudCoordinator.revokeDevice(workspace, selected.id()),
                result -> {
                    toastMessage("cloud.success.device_revoked");
                    refreshCloudData();
                });
    }

    private void editCloudDisplayName() {
        String currentName = cloudSnapshot == null ? ""
                : cloudAccountDisplayName != null ? cloudAccountDisplayName
                : cloudSnapshot.displayName();
        String name = IdentityDialogSupport.promptName(owner,
                "cloud.display_name.prompt_title", "cloud.display_name.prompt_header",
                currentName == null ? "" : currentName, "cloud.display_name.empty");
        if (name == null) {
            return;
        }
        runCloudTask("cloud.progress.display_name", false,
                () -> cloudCoordinator.updateDisplayName(name),
                result -> {
                    cloudAccountDisplayName = name;
                    toastMessage("cloud.success.display_name_updated");
                    refreshCloudData();
                });
    }

    private void refreshCloudDataOnOpen() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudSnapshot == null || workspace == null) {
            return;
        }
        if (cloudSnapshot.signedIn()) {
            refreshCloudData();
            return;
        }
        if (cloudSnapshot.bindingState() != CloudAccountCoordinator.BindingState.BOUND) {
            return;
        }
        runCloudTask("cloud.progress.restore", false,
                () -> CloudAccountCoordinator.Result.success(
                        cloudCoordinator.restoreForWorkspace(workspace)),
                result -> {
                    CloudAccountCoordinator.RestoreOutcome outcome = result.value();
                    if (outcome == null) {
                        return;
                    }
                    if (outcome.status() == CloudAccountCoordinator.RestoreStatus.AMBIGUOUS
                            || outcome.status() == CloudAccountCoordinator.RestoreStatus.FAILED) {
                        showCloudError(outcome.code());
                    }
                    if (outcome.snapshot() != null && outcome.snapshot().signedIn()) {
                        refreshCloudData();
                    }
                });
    }

    private void refreshCloudData() {
        LocalWorkspace workspace = currentWorkspace.get();
        if (cloudCoordinator == null || workspace == null) {
            return;
        }
        runCloudTask("cloud.progress.refresh_workspace", false, () -> {
            var binding = cloudCoordinator.refreshWorkspaceBinding(workspace);
            var devices = binding.isSuccess() ? cloudCoordinator.listDevices(workspace) : null;
            var entitlements = binding.isSuccess()
                    ? cloudCoordinator.listEntitlements(workspace) : null;
            var account = cloudCoordinator.account();
            return CloudAccountCoordinator.Result.success(
                    new CloudData(binding, devices, entitlements, account));
        }, result -> {
            CloudData data = result.value();
            if (data == null) {
                return;
            }
            if (data.devices() != null && data.devices().isSuccess()) {
                cloudDevices = data.devices().value() == null ? List.of()
                        : data.devices().value();
            } else if (data.binding().isFailure()
                    && CloudAccountCoordinator.CODE_CLOUD_WORKSPACE_NOT_BOUND
                    .equals(data.binding().code())) {
                cloudDevices = List.of();
            }
            if (data.entitlements() != null && data.entitlements().isSuccess()) {
                cloudEntitlements = data.entitlements().value() == null
                        ? List.of() : data.entitlements().value();
            } else if (data.binding().isFailure()
                    && CloudAccountCoordinator.CODE_CLOUD_WORKSPACE_NOT_BOUND
                    .equals(data.binding().code())) {
                cloudEntitlements = List.of();
            }
            if (data.account() != null && data.account().isSuccess()
                    && data.account().value() != null) {
                cloudAccountDisplayName = data.account().value().displayName();
            }
            if (data.binding().isFailure()
                    && !CloudAccountCoordinator.CODE_CLOUD_WORKSPACE_NOT_BOUND
                    .equals(data.binding().code())) {
                showCloudError(data.binding().code());
            }
        });
    }

    private <T> void runCloudTask(String progressKey, boolean cancellable,
                                  java.util.concurrent.Callable<
                                          CloudAccountCoordinator.Result<T>> action,
                                  java.util.function.Consumer<
                                          CloudAccountCoordinator.Result<T>> onSuccess) {
        if (cloudBusy || cloudCoordinator == null) {
            return;
        }
        cloudSignInRunning = cancellable;
        setCloudBusy(true, progressKey);
        Task<CloudAccountCoordinator.Result<T>> task = new Task<>() {
            @Override
            protected CloudAccountCoordinator.Result<T> call() throws Exception {
                return action.call();
            }
        };
        task.setOnSucceeded(event -> {
            CloudAccountCoordinator.Result<T> result = task.getValue();
            cloudSignInRunning = false;
            setCloudBusy(false, null);
            if (result == null) {
                showCloudError(CloudAccountCoordinator.CODE_CLOUD_ERROR);
            } else if (result.isFailure()) {
                showCloudError(result);
            } else if (onSuccess != null) {
                onSuccess.accept(result);
            }
            refreshCloudUi();
        });
        task.setOnFailed(event -> {
            cloudSignInRunning = false;
            setCloudBusy(false, null);
            showCloudError(CloudAccountCoordinator.CODE_CLOUD_ERROR);
            refreshCloudUi();
        });
        Thread thread = new Thread(task, "fa-cloud-ui");
        thread.setDaemon(true);
        thread.start();
    }

    private record CloudData(
            CloudAccountCoordinator.Result<CloudWorkspace> binding,
            CloudAccountCoordinator.Result<List<CloudDevice>> devices,
            CloudAccountCoordinator.Result<List<CloudEntitlement>> entitlements,
            CloudAccountCoordinator.Result<CloudAccount> account) {
    }

    private String workspaceStateText(LocalWorkspace workspace) {
        if (workspace == null) {
            return "";
        }
        if (workspace.provisioning()) {
            return languageManager.getString("account.center.workspace.state.provisioning");
        }
        if (workspace.migrating()) {
            return languageManager.getString("account.center.workspace.state.migrating");
        }
        if (workspace.failed()) {
            return languageManager.getString("account.center.workspace.state.failed");
        }
        if (workspace.archived()) {
            return languageManager.getString("account.center.workspace.state.archived");
        }
        return languageManager.getString("account.center.workspace.state.active");
    }

    // ---------------------------------------------------------------- 二次确认

    /** 生产确认框：默认焦点在“取消/保持”，危险操作使用危险按钮样式。 */
    private final class DefaultBindingConfirmations implements BindingConfirmations {

        @Override
        public boolean confirmBindWorkspace(LocalWorkspace workspace, String accountLabel,
                                            CloudAccountCoordinator.BoundAccountView currentOwner) {
            return showConfirmation("cloud.confirm.bind.title", "cloud.confirm.bind.message",
                    new Object[]{workspace.displayName(), accountLabel},
                    "cloud.confirm.bind.ok", false);
        }

        @Override
        public boolean confirmTransferOwnership(LocalWorkspace workspace, String accountLabel,
                                                CloudAccountCoordinator.BoundAccountView owner) {
            return showConfirmation("cloud.confirm.transfer.title", "cloud.confirm.transfer.message",
                    new Object[]{workspace.displayName(), accountLabel(owner), accountLabel},
                    "cloud.confirm.transfer.ok", true);
        }

        @Override
        public boolean confirmUnbindAccount(LocalWorkspace workspace, String accountLabel,
                                            CloudAccountCoordinator.BoundAccountView owner) {
            return showConfirmation("cloud.confirm.unbind.title", "cloud.confirm.unbind.message",
                    new Object[]{workspace.displayName(), accountLabel(owner)},
                    "cloud.confirm.unbind.ok", true);
        }

        private boolean showConfirmation(String titleKey, String messageKey, Object[] args,
                                         String okKey, boolean danger) {
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
            IdentityDialogSupport.prepare(alert, owner);
            alert.setTitle(languageManager.getString(titleKey));
            alert.setHeaderText(null);
            alert.setContentText(IdentityDialogSupport.message(messageKey, args));
            ButtonType okType = new ButtonType(languageManager.getString(okKey),
                    ButtonBar.ButtonData.OK_DONE);
            ButtonType cancelType = new ButtonType(languageManager.getString("button.cancel"),
                    ButtonBar.ButtonData.CANCEL_CLOSE);
            alert.getButtonTypes().setAll(okType, cancelType);
            Node okNode = alert.getDialogPane().lookupButton(okType);
            if (okNode instanceof Button okButton) {
                okButton.getStyleClass().add(danger ? "button-danger" : "button-primary");
                okButton.setDefaultButton(false);
                okButton.setMinWidth(90);
            }
            Node cancelNode = alert.getDialogPane().lookupButton(cancelType);
            if (cancelNode instanceof Button cancelButton) {
                cancelButton.setDefaultButton(true);
                cancelButton.setMinWidth(90);
            }
            return alert.showAndWait().orElse(cancelType) == okType;
        }
    }

    // ---------------------------------------------------------------- 通用

    private void showLoadError(RuntimeException failure) {
        if (errorLabel == null) {
            return;
        }
        errorLabel.setText(IdentityDialogSupport.message("account.center.error.message",
                failure == null || failure.getMessage() == null
                        ? "unknown error" : failure.getMessage()));
        errorLabel.setVisible(true);
        errorLabel.setManaged(true);
    }

    private void toastMessage(String key) {
        Scene scene = IdentityDialogSupport.sceneOf(workspaceList);
        if (scene != null) {
            Toast.show(scene, languageManager.getString(key));
        }
    }

    private void toastSuccess(String key, Object... args) {
        Scene scene = IdentityDialogSupport.sceneOf(workspaceList);
        if (scene != null) {
            Toast.success(scene, IdentityDialogSupport.message(key, args));
        }
    }

    private void toastError(RuntimeException failure) {
        Scene scene = IdentityDialogSupport.sceneOf(workspaceList);
        if (scene != null) {
            Toast.error(scene, failure == null || failure.getMessage() == null
                    ? "unknown error" : failure.getMessage());
        }
    }
}
