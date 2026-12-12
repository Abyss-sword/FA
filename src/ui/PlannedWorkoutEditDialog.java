package ui;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import service.ExerciseCatalog;
import service.PlannedWorkoutStore;
import util.ExerciseDisplay;
import util.LanguageManager;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** 编辑训练日程中的焦点与动作组数据。 */
public final class PlannedWorkoutEditDialog {

    private PlannedWorkoutEditDialog() {
    }

    public static Optional<PlannedWorkoutStore.PlannedWorkout> show(
            Scene ownerScene, TrainingPlan plan, LocalDate date, AlertSink alertSink) {
        return showInternal(ownerScene, plan, date, null, alertSink);
    }

    /** 生产入口：直接编辑用户选中的稳定日程，保留 UUID/revision 与同日其他日程。 */
    public static Optional<PlannedWorkoutStore.PlannedWorkout> show(
            Scene ownerScene, TrainingPlan plan,
            PlannedWorkoutStore.ScheduledWorkout scheduled, AlertSink alertSink) {
        if (scheduled == null) {
            throw new IllegalArgumentException("日程不能为空");
        }
        return showInternal(ownerScene, plan, scheduled.date(), scheduled, alertSink);
    }

    /** 编辑预填：优先旧表镜像；只有完整处方时从 prescription_json 回退。 */
    private static List<PlannedWorkoutStore.PlannedExercise> scheduledExercises(
            PlannedWorkoutStore.ScheduledWorkout scheduled) {
        if (scheduled.exercises() != null && !scheduled.exercises().isEmpty()) {
            return scheduled.exercises();
        }
        if (scheduled.prescriptionJson() == null || scheduled.prescriptionJson().isBlank()) {
            return List.of();
        }
        try {
            application.planning.PlanSnapshotCodec.WorkoutPrescription prescription =
                    application.planning.PlanSnapshotCodec.decodeWorkout(scheduled.prescriptionJson());
            List<PlannedWorkoutStore.PlannedExercise> result = new ArrayList<>();
            for (application.planning.PlanSnapshotCodec.ExercisePrescription exercise
                    : prescription.exercises()) {
                Integer reps = null;
                Double weight = null;
                Double rpe = null;
                for (application.planning.PlanSnapshotCodec.SetPrescription set
                        : exercise.plannedSets()) {
                    if (reps == null && set.reps() != null && set.reps() > 0) reps = set.reps();
                    if (weight == null && set.weightKg() != null && set.weightKg() > 0) weight = set.weightKg();
                    if (rpe == null && set.rpe() != null && set.rpe() > 0) rpe = set.rpe();
                }
                result.add(new PlannedWorkoutStore.PlannedExercise(exercise.name(),
                        exercise.plannedSets().size(), reps == null ? 0 : reps,
                        rpe == null ? 0 : rpe, weight == null ? 0 : weight));
            }
            return result;
        } catch (RuntimeException broken) {
            return List.of();
        }
    }

