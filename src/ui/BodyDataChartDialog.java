package ui;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.RadioButton;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import model.BodyMeasurement;
import model.TrainingPlan;
import ui.chart.BodyMetricAreaChart;
import util.ChartExporter;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 身体数据图表分析对话框 + 图表窗口（从 MainView 抽出）。
 *
 * <p>选择指标与数据记录范围后，用 BodyMetricAreaChart 渲染，支持导出 PNG/PDF。
 */
public final class BodyDataChartDialog {

    private record ChartAnalysisConfig(List<String> selectedMetrics,
                                       List<BodyMeasurement> selectedMeasurements) {
    }

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final BodyMetricAreaChart bodyMetricChart;
    private final AlertSink alertSink;

    private BodyDataChartDialog(Scene ownerScene, TrainingPlan plan, BodyMetricAreaChart bodyMetricChart,
                                AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.bodyMetricChart = bodyMetricChart;
        this.alertSink = alertSink;
    }

    /** 打开身体数据图表分析流程（选择 → 渲染窗口）。 */
    public static void show(Scene ownerScene, TrainingPlan plan, BodyMetricAreaChart bodyMetricChart,
                            AlertSink alertSink) {
        new BodyDataChartDialog(ownerScene, plan, bodyMetricChart, alertSink).showDialog();
    }

    private void showDialog() {
        List<BodyMeasurement> allMeasurements = plan.getBodyDataManager().getAllMeasurements();
        if (allMeasurements == null || allMeasurements.isEmpty()) {
            alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "body.data.chart.empty");
            return;
        }

        Dialog<ChartAnalysisConfig> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.body.data.chart.title"));
        dialog.setHeaderText(languageManager.getString("dialog.body.data.chart.select.metrics"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox content = new VBox(15);
        content.setPadding(new Insets(20));
        content.setPrefWidth(600);

        Label metricsLabel = new Label(languageManager.getString("dialog.body.data.chart.select.metrics") + ":");
        metricsLabel.getStyleClass().add("label-subtitle");

        CheckBox cbWeight = metricCheckBox("body.data.metric.weight", "kg", true);
        CheckBox cbHeight = metricCheckBox("body.data.metric.height", "cm", false);
        CheckBox cbBodyFat = metricCheckBox("body.data.metric.bodyFat", "%", false);
        CheckBox cbArm = metricCheckBox("body.data.metric.arm", "cm", false);
        CheckBox cbChest = metricCheckBox("body.data.metric.chest", "cm", false);
        CheckBox cbWaist = metricCheckBox("body.data.metric.waist", "cm", false);
        CheckBox cbForearm = metricCheckBox("body.data.metric.forearm", "cm", false);
        CheckBox cbHip = metricCheckBox("body.data.metric.hip", "cm", false);
        CheckBox cbThigh = metricCheckBox("body.data.metric.thigh", "cm", false);
        CheckBox cbCalf = metricCheckBox("body.data.metric.calf", "cm", false);
        CheckBox cbNeck = metricCheckBox("body.data.metric.neck", "cm", false);
        CheckBox cbBMI = metricCheckBox("body.data.metric.bmi", "", false);
        VBox metricsBox = new VBox(8);
        metricsBox.getChildren().addAll(cbWeight, cbHeight, cbBodyFat, cbArm, cbChest,
                cbWaist, cbForearm, cbHip, cbThigh, cbCalf, cbNeck, cbBMI);

        Label recordsLabel = new Label(languageManager.getString("dialog.body.data.chart.select.records") + ":");
        recordsLabel.getStyleClass().add("label-subtitle");

        ToggleGroup rangeGroup = new ToggleGroup();
        RadioButton rbAll = new RadioButton(languageManager.getString("dialog.body.data.chart.option.all"));
        RadioButton rbDate = new RadioButton(languageManager.getString("dialog.body.data.chart.option.date"));
        RadioButton rbManual = new RadioButton(languageManager.getString("dialog.body.data.chart.option.manual"));
        rbAll.setToggleGroup(rangeGroup);
        rbDate.setToggleGroup(rangeGroup);
        rbManual.setToggleGroup(rangeGroup);
        rbAll.setSelected(true);

        DatePicker startDatePicker = new DatePicker();
        DatePicker endDatePicker = new DatePicker();
        HBox dateBox = new HBox(10);
        Label startLabel = new Label(languageManager.getString("dialog.body.data.chart.start.date"));
        Label endLabel = new Label(languageManager.getString("dialog.body.data.chart.end.date"));
        startLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        endLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        dateBox.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        dateBox.getChildren().addAll(startLabel, startDatePicker, endLabel, endDatePicker);
        dateBox.setDisable(true);

        ListView<BodyMeasurement> manualListView = new ListView<>();
        manualListView.setItems(FXCollections.observableArrayList(allMeasurements));
        manualListView.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        manualListView.setPrefHeight(150);
        manualListView.setDisable(true);
        manualListView.setCellFactory(param -> new ListCell<>() {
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
                    sb.append(" - ").append(String.format("%.1f", item.getWeight())).append("kg");
                }
                setText(sb.toString());
            }
        });

        Label selectedCountLabel = new Label();
        selectedCountLabel.getStyleClass().add("label-count");
        updateSelectedCountLabel(selectedCountLabel, manualListView);

