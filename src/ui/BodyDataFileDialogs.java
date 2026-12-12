package ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import model.BodyDataManager;
import model.BodyMeasurement;
import model.TrainingPlan;
import service.BodyDataExporter;
import storage.BodyDataStorage;
import util.LanguageManager;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 身体数据文件 IO 对话框（从 MainView 抽出）：CSV/TXT 导出、从数据库历史记录加载/设为当前/目标/删除。
 */
public final class BodyDataFileDialogs {

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;

    private BodyDataFileDialogs(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
    }

    /** 导出身体数据为 CSV/TXT。 */
    public static void export(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        BodyDataFileDialogs dialogs = new BodyDataFileDialogs(ownerScene, plan, alertSink);
        dialogs.exportBodyData();
    }

    /** 从数据库历史记录加载身体数据（可设为当前/目标或删除）。 */
    public static void load(Scene ownerScene, TrainingPlan plan, BodyDataStorage bodyDataStorage,
                            AlertSink alertSink, Runnable refreshPanel) {
        new BodyDataFileDialogs(ownerScene, plan, alertSink).loadBodyData(bodyDataStorage, refreshPanel);
    }

    private void exportBodyData() {
        List<BodyMeasurement> measurements = plan.getBodyDataManager().getAllMeasurements();
        if (measurements == null || measurements.isEmpty()) {
            alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.export.body.data.no.data");
            return;
        }

        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(languageManager.getString("dialog.export.body.data.title"));
        FileChooser.ExtensionFilter csvFilter = new FileChooser.ExtensionFilter(
                languageManager.getString("file.filter.csv"), "*.csv");
        FileChooser.ExtensionFilter txtFilter = new FileChooser.ExtensionFilter(
                languageManager.getString("file.filter.txt"), "*.txt");
        fileChooser.getExtensionFilters().addAll(csvFilter, txtFilter);
        fileChooser.setSelectedExtensionFilter(csvFilter);
        fileChooser.setInitialFileName(plan.getName() + "_body_data_"
                + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + ".csv");

        Stage stage = (Stage) ownerScene.getWindow();
        File file = fileChooser.showSaveDialog(stage);
        if (file == null) {
            return;
        }
        try {
            BodyDataExporter exporter = new BodyDataExporter();
            String filePath = file.getAbsolutePath();
            if (filePath.toLowerCase().endsWith(".csv")) {
                exporter.exportToCSV(measurements, filePath);
            } else {
                exporter.exportToText(measurements, filePath);
            }
            alertSink.show(Alert.AlertType.INFORMATION, "alert.title.info",
                    "message.export.body.data.success", filePath);
        } catch (IOException ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.export.error", ex.getMessage());
        }
    }

    /** 双击历史记录后展示完整身体数据详情。 */
    private void showBodyDataDetail(BodyMeasurement measurement) {
        Dialog<Void> detail = new Dialog<>();
        detail.setTitle(languageManager.getString("dialog.body.data.detail.title"));
        detail.setHeaderText(null);
        StyleSupport.applyDialogStyles(detail, ownerScene);
        RichTextPane pane = new RichTextPane();
        pane.setPrefHeight(430);
        pane.setText(BodyDataFormat.format(measurement,
                languageManager.getString("dialog.body.data.history.title")));
        detail.getDialogPane().setContent(pane.getView());
        detail.getDialogPane().getButtonTypes().add(DialogButtons.close());
        detail.getDialogPane().setPrefWidth(680);
        detail.getDialogPane().setPrefHeight(580);
        detail.showAndWait();
    }

