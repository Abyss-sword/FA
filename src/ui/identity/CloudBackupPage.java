package ui.identity;

import application.backup.BackupException;
import application.backup.BackupProgressListener;
import application.backup.BackupRestoreCoordinator;
import application.backup.BackupScope;
import application.backup.BackupStage;
import application.backup.CancellationToken;
import application.backup.CloudBackupConfig;
import application.backup.CloudBackupConfigStore;
import application.backup.CloudBackupService;
import application.backup.LocalBackupService;
import application.cloud.api.CloudBackupScope;
import application.cloud.api.CloudBackupSummary;
import application.cloud.credentials.WindowsDpapiKeyProtector;
import application.cloud.session.CloudAccountCoordinator;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceRegistry;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import ui.Toast;
import util.LanguageManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Account center page for encrypted cloud backup (3.5-A).
 *
 * <p>All cloud work runs on daemon background tasks; the page itself only reads local
 * files and renders state on the JavaFX thread. Cloud failures degrade to inline
 * status or error text and never affect local data.</p>
 */
public final class CloudBackupPage extends VBox implements AutoCloseable {

    public static final String ID_PAGE = "cloud-backup-page";
    public static final String ID_STATUS = "cloud-backup-status";
    public static final String ID_STATUS_DETAIL = "cloud-backup-status-detail";
    public static final String ID_ENABLED_STATE = "cloud-backup-enabled-state";
    public static final String ID_LOCAL_SUMMARY = "cloud-backup-local-summary";
    public static final String ID_QUOTA = "cloud-backup-quota";
    public static final String ID_QUOTA_BAR = "cloud-backup-quota-bar";
    public static final String ID_ERROR = "cloud-backup-error";
    public static final String ID_REFRESH = "cloud-backup-refresh";
    public static final String ID_ENABLE = "cloud-backup-enable";
    public static final String ID_DISABLE = "cloud-backup-disable";
    public static final String ID_SCOPE_PHOTOS = "cloud-backup-scope-photos";
    public static final String ID_SCOPE_AI = "cloud-backup-scope-ai";
    public static final String ID_SCOPE_MEMORY = "cloud-backup-scope-memory";
    public static final String ID_SCOPE_SAVE = "cloud-backup-scope-save";
    public static final String ID_SCOPE_ERROR = "cloud-backup-scope-error";
    public static final String ID_INIT_RECOVERY = "cloud-backup-init-recovery";
    public static final String ID_ROTATE_RECOVERY = "cloud-backup-rotate-recovery";
    public static final String ID_RECOVERY_STATE = "cloud-backup-recovery-state";
    public static final String ID_RECOVERY_DETAIL = "cloud-backup-recovery-detail";
    public static final String ID_RECOVERY_ONETIME = "cloud-backup-recovery-onetime";
    public static final String ID_RECOVERY_DISPLAY = "cloud-backup-recovery-display";
    public static final String ID_RECOVERY_COPIED = "cloud-backup-recovery-copied";
    public static final String ID_RECOVERY_CONFIRM = "cloud-backup-recovery-confirm";
    public static final String ID_RECOVERY_VERIFY = "cloud-backup-recovery-verify";
    public static final String ID_RECOVERY_ERROR = "cloud-backup-recovery-error";
    public static final String ID_BACKUP_NOW = "cloud-backup-backup-now";
    public static final String ID_CANCEL = "cloud-backup-cancel";
    public static final String ID_STAGE = "cloud-backup-stage";
    public static final String ID_PROGRESS = "cloud-backup-progress";
    public static final String ID_BACKUP_ERROR = "cloud-backup-backup-error";
    public static final String ID_RETRY_HINT = "cloud-backup-retry-hint";
    public static final String ID_HISTORY_LIST = "cloud-backup-history-list";
    public static final String ID_HISTORY_REFRESH = "cloud-backup-history-refresh";
    public static final String ID_HISTORY_ERROR = "cloud-backup-history-error";
    public static final String ID_RESTORE_PREVIEW = "cloud-backup-restore-preview";
    public static final String ID_RESTORE_NEW = "cloud-backup-restore-new";
    public static final String ID_DELETE = "cloud-backup-delete";
    public static final String ID_RESTORE_CREDENTIAL_BOX = "cloud-backup-restore-credential-box";
    public static final String ID_RESTORE_TARGET = "cloud-backup-restore-target";
    public static final String ID_RESTORE_CREDENTIAL = "cloud-backup-restore-credential";
    public static final String ID_RESTORE_START = "cloud-backup-restore-start";
    public static final String ID_RESTORE_CANCEL = "cloud-backup-restore-cancel";
    public static final String ID_RESTORE_STAGE = "cloud-backup-restore-stage";
    public static final String ID_RESTORE_PROGRESS = "cloud-backup-restore-progress";
    public static final String ID_RESTORE_ERROR = "cloud-backup-restore-error";
    public static final String ID_RESTORE_PREVIEW_PANEL = "cloud-backup-restore-preview-panel";
    public static final String ID_RESTORE_PREVIEW_SUMMARY = "cloud-backup-restore-preview-summary";
    public static final String ID_RESTORE_PREVIEW_DETAIL = "cloud-backup-restore-preview-detail";
    public static final String ID_RESTORE_PREVIEW_CLOSE = "cloud-backup-restore-preview-close";
    public static final String ID_RESTORE_PREVIEW_ERROR = "cloud-backup-restore-preview-error";
    public static final String ID_RESTORE_RESULT = "cloud-backup-restore-result";
    public static final String ID_ENTITLEMENT = "cloud-backup-entitlement";
    public static final String ID_POLICY = "cloud-backup-policy";
    public static final String ID_SERVICE_QUOTA = "cloud-backup-service-quota";

    public static final String ID_CARD_INTRO = "cloud-backup-card-intro";
    public static final String ID_CARD_STATUS = "cloud-backup-card-status";
    public static final String ID_CARD_SCOPE = "cloud-backup-card-scope";
    public static final String ID_CARD_RECOVERY = "cloud-backup-card-recovery";
    public static final String ID_CARD_BACKUP = "cloud-backup-card-backup";
    public static final String ID_CARD_HISTORY = "cloud-backup-card-history";
    public static final String ID_CARD_SERVICE = "cloud-backup-card-service";

    private static final String STATUS_KEY_AVAILABLE = "account.cloudBackup.status.available";
    private static final String ERROR_PREFIX = "account.cloudBackup.error.";

    private final Window owner;
    private final WorkspaceRegistry registry;
    private final LocalWorkspace workspace;
    private final CloudAccountCoordinator coordinator;
    private final LanguageManager language = LanguageManager.getInstance();
    private final WindowsDpapiKeyProtector protector = new WindowsDpapiKeyProtector();

    private volatile CloudBackupService service;
    private volatile CancellationToken activeCancellation;
    private volatile BackupRestoreCoordinator.RestoreSession restoreSession;
    private volatile CloudBackupService.RecoverySetup pendingRecovery;
    private boolean busy;
    private boolean cancellableRunning;
    private boolean disposed;
    private boolean scopeDirty;
    private boolean applyingScope;
    private String activeOperation;
    private CloudBackupService.CloudBackupStatus lastStatus;
    private CloudBackupConfig lastConfig;

    private Label statusLabel;
    private Label statusDetailLabel;
    private Label enabledLabel;
    private Label localSummaryLabel;
    private Label quotaLabel;
    private ProgressBar quotaBar;
    private Label errorLabel;
    private Button refreshButton;
    private Button enableButton;
    private Button disableButton;
    private CheckBox photosCheck;
    private CheckBox aiCheck;
    private CheckBox memoryCheck;
    private Button saveScopeButton;
    private Label scopeErrorLabel;
    private Label recoveryStateLabel;
    private Label recoveryDetailLabel;
    private VBox recoveryOneTimeBox;
    private TextArea recoveryDisplayArea;
    private CheckBox recoveryCopied;
    private PasswordField recoveryConfirmField;
    private Button initRecoveryButton;
    private Button rotateRecoveryButton;
    private Button recoveryVerifyButton;
    private Label recoveryErrorLabel;
    private Button backupNowButton;
    private Button cancelButton;
    private Label stageLabel;
    private ProgressBar backupProgressBar;
    private Label backupErrorLabel;
    private Label retryHintLabel;
    private ListView<CloudBackupSummary> historyList;
    private Button historyRefreshButton;
    private Button restorePreviewButton;
    private Button deleteButton;
    private Label historyErrorLabel;
    private VBox restoreCredentialBox;
    private Label restoreTargetLabel;
    private PasswordField restoreCredentialField;
    private Button restoreStartButton;
    private Button restoreCancelButton;
    private Label restoreStageLabel;
    private ProgressBar restoreProgressBar;
    private Label restoreErrorLabel;
    private VBox restorePreviewBox;
    private Label restorePreviewSummary;
    private TextArea restorePreviewDetail;
    private Label restoreResultLabel;
    private Button restoreNewButton;
    private Button closePreviewButton;
    private Label restorePreviewErrorLabel;
    private Label entitlementLabel;
    private Label policyLabel;
    private Label serviceQuotaLabel;

    private CloudBackupPage(Window owner, WorkspaceRegistry registry, LocalWorkspace workspace,
                            CloudAccountCoordinator coordinator) {
        super(14);
        this.owner = owner;
        this.registry = registry;
        this.workspace = workspace;
        this.coordinator = coordinator;
        setId(ID_PAGE);
        getStyleClass().add("cloud-backup-page");
        setFillWidth(true);
        setMaxWidth(Double.MAX_VALUE);
        getChildren().addAll(buildIntroCard(), buildStatusCard(), buildScopeCard(),
                buildRecoveryCard(), buildBackupCard(), buildHistoryCard(), buildServiceCard());
        lastConfig = loadLocalConfig();
        if (lastConfig != null) {
            applyScope(lastConfig.scope());
        }
        applyLocalSummary(loadLocalSummary());
        if (coordinator == null || !coordinator.isConfigured()) {
            renderCloudUnavailable("NOT_CONFIGURED");
        } else if (registry == null || workspace == null) {
            renderCloudUnavailable("WORKSPACE_REQUIRED");
        } else {
            renderLoading();
        }
        updateActionState();
    }

