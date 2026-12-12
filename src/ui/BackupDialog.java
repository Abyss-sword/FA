package ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.Separator;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import model.TrainingPlan;
import service.BackupService;
import service.CsvService;
import util.LanguageManager;

import java.io.File;
import java.io.IOException;

/**
 * 备份与导入：完整备份 / 恢复 + 训练记录与身体数据 CSV 导出 / 导入。
 */
public final class BackupDialog {

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final Runnable onImported;
    private final AlertSink alertSink;
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private BackupDialog(Scene ownerScene, TrainingPlan plan, Runnable onImported, AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.onImported = onImported;
        this.alertSink = alertSink;
    }

    /** 打开备份与导入对话框。 */
    public static void show(Scene ownerScene, TrainingPlan plan, Runnable onImported, AlertSink alertSink) {
        new BackupDialog(ownerScene, plan, onImported, alertSink).showDialog();
    }

    private void showDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("backup.dialog.title"));
        dialog.setHeaderText(languageManager.getString("backup.dialog.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox box = new VBox(12);
        box.setPadding(new Insets(20));
        box.setPrefWidth(620);

        Label backupTitle = new Label(languageManager.getString("backup.section.backup"));
        backupTitle.getStyleClass().add("label-bold-13");
        Label backupDesc = new Label(languageManager.getString("backup.desc.backup"));
        backupDesc.setWrapText(true);
        backupDesc.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        backupDesc.getStyleClass().add("label-info");

        Button createButton = new Button(languageManager.getString("button.backup.create"));
        createButton.getStyleClass().addAll("modern-button", "button-success");
        createButton.setOnAction(e -> {
            File target = chooser(languageManager.getString("file.filter.zip"), "backup.zip", true);
            if (target == null) {
                return;
            }
            try {
                BackupService.createBackup(target);
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.backup.created", target.getAbsolutePath());
            } catch (IOException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.backup.failed", ex.getMessage());
            }
        });

        Button restoreButton = new Button(languageManager.getString("button.restore"));
        restoreButton.getStyleClass().addAll("modern-button", "button-danger");
        restoreButton.setOnAction(e -> {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            StyleSupport.applyAlertStyles(confirm, ownerScene);
            confirm.setTitle(languageManager.getString("label.confirm.delete"));
            confirm.setHeaderText(null);
            confirm.setContentText(languageManager.getString("backup.confirm.restore"));
            confirm.showAndWait().ifPresent(response -> {
                if (response != ButtonType.OK) {
                    return;
                }
                File zip = chooser(languageManager.getString("file.filter.zip"), null, false);
                if (zip == null) {
                    return;
                }
                try {
                    BackupService.restoreBackup(zip);
                    alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                            "message.restore.success");
                } catch (IOException ex) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                            "message.restore.failed", ex.getMessage());
                }
            });
        });

        HBox backupButtons = new HBox(10, createButton, restoreButton);
        backupButtons.setAlignment(Pos.CENTER_LEFT);

        Separator separator = new Separator();

        Label csvTitle = new Label(languageManager.getString("backup.section.csv"));
        csvTitle.getStyleClass().add("label-bold-13");

        Button exportTraining = new Button(languageManager.getString("button.export.training.csv"));
        exportTraining.getStyleClass().addAll("modern-button", "button-default");
        exportTraining.setOnAction(e -> exportCsv(languageManager.getString("file.filter.csv"),
                "training_records.csv", file -> CsvService.exportTrainingCsv(plan, file)));

        Button exportBody = new Button(languageManager.getString("button.export.body.csv"));
        exportBody.getStyleClass().addAll("modern-button", "button-default");
        exportBody.setOnAction(e -> exportCsv(languageManager.getString("file.filter.csv"),
                "body_data.csv", file -> CsvService.exportBodyCsv(plan, file)));

        Button importBody = new Button(languageManager.getString("button.import.body.csv"));
        importBody.getStyleClass().addAll("modern-button", "button-default");
        importBody.setOnAction(e -> {
            File file = chooser(languageManager.getString("file.filter.csv"), null, false);
            if (file == null) {
                return;
            }
            try {
                CsvService.ImportResult result = CsvService.importBodyCsv(plan, file);
                if (onImported != null) {
                    onImported.run();
                }
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.csv.imported", result.imported(), result.skipped());
            } catch (IOException | RuntimeException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.csv.import.failed", ex.getMessage());
            }
        });

        Button importThirdParty = new Button(languageManager.getString("button.import.thirdparty"));
        importThirdParty.getStyleClass().addAll("modern-button", "button-default");
        importThirdParty.setOnAction(e -> {
            File file = chooser(languageManager.getString("file.filter.csv"), null, false);
            if (file == null) {
                return;
            }
            try {
                var result = service.WorkoutImportService.importCsv(plan, file);
                if (onImported != null) {
                    onImported.run();
                }
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.import.workout.result", result.sessions(), result.records(), result.skipped());
            } catch (IOException | RuntimeException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.csv.import.failed", ex.getMessage());
            }
        });

        // 四个按钮一行放不下时换行，而不是把文字压成省略号
        javafx.scene.layout.FlowPane csvButtons = new javafx.scene.layout.FlowPane(10, 8,
                exportTraining, exportBody, importBody, importThirdParty);
        csvButtons.setAlignment(Pos.CENTER_LEFT);
        for (Button button : new Button[] {exportTraining, exportBody, importBody, importThirdParty}) {
            button.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        }

        Label keyTitle = new Label(languageManager.getString("backup.section.photo.key"));
        keyTitle.getStyleClass().add("label-bold-13");
        Label keyDesc = new Label(languageManager.getString("backup.desc.photo.key"));
        keyDesc.setWrapText(true);
        keyDesc.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        keyDesc.getStyleClass().add("label-info");
        Button exportKey = new Button(languageManager.getString("button.photo.key.export"));
        exportKey.getStyleClass().addAll("modern-button", "button-default");
        exportKey.setOnAction(e -> exportPhotoKey());
        Button importKey = new Button(languageManager.getString("button.photo.key.import"));
        importKey.getStyleClass().addAll("modern-button", "button-default");
        importKey.setOnAction(e -> importPhotoKey());
        HBox keyButtons = new HBox(10, exportKey, importKey);
        keyButtons.setAlignment(Pos.CENTER_LEFT);

        Label diagTitle = new Label(languageManager.getString("backup.section.diagnostics"));
        diagTitle.getStyleClass().add("label-bold-13");
        Button exportLogs = new Button(languageManager.getString("button.export.logs"));
        exportLogs.getStyleClass().addAll("modern-button", "button-default");
        exportLogs.setOnAction(e -> {
            File target = chooser(languageManager.getString("file.filter.logs"), "app.log", true);
            if (target == null) {
                return;
            }
            try {
                java.nio.file.Path logFile = util.AppLog.logFile();
                if (logFile == null || !java.nio.file.Files.exists(logFile)) {
                    throw new IOException("log file not found");
                }
                java.nio.file.Files.copy(logFile, target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.logs.exported", target.getAbsolutePath());
            } catch (IOException | RuntimeException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.logs.export.failed", ex.getMessage());
            }
        });

        box.getChildren().addAll(backupTitle, backupDesc, backupButtons, separator,
                csvTitle, csvButtons, new Separator(), keyTitle, keyDesc, keyButtons,
                new Separator(), diagTitle, exportLogs);
        dialog.getDialogPane().setContent(box);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(700);
        dialog.showAndWait();
    }

    private void exportPhotoKey() {
        if (!java.nio.file.Files.isRegularFile(service.PhotoVaultKeyStore.keyPath())) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                    "backup.photo.key.failed", languageManager.getString("backup.photo.key.missing"));
            return;
        }
        File target = chooser(languageManager.getString("file.filter.key.recovery"),
                "photo-key.fakr", true);
        if (target == null) {
            return;
        }
        String passphrase = askPassphrase(true);
        if (passphrase == null) {
            return;
        }
        try {
            service.PhotoKeyRecoveryService.exportKey(target.toPath(), passphrase.toCharArray());
            alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                    "backup.photo.key.exported", target.getAbsolutePath());
        } catch (RuntimeException ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                    "backup.photo.key.failed", ex.getMessage());
        }
    }

    private void importPhotoKey() {
        File source = chooser(languageManager.getString("file.filter.key.recovery"), null, false);
        if (source == null) {
            return;
        }
        boolean replace = java.nio.file.Files.isRegularFile(service.PhotoVaultKeyStore.keyPath());
        if (replace) {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            StyleSupport.applyAlertStyles(confirm, ownerScene);
            confirm.setTitle(languageManager.getString("alert.title.confirm"));
            confirm.setHeaderText(null);
            confirm.setContentText(languageManager.getString("backup.photo.key.overwrite.confirm"));
            if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
                return;
            }
        }
        String passphrase = askPassphrase(false);
        if (passphrase == null) {
            return;
        }
        try {
            service.PhotoKeyRecoveryService.importKey(source.toPath(), passphrase.toCharArray(), replace);
            alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                    "backup.photo.key.imported");
        } catch (RuntimeException ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                    "backup.photo.key.failed", ex.getMessage());
        }
    }

    private String askPassphrase(boolean confirm) {
        Dialog<String> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("backup.section.photo.key"));
        dialog.setHeaderText(languageManager.getString(confirm
                ? "backup.photo.key.passphrase.export" : "backup.photo.key.passphrase.import"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        PasswordField first = new PasswordField();
        first.setPromptText(languageManager.getString("backup.photo.key.passphrase.placeholder"));
        VBox content = new VBox(8, first);
        PasswordField second = null;
        if (confirm) {
            second = new PasswordField();
            second.setPromptText(languageManager.getString("backup.photo.key.passphrase.repeat"));
            content.getChildren().add(second);
        }
        content.setPadding(new Insets(12));
        dialog.getDialogPane().setContent(content);
        ButtonType ok = new ButtonType(languageManager.getString("button.ok"),
                javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ok, ButtonType.CANCEL);
        PasswordField repeatField = second;
        dialog.setResultConverter(button -> {
            if (button != ok) {
                return null;
            }
            String value = first.getText();
            if (value == null || value.length() < 8) {
                return null;
            }
            if (repeatField != null && !value.equals(repeatField.getText())) {
                return null;
            }
            return value;
        });
        return dialog.showAndWait().orElse(null);
    }

    private void exportCsv(String filterName, String defaultName, CsvExport export) {
        File target = chooser(filterName, defaultName, true);
        if (target == null) {
            return;
        }
        try {
            export.write(target);
            alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                    "message.csv.exported", target.getAbsolutePath());
        } catch (IOException | RuntimeException ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                    "message.csv.export.failed", ex.getMessage());
        }
    }

    private File chooser(String filterName, String defaultName, boolean save) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(languageManager.getString("backup.dialog.title"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(filterName, "*.*"));
        if (defaultName != null) {
            chooser.setInitialFileName(defaultName);
        }
        return save
                ? chooser.showSaveDialog(ownerScene == null ? null : ownerScene.getWindow())
                : chooser.showOpenDialog(ownerScene == null ? null : ownerScene.getWindow());
    }

    @FunctionalInterface
    private interface CsvExport {
        void write(File file) throws IOException;
    }
}