    private void loadBodyData(BodyDataStorage bodyDataStorage, Runnable refreshPanel) {
        try {
            List<BodyMeasurement> measurements = bodyDataStorage.loadAllBodyData();
            if (measurements.isEmpty()) {
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.info", "message.body.data.no.history");
                return;
            }

            Dialog<Void> dialog = new Dialog<>();
            dialog.setTitle(languageManager.getString("dialog.load.body.data.title"));
            dialog.setHeaderText(languageManager.getString("dialog.load.body.data.header"));
            StyleSupport.applyDialogStyles(dialog, ownerScene);

            VBox mainBox = new VBox(15);
            mainBox.setPadding(new Insets(20));
            mainBox.setPrefWidth(600);

            ListView<BodyMeasurement> listView = new ListView<>();
            ObservableList<BodyMeasurement> observableList = FXCollections.observableArrayList(measurements);
            listView.setItems(observableList);
            listView.setPrefHeight(380);
            listView.setCellFactory(param -> new ListCell<>() {
                @Override
                protected void updateItem(BodyMeasurement item, boolean empty) {
                    super.updateItem(item, empty);
                    if (empty || item == null) {
                        setText(null);
                        return;
                    }
                    StringBuilder sb = new StringBuilder();
                    sb.append(util.DateFormats.display(item.getDate()));
                    if (item.getName() != null && !item.getName().isEmpty()) {
                        sb.append(" - ").append(item.getName());
                    }
                    if (item.getWeight() != null) {
                        sb.append(" - ").append(languageManager.getString("label.body.data.weight.display"))
                                .append(util.Units.formatWeight(item.getWeight())).append(util.Units.weightUnit());
                    }
                    if (item.getHeight() != null) {
                        sb.append(", ").append(languageManager.getString("label.body.data.height.display"))
                                .append(util.Units.formatLength(item.getHeight())).append(util.Units.lengthUnit());
                    }
                    setText(sb.toString());
                }
            });

            Label hint = new Label(languageManager.getString("label.double.click.details"));
            hint.getStyleClass().add("label-info");
            hint.setVisible(false);
            hint.setManaged(false);
            listView.setTooltip(new javafx.scene.control.Tooltip(
                    languageManager.getString("label.double.click.details")));
            listView.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
                boolean hasSelection = newVal != null;
                hint.setVisible(hasSelection);
                hint.setManaged(hasSelection);
            });
            listView.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2) {
                    BodyMeasurement selected = listView.getSelectionModel().getSelectedItem();
                    if (selected != null) {
                        showBodyDataDetail(selected);
                    }
                }
            });
            listView.getSelectionModel().selectFirst();

            HBox buttonBox = new HBox(10);
            Button btnSetCurrent = new Button(languageManager.getString("button.set.current.data"));
            btnSetCurrent.getStyleClass().addAll("modern-button", "button-success");
            btnSetCurrent.setOnAction(e -> {
                BodyMeasurement selected = listView.getSelectionModel().getSelectedItem();
                if (selected == null) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.body.data.record");
                    return;
                }
                BodyDataManager manager = plan.getBodyDataManager();
                if (manager.getMeasurementByDate(selected.getDate()) == null) {
                    manager.addMeasurement(selected);
                }
                refreshPanel.run();
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.body.data.set.current.success");
                dialog.close();
            });

            Button btnSetTarget = new Button(languageManager.getString("button.set.target.data"));
            btnSetTarget.getStyleClass().addAll("modern-button", "button-primary");
            btnSetTarget.setOnAction(e -> {
                BodyMeasurement selected = listView.getSelectionModel().getSelectedItem();
                if (selected == null) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.body.data.record");
                    return;
                }
                BodyDataManager manager = plan.getBodyDataManager();
                if (manager.getMeasurementByDate(selected.getDate()) == null) {
                    manager.addMeasurement(selected);
                }
                manager.setTargetMeasurement(selected);
                refreshPanel.run();
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.body.data.set.target.success");
                dialog.close();
            });

            Button btnDelete = new Button(languageManager.getString("button.delete"));
            btnDelete.getStyleClass().addAll("modern-button", "button-danger");
            btnDelete.setOnAction(e -> {
                BodyMeasurement selected = listView.getSelectionModel().getSelectedItem();
                if (selected == null) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.body.data.record");
                    return;
                }
                Alert confirmAlert = new Alert(Alert.AlertType.CONFIRMATION);
                StyleSupport.applyAlertStyles(confirmAlert, ownerScene);
                confirmAlert.setTitle(languageManager.getString("label.confirm.delete"));
                confirmAlert.setHeaderText(languageManager.getString("message.confirm.delete.body.data"));
                String displayName = selected.getName() != null && !selected.getName().isEmpty()
                        ? selected.getName() : util.DateFormats.display(selected.getDate());
                confirmAlert.setContentText(String.format(
                        languageManager.getString("message.confirm.delete.body.data.detail"), displayName));
                confirmAlert.showAndWait().ifPresent(response -> {
                    if (response != ButtonType.OK) {
                        return;
                    }
                    try {
                        new service.RecycleBinService().captureBodyMeasurement(selected);
                    } catch (RuntimeException ignored) {
                        // 回收站写入失败不影响删除
                    }
                    if (plan.getBodyDataManager().removeMeasurement(selected)) {
                        bodyDataStorage.deleteBodyData(selected.getDate());
                        observableList.remove(selected);
                        refreshPanel.run();
                        alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                                "message.body.data.delete.success");
                    } else {
                        alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                                "message.body.data.delete.failed");
                    }
                });
            });
            buttonBox.getChildren().addAll(btnSetCurrent, btnSetTarget, btnDelete);

            mainBox.getChildren().addAll(
                    new Label(languageManager.getString("label.select.history.record")),
                    listView, hint, buttonBox);
            dialog.getDialogPane().setContent(mainBox);
            dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
            dialog.getDialogPane().setPrefWidth(650);
            dialog.getDialogPane().setPrefHeight(550);
            dialog.showAndWait();
        } catch (Exception ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.body.data.load.failed", ex.getMessage());
        }
    }
}