    /** Builds the page without reading cloud state; the tab selection triggers refresh. */
    public static CloudBackupPage create(Window owner, WorkspaceRegistry registry,
                                         LocalWorkspace workspace,
                                         CloudAccountCoordinator coordinator) {
        return new CloudBackupPage(owner, registry, workspace, coordinator);
    }

    // ---------------------------------------------------------------- layout

    private Node buildIntroCard() {
        Label local = wrap("account.cloudBackup.intro.local", "label-info");
        Label cloud = wrap("account.cloudBackup.intro.cloud", "label-info");
        Label sync = wrap("account.cloudBackup.intro.sync", "label-info");
        Label note = wrap("account.cloudBackup.intro.note", "v2-faint");
        return card("account.cloudBackup.card.intro", ID_CARD_INTRO, local, cloud, sync, note);
    }

    private Node buildStatusCard() {
        statusLabel = new Label();
        statusLabel.setId(ID_STATUS);
        statusLabel.setWrapText(true);
        statusLabel.setMaxWidth(Double.MAX_VALUE);
        statusLabel.getStyleClass().add("label-bold-13");
        statusDetailLabel = wrap("account.cloudBackup.status.loadingDetail", "label-info");
        statusDetailLabel.setId(ID_STATUS_DETAIL);
        enabledLabel = wrap("account.cloudBackup.status.readyDisabled", "label-info");
        enabledLabel.setId(ID_ENABLED_STATE);
        localSummaryLabel = new Label();
        localSummaryLabel.setId(ID_LOCAL_SUMMARY);
        localSummaryLabel.setWrapText(true);
        localSummaryLabel.setMaxWidth(Double.MAX_VALUE);
        localSummaryLabel.getStyleClass().add("v2-faint");
        quotaLabel = new Label();
        quotaLabel.setId(ID_QUOTA);
        quotaLabel.setWrapText(true);
        quotaLabel.setMaxWidth(Double.MAX_VALUE);
        quotaLabel.getStyleClass().add("label-info");
        quotaBar = new ProgressBar(0);
        quotaBar.setId(ID_QUOTA_BAR);
        quotaBar.setMaxWidth(Double.MAX_VALUE);
        errorLabel = inlineLabel(ID_ERROR);
        enableButton = IdentityDialogSupport.actionButton("account.cloudBackup.enable",
                "modern-button", "button-primary");
        enableButton.setId(ID_ENABLE);
        enableButton.setOnAction(event -> enableBackup());
        disableButton = IdentityDialogSupport.actionButton("account.cloudBackup.disable",
                "modern-button", "button-default");
        disableButton.setId(ID_DISABLE);
        disableButton.setOnAction(event -> disableBackup());
        VBox card = card("account.cloudBackup.card.status", ID_CARD_STATUS, statusLabel,
                statusDetailLabel, enabledLabel, localSummaryLabel, quotaLabel, quotaBar,
                errorLabel, actionRow(enableButton, disableButton));
        card.getChildren().add(wrap("account.cloudBackup.disable.note", "v2-faint"));
        return card;
    }

    private Node buildScopeCard() {
        Label base = wrap("account.cloudBackup.scope.base", "label-bold-13");
        photosCheck = checkBox("account.cloudBackup.scope.photos", ID_SCOPE_PHOTOS);
        aiCheck = checkBox("account.cloudBackup.scope.ai", ID_SCOPE_AI);
        memoryCheck = checkBox("account.cloudBackup.scope.memory", ID_SCOPE_MEMORY);
        saveScopeButton = IdentityDialogSupport.actionButton("account.cloudBackup.scope.save",
                "modern-button", "button-default");
        saveScopeButton.setId(ID_SCOPE_SAVE);
        saveScopeButton.setOnAction(event -> saveScope());
        scopeErrorLabel = inlineLabel(ID_SCOPE_ERROR);
        return card("account.cloudBackup.card.scope", ID_CARD_SCOPE, base, photosCheck, aiCheck,
                memoryCheck, wrap("account.cloudBackup.scope.sensitive", "label-info"),
                wrap("account.cloudBackup.scope.pending", "v2-faint"),
                actionRow(saveScopeButton), scopeErrorLabel);
    }

    private CheckBox checkBox(String key, String id) {
        CheckBox box = new CheckBox(text(key));
        box.setId(id);
        box.setWrapText(true);
        box.setMaxWidth(Double.MAX_VALUE);
        box.selectedProperty().addListener((observable, oldValue, newValue) -> {
            if (!applyingScope) {
                scopeDirty = true;
            }
        });
        return box;
    }

    private Node buildRecoveryCard() {
        recoveryStateLabel = new Label();
        recoveryStateLabel.setId(ID_RECOVERY_STATE);
        recoveryStateLabel.setWrapText(true);
        recoveryStateLabel.setMaxWidth(Double.MAX_VALUE);
        recoveryStateLabel.getStyleClass().add("label-bold-13");
        recoveryDetailLabel = new Label();
        recoveryDetailLabel.setId(ID_RECOVERY_DETAIL);
        recoveryDetailLabel.setWrapText(true);
        recoveryDetailLabel.setMaxWidth(Double.MAX_VALUE);
        recoveryDetailLabel.getStyleClass().add("label-info");
        initRecoveryButton = IdentityDialogSupport.actionButton(
                "account.cloudBackup.recovery.init", "modern-button", "button-primary");
        initRecoveryButton.setId(ID_INIT_RECOVERY);
        initRecoveryButton.setOnAction(event -> startRecovery(false));
        rotateRecoveryButton = IdentityDialogSupport.actionButton(
                "account.cloudBackup.recovery.rotate", "modern-button", "button-default");
        rotateRecoveryButton.setId(ID_ROTATE_RECOVERY);
        rotateRecoveryButton.setOnAction(event -> startRecovery(true));
        recoveryOneTimeBox = new VBox(8);
        recoveryOneTimeBox.setId(ID_RECOVERY_ONETIME);
        recoveryOneTimeBox.getChildren().addAll(
                wrap("account.cloudBackup.recovery.onetime.title", "label-warning-small"),
                wrap("account.cloudBackup.recovery.onetime.body", "label-info"),
                wrap("account.cloudBackup.recovery.display", "v2-faint"));
        recoveryDisplayArea = new TextArea();
        recoveryDisplayArea.setId(ID_RECOVERY_DISPLAY);
        recoveryDisplayArea.setEditable(false);
        recoveryDisplayArea.setWrapText(false);
        recoveryDisplayArea.setPrefRowCount(2);
        recoveryDisplayArea.setMaxWidth(Double.MAX_VALUE);
        recoveryDisplayArea.setStyle("-fx-font-family: monospace; -fx-font-size: 13px;");
        recoveryCopied = new CheckBox(text("account.cloudBackup.recovery.copied"));
        recoveryCopied.setId(ID_RECOVERY_COPIED);
        recoveryCopied.setWrapText(true);
        recoveryCopied.setMaxWidth(Double.MAX_VALUE);
        recoveryConfirmField = new PasswordField();
        recoveryConfirmField.setId(ID_RECOVERY_CONFIRM);
        recoveryConfirmField.setPromptText(text("account.cloudBackup.recovery.confirmPrompt"));
        recoveryConfirmField.setMaxWidth(Double.MAX_VALUE);
        recoveryVerifyButton = IdentityDialogSupport.actionButton(
                "account.cloudBackup.recovery.verify", "modern-button", "button-default");
        recoveryVerifyButton.setId(ID_RECOVERY_VERIFY);
        recoveryVerifyButton.setOnAction(event -> verifyRecoveryCredential());
        recoveryErrorLabel = inlineLabel(ID_RECOVERY_ERROR);
        recoveryOneTimeBox.getChildren().addAll(recoveryDisplayArea, recoveryCopied,
                recoveryConfirmField, actionRow(recoveryVerifyButton), recoveryErrorLabel);
        setRowVisible(recoveryOneTimeBox, false);
        return card("account.cloudBackup.card.recovery", ID_CARD_RECOVERY, recoveryStateLabel,
                recoveryDetailLabel, actionRow(initRecoveryButton, rotateRecoveryButton),
                recoveryOneTimeBox, wrap("account.cloudBackup.recovery.note", "label-info"),
                wrap("account.cloudBackup.recovery.rotate.note", "v2-faint"));
    }

    private Node buildBackupCard() {
        stageLabel = new Label(text("account.cloudBackup.backup.stage.ready"));
        stageLabel.setId(ID_STAGE);
        stageLabel.setWrapText(true);
        stageLabel.setMaxWidth(Double.MAX_VALUE);
        stageLabel.getStyleClass().add("label-info");
        backupProgressBar = new ProgressBar(0);
        backupProgressBar.setId(ID_PROGRESS);
        backupProgressBar.setMaxWidth(Double.MAX_VALUE);
        backupNowButton = IdentityDialogSupport.actionButton("account.cloudBackup.backup.now",
                "modern-button", "button-primary");
        backupNowButton.setId(ID_BACKUP_NOW);
        backupNowButton.setOnAction(event -> startBackup());
        cancelButton = IdentityDialogSupport.actionButton("account.cloudBackup.backup.cancel",
                "modern-button", "button-danger-outline");
        cancelButton.setId(ID_CANCEL);
        cancelButton.setOnAction(event -> cancelActiveOperation());
        backupErrorLabel = inlineLabel(ID_BACKUP_ERROR);
        retryHintLabel = wrap("account.cloudBackup.backup.retryHint", "v2-faint");
        retryHintLabel.setId(ID_RETRY_HINT);
        setRowVisible(retryHintLabel, false);
        return card("account.cloudBackup.card.backup", ID_CARD_BACKUP,
                wrap("account.cloudBackup.backup.note", "label-info"), stageLabel,
                backupProgressBar, actionRow(backupNowButton, cancelButton), backupErrorLabel,
                retryHintLabel);
    }

