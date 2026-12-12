package ui;

import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import model.BodyMeasurement;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.Optional;

/**
 * 身体数据录入对话框（从 MainView 抽出，当前/目标数据共用）。
 *
 * <p>只负责界面与输入解析/校验，返回 {@link BodyMeasurement}；
 * 写入目标数据、保存数据库、刷新界面等由宿主决定。
 */
public final class BodyDataEntryDialog {

    private final Scene ownerScene;
    private final boolean target;
    private final AlertSink alertSink;
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private BodyDataEntryDialog(Scene ownerScene, boolean target, AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.target = target;
        this.alertSink = alertSink;
    }

    /**
     * 打开身体数据录入对话框。
     *
     * @param ownerScene 主场景
     * @param target true=设置目标数据；false=记录当前数据
     * @param alertSink 校验失败提示
     * @return 用户确认后的身体数据；取消/校验失败为空
     */
    public static Optional<BodyMeasurement> show(Scene ownerScene, boolean target, AlertSink alertSink) {
        return new BodyDataEntryDialog(ownerScene, target, alertSink).showDialog();
    }

    private Optional<BodyMeasurement> showDialog() {
        Dialog<BodyMeasurement> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString(target
                ? "dialog.body.data.target.title" : "dialog.body.data.current.title"));
        dialog.setHeaderText(languageManager.getString(target
                ? "dialog.body.data.target.header" : "dialog.body.data.current.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));

        DatePicker datePicker = new DatePicker(target ? null : LocalDate.now());
        TextField nameField = textField(languageManager.getString("body.data.name.optional"));
        nameField.setId("body-name");
        TextField heightField = textField(util.Units.lengthUnit());
        heightField.setId("body-height");
        TextField weightField = textField(util.Units.weightUnit());
        weightField.setId("body-weight");
        TextField bodyFatField = textField("%");
        TextField armField = textField(util.Units.lengthUnit());
        TextField chestField = textField(util.Units.lengthUnit());
        TextField waistField = textField(util.Units.lengthUnit());
        TextField forearmField = textField(util.Units.lengthUnit());
        TextField hipField = textField(util.Units.lengthUnit());
        TextField thighField = textField(util.Units.lengthUnit());
        TextField calfField = textField(util.Units.lengthUnit());
        TextField neckField = textField(util.Units.lengthUnit());

        int row = 0;
        if (!target) {
            grid.add(new Label(languageManager.getString("body.data.date.label")), 0, row);
            grid.add(datePicker, 1, row++);
        }
        grid.add(new Label(languageManager.getString("body.data.record.name.label")), 0, row);
        grid.add(nameField, 1, row++);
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
            LocalDate date = target ? LocalDate.now() : datePicker.getValue();
            if (date == null) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.select.date");
                return null;
            }
            try {
                BodyMeasurement measurement = new BodyMeasurement(date);
                if (!nameField.getText().trim().isEmpty()) {
                    measurement.setName(nameField.getText().trim());
                }
                setIfPresent(heightField, util.Units::lengthToStorage, measurement::setHeight);
                setIfPresent(weightField, util.Units::weightToStorage, measurement::setWeight);
                setIfPresent(bodyFatField, value -> value, measurement::setBodyFatPercentage);
                setIfPresent(armField, util.Units::lengthToStorage, measurement::setArmCircumference);
                setIfPresent(chestField, util.Units::lengthToStorage, measurement::setChestCircumference);
                setIfPresent(waistField, util.Units::lengthToStorage, measurement::setWaistCircumference);
                setIfPresent(forearmField, util.Units::lengthToStorage, measurement::setForearmCircumference);
                setIfPresent(hipField, util.Units::lengthToStorage, measurement::setHipCircumference);
                setIfPresent(thighField, util.Units::lengthToStorage, measurement::setThighCircumference);
                setIfPresent(calfField, util.Units::lengthToStorage, measurement::setCalfCircumference);
                setIfPresent(neckField, util.Units::lengthToStorage, measurement::setNeckCircumference);
                if (!measurement.hasAnyData()) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                            "message.body.data.at.least.one");
                    return null;
                }
                return measurement;
            } catch (NumberFormatException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.body.data.invalid.number");
                return null;
            } catch (IllegalArgumentException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.body.data.invalid.value", ex.getMessage());
                return null;
            }
        });
        return dialog.showAndWait();
    }

    private TextField textField(String prompt) {
        TextField field = new TextField();
        field.setPromptText(prompt);
        return field;
    }

    private void addRow(GridPane grid, int row, String labelKey, TextField field) {
        grid.add(new Label(util.Units.localizeUnitSuffix(languageManager.getString(labelKey))), 0, row);
        grid.add(field, 1, row);
    }

    private void setIfPresent(TextField field, java.util.function.DoubleUnaryOperator toStorage,
                              java.util.function.Consumer<Double> setter) {
        String text = field.getText().trim();
        if (!text.isEmpty()) {
            setter.accept(toStorage.applyAsDouble(Double.parseDouble(text)));
        }
    }
}
