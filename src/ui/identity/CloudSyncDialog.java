package ui.identity;

import application.backup.crypto.RecoveryCredential;
import application.sync.CloudSyncService;
import application.sync.SyncAutoScheduler;
import application.sync.SyncConflictStore;
import application.sync.SyncException;
import application.sync.SyncRuntime;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import java.text.MessageFormat;
import java.util.List;
import util.LanguageManager;

/**
 * 3.5-B Lite 云同步最小可用 UI：启用/停用、恢复凭据输入、同步状态、立即同步、
 * 仅发布日程、冲突提示。所有网络/数据库操作都在 daemon 后台线程执行，
 * JavaFX 线程只做状态渲染（契约 §7：不得阻塞 UI 主线程）。
 *
 * <p>默认关闭：未启用时按钮只显示本地状态，不访问网络；服务端未开放时显示“同步未开放”，
 * 不弹错误框。</p>
 */
public final class CloudSyncDialog {

    public static final String ID_STATUS = "cloud-sync-status";
    public static final String ID_DETAIL = "cloud-sync-detail";
    public static final String ID_CONFLICTS = "cloud-sync-conflicts";
    public static final String ID_CONFLICT_LIST = "cloud-sync-conflict-list";
    public static final String ID_CREDENTIAL = "cloud-sync-credential";
    public static final String ID_ENABLE = "cloud-sync-enable";
    public static final String ID_DISABLE = "cloud-sync-disable";
    public static final String ID_SYNC_NOW = "cloud-sync-now";
    public static final String ID_PUBLISH_NOW = "cloud-sync-publish-now";
    public static final String ID_REFRESH = "cloud-sync-refresh";
    public static final String ID_ERROR = "cloud-sync-error";
    public static final String ID_AUTO_NOTE = "cloud-sync-auto-note";

    private CloudSyncDialog() {
    }

