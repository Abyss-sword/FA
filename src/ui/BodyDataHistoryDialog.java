package ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import model.BodyMeasurement;
import model.TrainingPlan;
import storage.BodyDataStorage;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.List;

/**
 * 身体数据对比 / 历史记录对话框（从 MainView 抽出）。
 *
 * <p>历史对话框支持查看详情、编辑（写回 BodyDataManager 与数据库）、删除；
 * 修改后通过 refreshPanel 回调刷新身体数据面板。
 */
public final class BodyDataHistoryDialog {

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final BodyDataStorage storage;
    private final AlertSink alertSink;
    private final Runnable refreshPanel;

    private BodyDataHistoryDialog(Scene ownerScene, TrainingPlan plan,
                                  BodyDataStorage storage, AlertSink alertSink, Runnable refreshPanel) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.storage = storage;
        this.alertSink = alertSink;
        this.refreshPanel = refreshPanel;
    }

    /** 显示“现有数据 vs 目标数据”对比。 */
    public static void showComparison(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        LanguageManager lang = LanguageManager.getInstance();
        String comparison = plan.getBodyDataManager().compareWithTarget(null);
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(lang.getString("dialog.body.data.compare.title"));
        dialog.setHeaderText(lang.getString("dialog.body.data.compare.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        RichTextPane textPane = new RichTextPane();
        textPane.setPrefHeight(400);
        textPane.setText(comparison);
        dialog.getDialogPane().setContent(textPane.getView());
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.showAndWait();
    }

    /** 显示历史记录对话框。 */
    public static void showHistory(Scene ownerScene, TrainingPlan plan, BodyDataStorage storage,
                                   AlertSink alertSink, Runnable refreshPanel) {
        new BodyDataHistoryDialog(ownerScene, plan, storage, alertSink, refreshPanel).showHistoryDialog();
    }

    private void showHistoryDialog() {
        List<BodyMeasurement> measurements = plan.getBodyDataManager().getAllMeasurements();
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.body.data.history.title"));
        dialog.setHeaderText(languageManager.getString("dialog.body.data.history.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        if (measurements.isEmpty()) {
            dialog.getDialogPane().setContent(new Label(languageManager.getString("body.data.history.empty")));
        } else {
            ObservableList<BodyMeasurement> observableList = FXCollections.observableArrayList(measurements);
            ListView<BodyMeasurement> listView = new ListView<>(observableList);
            listView.setCellFactory(param -> new ListCell<BodyMeasurement>() {
                @Override
                protected void updateItem(BodyMeasurement item, boolean empty) {
                    super.updateItem(item, empty);
                    if (empty || item == null) {
                        setText(null);
                        return;
                    }
                    StringBuilder sb = new StringBuilder();
                    if (item.getName() != null && !item.getName().isEmpty()) {
                        sb.append(item.getName()).append(" - ");
                    }
                    sb.append(util.DateFormats.display(item.getDate()));
                    if (item.getWeight() != null) {
                        sb.append(" - ").append(languageManager.getString("body.data.metric.weight"))
                                .append(": ").append(util.Units.formatWeight(item.getWeight()))
                                .append(" ").append(util.Units.weightUnit());
                    }
                    if (item.getHeight() != null) {
                        sb.append(", ").append(languageManager.getString("body.data.metric.height"))
                                .append(": ").append(util.Units.formatLength(item.getHeight()))
                                .append(" ").append(util.Units.lengthUnit());
                    }
                    setText(sb.toString());
                }
            });

            RichTextPane detailArea = new RichTextPane();
            detailArea.setPrefHeight(260);
            listView.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
                if (newVal != null) {
                    detailArea.setText(BodyDataFormat.format(newVal,
                            languageManager.getString("dialog.body.data.history.title")));
                }
            });

            HBox buttonBox = new HBox(10);
            Button btnEdit = new Button(languageManager.getString("button.edit"));
            btnEdit.getStyleClass().addAll("modern-button", "button-primary");
            btnEdit.setOnAction(e -> {
                BodyMeasurement selected = listView.getSelectionModel().getSelectedItem();
                if (selected == null) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.body.data.record");
                    return;
                }
                editBodyMeasurement(selected, observableList);
            });
            Button btnDelete = new Button(languageManager.getString("button.delete"));
            btnDelete.getStyleClass().addAll("modern-button", "button-danger");
            btnDelete.setOnAction(e -> {
                BodyMeasurement selected = listView.getSelectionModel().getSelectedItem();
                if (selected == null) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.body.data.record");
                    return;
                }
                deleteBodyMeasurement(selected, observableList);
            });
            buttonBox.getChildren().addAll(btnEdit, btnDelete);

            VBox vbox = new VBox(10);
            vbox.getChildren().addAll(
                    new Label(languageManager.getString("label.select.history.record") + ":"),
                    listView, buttonBox,
                    new Label(languageManager.getString("label.details")), detailArea.getView());
            vbox.setPadding(new Insets(10));
            vbox.setPrefWidth(620);
            ScrollPane scroll = new ScrollPane(vbox);
            scroll.setFitToWidth(true);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
            scroll.getStyleClass().add("settings-scroll");
            dialog.getDialogPane().setContent(scroll);
            dialog.getDialogPane().setPrefWidth(680);
            dialog.getDialogPane().setPrefHeight(600);
        }

        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.showAndWait();
    }

    /** 编辑一条身体数据并写回数据库/内存。 */
    private void editBodyMeasurement(BodyMeasurement measurement, ObservableList<BodyMeasurement> observableList) {
        Dialog<BodyMeasurement> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.body.data.edit.title"));
        dialog.setHeaderText(languageManager.getString("dialog.body.data.edit.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));
        DatePicker datePicker = new DatePicker(measurement.getDate());
        TextField nameField = textField(measurement.getName(), languageManager.getString("body.data.name.optional"));
        TextField heightField = textField(lengthValue(measurement.getHeight()), util.Units.lengthUnit());
        TextField weightField = textField(weightValue(measurement.getWeight()), util.Units.weightUnit());
        TextField bodyFatField = textField(value(measurement.getBodyFatPercentage()), "%");
        TextField armField = textField(lengthValue(measurement.getArmCircumference()), util.Units.lengthUnit());
        TextField chestField = textField(lengthValue(measurement.getChestCircumference()), util.Units.lengthUnit());
        TextField waistField = textField(lengthValue(measurement.getWaistCircumference()), util.Units.lengthUnit());
        TextField forearmField = textField(lengthValue(measurement.getForearmCircumference()), util.Units.lengthUnit());
        TextField hipField = textField(lengthValue(measurement.getHipCircumference()), util.Units.lengthUnit());
        TextField thighField = textField(lengthValue(measurement.getThighCircumference()), util.Units.lengthUnit());
        TextField calfField = textField(lengthValue(measurement.getCalfCircumference()), util.Units.lengthUnit());
        TextField neckField = textField(lengthValue(measurement.getNeckCircumference()), util.Units.lengthUnit());

        int row = 0;
        addRow(grid, row++, "label.body.data.date", datePicker);
        addRow(grid, row++, "body.data.record.name.label", nameField);
        addRow(grid, row++, "label.body.data.height", heightField);
        addRow(grid, row++, "label.body.data.weight", weightField);
        addRow(grid, row++, "label.body.data.bodyfat", bodyFatField);
        addRow(grid, row++, "label.body.data.arm", armField);
        addRow(grid, row++, "label.body.data.chest", chestField);
        addRow(grid, row++, "label.body.data.waist", waistField);
        addRow(grid, row++, "label.body.data.forearm", forearmField);
        addRow(grid, row++, "label.body.data.hip", hipField);
        addRow(grid, row++, "label.body.data.thigh", thighField);
        addRow(grid, row++, "label.body.data.calf", calfField);
        addRow(grid, row, "label.body.data.neck", neckField);

        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.getDialogPane().setPrefWidth(500);

        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK) {
                return null;
            }
            LocalDate date = datePicker.getValue();
            if (date == null) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.select.date");
                return null;
            }
            try {
                BodyMeasurement updated = new BodyMeasurement(date);
                if (!nameField.getText().trim().isEmpty()) {
                    updated.setName(nameField.getText().trim());
                }
                setIfPresent(heightField, util.Units::lengthToStorage, updated::setHeight);
                setIfPresent(weightField, util.Units::weightToStorage, updated::setWeight);
                setIfPresent(bodyFatField, value -> value, updated::setBodyFatPercentage);
                setIfPresent(armField, util.Units::lengthToStorage, updated::setArmCircumference);
                setIfPresent(chestField, util.Units::lengthToStorage, updated::setChestCircumference);
                setIfPresent(waistField, util.Units::lengthToStorage, updated::setWaistCircumference);
                setIfPresent(forearmField, util.Units::lengthToStorage, updated::setForearmCircumference);
                setIfPresent(hipField, util.Units::lengthToStorage, updated::setHipCircumference);
                setIfPresent(thighField, util.Units::lengthToStorage, updated::setThighCircumference);
                setIfPresent(calfField, util.Units::lengthToStorage, updated::setCalfCircumference);
                setIfPresent(neckField, util.Units::lengthToStorage, updated::setNeckCircumference);
                if (!updated.hasAnyData()) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                            "message.body.data.at.least.one");
                    return null;
                }
                if (plan.getBodyDataManager().updateMeasurement(measurement, updated)) {
                    storage.saveBodyData(updated);
                    observableList.clear();
                    observableList.addAll(plan.getBodyDataManager().getAllMeasurements());
                    refreshPanel.run();
                    alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                            "message.body.data.update.success");
                    return updated;
                }
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.body.data.update.failed");
                return null;
            } catch (NumberFormatException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.body.data.invalid.number");
                return null;
            } catch (IllegalArgumentException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.body.data.invalid.value", ex.getMessage());
                return null;
            }
        });
        dialog.showAndWait();
    }

    /** 删除一条身体数据（确认后同时删内存与数据库）。 */
    private void deleteBodyMeasurement(BodyMeasurement measurement, ObservableList<BodyMeasurement> observableList) {
        Alert confirmAlert = new Alert(Alert.AlertType.CONFIRMATION);
        StyleSupport.applyAlertStyles(confirmAlert, ownerScene);
        confirmAlert.setTitle(languageManager.getString("label.confirm.delete"));
        confirmAlert.setHeaderText(languageManager.getString("message.confirm.delete.body.data"));
        String displayName = measurement.getName() != null && !measurement.getName().isEmpty()
                ? measurement.getName() : util.DateFormats.display(measurement.getDate());
        confirmAlert.setContentText(languageManager.getString("message.confirm.delete.body.data")
                + " \"" + displayName + "\"?");
        confirmAlert.showAndWait().ifPresent(response -> {
            if (response == ButtonType.OK) {
                try {
                    new service.RecycleBinService().captureBodyMeasurement(measurement);
                } catch (RuntimeException ignored) {
                    // 回收站写入失败不影响删除
                }
                if (plan.getBodyDataManager().removeMeasurement(measurement)) {
                    storage.deleteBodyData(measurement.getDate());
                    observableList.remove(measurement);
                    refreshPanel.run();
                    alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                            "message.body.data.delete.success");
                } else {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                            "message.body.data.delete.failed");
                }
            }
        });
    }

    private TextField textField(String value, String prompt) {
        TextField field = new TextField(value == null ? "" : value);
        field.setPromptText(prompt);
        return field;
    }

    private String value(Double v) {
        return v == null ? "" : String.valueOf(v);
    }

    private void addRow(GridPane grid, int row, String labelKey, javafx.scene.Node control) {
        grid.add(new Label(util.Units.localizeUnitSuffix(languageManager.getString(labelKey))), 0, row);
        grid.add(control, 1, row);
    }

    private void setIfPresent(TextField field, java.util.function.DoubleUnaryOperator toStorage,
                              java.util.function.Consumer<Double> setter) {
        String text = field.getText().trim();
        if (!text.isEmpty()) {
            setter.accept(toStorage.applyAsDouble(Double.parseDouble(text)));
        }
    }

    private String lengthValue(Double cm) {
        return cm == null ? "" : String.format("%.1f", util.Units.lengthToDisplay(cm));
    }

    private String weightValue(Double kg) {
        return kg == null ? "" : String.format("%.1f", util.Units.weightToDisplay(kg));
    }
}
