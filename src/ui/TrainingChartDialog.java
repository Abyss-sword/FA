package ui;

import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import model.TrainingSession;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 图表分析范围选择对话框（从 MainView 抽出）。
 *
 * <p>支持“全部记录 / 表格中选中记录 / 日期范围”三种范围，确认后通过回调把选中的会话
 * 交给宿主打开图表窗口。
 */
public final class TrainingChartDialog {

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final ObservableList<TrainingRecordRow> selectedRows;
    private final AlertSink alertSink;
    private final Consumer<List<TrainingSession>> onConfirm;

    private Label selectedCountLabel;

    private TrainingChartDialog(Scene ownerScene, TrainingPlan plan,
                                ObservableList<TrainingRecordRow> selectedRows,
                                AlertSink alertSink, Consumer<List<TrainingSession>> onConfirm) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.selectedRows = selectedRows;
        this.alertSink = alertSink;
        this.onConfirm = onConfirm;
    }

    /** 打开图表分析范围选择对话框。 */
    public static void show(Scene ownerScene, TrainingPlan plan,
                            ObservableList<TrainingRecordRow> selectedRows,
                            AlertSink alertSink, Consumer<List<TrainingSession>> onConfirm) {
        new TrainingChartDialog(ownerScene, plan, selectedRows, alertSink, onConfirm).showDialog();
    }

    private void showDialog() {
        Dialog<List<TrainingSession>> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.chart.analysis.title"));
        dialog.setHeaderText(languageManager.getString("dialog.chart.analysis.range"));

        VBox content = new VBox(15);
        content.setPadding(new Insets(20));
        content.setPrefWidth(500);

        ToggleGroup rangeGroup = new ToggleGroup();
        RadioButton rbAll = new RadioButton(languageManager.getString("dialog.chart.analysis.option.all"));
        RadioButton rbSelected = new RadioButton(languageManager.getString("dialog.chart.analysis.option.selected"));
        RadioButton rbDate = new RadioButton(languageManager.getString("dialog.chart.analysis.option.date"));
        rbAll.setToggleGroup(rangeGroup);
        rbSelected.setToggleGroup(rangeGroup);
        rbDate.setToggleGroup(rangeGroup);
        rbAll.setSelected(true);

        DatePicker startDatePicker = new DatePicker();
        DatePicker endDatePicker = new DatePicker();
        HBox dateBox = new HBox(10);
        dateBox.getChildren().addAll(
                new Label(languageManager.getString("dialog.chart.analysis.start.date")),
                startDatePicker,
                new Label(languageManager.getString("dialog.chart.analysis.end.date")),
                endDatePicker);
        dateBox.setDisable(true);

        selectedCountLabel = new Label();
        selectedCountLabel.getStyleClass().add("label-count");
        updateSelectedCountLabel();

        rbDate.selectedProperty().addListener((obs, oldVal, newVal) -> dateBox.setDisable(!newVal));
        rbSelected.selectedProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal) {
                updateSelectedCountLabel();
            }
        });
        selectedRows.addListener((javafx.collections.ListChangeListener.Change<? extends TrainingRecordRow> change) -> {
            if (rbSelected.isSelected()) {
                updateSelectedCountLabel();
            }
        });

        content.getChildren().addAll(rbAll, rbSelected, selectedCountLabel, rbDate, dateBox);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        dialog.setResultConverter(buttonType -> {
            if (buttonType != ButtonType.OK) {
                return null;
            }
            List<TrainingSession> selectedSessions = new ArrayList<>();
            if (rbAll.isSelected()) {
                selectedSessions.addAll(plan.getSessions());
            } else if (rbSelected.isSelected()) {
                if (selectedRows.isEmpty()) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.record.first");
                    return null;
                }
                for (TrainingRecordRow row : selectedRows) {
                    selectedSessions.add(row.getSession());
                }
            } else if (rbDate.isSelected()) {
                LocalDate startDate = startDatePicker.getValue();
                LocalDate endDate = endDatePicker.getValue();
                if (startDate == null || endDate == null) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning",
                            "message.chart.analysis.date.required");
                    return null;
                }
                if (startDate.isAfter(endDate)) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning",
                            "message.chart.analysis.date.invalid");
                    return null;
                }
                for (TrainingSession session : plan.getSessions()) {
                    LocalDate sessionDate = session.getDate();
                    if (!sessionDate.isBefore(startDate) && !sessionDate.isAfter(endDate)) {
                        selectedSessions.add(session);
                    }
                }
            }
            if (selectedSessions.isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "dialog.chart.analysis.no.data");
                return null;
            }
            return selectedSessions;
        });

        dialog.showAndWait().ifPresent(sessions -> {
            if (!sessions.isEmpty()) {
                onConfirm.accept(sessions);
            }
        });
    }

    private void updateSelectedCountLabel() {
        int count = selectedRows.size();
        selectedCountLabel.setText(languageManager.getString("dialog.chart.analysis.selected.count")
                .replace("{0}", String.valueOf(count)));
    }
}