        rbDate.selectedProperty().addListener((obs, oldVal, newVal) -> {
            dateBox.setDisable(!newVal);
            manualListView.setDisable(true);
        });
        rbManual.selectedProperty().addListener((obs, oldVal, newVal) -> {
            manualListView.setDisable(!newVal);
            dateBox.setDisable(true);
        });
        rbAll.selectedProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal) {
                dateBox.setDisable(true);
                manualListView.setDisable(true);
            }
        });
        manualListView.getSelectionModel().getSelectedItems().addListener(
                (javafx.collections.ListChangeListener.Change<? extends BodyMeasurement> change) ->
                        updateSelectedCountLabel(selectedCountLabel, manualListView));

        VBox recordsBox = new VBox(10);
        recordsBox.getChildren().addAll(rbAll, rbDate, dateBox, rbManual, manualListView, selectedCountLabel);
        content.getChildren().addAll(metricsLabel, metricsBox, recordsLabel, recordsBox);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK) {
                return null;
            }
            List<String> selectedMetrics = new ArrayList<>();
            if (cbWeight.isSelected()) selectedMetrics.add("weight");
            if (cbHeight.isSelected()) selectedMetrics.add("height");
            if (cbBodyFat.isSelected()) selectedMetrics.add("bodyFat");
            if (cbArm.isSelected()) selectedMetrics.add("arm");
            if (cbChest.isSelected()) selectedMetrics.add("chest");
            if (cbWaist.isSelected()) selectedMetrics.add("waist");
            if (cbForearm.isSelected()) selectedMetrics.add("forearm");
            if (cbHip.isSelected()) selectedMetrics.add("hip");
            if (cbThigh.isSelected()) selectedMetrics.add("thigh");
            if (cbCalf.isSelected()) selectedMetrics.add("calf");
            if (cbNeck.isSelected()) selectedMetrics.add("neck");
            if (cbBMI.isSelected()) selectedMetrics.add("bmi");
            if (selectedMetrics.isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning",
                        "dialog.body.data.chart.select.metrics");
                return null;
            }

            List<BodyMeasurement> selectedMeasurements = new ArrayList<>();
            if (rbAll.isSelected()) {
                selectedMeasurements.addAll(allMeasurements);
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
                for (BodyMeasurement measurement : allMeasurements) {
                    LocalDate date = measurement.getDate();
                    if (!date.isBefore(startDate) && !date.isAfter(endDate)) {
                        selectedMeasurements.add(measurement);
                    }
                }
            } else if (rbManual.isSelected()) {
                selectedMeasurements.addAll(manualListView.getSelectionModel().getSelectedItems());
            }
            if (selectedMeasurements.isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "dialog.body.data.chart.no.data");
                return null;
            }
            return new ChartAnalysisConfig(selectedMetrics, selectedMeasurements);
        });

        dialog.showAndWait().ifPresent(this::showChartWindow);
    }

    private CheckBox metricCheckBox(String labelKey, String unit, boolean selected) {
        String text = languageManager.getString(labelKey) + (unit.isEmpty() ? "" : " (" + unit + ")");
        CheckBox cb = new CheckBox(text);
        cb.setSelected(selected);
        return cb;
    }

    private void updateSelectedCountLabel(Label label, ListView<BodyMeasurement> listView) {
        int count = listView.getSelectionModel().getSelectedItems().size();
        label.setText(languageManager.getString("dialog.body.data.chart.selected.count")
                .replace("{0}", String.valueOf(count)));
    }

    private void showChartWindow(ChartAnalysisConfig config) {
        Node chartNode = bodyMetricChart.createChart(config.selectedMeasurements(), config.selectedMetrics());
        final Stage[] windowHolder = new Stage[1];

        HBox exportToolbar = new HBox(10);
        exportToolbar.setPadding(new Insets(10));
        exportToolbar.setAlignment(Pos.CENTER_RIGHT);
        exportToolbar.getStyleClass().add("chart-export-toolbar");

        Button btnExportPNG = new Button(languageManager.getString("btn.export.chart.png"));
        btnExportPNG.getStyleClass().add("modern-button");
        btnExportPNG.setOnAction(e -> {
            if (new ChartExporter().exportAsPNG(chartNode, windowHolder[0], plan.getName() + "_body_data_chart")) {
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.export.chart.success");
            } else {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.export.chart.error");
            }
        });
        Button btnExportPDF = new Button(languageManager.getString("btn.export.chart.pdf"));
        btnExportPDF.getStyleClass().add("modern-button");
        btnExportPDF.setOnAction(e -> {
            if (new ChartExporter().exportAsPDF(chartNode, windowHolder[0], plan.getName() + "_body_data_chart")) {
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.export.chart.success");
            } else {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning",
                        "message.export.chart.pdf.warning");
            }
        });
        exportToolbar.getChildren().addAll(btnExportPNG, btnExportPDF);

        VBox rootContainer = new VBox(10);
        rootContainer.setPadding(new Insets(20));
        Label chartNote = new Label(languageManager.getString("chart.note.units"));
        chartNote.getStyleClass().add("label-info");
        chartNote.setWrapText(true);
        rootContainer.getChildren().addAll(exportToolbar, chartNode, chartNote);

        windowHolder[0] = CustomWindowSupport.show(
                languageManager.getString("dialog.body.data.chart.title"),
                rootContainer, 900, 500, ownerScene);
    }

}