    private static Optional<PlannedWorkoutStore.PlannedWorkout> showInternal(
            Scene ownerScene, TrainingPlan plan, LocalDate date,
            PlannedWorkoutStore.ScheduledWorkout scheduled, AlertSink alertSink) {
        LanguageManager lang = LanguageManager.getInstance();
        Optional<PlannedWorkoutStore.PlannedWorkout> existing = scheduled == null
                ? PlannedWorkoutStore.onDate(plan.getName(), date)
                : Optional.of(new PlannedWorkoutStore.PlannedWorkout(scheduled.date(),
                        scheduled.name(), scheduled.focus(), scheduledExercises(scheduled)));
        Dialog<PlannedWorkoutStore.PlannedWorkout> dialog = new Dialog<>();
        dialog.setTitle(lang.getString("plan.schedule.edit"));
        dialog.setHeaderText(date.format(DateTimeFormatter.ISO_LOCAL_DATE));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        TextField nameField = new TextField(existing.map(PlannedWorkoutStore.PlannedWorkout::name).orElse(""));
        nameField.setPromptText(lang.getString("plan.schedule.name.prompt"));
        HBox nameRow = new HBox(8, new Label(lang.getString("plan.schedule.name")), nameField);
        nameRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(nameField, Priority.ALWAYS);

        TextField focusField = new TextField(existing.map(PlannedWorkoutStore.PlannedWorkout::focus).orElse(""));
        focusField.setPromptText(lang.getString("plan.schedule.focus"));
        HBox focusRow = new HBox(8, new Label(lang.getString("plan.schedule.focus")), focusField);
        focusRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(focusField, Priority.ALWAYS);

        List<Exercise> library = ExerciseCatalog.displayList(plan);
        List<Row> rows = new ArrayList<>();
        VBox rowBox = new VBox(8);
        ScrollPane scroll = new ScrollPane(rowBox);
        scroll.setFitToWidth(true);
        scroll.setPrefHeight(320);
        scroll.getStyleClass().add("exercise-grid-scroll");

        Runnable rebuild = () -> {
            rowBox.getChildren().clear();
            for (Row row : rows) {
                rowBox.getChildren().add(buildRow(row, rows, rowBox, ownerScene, plan, alertSink));
            }
        };

        if (existing.isPresent()) {
            for (PlannedWorkoutStore.PlannedExercise planned : existing.get().exercises()) {
                Exercise exercise = plan.getExerciseByName(planned.name());
                if (exercise == null) {
                    exercise = new Exercise(planned.name(), MuscleGroup.OTHERS, ExerciseType.WEIGHTED);
                }
                rows.add(new Row(exercise, planned.sets(), planned.reps(),
                        planned.weight(), planned.rpe()));
            }
        }
        rebuild.run();

        Button addRow = new Button(lang.getString("button.add.exercise"));
        addRow.getStyleClass().addAll("modern-button", "button-default");
        addRow.setOnAction(e -> ExercisePickerDialog.showSingle(ownerScene, plan, alertSink)
                .ifPresent(exercise -> {
                    rows.add(new Row(exercise, 3, 10, 0, 0));
                    rebuild.run();
                }));

        VBox content = new VBox(10, nameRow, focusRow, new Label(lang.getString("plan.schedule.exercises")), scroll, addRow);
        content.setPadding(new Insets(14));
        content.setPrefWidth(760);
        dialog.getDialogPane().setContent(content);
        ButtonType save = new ButtonType(lang.getString("button.save"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save, ButtonType.CANCEL);
        dialog.setResultConverter(button -> {
            if (button != save) {
                return null;
            }
            if (rows.isEmpty()) {
                alertSink.show(javafx.scene.control.Alert.AlertType.WARNING,
                        "alert.title.warning", "plan.schedule.select.first");
                return null;
            }
            List<PlannedWorkoutStore.PlannedExercise> exercises = new ArrayList<>();
            for (Row row : rows) {
                if (row.exercise == null || row.exercise.getName() == null || row.exercise.getName().isBlank()) {
                    continue;
                }
                int sets = parseInt(row.sets.getText(), 0);
                int reps = parseInt(row.reps.getText(), 0);
                double weight = parseDouble(row.weight.getText(), 0);
                double rpe = parseDouble(row.rpe.getText(), 0);
                if (sets <= 0 || reps <= 0 || weight < 0 || rpe < 0 || rpe > 10) {
                    alertSink.show(javafx.scene.control.Alert.AlertType.WARNING,
                            "alert.title.warning", "plan.schedule.invalid.data");
                    return null;
                }
                exercises.add(new PlannedWorkoutStore.PlannedExercise(
                        row.exercise.getName(), sets, reps, rpe, weight));
            }
            return new PlannedWorkoutStore.PlannedWorkout(date, nameField.getText(), focusField.getText(), exercises);
        });
        return dialog.showAndWait();
    }

    private static HBox buildRow(Row row, List<Row> rows, VBox rowBox,
                                  Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        LanguageManager lang = LanguageManager.getInstance();
        Button exerciseButton = new Button(row.exercise == null
                ? lang.getString("button.choose.exercise") : ExerciseDisplay.name(row.exercise));
        exerciseButton.getStyleClass().add("exercise-picker-button");
        exerciseButton.setPrefWidth(170);
        exerciseButton.setOnAction(e -> ExercisePickerDialog.showSingle(ownerScene, plan, alertSink)
                .ifPresent(exercise -> {
                    row.exercise = exercise;
                    exerciseButton.setText(ExerciseDisplay.name(exercise));
                }));

        TextField sets = row.sets;
        sets.setPrefWidth(45);
        TextField reps = row.reps;
        reps.setPrefWidth(45);
        TextField weight = row.weight;
        weight.setPrefWidth(55);
        TextField rpe = row.rpe;
        rpe.setPrefWidth(45);

        // 原来是 12×12 的标签，「×」放不下会显示成省略号，也无法用键盘操作；改成正常的小按钮
        Button delete = new Button("×");
        delete.getStyleClass().addAll("modern-button", "button-quiet", "button-icon");
        delete.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        delete.setTooltip(new javafx.scene.control.Tooltip(lang.getString("plan.schedule.row.remove")));
        delete.setAccessibleText(lang.getString("plan.schedule.row.remove"));
        delete.setOnAction(e -> {
            rows.remove(row);
            rowBox.getChildren().removeIf(node -> node.getUserData() == row);
        });

        javafx.scene.layout.Region spacer = new javafx.scene.layout.Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label setsLabel = new Label(lang.getString("label.sets"));
        setsLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        Label repsLabel = new Label(lang.getString("label.reps"));
        repsLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        Label weightLabel = new Label(lang.getString("label.weight"));
        weightLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        HBox box = new HBox(5,
                exerciseButton,
                setsLabel, sets,
                repsLabel, reps,
                weightLabel, weight,
                new Label("RPE"), rpe,
                spacer, delete);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setUserData(row);
        return box;
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value == null ? "" : value.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static double parseDouble(String value, double fallback) {
        try {
            return Double.parseDouble(value == null ? "" : value.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static final class Row {
        private Exercise exercise;
        private final int setsValue;
        private final int repsValue;
        private final double weightValue;
        private final double rpeValue;
        private final TextField sets;
        private final TextField reps;
        private final TextField weight;
        private final TextField rpe;

        private Row(Exercise exercise, int setsValue, int repsValue, double weightValue, double rpeValue) {
            this.exercise = exercise;
            this.setsValue = setsValue;
            this.repsValue = repsValue;
            this.weightValue = weightValue;
            this.rpeValue = rpeValue;
            this.sets = new TextField(String.valueOf(setsValue));
            this.reps = new TextField(String.valueOf(repsValue));
            this.weight = new TextField(String.valueOf(weightValue));
            this.rpe = new TextField(String.valueOf(rpeValue));
        }
    }
}