    private Node buildHistoryCard() {
        historyList = new ListView<>();
        historyList.setId(ID_HISTORY_LIST);
        historyList.setPrefHeight(190);
        historyList.setMaxWidth(Double.MAX_VALUE);
        Label placeholder = new Label(text("account.cloudBackup.history.empty"));
        placeholder.setWrapText(true);
        historyList.setPlaceholder(placeholder);
        historyList.setCellFactory(list -> new ListCell<CloudBackupSummary>() {
            @Override
            protected void updateItem(CloudBackupSummary item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    return;
                }
                setText(historyLine(item));
                setWrapText(true);
                setMaxWidth(Double.MAX_VALUE);
            }
        });
        historyList.getSelectionModel().selectedItemProperty().addListener(
                (observable, oldValue, newValue) -> updateActionState());
        historyRefreshButton = IdentityDialogSupport.actionButton(
                "account.cloudBackup.history.refresh", "modern-button", "button-default");
        historyRefreshButton.setId(ID_HISTORY_REFRESH);
        historyRefreshButton.setOnAction(event -> refreshAsync());
        restorePreviewButton = IdentityDialogSupport.actionButton(
                "account.cloudBackup.history.preview", "modern-button", "button-default");
        restorePreviewButton.setId(ID_RESTORE_PREVIEW);
        restorePreviewButton.setOnAction(event -> openRestoreCredential());
        deleteButton = IdentityDialogSupport.actionButton("account.cloudBackup.history.delete",
                "modern-button", "button-danger-outline");
        deleteButton.setId(ID_DELETE);
        deleteButton.setOnAction(event -> deleteSelected());
        historyErrorLabel = inlineLabel(ID_HISTORY_ERROR);
        restoreCredentialBox = buildRestoreCredentialBox();
        restorePreviewBox = buildRestorePreviewBox();
        return card("account.cloudBackup.card.history", ID_CARD_HISTORY, historyList,
                historyErrorLabel,
                actionRow(historyRefreshButton, restorePreviewButton, deleteButton),
                restoreCredentialBox, restorePreviewBox);
    }

    private VBox buildRestoreCredentialBox() {
        VBox box = new VBox(8);
        box.setId(ID_RESTORE_CREDENTIAL_BOX);
        restoreTargetLabel = new Label();
        restoreTargetLabel.setId(ID_RESTORE_TARGET);
        restoreTargetLabel.setWrapText(true);
        restoreTargetLabel.setMaxWidth(Double.MAX_VALUE);
        restoreTargetLabel.getStyleClass().add("label-bold-13");
        restoreCredentialField = new PasswordField();
        restoreCredentialField.setId(ID_RESTORE_CREDENTIAL);
        restoreCredentialField.setPromptText(text("account.cloudBackup.restore.credentialPrompt"));
        restoreCredentialField.setMaxWidth(Double.MAX_VALUE);
        restoreStartButton = IdentityDialogSupport.actionButton("account.cloudBackup.restore.start",
                "modern-button", "button-primary");
        restoreStartButton.setId(ID_RESTORE_START);
        restoreStartButton.setOnAction(event -> startRestorePreview());
        restoreCancelButton = IdentityDialogSupport.actionButton(
                "account.cloudBackup.restore.cancel", "modern-button", "button-default");
        restoreCancelButton.setId(ID_RESTORE_CANCEL);
        restoreCancelButton.setOnAction(event -> cancelActiveOperation());
        restoreStageLabel = new Label(text("account.cloudBackup.backup.stage.ready"));
        restoreStageLabel.setId(ID_RESTORE_STAGE);
        restoreStageLabel.setWrapText(true);
        restoreStageLabel.setMaxWidth(Double.MAX_VALUE);
        restoreStageLabel.getStyleClass().add("label-info");
        restoreProgressBar = new ProgressBar(0);
        restoreProgressBar.setId(ID_RESTORE_PROGRESS);
        restoreProgressBar.setMaxWidth(Double.MAX_VALUE);
        restoreErrorLabel = inlineLabel(ID_RESTORE_ERROR);
        box.getChildren().addAll(wrap("account.cloudBackup.restore.credentialHint", "label-info"),
                restoreTargetLabel, restoreCredentialField,
                actionRow(restoreStartButton, restoreCancelButton), restoreStageLabel,
                restoreProgressBar, restoreErrorLabel);
        setRowVisible(box, false);
        return box;
    }

    private VBox buildRestorePreviewBox() {
        VBox box = new VBox(8);
        box.setId(ID_RESTORE_PREVIEW_PANEL);
        restorePreviewSummary = new Label();
        restorePreviewSummary.setId(ID_RESTORE_PREVIEW_SUMMARY);
        restorePreviewSummary.setWrapText(true);
        restorePreviewSummary.setMaxWidth(Double.MAX_VALUE);
        restorePreviewSummary.getStyleClass().add("label-bold-13");
        restorePreviewDetail = new TextArea();
        restorePreviewDetail.setId(ID_RESTORE_PREVIEW_DETAIL);
        restorePreviewDetail.setEditable(false);
        restorePreviewDetail.setWrapText(true);
        restorePreviewDetail.setPrefRowCount(8);
        restorePreviewDetail.setMaxWidth(Double.MAX_VALUE);
        restorePreviewDetail.setStyle("-fx-font-family: monospace; -fx-font-size: 12px;");
        restoreResultLabel = new Label();
        restoreResultLabel.setId(ID_RESTORE_RESULT);
        restoreResultLabel.setWrapText(true);
        restoreResultLabel.setMaxWidth(Double.MAX_VALUE);
        restoreResultLabel.getStyleClass().add("label-success-small");
        setRowVisible(restoreResultLabel, false);
        restoreNewButton = IdentityDialogSupport.actionButton("account.cloudBackup.restore.new",
                "modern-button", "button-primary");
        restoreNewButton.setId(ID_RESTORE_NEW);
        restoreNewButton.setOnAction(event -> startRestoreToNewWorkspace());
        closePreviewButton = IdentityDialogSupport.actionButton(
                "account.cloudBackup.restore.close", "modern-button", "button-default");
        closePreviewButton.setId(ID_RESTORE_PREVIEW_CLOSE);
        closePreviewButton.setOnAction(event -> closeRestorePreview());
        restorePreviewErrorLabel = inlineLabel(ID_RESTORE_PREVIEW_ERROR);
        box.getChildren().addAll(restorePreviewSummary, restorePreviewDetail,
                wrap("account.cloudBackup.restore.note", "v2-faint"),
                actionRow(restoreNewButton, closePreviewButton), restoreResultLabel,
                restorePreviewErrorLabel);
        setRowVisible(box, false);
        return box;
    }

    private Node buildServiceCard() {
        entitlementLabel = new Label();
        entitlementLabel.setId(ID_ENTITLEMENT);
        entitlementLabel.setWrapText(true);
        entitlementLabel.setMaxWidth(Double.MAX_VALUE);
        entitlementLabel.getStyleClass().add("label-info");
        serviceQuotaLabel = new Label();
        serviceQuotaLabel.setId(ID_SERVICE_QUOTA);
        serviceQuotaLabel.setWrapText(true);
        serviceQuotaLabel.setMaxWidth(Double.MAX_VALUE);
        serviceQuotaLabel.getStyleClass().add("label-info");
        policyLabel = new Label();
        policyLabel.setId(ID_POLICY);
        policyLabel.setWrapText(true);
        policyLabel.setMaxWidth(Double.MAX_VALUE);
        policyLabel.getStyleClass().add("label-info");
        refreshButton = IdentityDialogSupport.actionButton(
                "account.cloudBackup.service.refresh", "modern-button", "button-default");
        refreshButton.setId(ID_REFRESH);
        refreshButton.setOnAction(event -> refreshAsync());
        return card("account.cloudBackup.card.service", ID_CARD_SERVICE, entitlementLabel,
                serviceQuotaLabel, policyLabel,
                wrap("account.cloudBackup.service.note", "v2-faint"),
                actionRow(refreshButton));
    }

    private VBox card(String titleKey, String id, Node... children) {
        Label title = new Label(text(titleKey));
        title.getStyleClass().add("v2-h3");
        VBox box = new VBox(8);
        box.getStyleClass().add("v2-card");
        if (id != null) {
            box.setId(id);
        }
        box.setMaxWidth(Double.MAX_VALUE);
        box.getChildren().add(title);
        box.getChildren().addAll(children);
        return box;
    }

    private FlowPane actionRow(Node... nodes) {
        FlowPane row = new FlowPane(8, 8, nodes);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private Label wrap(String key, String styleClass) {
        Label label = new Label(text(key));
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        if (styleClass != null) {
            label.getStyleClass().add(styleClass);
        }
        return label;
    }

    private Label inlineLabel(String id) {
        Label label = new Label();
        label.setId(id);
        label.setWrapText(true);
        label.setMaxWidth(Double.MAX_VALUE);
        label.getStyleClass().add("field-error-text");
        setRowVisible(label, false);
        return label;
    }

    private static void setRowVisible(Node node, boolean visible) {
        if (node == null) {
            return;
        }
        node.setVisible(visible);
        node.setManaged(visible);
    }

    // ---------------------------------------------------------------- state loading

    /** Refreshes status, history and local backup summary on a background daemon task. */
    public void refreshAsync() {
        if (disposed || busy) {
            return;
        }
        if (coordinator == null || !coordinator.isConfigured()) {
            lastConfig = loadLocalConfig();
            renderCloudUnavailable("NOT_CONFIGURED");
            applyLocalSummary(loadLocalSummary());
            updateActionState();
            return;
        }
        if (registry == null || workspace == null) {
            lastConfig = loadLocalConfig();
            renderCloudUnavailable("WORKSPACE_REQUIRED");
            applyLocalSummary(loadLocalSummary());
            updateActionState();
            return;
        }
        busy = true;
        cancellableRunning = false;
        activeOperation = null;
        renderLoading();
        updateActionState();
        Task<LoadResult> task = new Task<>() {
            @Override
            protected LoadResult call() {
                return loadAll();
            }
        };
        task.setOnSucceeded(event -> {
            if (disposed) {
                busy = false;
                return;
            }
            busy = false;
            applyLoadResult(task.getValue());
            updateActionState();
        });
        task.setOnFailed(event -> {
            if (disposed) {
                busy = false;
                return;
            }
            busy = false;
            showPageErrorCode(codeOf(task.getException()));
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-refresh");
    }

    private LoadResult loadAll() {
        String errorCode = null;
        CloudBackupService loaded = null;
        CloudBackupService.CloudBackupStatus status = null;
        CloudBackupConfig config = loadLocalConfig();
        List<CloudBackupSummary> history = List.of();
        String historyError = null;
        try {
            loaded = ensureService();
        } catch (RuntimeException failure) {
            errorCode = codeOf(failure);
        }
        if (loaded != null) {
            try {
                config = loaded.config();
            } catch (RuntimeException failure) {
                config = loadLocalConfig();
            }
            try {
                status = loaded.status();
            } catch (RuntimeException failure) {
                if (errorCode == null) {
                    errorCode = codeOf(failure);
                }
            }
            if (status != null) {
                try {
                    history = loaded.history();
                } catch (RuntimeException failure) {
                    historyError = codeOf(failure);
                }
            }
        }
        return new LoadResult(loaded, status, config, history, historyError,
                loadLocalSummary(), errorCode);
    }

    private CloudBackupService ensureService() {
        CloudBackupService current = service;
        if (current != null) {
            return current;
        }
        if (coordinator == null || !coordinator.isConfigured()) {
            throw new BackupException(BackupException.Code.NOT_CONFIGURED, "cloud backup not configured");
        }
        if (registry == null || workspace == null) {
            throw new BackupException(BackupException.Code.NOT_CONFIGURED, "workspace missing");
        }
        synchronized (this) {
            current = service;
            if (current == null) {
                current = CloudBackupService.create(registry.rootDir(), workspace, coordinator,
                        protector);
                service = current;
            }
        }
        return current;
    }

    private void applyLoadResult(LoadResult result) {
        if (result == null) {
            return;
        }
        if (result.service() != null) {
            service = result.service();
        }
        applyLocalSummary(result.localSummary());
        if (result.config() != null) {
            lastConfig = result.config();
        }
        if (result.errorCode() != null && !result.errorCode().isBlank()) {
            renderCloudUnavailable(result.errorCode());
            updateHistory(List.of(), result.historyErrorCode());
            if (isExpectedStateCode(result.errorCode())) {
                clearPageError();
            } else {
                showPageErrorCode(result.errorCode());
            }
            return;
        }
        lastConfig = result.config();
        renderStatus(result.status());
        updateHistory(result.history(), result.historyErrorCode());
    }

    private void renderLoading() {
        statusLabel.setText(text("account.cloudBackup.status.loading"));
        clearStatusTone();
        setRowVisible(statusDetailLabel, true);
        statusDetailLabel.setText(text("account.cloudBackup.status.loadingDetail"));
        setRowVisible(enabledLabel, false);
        clearPageError();
        if (lastStatus == null) {
            quotaLabel.setText(text("account.cloudBackup.quota.unavailable"));
            serviceQuotaLabel.setText(text("account.cloudBackup.quota.unavailable"));
            quotaBar.setProgress(0);
            entitlementLabel.setText(text("account.cloudBackup.service.unavailable"));
            policyLabel.setText(text("account.cloudBackup.service.unavailable"));
        }
        renderRecovery();
    }

    private void renderCloudUnavailable(String code) {
        lastStatus = null;
        statusLabel.setText(text(stateKeyForError(code)));
        setStatusTone(true);
        setRowVisible(statusDetailLabel, false);
        setRowVisible(enabledLabel, false);
        quotaLabel.setText(text("account.cloudBackup.quota.unavailable"));
        serviceQuotaLabel.setText(text("account.cloudBackup.quota.unavailable"));
        quotaBar.setProgress(0);
        entitlementLabel.setText(text("account.cloudBackup.service.unavailable"));
        policyLabel.setText(text("account.cloudBackup.service.unavailable"));
        renderRecovery();
    }

    private String stateKeyForError(String code) {
        String normalized = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "NOT_CONFIGURED", "CLOUD_NOT_CONFIGURED" ->
                    "account.cloudBackup.status.notConfigured";
            case "WORKSPACE_REQUIRED" -> "account.cloudBackup.status.noWorkspace";
            case "NOT_SIGNED_IN", "UNAUTHORIZED", "NOT_AUTHENTICATED", "SESSION_EXPIRED",
                 "TOKENS_MISSING" -> "account.cloudBackup.status.notSignedIn";
            case "NOT_BOUND", "CLOUD_WORKSPACE_NOT_BOUND" ->
                    "account.cloudBackup.status.notBound";
            case "ENTITLEMENT_REQUIRED" -> "account.cloudBackup.status.noEntitlement";
            default -> "account.cloudBackup.status.unavailable";
        };
    }

    private void renderStatus(CloudBackupService.CloudBackupStatus status) {
        if (status == null) {
            renderCloudUnavailable("UNEXPECTED");
            return;
        }
        lastStatus = status;
        String key = statusKey(status);
        statusLabel.setText(text(key));
        setStatusTone(!STATUS_KEY_AVAILABLE.equals(key));
        setRowVisible(statusDetailLabel, true);
        String lastBackupAt = status.lastBackupAt();
        if (lastBackupAt == null || lastBackupAt.isBlank()) {
            statusDetailLabel.setText(text("account.cloudBackup.status.noBackup"));
        } else {
            statusDetailLabel.setText(message("account.cloudBackup.status.lastBackup",
                    formatTimestamp(lastBackupAt),
                    text("account.cloudBackup.status.lastBackupSuccess")));
        }
        setRowVisible(enabledLabel, true);
        enabledLabel.setText(text(status.enabled()
                ? "account.cloudBackup.status.readyEnabled"
                : "account.cloudBackup.status.readyDisabled"));
        String quotaText;
        if (status.quotaBytes() > 0) {
            quotaText = message("account.cloudBackup.quota.used",
                    formatBytes(status.usedBytes()), formatBytes(status.quotaBytes()));
            double progress = (double) status.usedBytes() / (double) status.quotaBytes();
            quotaBar.setProgress(Math.max(0.0, Math.min(1.0, progress)));
        } else {
            quotaText = text("account.cloudBackup.quota.unavailable");
            quotaBar.setProgress(0);
        }
        quotaLabel.setText(quotaText);
        serviceQuotaLabel.setText(quotaText);
        entitlementLabel.setText(message("account.cloudBackup.service.entitlement",
                text(status.entitlementActive()
                        ? "account.cloudBackup.service.active"
                        : "account.cloudBackup.service.inactive")));
        String max = status.maxBytes() > 0
                ? formatBytes(status.maxBytes())
                : text("account.cloudBackup.service.policyNoLimit");
        policyLabel.setText(message("account.cloudBackup.service.policy",
                status.maxVersions(), status.keepDays(), max));
        if (!scopeDirty) {
            applyScope(status.scope());
        }
        if (status.errorCode() != null && !status.errorCode().isBlank()) {
            showPageErrorCode(status.errorCode());
        } else {
            clearPageError();
        }
        renderRecovery();
    }

    private String statusKey(CloudBackupService.CloudBackupStatus status) {
        if (status == null) {
            return "account.cloudBackup.status.unavailable";
        }
        if (!status.signedIn()) {
            return "account.cloudBackup.status.notSignedIn";
        }
        if (!status.bound()) {
            return "account.cloudBackup.status.notBound";
        }
        if (!status.entitlementActive()) {
            return "account.cloudBackup.status.noEntitlement";
        }
        String code = status.errorCode() == null ? "" : status.errorCode().trim().toUpperCase(Locale.ROOT);
        if (code.isEmpty()) {
            return STATUS_KEY_AVAILABLE;
        }
        if (code.contains("UNAUTHORIZED") || code.contains("AUTHENTICATED")
                || code.contains("SESSION_EXPIRED") || code.contains("TOKENS_MISSING")) {
            return "account.cloudBackup.status.notSignedIn";
        }
        if (code.contains("WORKSPACE_NOT_BOUND") || code.equals("NOT_BOUND")) {
            return "account.cloudBackup.status.notBound";
        }
        if (code.contains("ENTITLEMENT")) {
            return "account.cloudBackup.status.noEntitlement";
        }
        return "account.cloudBackup.status.unavailable";
    }

    private void setStatusTone(boolean blocked) {
        clearStatusTone();
        statusLabel.getStyleClass().add(blocked ? "label-warning-small" : "label-success-small");
    }

    private void clearStatusTone() {
        statusLabel.getStyleClass().removeAll("label-success-small", "label-warning-small",
                "label-danger");
    }

    private boolean isExpectedStateCode(String code) {
        if (code == null || code.isBlank()) {
            return true;
        }
        String normalized = code.trim().toUpperCase(Locale.ROOT);
        return Set.of("NOT_CONFIGURED", "CLOUD_NOT_CONFIGURED", "WORKSPACE_REQUIRED",
                "NOT_SIGNED_IN", "UNAUTHORIZED", "NOT_AUTHENTICATED", "SESSION_EXPIRED",
                "TOKENS_MISSING", "NOT_BOUND", "CLOUD_WORKSPACE_NOT_BOUND",
                "ENTITLEMENT_REQUIRED").contains(normalized);
    }

    private void updateHistory(List<CloudBackupSummary> items, String errorCode) {
        String selectedId = selectedBackupId();
        historyList.getSelectionModel().clearSelection();
        List<CloudBackupSummary> safe = items == null ? List.of() : items;
        historyList.getItems().setAll(safe);
        boolean restored = false;
        if (selectedId != null) {
            for (CloudBackupSummary item : safe) {
                if (item != null && selectedId.equals(item.backupId())) {
                    historyList.getSelectionModel().select(item);
                    restored = true;
                    break;
                }
            }
        }
        if (!restored) {
            historyList.getSelectionModel().clearSelection();
        }
        if (errorCode != null && !errorCode.isBlank() && !isExpectedStateCode(errorCode)) {
            showHistoryErrorCode(errorCode);
        } else {
            clearHistoryError();
        }
    }

    private CloudBackupSummary selectedBackup() {
        return historyList == null ? null : historyList.getSelectionModel().getSelectedItem();
    }

    private String selectedBackupId() {
        CloudBackupSummary summary = selectedBackup();
        return summary == null ? null : summary.backupId();
    }

    private void updateActionState() {
        if (statusLabel == null) {
            return;
        }
        boolean hasService = service != null && lastStatus != null;
        boolean available = hasService && STATUS_KEY_AVAILABLE.equals(statusKey(lastStatus));
        boolean enabled = hasService && lastStatus.enabled();
        boolean pending = pendingRecovery != null;
        boolean recoveryReady = lastConfig != null && lastConfig.recoveryEnvelopeId() != null
                && !lastConfig.recoveryEnvelopeId().isBlank();
        boolean selected = selectedBackup() != null;
        refreshButton.setDisable(busy);
        enableButton.setDisable(busy || !available || enabled);
        disableButton.setDisable(busy || !hasService || !enabled);
        saveScopeButton.setDisable(busy || !hasService);
        backupNowButton.setDisable(busy || !available || !enabled);
        cancelButton.setDisable(!cancellableRunning || activeCancellation == null);
        historyRefreshButton.setDisable(busy || !hasService);
        restorePreviewButton.setDisable(busy || !hasService || !selected
                || restoreSession != null);
        deleteButton.setDisable(busy || !hasService || !selected || restoreSession != null);
        initRecoveryButton.setDisable(busy || !available || pending || recoveryReady);
        rotateRecoveryButton.setDisable(busy || !available || pending || !recoveryReady);
        recoveryVerifyButton.setDisable(busy || !pending || service == null);
        restoreStartButton.setDisable(busy || service == null || restoreSession != null);
        restoreCancelButton.setDisable(!cancellableRunning || activeCancellation == null);
        restoreNewButton.setDisable(busy || restoreSession == null);
        closePreviewButton.setDisable(busy);
        photosCheck.setDisable(busy);
        aiCheck.setDisable(busy);
        memoryCheck.setDisable(busy);
        recoveryConfirmField.setDisable(busy || !pending);
        recoveryCopied.setDisable(busy || !pending);
        restoreCredentialField.setDisable(busy);
    }

    // ---------------------------------------------------------------- recovery credential

    private void renderRecovery() {
        if (recoveryStateLabel == null) {
            return;
        }
        boolean pending = pendingRecovery != null;
        String envelopeId = lastConfig == null ? "" : lastConfig.recoveryEnvelopeId();
        boolean initialized = envelopeId != null && !envelopeId.isBlank();
        int keyVersion = lastConfig == null ? 0 : lastConfig.keyVersion();
        if (pending) {
            recoveryStateLabel.setText(text("account.cloudBackup.recovery.pending"));
            recoveryDetailLabel.setText(message("account.cloudBackup.recovery.pendingDetail",
                    pendingRecovery.keyVersion(), shortId(pendingRecovery.envelopeId())));
            setRowVisible(recoveryOneTimeBox, true);
            setRowVisible(initRecoveryButton, false);
            setRowVisible(rotateRecoveryButton, false);
        } else if (initialized) {
            recoveryStateLabel.setText(text("account.cloudBackup.recovery.ready"));
            recoveryDetailLabel.setText(message("account.cloudBackup.recovery.detail",
                    keyVersion, shortId(envelopeId)));
            setRowVisible(recoveryOneTimeBox, false);
            setRowVisible(initRecoveryButton, false);
            setRowVisible(rotateRecoveryButton, true);
        } else if (service == null) {
            recoveryStateLabel.setText(text("account.cloudBackup.recovery.notInitialized"));
            recoveryDetailLabel.setText(text("account.cloudBackup.recovery.needCloud"));
            setRowVisible(recoveryOneTimeBox, false);
            setRowVisible(initRecoveryButton, false);
            setRowVisible(rotateRecoveryButton, false);
        } else if (lastStatus != null && lastStatus.keyInitialized()) {
            recoveryStateLabel.setText(text("account.cloudBackup.recovery.keyOnly"));
            recoveryDetailLabel.setText(text("account.cloudBackup.recovery.keyOnlyDetail"));
            setRowVisible(recoveryOneTimeBox, false);
            setRowVisible(initRecoveryButton, true);
            setRowVisible(rotateRecoveryButton, false);
        } else {
            recoveryStateLabel.setText(text("account.cloudBackup.recovery.notInitialized"));
            recoveryDetailLabel.setText(text("account.cloudBackup.recovery.notInitializedDetail"));
            setRowVisible(recoveryOneTimeBox, false);
            setRowVisible(initRecoveryButton, true);
            setRowVisible(rotateRecoveryButton, false);
        }
    }

    private void startRecovery(boolean rotate) {
        if (busy) {
            return;
        }
        CloudBackupService current = service;
        if (current == null) {
            showRecoveryErrorText(text("account.cloudBackup.error.NOT_CONFIGURED"));
            return;
        }
        if (rotate && !confirm("account.cloudBackup.recovery.rotateConfirm.title",
                "account.cloudBackup.recovery.rotateConfirm.message",
                "account.cloudBackup.recovery.rotateConfirm.ok", false)) {
            return;
        }
        busy = true;
        clearRecoveryError();
        clearPageError();
        updateActionState();
        String label = text("account.cloudBackup.recovery.label");
        Task<CloudBackupService.RecoverySetup> task = new Task<>() {
            @Override
            protected CloudBackupService.RecoverySetup call() {
                return rotate
                        ? current.rotateRecoveryCredential(label)
                        : current.initializeRecoveryCredential(label);
            }
        };
        task.setOnSucceeded(event -> {
            if (disposed) {
                busy = false;
                return;
            }
            busy = false;
            CloudBackupService.RecoverySetup setup = task.getValue();
            if (setup == null) {
                showRecoveryErrorCode("UNEXPECTED");
                updateActionState();
                return;
            }
            CloudBackupConfig baseConfig = lastConfig == null
                    ? CloudBackupConfig.disabled() : lastConfig;
            lastConfig = baseConfig.withRecovery(setup.envelopeId(), setup.keyVersion());
            pendingRecovery = setup;
            showOneTimeCredential(setup);
            toastSuccessText(text(rotate
                    ? "account.cloudBackup.recovery.rotated"
                    : "account.cloudBackup.recovery.generated"));
            refreshAsync();
        });
        task.setOnFailed(event -> {
            if (disposed) {
                busy = false;
                return;
            }
            busy = false;
            showRecoveryErrorCode(codeOf(task.getException()));
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-recovery");
    }

    private void showOneTimeCredential(CloudBackupService.RecoverySetup setup) {
        if (setup == null || recoveryDisplayArea == null) {
            return;
        }
        recoveryDisplayArea.setText(setup.displayForm());
        recoveryCopied.setSelected(false);
        recoveryConfirmField.clear();
        clearRecoveryError();
        renderRecovery();
        updateActionState();
        Platform.runLater(() -> {
            if (!disposed) {
                recoveryDisplayArea.requestFocus();
            }
        });
    }

    private void verifyRecoveryCredential() {
        if (busy || pendingRecovery == null) {
            return;
        }
        if (!recoveryCopied.isSelected()) {
            showRecoveryErrorText(text("account.cloudBackup.recovery.copiedRequired"));
            return;
        }
        String entered = recoveryConfirmField.getText();
        if (entered == null || entered.isBlank()) {
            showRecoveryErrorText(text("account.cloudBackup.recovery.entryRequired"));
            return;
        }
        CloudBackupService current = service;
        if (current == null) {
            showRecoveryErrorCode("NOT_CONFIGURED");
            return;
        }
        String display = entered.trim();
        busy = true;
        clearRecoveryError();
        updateActionState();
        Task<Boolean> task = new Task<>() {
            @Override
            protected Boolean call() {
                return current.verifyRecoveryCredential(display);
            }
        };
        task.setOnSucceeded(event -> {
            if (disposed) {
                busy = false;
                return;
            }
            busy = false;
            if (Boolean.TRUE.equals(task.getValue())) {
                pendingRecovery = null;
                recoveryDisplayArea.clear();
                recoveryConfirmField.clear();
                recoveryCopied.setSelected(false);
                renderRecovery();
                toastSuccessText(text("account.cloudBackup.recovery.verified"));
                refreshAsync();
            } else {
                recoveryConfirmField.clear();
                showRecoveryErrorText(text("account.cloudBackup.recovery.verifyFailed"));
                updateActionState();
            }
        });
        task.setOnFailed(event -> {
            if (disposed) {
                busy = false;
                return;
            }
            busy = false;
            recoveryConfirmField.clear();
            showRecoveryErrorCode(codeOf(task.getException()));
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-recovery-verify");
    }

    // ---------------------------------------------------------------- manual backup

    private void startBackup() {
        if (busy) {
            return;
        }
        CloudBackupService current = service;
        if (current == null || lastStatus == null) {
            showBackupErrorCode("NOT_CONFIGURED");
            return;
        }
        if (!lastStatus.enabled()) {
            showBackupErrorText(text("account.cloudBackup.backup.needEnabled"));
            return;
        }
        CancellationToken token = new CancellationToken();
        activeCancellation = token;
        cancellableRunning = true;
        activeOperation = "backup";
        busy = true;
        clearBackupError();
        clearPageError();
        setRowVisible(retryHintLabel, false);
        stageLabel.setText(text("account.cloudBackup.backup.stage.ready"));
        backupProgressBar.setProgress(0);
        updateActionState();
        BackupProgressListener listener = progressListener(stageLabel, backupProgressBar);
        Task<CloudBackupService.CloudBackupRun> task = new Task<>() {
            @Override
            protected CloudBackupService.CloudBackupRun call() {
                return current.backupNow(listener, token);
            }
        };
        task.setOnSucceeded(event -> {
            busy = false;
            cancellableRunning = false;
            activeCancellation = null;
            activeOperation = null;
            if (disposed) {
                return;
            }
            CloudBackupService.CloudBackupRun run = task.getValue();
            stageLabel.setText(stageText(BackupStage.DONE));
            backupProgressBar.setProgress(1);
            clearBackupError();
            setRowVisible(retryHintLabel, false);
            if (run != null && run.backup() == null) {
                toastText(text("account.cloudBackup.backup.alreadyCommitted"));
            } else {
                toastSuccessText(text("account.cloudBackup.backup.completed"));
            }
            updateActionState();
            refreshAsync();
        });
        task.setOnFailed(event -> {
            busy = false;
            cancellableRunning = false;
            activeCancellation = null;
            activeOperation = null;
            if (disposed) {
                return;
            }
            String code = codeOf(task.getException());
            if ("CANCELLED".equals(code)) {
                stageLabel.setText(text("account.cloudBackup.backup.stage.cancelled"));
                toastText(text("account.cloudBackup.backup.cancelled"));
                clearBackupError();
                setRowVisible(retryHintLabel, false);
            } else {
                stageLabel.setText(text("account.cloudBackup.backup.stage.failed"));
                showBackupErrorCode(code);
                setRowVisible(retryHintLabel, isRetryable(code));
            }
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-run");
    }

    private void cancelActiveOperation() {
        CancellationToken token = activeCancellation;
        if (token == null) {
            return;
        }
        token.cancel();
        cancelButton.setDisable(true);
        restoreCancelButton.setDisable(true);
        if ("backup".equals(activeOperation)) {
            stageLabel.setText(text("account.cloudBackup.backup.cancelRequested"));
        }
        if ("restore".equals(activeOperation)) {
            restoreStageLabel.setText(text("account.cloudBackup.backup.cancelRequested"));
        }
    }

    private BackupProgressListener progressListener(Label stage, ProgressBar bar) {
        AtomicInteger lastPercent = new AtomicInteger(-1);
        return new BackupProgressListener() {
            @Override
            public void onStage(BackupStage backupStage, String detail) {
                Platform.runLater(() -> {
                    if (!disposed && stage != null) {
                        stage.setText(stageText(backupStage));
                    }
                });
            }

            @Override
            public void onProgress(long completed, long total) {
                if (total <= 0) {
                    return;
                }
                int percent = (int) Math.max(0, Math.min(100, completed * 100 / total));
                if (lastPercent.getAndSet(percent) == percent) {
                    return;
                }
                Platform.runLater(() -> {
                    if (!disposed && bar != null) {
                        bar.setProgress(percent / 100.0);
                    }
                });
            }
        };
    }

    private String stageText(BackupStage stage) {
        if (stage == null) {
            return text("account.cloudBackup.backup.stage.ready");
        }
        return switch (stage) {
            case SNAPSHOT, FILTER -> text("account.cloudBackup.backup.stage.snapshot");
            case VERIFY -> text("account.cloudBackup.backup.stage.verify");
            case ARCHIVE, ENCRYPT -> text("account.cloudBackup.backup.stage.encrypt");
            case LOCAL_WRITE -> text("account.cloudBackup.backup.stage.localWrite");
            case UPLOAD -> text("account.cloudBackup.backup.stage.upload");
            case DOWNLOAD -> text("account.cloudBackup.backup.stage.download");
            case DECRYPT -> text("account.cloudBackup.backup.stage.decrypt");
            case RESTORE_PREPARE -> text("account.cloudBackup.backup.stage.restorePrepare");
            case RESTORE_APPLY -> text("account.cloudBackup.backup.stage.restoreApply");
            case DONE -> text("account.cloudBackup.backup.stage.done");
        };
    }

    private void startDaemon(Task<?> task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
    }

    // ---------------------------------------------------------------- scope and switch

    private void saveScope() {
        if (busy) {
            return;
        }
        CloudBackupService current = service;
        if (current == null) {
            showScopeErrorText(text("account.cloudBackup.scope.needService"));
            return;
        }
        BackupScope scope = selectedScope();
        busy = true;
        clearScopeError();
        clearPageError();
        updateActionState();
        Task<Void> task = new Task<>() {
            @Override
            protected Void call() {
                current.updateScope(scope);
                return null;
            }
        };
        task.setOnSucceeded(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            scopeDirty = false;
            toastSuccessText(text("account.cloudBackup.scope.saved"));
            refreshAsync();
        });
        task.setOnFailed(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            showScopeErrorCode(codeOf(task.getException()));
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-scope");
    }

    private void applyScope(BackupScope scope) {
        applyingScope = true;
        try {
            photosCheck.setSelected(scope != null && scope.photos());
            aiCheck.setSelected(scope != null && scope.aiChat());
            memoryCheck.setSelected(scope != null && scope.agentMemory());
        } finally {
            applyingScope = false;
            scopeDirty = false;
        }
    }

    private BackupScope selectedScope() {
        return BackupScope.of(photosCheck.isSelected(), aiCheck.isSelected(),
                memoryCheck.isSelected());
    }

    private void enableBackup() {
        if (busy) {
            return;
        }
        CloudBackupService current = service;
        if (current == null || lastStatus == null) {
            showPageErrorCode("NOT_CONFIGURED");
            return;
        }
        boolean recoveryReady = lastConfig != null && lastConfig.recoveryEnvelopeId() != null
                && !lastConfig.recoveryEnvelopeId().isBlank();
        if (!recoveryReady) {
            showPageGuidance("account.cloudBackup.enable.needRecovery");
            if (initRecoveryButton != null && initRecoveryButton.isManaged()) {
                initRecoveryButton.requestFocus();
            }
            return;
        }
        if (!lastStatus.entitlementActive()) {
            showPageGuidance("account.cloudBackup.enable.noEntitlement");
            return;
        }
        BackupScope scope = selectedScope();
        busy = true;
        clearPageError();
        updateActionState();
        Task<CloudBackupService.CloudBackupStatus> task = new Task<>() {
            @Override
            protected CloudBackupService.CloudBackupStatus call() {
                current.enable(scope);
                return current.status();
            }
        };
        task.setOnSucceeded(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            scopeDirty = false;
            CloudBackupService.CloudBackupStatus updated = task.getValue();
            if (updated != null) {
                lastStatus = updated;
                renderStatus(updated);
            }
            toastSuccessText(text("account.cloudBackup.toast.enabled"));
            refreshAsync();
        });
        task.setOnFailed(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            showPageErrorCode(codeOf(task.getException()));
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-enable");
    }

    private void disableBackup() {
        if (busy) {
            return;
        }
        CloudBackupService current = service;
        if (current == null) {
            showPageErrorCode("NOT_CONFIGURED");
            return;
        }
        busy = true;
        clearPageError();
        updateActionState();
        Task<Void> task = new Task<>() {
            @Override
            protected Void call() {
                current.disable();
                return null;
            }
        };
        task.setOnSucceeded(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            toastText(text("account.cloudBackup.toast.disabled"));
            refreshAsync();
        });
        task.setOnFailed(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            showPageErrorCode(codeOf(task.getException()));
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-disable");
    }

    // ---------------------------------------------------------------- history and restore

    private void deleteSelected() {
        if (busy) {
            return;
        }
        CloudBackupSummary summary = selectedBackup();
        if (summary == null) {
            showHistoryErrorText(text("account.cloudBackup.history.selectFirst"));
            return;
        }
        CloudBackupService current = service;
        if (current == null) {
            showHistoryErrorCode("NOT_CONFIGURED");
            return;
        }
        String time = historyTime(summary);
        if (!confirm("account.cloudBackup.history.deleteConfirm.title",
                "account.cloudBackup.history.deleteConfirm.message",
                "account.cloudBackup.history.deleteConfirm.ok", true, time)) {
            return;
        }
        busy = true;
        clearHistoryError();
        updateActionState();
        Task<Void> task = new Task<>() {
            @Override
            protected Void call() {
                current.deleteBackup(summary.backupId());
                return null;
            }
        };
        task.setOnSucceeded(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            toastSuccessText(text("account.cloudBackup.history.deleted"));
            refreshAsync();
        });
        task.setOnFailed(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            showHistoryErrorCode(codeOf(task.getException()));
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-delete");
    }

    private void openRestoreCredential() {
        if (busy) {
            return;
        }
        CloudBackupSummary summary = selectedBackup();
        if (summary == null) {
            showHistoryErrorText(text("account.cloudBackup.history.selectFirst"));
            return;
        }
        if (service == null) {
            showHistoryErrorCode("NOT_CONFIGURED");
            return;
        }
        closeRestoreSession();
        setRowVisible(restorePreviewBox, false);
        restorePreviewSummary.setText("");
        restorePreviewDetail.clear();
        restoreResultLabel.setText("");
        setRowVisible(restoreResultLabel, false);
        clearPreviewError();
        clearHistoryError();
        restoreTargetLabel.setText(message("account.cloudBackup.restore.target",
                historyTime(summary), scopeSummary(summary.scope())));
        restoreCredentialField.clear();
        restoreStageLabel.setText(text("account.cloudBackup.backup.stage.ready"));
        restoreProgressBar.setProgress(0);
        clearRestoreError();
        setRowVisible(restoreCredentialBox, true);
        updateActionState();
        Platform.runLater(() -> {
            if (!disposed) {
                restoreCredentialField.requestFocus();
            }
        });
    }

    private void startRestorePreview() {
        if (busy) {
            return;
        }
        CloudBackupSummary summary = selectedBackup();
        if (summary == null) {
            showHistoryErrorText(text("account.cloudBackup.history.selectFirst"));
            return;
        }
        CloudBackupService current = service;
        if (current == null) {
            showRestoreErrorCode("NOT_CONFIGURED");
            return;
        }
        String credential = restoreCredentialField.getText();
        if (credential == null || credential.isBlank()) {
            showRestoreErrorText(text("account.cloudBackup.restore.needCredential"));
            return;
        }
        String display = credential.trim();
        closeRestoreSession();
        setRowVisible(restorePreviewBox, false);
        restorePreviewDetail.clear();
        restorePreviewSummary.setText("");
        clearRestoreError();
        clearPreviewError();
        CancellationToken token = new CancellationToken();
        activeCancellation = token;
        cancellableRunning = true;
        activeOperation = "restore";
        busy = true;
        restoreStageLabel.setText(text("account.cloudBackup.backup.stage.download"));
        restoreProgressBar.setProgress(0);
        updateActionState();
        BackupProgressListener listener = progressListener(restoreStageLabel, restoreProgressBar);
        Task<BackupRestoreCoordinator.RestoreSession> task = new Task<>() {
            @Override
            protected BackupRestoreCoordinator.RestoreSession call() {
                return current.prepareRestore(summary.backupId(), display, listener, token);
            }
        };
        task.setOnSucceeded(event -> {
            busy = false;
            cancellableRunning = false;
            activeCancellation = null;
            activeOperation = null;
            BackupRestoreCoordinator.RestoreSession session = task.getValue();
            if (disposed) {
                if (session != null) {
                    session.close();
                }
                return;
            }
            if (session == null) {
                showRestoreErrorCode("UNEXPECTED");
                updateActionState();
                return;
            }
            restoreSession = session;
            restoreCredentialField.clear();
            setRowVisible(restoreCredentialBox, false);
            clearRestoreError();
            showRestorePreview(session.preview());
            toastSuccessText(text("account.cloudBackup.restore.ready"));
            updateActionState();
        });
        task.setOnFailed(event -> {
            busy = false;
            cancellableRunning = false;
            activeCancellation = null;
            activeOperation = null;
            if (disposed) {
                return;
            }
            String code = codeOf(task.getException());
            restoreCredentialField.clear();
            if ("CANCELLED".equals(code)) {
                showRestoreErrorText(text("account.cloudBackup.restore.cancelled"));
            } else {
                showRestoreErrorCode(code);
            }
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-restore-preview");
    }

    private void showRestorePreview(BackupRestoreCoordinator.RestorePreview preview) {
        if (preview == null) {
            showPreviewErrorCode("UNEXPECTED");
            return;
        }
        String time = formatTimestamp(preview.createdAt());
        if (time.isBlank()) {
            time = text("account.cloudBackup.history.timeUnknown");
        }
        restorePreviewSummary.setText(message("account.cloudBackup.restore.summary", time,
                scopeSummary(preview.scope()), preview.photoCount()));
        List<String> lines = new ArrayList<>();
        lines.add(text("account.cloudBackup.restore.tableCounts"));
        Map<String, Long> counts = preview.tableCounts();
        int shown = 0;
        if (counts != null) {
            for (Map.Entry<String, Long> entry : counts.entrySet()) {
                if (shown >= 8) {
                    break;
                }
                lines.add(message("account.cloudBackup.restore.tableLine", entry.getKey(),
                        entry.getValue()));
                shown++;
            }
            if (counts.size() > shown) {
                lines.add(message("account.cloudBackup.restore.moreTables", counts.size() - shown));
            }
        }
        lines.add(message("account.cloudBackup.restore.photoCount", preview.photoCount()));
        lines.add(preview.photoKeyIncluded()
                ? text("account.cloudBackup.restore.photoKeyIncluded")
                : text("account.cloudBackup.restore.photoKeyMissing"));
        lines.add(message("account.cloudBackup.restore.totalBytes",
                formatBytes(preview.totalBytes())));
        lines.add(preview.requiresMigration()
                ? message("account.cloudBackup.restore.schemaMigration",
                        preview.backupSchemaVersion(), preview.currentSchemaVersion())
                : message("account.cloudBackup.restore.schemaCompatible",
                        preview.backupSchemaVersion(), preview.currentSchemaVersion()));
        List<String> warnings = preview.warnings();
        if (warnings == null || warnings.isEmpty()) {
            lines.add(text("account.cloudBackup.restore.noWarnings"));
        } else {
            lines.add(text("account.cloudBackup.restore.warnings"));
            for (String warning : warnings) {
                lines.add(message("account.cloudBackup.restore.warningLine", warningText(warning)));
            }
        }
        restorePreviewDetail.setText(String.join(System.lineSeparator(), lines));
        restoreResultLabel.setText("");
        setRowVisible(restoreResultLabel, false);
        clearPreviewError();
        setRowVisible(restorePreviewBox, true);
        updateActionState();
    }

    private void startRestoreToNewWorkspace() {
        if (busy) {
            return;
        }
        BackupRestoreCoordinator.RestoreSession session = restoreSession;
        CloudBackupService current = service;
        if (session == null || current == null || registry == null) {
            showPreviewErrorText(text("account.cloudBackup.restore.needPreview"));
            return;
        }
        BackupRestoreCoordinator.RestorePreview preview = session.preview();
        String time = preview == null ? "" : formatTimestamp(preview.createdAt());
        if (time.isBlank()) {
            time = text("account.cloudBackup.history.timeUnknown");
        }
        if (!confirm("account.cloudBackup.restore.newConfirm.title",
                "account.cloudBackup.restore.newConfirm.message",
                "account.cloudBackup.restore.newConfirm.ok", false, time)) {
            return;
        }
        String displayName = message("account.cloudBackup.restore.newWorkspaceName", time);
        String accountId = workspace == null ? null : workspace.createdByAccountId();
        if ((accountId == null || accountId.isBlank()) && registry != null) {
            accountId = registry.activeAccountId().orElse(null);
        }
        String ownerAccountId = accountId;
        busy = true;
        clearPreviewError();
        updateActionState();
        Task<LocalWorkspace> task = new Task<>() {
            @Override
            protected LocalWorkspace call() {
                return current.restoreToNewWorkspace(session, registry, displayName,
                        ownerAccountId);
            }
        };
        task.setOnSucceeded(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            LocalWorkspace created = task.getValue();
            closeRestoreSession();
            if (created == null) {
                showPreviewErrorCode("UNEXPECTED");
                updateActionState();
                return;
            }
            String done = message("account.cloudBackup.restore.completed",
                    created.displayName());
            restoreResultLabel.setText(done);
            setRowVisible(restoreResultLabel, true);
            toastSuccessText(done);
            updateActionState();
        });
        task.setOnFailed(event -> {
            busy = false;
            if (disposed) {
                return;
            }
            showPreviewErrorCode(codeOf(task.getException()));
            updateActionState();
        });
        startDaemon(task, "fa-cloud-backup-restore-new");
    }

    private void closeRestorePreview() {
        if (busy) {
            return;
        }
        closeRestoreSession();
        setRowVisible(restorePreviewBox, false);
        setRowVisible(restoreCredentialBox, false);
        restorePreviewSummary.setText("");
        restorePreviewDetail.clear();
        restoreResultLabel.setText("");
        setRowVisible(restoreResultLabel, false);
        restoreCredentialField.clear();
        clearPreviewError();
        clearRestoreError();
        toastText(text("account.cloudBackup.restore.closed"));
        updateActionState();
    }

    private void closeRestoreSession() {
        BackupRestoreCoordinator.RestoreSession session = restoreSession;
        restoreSession = null;
        if (session != null) {
            try {
                session.close();
            } catch (RuntimeException ignored) {
                // closing staging is best effort; the original operation result is unchanged
            }
        }
    }

    // ---------------------------------------------------------------- formatting and errors

    private String historyLine(CloudBackupSummary item) {
        if (item == null) {
            return "";
        }
        String time = formatTimestamp(firstText(item.committedAt(), item.createdAt()));
        if (time.isBlank()) {
            time = text("account.cloudBackup.history.timeUnknown");
        }
        String device = item.deviceLabel() == null || item.deviceLabel().isBlank()
                ? text("account.cloudBackup.history.unknownDevice")
                : item.deviceLabel();
        long bytes = item.ciphertextBytes() > 0 ? item.ciphertextBytes() : item.plaintextBytes();
        return message("account.cloudBackup.history.entry", time, scopeSummary(item.scope()),
                formatBytes(bytes), item.keyVersion(), device);
    }

    private String historyTime(CloudBackupSummary item) {
        if (item == null) {
            return text("account.cloudBackup.history.timeUnknown");
        }
        String time = formatTimestamp(firstText(item.committedAt(), item.createdAt()));
        return time.isBlank() ? text("account.cloudBackup.history.timeUnknown") : time;
    }

    private String scopeSummary(BackupScope scope) {
        List<String> parts = new ArrayList<>();
        parts.add(text("account.cloudBackup.scope.summaryBase"));
        if (scope != null) {
            if (scope.photos()) {
                parts.add(text("account.cloudBackup.scope.summaryPhotos"));
            }
            if (scope.aiChat()) {
                parts.add(text("account.cloudBackup.scope.summaryAi"));
            }
            if (scope.agentMemory()) {
                parts.add(text("account.cloudBackup.scope.summaryMemory"));
            }
        }
        return String.join(text("account.cloudBackup.scope.separator"), parts);
    }

    private String scopeSummary(CloudBackupScope scope) {
        List<String> parts = new ArrayList<>();
        parts.add(text("account.cloudBackup.scope.summaryBase"));
        if (scope != null) {
            if (scope.photos()) {
                parts.add(text("account.cloudBackup.scope.summaryPhotos"));
            }
            if (scope.aiChat()) {
                parts.add(text("account.cloudBackup.scope.summaryAi"));
            }
            if (scope.agentMemory()) {
                parts.add(text("account.cloudBackup.scope.summaryMemory"));
            }
        }
        return String.join(text("account.cloudBackup.scope.separator"), parts);
    }

    private String formatBytes(long bytes) {
        if (bytes < 0) {
            return text("account.cloudBackup.unit.unknown");
        }
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f %s", bytes / 1073741824.0,
                    text("account.cloudBackup.unit.gb"));
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f %s", bytes / 1048576.0,
                    text("account.cloudBackup.unit.mb"));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.ROOT, "%.1f %s", bytes / 1024.0,
                    text("account.cloudBackup.unit.kb"));
        }
        return bytes + " " + text("account.cloudBackup.unit.bytes");
    }

    private String formatTimestamp(String value) {
        return IdentityDialogSupport.formatTimestamp(value);
    }

    private static String firstText(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second == null ? "" : second;
    }

    private String shortId(String value) {
        if (value == null || value.isBlank()) {
            return text("account.cloudBackup.valueNone");
        }
        String trimmed = value.trim();
        if (trimmed.length() <= 12) {
            return trimmed;
        }
        return trimmed.substring(0, 12) + text("account.cloudBackup.ellipsis");
    }

    private String warningText(String warning) {
        if (warning == null || warning.isBlank()) {
            return text("account.cloudBackup.restore.warning.unknown");
        }
        int index = warning.indexOf("：");
        if (index < 0) {
            index = warning.indexOf(":");
        }
        String code = index > 0 ? warning.substring(0, index).trim() : warning.trim();
        return switch (code) {
            case "PHOTO_KEY_MISSING" ->
                    text("account.cloudBackup.restore.warning.PHOTO_KEY_MISSING");
            case "LEGACY_ZIP" -> text("account.cloudBackup.restore.warning.LEGACY_ZIP");
            case "SCHEMA_MIGRATION" ->
                    text("account.cloudBackup.restore.warning.SCHEMA_MIGRATION");
            default -> message("account.cloudBackup.restore.warning.generic", code);
        };
    }

    private static String codeOf(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof BackupException backupFailure && backupFailure.code() != null) {
                return backupFailure.code().name();
            }
            current = current.getCause();
        }
        return "UNEXPECTED";
    }

    private boolean isRetryable(String code) {
        return Set.of("UPLOAD_INCOMPLETE", "CLOUD_UNAVAILABLE", "CLOUD_CONFLICT", "IO_FAILURE",
                "NETWORK_ERROR", "BACKUP_CONFLICT", "CHUNK_CONFLICT", "UPLOAD_EXPIRED",
                "UPLOAD_NOT_FOUND", "INVALID_RESPONSE").contains(code);
    }

    private String errorText(String code) {
        String normalized = code == null || code.isBlank() ? "UNEXPECTED" : code.trim();
        String upper = normalized.toUpperCase(Locale.ROOT);
        String friendly = LOCALIZED_ERROR_CODES.contains(upper)
                ? text(ERROR_PREFIX + upper)
                : text("account.cloudBackup.error.UNEXPECTED");
        return message("account.cloudBackup.error.format", normalized, friendly);
    }

    private void setInline(Label label, String value) {
        if (label == null) {
            return;
        }
        boolean visible = value != null && !value.isBlank();
        label.setText(visible ? value : "");
        setRowVisible(label, visible);
    }

    private void clearInline(Label label) {
        setInline(label, "");
    }

    private void showPageErrorCode(String code) {
        setInline(errorLabel, errorText(code));
    }

    private void showPageGuidance(String key) {
        setInline(errorLabel, text(key));
    }

    private void clearPageError() {
        clearInline(errorLabel);
    }

    private void showScopeErrorCode(String code) {
        setInline(scopeErrorLabel, errorText(code));
    }

    private void showScopeErrorText(String value) {
        setInline(scopeErrorLabel, value);
    }

    private void clearScopeError() {
        clearInline(scopeErrorLabel);
    }

    private void showRecoveryErrorCode(String code) {
        setInline(recoveryErrorLabel, errorText(code));
    }

    private void showRecoveryErrorText(String value) {
        setInline(recoveryErrorLabel, value);
    }

    private void clearRecoveryError() {
        clearInline(recoveryErrorLabel);
    }

    private void showBackupErrorCode(String code) {
        setInline(backupErrorLabel, errorText(code));
    }

    private void showBackupErrorText(String value) {
        setInline(backupErrorLabel, value);
    }

    private void clearBackupError() {
        clearInline(backupErrorLabel);
    }

    private void showHistoryErrorCode(String code) {
        setInline(historyErrorLabel, errorText(code));
    }

    private void showHistoryErrorText(String value) {
        setInline(historyErrorLabel, value);
    }

    private void clearHistoryError() {
        clearInline(historyErrorLabel);
    }

    private void showRestoreErrorCode(String code) {
        setInline(restoreErrorLabel, errorText(code));
    }

    private void showRestoreErrorText(String value) {
        setInline(restoreErrorLabel, value);
    }

    private void clearRestoreError() {
        clearInline(restoreErrorLabel);
    }

    private void showPreviewErrorCode(String code) {
        setInline(restorePreviewErrorLabel, errorText(code));
    }

    private void showPreviewErrorText(String value) {
        setInline(restorePreviewErrorLabel, value);
    }

    private void clearPreviewError() {
        clearInline(restorePreviewErrorLabel);
    }

    private CloudBackupConfig loadLocalConfig() {
        if (workspace == null || workspace.directory() == null) {
            return null;
        }
        try {
            return new CloudBackupConfigStore(workspace.directory()).load();
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private LocalSummary loadLocalSummary() {
        if (registry == null || workspace == null || workspace.directory() == null) {
            return new LocalSummary(false, 0, "");
        }
        try (LocalBackupService local = new LocalBackupService(registry.rootDir(),
                workspace.directory(), workspace.id())) {
            List<LocalBackupService.LocalBackup> backups = local.list();
            if (backups.isEmpty()) {
                return new LocalSummary(true, 0, "");
            }
            return new LocalSummary(true, backups.size(), backups.get(0).receipt().createdAt());
        } catch (RuntimeException failure) {
            return new LocalSummary(false, 0, "");
        }
    }

    private void applyLocalSummary(LocalSummary summary) {
        if (localSummaryLabel == null) {
            return;
        }
        if (summary == null || !summary.available()) {
            localSummaryLabel.setText(text("account.cloudBackup.local.unavailable"));
            return;
        }
        if (summary.count() <= 0) {
            localSummaryLabel.setText(text("account.cloudBackup.local.empty"));
            return;
        }
        String time = formatTimestamp(summary.latestAt());
        if (time.isBlank()) {
            time = text("account.cloudBackup.local.timeUnknown");
        }
        localSummaryLabel.setText(message("account.cloudBackup.local.summary", summary.count(),
                time));
    }

    // ---------------------------------------------------------------- common helpers

    private String text(String key) {
        return language.getString(key);
    }

    private String message(String key, Object... args) {
        return IdentityDialogSupport.message(key, args);
    }

    private void toastText(String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        Scene scene = getScene();
        if (scene != null) {
            Toast.show(scene, value);
        }
    }

    private void toastSuccessText(String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        Scene scene = getScene();
        if (scene != null) {
            Toast.success(scene, value);
        }
    }

    private boolean confirm(String titleKey, String messageKey, String okKey, boolean danger,
                             Object... args) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        IdentityDialogSupport.prepare(alert, owner);
        alert.setTitle(text(titleKey));
        alert.setHeaderText(null);
        alert.setContentText(message(messageKey, args));
        ButtonType ok = new ButtonType(text(okKey), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(text("button.cancel"),
                ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(ok, cancel);
        Node okNode = alert.getDialogPane().lookupButton(ok);
        if (okNode instanceof Button okButton) {
            okButton.getStyleClass().add(danger ? "button-danger" : "button-primary");
            okButton.setDefaultButton(false);
            okButton.setMinWidth(90);
        }
        Node cancelNode = alert.getDialogPane().lookupButton(cancel);
        if (cancelNode instanceof Button cancelButtonNode) {
            cancelButtonNode.setDefaultButton(true);
            cancelButtonNode.setMinWidth(90);
        }
        return alert.showAndWait().orElse(cancel) == ok;
    }

    private static final Set<String> LOCALIZED_ERROR_CODES = Set.of(
            "UNEXPECTED", "SCOPE_INVALID", "KEY_UNAVAILABLE", "SNAPSHOT_FAILED",
            "INTEGRITY_FAILED", "ENCRYPTION_FAILED", "SCHEMA_TOO_NEW", "SCHEMA_TOO_OLD",
            "MIGRATION_REHEARSAL_FAILED", "DISK_INSUFFICIENT", "CORRUPT_CONTAINER",
            "WRONG_KEY", "WRONG_RECOVERY_CREDENTIAL", "RESTORE_INTERRUPTED",
            "RESTORE_CONFLICT", "NOT_CONFIGURED", "NOT_SIGNED_IN", "NOT_BOUND",
            "ENTITLEMENT_REQUIRED", "QUOTA_EXCEEDED", "DEVICE_REVOKED",
            "CLOUD_UNAVAILABLE", "CLOUD_CONFLICT", "UPLOAD_INCOMPLETE", "CANCELLED",
            "IO_FAILURE", "INVALID_ARGUMENT", "UNAUTHORIZED", "NOT_AUTHENTICATED",
            "SESSION_EXPIRED", "TOKENS_MISSING", "CLOUD_WORKSPACE_NOT_BOUND",
            "NETWORK_ERROR", "BACKUP_CONFLICT", "CHUNK_CONFLICT", "UPLOAD_EXPIRED",
            "UPLOAD_NOT_FOUND", "BACKUP_NOT_FOUND", "DEVICE_NOT_ACTIVE",
            "INVALID_RESPONSE", "CLOUD_NOT_CONFIGURED", "WORKSPACE_REQUIRED");

    private record LoadResult(CloudBackupService service,
                              CloudBackupService.CloudBackupStatus status,
                              CloudBackupConfig config, List<CloudBackupSummary> history,
                              String historyErrorCode, LocalSummary localSummary,
                              String errorCode) {
    }

    private record LocalSummary(boolean available, int count, String latestAt) {
    }

    @Override
    public void close() {
        dispose();
    }

    /** Releases staging, clears one-time secrets and stops the local DPAPI worker. */
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        CancellationToken token = activeCancellation;
        activeCancellation = null;
        if (token != null) {
            token.cancel();
        }
        closeRestoreSession();
        pendingRecovery = null;
        if (recoveryDisplayArea != null) {
            recoveryDisplayArea.clear();
        }
        if (recoveryConfirmField != null) {
            recoveryConfirmField.clear();
        }
        if (restoreCredentialField != null) {
            restoreCredentialField.clear();
        }
        CloudBackupService current = service;
        service = null;
        if (current != null) {
            try {
                current.close();
            } catch (RuntimeException ignored) {
                // service has no persistent handle; ignore cleanup failures
            }
        }
        try {
            protector.close();
        } catch (RuntimeException ignored) {
            // DPAPI worker close is best effort
        }
    }
}