    /** 菜单入口：打开最小同步对话框（未装配运行时显示“未配置”，不影响本地功能）。 */
    public static void show(Window owner) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(text("sync.dialog.title"));
        dialog.initOwner(owner);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.getDialogPane().setContent(createContent(SyncRuntime.current()));
        dialog.setResizable(true);
        dialog.showAndWait();
    }

    /** 测试/复用入口：只构建内容，不打开窗口、不访问网络。 */
    public static Node createContent(SyncRuntime runtime) {
        return new Content(runtime).root;
    }

    private static final class Content {
        private final SyncRuntime runtime;
        private final VBox root = new VBox(12);
        private final Label statusLabel = new Label(text("sync.dialog.status.loading"));
        private final Label detailLabel = new Label();
        private final Label conflictsLabel = new Label();
        private final Label errorLabel = new Label();
        private final ListView<String> conflictList = new ListView<>();
        private final PasswordField credentialField = new PasswordField();
        private final Button enableButton = new Button(text("sync.dialog.enable"));
        private final Button disableButton = new Button(text("sync.dialog.disable"));
        private final Button syncNowButton = new Button(text("sync.dialog.syncNow"));
        private final Button publishNowButton = new Button(text("sync.dialog.publishNow"));
        private final Button refreshButton = new Button(text("sync.dialog.refresh"));
        private volatile boolean busy;

        private Content(SyncRuntime runtime) {
            this.runtime = runtime;
            root.setId("cloud-sync-dialog");
            root.setPrefWidth(560);
            root.getStyleClass().add("cloud-sync-dialog");
            statusLabel.setId(ID_STATUS);
            statusLabel.setWrapText(true);
            detailLabel.setId(ID_DETAIL);
            detailLabel.setWrapText(true);
            detailLabel.getStyleClass().add("label-info");
            conflictsLabel.setId(ID_CONFLICTS);
            conflictsLabel.setWrapText(true);
            errorLabel.setId(ID_ERROR);
            errorLabel.setWrapText(true);
            errorLabel.getStyleClass().add("label-warning-small");
            errorLabel.setVisible(false);
            credentialField.setId(ID_CREDENTIAL);
            credentialField.setPromptText(text("sync.dialog.status.credentialHint"));
            enableButton.setId(ID_ENABLE);
            disableButton.setId(ID_DISABLE);
            syncNowButton.setId(ID_SYNC_NOW);
            publishNowButton.setId(ID_PUBLISH_NOW);
            refreshButton.setId(ID_REFRESH);
            enableButton.getStyleClass().addAll("modern-button", "button-primary");
            for (Button button : List.of(disableButton, syncNowButton, publishNowButton,
                    refreshButton)) {
                button.getStyleClass().addAll("modern-button", "button-default");
            }
            HBox credentialRow = new HBox(8, credentialField, enableButton);
            credentialRow.setAlignment(Pos.CENTER_LEFT);
            HBox actionRow = new HBox(8, disableButton, syncNowButton, publishNowButton,
                    refreshButton);
            actionRow.setAlignment(Pos.CENTER_LEFT);
            conflictList.setId(ID_CONFLICT_LIST);
            conflictList.setPrefHeight(110);
            Label autoNote = new Label(text("sync.dialog.autoNote"));
            autoNote.setId(ID_AUTO_NOTE);
            autoNote.setWrapText(true);
            autoNote.getStyleClass().add("v2-faint");
            Label conflictTitle = new Label(text("sync.dialog.conflicts.title"));
            conflictTitle.getStyleClass().add("label-bold-13");
            root.getChildren().addAll(
                    new Label(text("sync.dialog.intro")),
                    statusLabel, detailLabel, conflictsLabel, credentialRow,
                    actionRow, errorLabel, autoNote, conflictTitle, conflictList);
            enableButton.setOnAction(event -> enable());
            disableButton.setOnAction(event -> disable());
            syncNowButton.setOnAction(event -> syncNow());
            publishNowButton.setOnAction(event -> publishNow());
            refreshButton.setOnAction(event -> refresh());
            if (runtime == null) {
                statusLabel.setText(text("sync.dialog.status.notConfigured"));
                setBusy(false);
            } else {
                refresh();
            }
        }

        private void refresh() {
            if (runtime == null) {
                return;
            }
            setBusy(true);
            runAsync(() -> {
                CloudSyncService service;
                try {
                    service = runtime.service();
                } catch (SyncException notReady) {
                    return new Snapshot(null, notReady.code().name());
                }
                return new Snapshot(service.status(), runtime.serviceErrorCode());
            }, snapshot -> {
                setBusy(false);
                if (snapshot == null) {
                    return;
                }
                if (snapshot.status == null) {
                    statusLabel.setText(text("sync.dialog.status.notConfigured"));
                    detailLabel.setText("");
                    conflictsLabel.setText("");
                    return;
                }
                render(snapshot.status);
            }, failure -> {
                setBusy(false);
                showError(failure);
            });
        }

        private void render(CloudSyncService.SyncStatus status) {
            statusLabel.setText(status.enabled() ? text("sync.dialog.status.enabled")
                    : text("sync.dialog.status.disabled"));
            StringBuilder detail = new StringBuilder();
            detail.append(MessageFormat.format(text("sync.dialog.status.keyVersion"),
                    status.keyVersion()));
            detail.append(" · ").append(status.keyReady()
                    ? text("sync.dialog.status.keyReady")
                    : text("sync.dialog.status.keyMissing"));
            if (status.lastSyncAt() != null) {
                detail.append(" · ").append(MessageFormat.format(
                        text("sync.dialog.status.lastSync"), status.lastSyncAt()));
            }
            detail.append(" · ").append(MessageFormat.format(text("sync.dialog.status.cursor"),
                    status.lastAckSeq()));
            detailLabel.setText(detail.toString());
            conflictsLabel.setText(MessageFormat.format(text("sync.dialog.status.conflicts"),
                    status.conflictCount()));
            if (Boolean.FALSE.equals(status.syncAvailable())) {
                showInfo(text("sync.dialog.status.unavailable"));
            }
            loadConflicts();
        }

        private void loadConflicts() {
            runAsync(() -> runtime == null ? List.<String>of() : runtime.service().conflicts(20)
                    .stream().map(CloudSyncDialog::formatConflict).toList(),
                    lines -> {
                        conflictList.getItems().setAll(lines);
                        if (lines == null || lines.isEmpty()) {
                            conflictList.getItems().setAll(
                                    List.of(text("sync.dialog.conflicts.empty")));
                        }
                    }, failure -> { });
        }

        private void enable() {
            if (runtime == null) {
                return;
            }
            String entered = credentialField.getText();
            if (entered == null || entered.isBlank()) {
                showErrorText(text("sync.dialog.needCredential"));
                return;
            }
            RecoveryCredential credential;
            try {
                credential = RecoveryCredential.parse(entered);
            } catch (RuntimeException invalid) {
                showErrorText(text("sync.dialog.credentialInvalid"));
                return;
            }
            setBusy(true);
            runAsync(() -> runtime.service().enable(credential), status -> {
                setBusy(false);
                credentialField.clear();
                render(status);
                showInfo(text("sync.dialog.enabled"));
            }, failure -> {
                setBusy(false);
                showError(failure);
            });
        }

        private void disable() {
            if (runtime == null) {
                return;
            }
            setBusy(true);
            runAsync(() -> runtime.service().disable(), status -> {
                setBusy(false);
                render(status);
                showInfo(text("sync.dialog.disabled"));
            }, failure -> {
                setBusy(false);
                showError(failure);
            });
        }

        private void syncNow() {
            if (runtime == null) {
                return;
            }
            setBusy(true);
            runAsync(() -> runtime.service().syncNow(), outcome -> {
                setBusy(false);
                if (CloudSyncService.STATE_DISABLED.equals(outcome.stateCode())) {
                    showInfo(text("sync.dialog.disabled"));
                } else if (CloudSyncService.STATE_SYNC_NOT_ENABLED.equals(outcome.stateCode())) {
                    showInfo(text("sync.dialog.status.unavailable"));
                } else {
                    showInfo(MessageFormat.format(text("sync.dialog.synced"),
                            outcome.published(), outcome.imported(), outcome.skipped(),
                            outcome.conflicts()));
                }
                refresh();
            }, failure -> {
                setBusy(false);
                showError(failure);
            });
        }

        private void publishNow() {
            if (runtime == null) {
                return;
            }
            setBusy(true);
            runAsync(() -> runtime.service().publishSchedules(), outcome -> {
                setBusy(false);
                if (CloudSyncService.STATE_OK.equals(outcome.stateCode())) {
                    showInfo(MessageFormat.format(text("sync.dialog.published"),
                            outcome.published(), outcome.duplicates(), outcome.conflicts()));
                } else {
                    showInfo(text("sync.dialog.status.unavailable"));
                }
                refresh();
            }, failure -> {
                setBusy(false);
                showError(failure);
            });
        }

        private void setBusy(boolean value) {
            busy = value;
            boolean enabled = runtime != null && !value;
            enableButton.setDisable(!enabled);
            disableButton.setDisable(!enabled);
            syncNowButton.setDisable(!enabled);
            publishNowButton.setDisable(!enabled);
            refreshButton.setDisable(!enabled);
            credentialField.setDisable(!enabled);
        }

        private void showInfo(String message) {
            errorLabel.setVisible(false);
            if (message != null && !message.isBlank()) {
                detailLabel.setText(message);
            }
        }

        private void showError(Throwable failure) {
            Throwable cause = failure instanceof java.util.concurrent.CompletionException
                    && failure.getCause() != null ? failure.getCause() : failure;
            if (cause instanceof SyncException sync) {
                String key = "sync.error." + sync.code().name();
                String translated = text(key);
                showErrorText(translated.equals(key) ? sync.getMessage() : translated);
            } else {
                showErrorText(cause == null ? text("sync.error.INTERNAL")
                        : String.valueOf(cause.getMessage()));
            }
        }

        private void showErrorText(String message) {
            errorLabel.setText(message == null ? "" : message);
            errorLabel.setVisible(true);
        }
    }

    private record Snapshot(CloudSyncService.SyncStatus status, String errorCode) {
    }

    private static String formatConflict(SyncConflictStore.Conflict conflict) {
        return MessageFormat.format(text("sync.dialog.conflicts.entry"),
                conflict.entityId(), conflict.localUuid(),
                conflict.remoteServerSeq() == null ? "-" : conflict.remoteServerSeq(),
                conflict.reason());
    }

    private static <T> void runAsync(java.util.concurrent.Callable<T> work,
                                     java.util.function.Consumer<T> onSuccess,
                                     java.util.function.Consumer<Throwable> onFailure) {
        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                return work.call();
            }
        };
        task.setOnSucceeded(event -> onSuccess.accept(task.getValue()));
        task.setOnFailed(event -> onFailure.accept(task.getException()));
        Thread thread = new Thread(task, "fa-sync-ui");
        thread.setDaemon(true);
        thread.start();
    }

    /** 语言键读取；缺失时返回键本身（测试会校验中英文键都存在）。 */
    static String text(String key) {
        try {
            String value = LanguageManager.getInstance().getString(key);
            return value == null || value.isBlank() ? key : value;
        } catch (RuntimeException failure) {
            return key;
        }
    }
}
