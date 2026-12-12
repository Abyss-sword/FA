package ui;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import service.PlanGenerator;
import util.LanguageManager;

import java.util.function.Consumer;

/**
 * 计划生成器：按目标 / 每周天数 / 经验水平生成一周训练安排并预览，可应用为当前计划的动作库。
 */
public final class PlanGeneratorDialog {

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final Consumer<PlanGenerator.Week> onApply;
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private PlanGenerator.Week generatedWeek;
    private RichTextPane preview;

    private PlanGeneratorDialog(Scene ownerScene, TrainingPlan plan, AlertSink alertSink,
                                Consumer<PlanGenerator.Week> onApply) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
        this.onApply = onApply;
    }

    /** 打开计划生成器。 */
    public static void show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink,
                            Consumer<PlanGenerator.Week> onApply) {
        new PlanGeneratorDialog(ownerScene, plan, alertSink, onApply).showDialog();
    }

    private void showDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("plan.generator.title"));
        dialog.setHeaderText(languageManager.getString("plan.generator.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox box = new VBox(12);
        box.setPadding(new Insets(20));
        box.setPrefWidth(760);

        ComboBox<PlanGenerator.Goal> goalCombo = new ComboBox<>(
                FXCollections.observableArrayList(PlanGenerator.Goal.values()));
        goalCombo.getSelectionModel().select(PlanGenerator.Goal.MUSCLE_GAIN);
        goalCombo.setCellFactory(list -> comboCell("plan.generator.goal."));
        goalCombo.setButtonCell(comboCell("plan.generator.goal."));

        ComboBox<Integer> daysCombo = new ComboBox<>(FXCollections.observableArrayList(2, 3, 4, 5, 6));
        daysCombo.getSelectionModel().select(Integer.valueOf(3));

        ComboBox<PlanGenerator.Experience> expCombo = new ComboBox<>(
                FXCollections.observableArrayList(PlanGenerator.Experience.values()));
        expCombo.getSelectionModel().select(PlanGenerator.Experience.INTERMEDIATE);
        expCombo.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(PlanGenerator.Experience item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : languageManager.getString("plan.generator.experience." + item.name().toLowerCase()));
            }
        });
        expCombo.setButtonCell(expCombo.getCellFactory().call(null));

        Label goalLabel = new Label(languageManager.getString("plan.generator.goal"));
        Label daysLabel = new Label(languageManager.getString("plan.generator.days"));
        Label expLabel = new Label(languageManager.getString("plan.generator.experience"));
        Button generateButton = new Button(languageManager.getString("plan.generator.generate"));
        generateButton.getStyleClass().addAll("modern-button", "button-primary");

        // 标签和下拉框成对换行：英文文案更长，挤在一行会被压成省略号
        javafx.scene.layout.FlowPane inputs = new javafx.scene.layout.FlowPane(16, 8,
                pair(goalLabel, goalCombo), pair(daysLabel, daysCombo), pair(expLabel, expCombo), generateButton);
        inputs.setAlignment(Pos.CENTER_LEFT);
        generateButton.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);

        preview = new RichTextPane();
        preview.setPrefHeight(380);
        preview.setText(languageManager.getString("plan.generator.placeholder"));

        Button applyButton = new Button(languageManager.getString("plan.generator.apply"));
        applyButton.getStyleClass().addAll("modern-button", "button-default");
        applyButton.setDisable(true);
        applyButton.setOnAction(e -> {
            if (generatedWeek == null) {
                return;
            }
            onApply.accept(generatedWeek);
            dialog.close();
        });

        HBox buttons = new HBox(10, applyButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        generateButton.setOnAction(e -> {
            PlanGenerator.Goal goal = goalCombo.getValue();
            Integer days = daysCombo.getValue();
            PlanGenerator.Experience experience = expCombo.getValue();
            if (goal == null || days == null || experience == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "plan.generator.select.all");
                return;
            }
            generatedWeek = PlanGenerator.generate(plan, goal, days, experience);
            preview.setText(PlanGenerator.toMarkdown(plan, generatedWeek));
            applyButton.setDisable(false);
        });

        box.getChildren().addAll(inputs, preview.getView(), buttons);
        VBox.setVgrow(preview.getView(), Priority.ALWAYS);
        dialog.getDialogPane().setContent(box);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(800);
        dialog.getDialogPane().setPrefHeight(620);
        dialog.showAndWait();
    }

    private javafx.scene.control.ListCell<PlanGenerator.Goal> comboCell(String keyPrefix) {
        return new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(PlanGenerator.Goal item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : languageManager.getString(keyPrefix + item.name().toLowerCase()));
            }
        };
    }

    /** 一个标签加它的控件，作为整体参与换行；两者都不允许被压窄。 */
    private static HBox pair(Label label, javafx.scene.control.Control control) {
        label.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        control.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        HBox box = new HBox(8, label, control);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }
}
