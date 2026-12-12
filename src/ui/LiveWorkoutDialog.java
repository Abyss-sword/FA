package ui;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSet;
import model.TrainingSession;
import util.AppPreferences;
import service.PlannedWorkoutStore;
import service.WorkoutDraftStore;
import util.ExerciseDisplay;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 现场训练对话框：逐组记录 + 组间休息倒计时。
 *
 * <p>用户选择动作、填写重量/次数后点「记录一组」，自动开始休息倒计时；
 * 结束训练时把本次记录交给宿主保存（复用现有的事务保存逻辑）。
 */
public final class LiveWorkoutDialog {

    /** 现场训练结果；回退路径也必须带来源，不能静默变成自由训练。 */
    public record Result(LocalDate date, List<TrainingRecord> records, String clientId,
                         String sourceWorkoutUuid, int sourcePrescriptionRevision,
                         LocalDate sourcePlannedDate) {
        /** 兼容旧调用。 */
        public Result(LocalDate date, List<TrainingRecord> records) {
            this(date, records, java.util.UUID.randomUUID().toString(), null, 0, null);
        }
    }

    private static final String REST_SECONDS_KEY = "workout.rest.seconds";

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private final LiveWorkoutLog workoutLog = new LiveWorkoutLog();
    private final javafx.collections.ObservableList<String> logLines = FXCollections.observableArrayList();
    private final Label summaryLabel = new Label();
    private final Label timerLabel = new Label();
    private final ListView<String> logView = new ListView<>(logLines);
    private Timeline timeline;
    private int remainingSeconds;
    private int restSeconds;
    private DatePicker datePicker;
    private TextField rpeField;
    private PlannedWorkoutStore.PlannedWorkout plannedToday;
    private final application.workout.WorkoutLaunchContext launchContext;
    private final String clientId = java.util.UUID.randomUUID().toString();

    private LiveWorkoutDialog(Scene ownerScene, TrainingPlan plan, AlertSink alertSink,
                              application.workout.WorkoutLaunchContext launchContext) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
        this.launchContext = launchContext;
        this.restSeconds = AppPreferences.getInt(REST_SECONDS_KEY, 90);
    }

    /** 打开现场训练对话框（自由训练）。 */
    public static Optional<Result> show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        return show(ownerScene, plan, alertSink,
                application.workout.WorkoutLaunchContext.free(plan.getName(), LocalDate.now()));
    }

    /** 打开现场训练对话框并保留用户选中的日程来源/计划日期。 */
    public static Optional<Result> show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink,
                                        application.workout.WorkoutLaunchContext context) {
        service.ExerciseCatalog.ensureSeeded(plan);
        if (context == null) {
            context = application.workout.WorkoutLaunchContext.free(plan.getName(), LocalDate.now());
        }
        return new LiveWorkoutDialog(ownerScene, plan, alertSink, context).showDialog();
    }

    private Optional<Result> showDialog() {
        Dialog<Result> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.live.title"));
        dialog.setHeaderText(languageManager.getString("dialog.live.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox main = new VBox(14);
        main.setPadding(new Insets(20));
        main.setPrefWidth(900);
        PlannedWorkoutStore.ScheduledWorkout scheduled = launchContext.scheduledWorkout();
        plannedToday = scheduled == null ? null
                : new PlannedWorkoutStore.PlannedWorkout(scheduled.date(), scheduled.name(),
                        scheduled.focus(), scheduled.exercises());

        // 日期 + RPE
        HBox topRow = new HBox(10);
        topRow.setAlignment(Pos.CENTER_LEFT);
        datePicker = new DatePicker(launchContext.trainingDate());
        rpeField = new TextField();
        rpeField.setPromptText(languageManager.getString("label.rpe.optional"));
        rpeField.setPrefWidth(60);
        topRow.getChildren().addAll(
                new Label(languageManager.getString("label.training.date")), datePicker,
                new Label("RPE"), rpeField);

        // 动作 + 重量 + 次数 + 记录一组
        HBox inputRow = new HBox(10);
        inputRow.setAlignment(Pos.CENTER_LEFT);
        TextField weightField = new TextField();
        weightField.setPromptText(util.Units.weightUnit());
        weightField.setPrefWidth(90);
        TextField repsField = new TextField();
        repsField.setPromptText("reps");
        repsField.setPrefWidth(90);
        Button exerciseButton = new Button(languageManager.getString("button.choose.exercise"));
        exerciseButton.getStyleClass().add("exercise-picker-button");
        exerciseButton.setPrefWidth(240);
        final Exercise[] selectedExercise = {null};
        java.util.function.Consumer<Exercise> selectExercise = exercise -> {
            selectedExercise[0] = exercise;
            exerciseButton.setText(exercise == null ? languageManager.getString("button.choose.exercise")
                    : util.ExerciseDisplay.name(exercise));
        };
        exerciseButton.setOnAction(e -> ExercisePickerDialog.showSingle(ownerScene, plan, alertSink)
                .ifPresent(exercise -> {
                    selectExercise.accept(exercise);
                    prefillFields(exercise, weightField, repsField);
                }));
        Exercise draftExercise = restoreDraft(weightField, repsField);
        if (draftExercise != null) {
            selectExercise.accept(draftExercise);
        }
        if (selectedExercise[0] == null && plannedToday != null && !plannedToday.exercises().isEmpty()) {
            Exercise planned = plan.getExerciseByName(plannedToday.exercises().get(0).name());
            if (planned != null) {
                selectExercise.accept(planned);
            }
        }
        if (selectedExercise[0] == null && !plan.getExercises().isEmpty()) {
            selectExercise.accept(plan.getExercises().get(0));
        }
        Button logButton = new Button(languageManager.getString("button.live.log.set"));
        logButton.getStyleClass().addAll("modern-button", "button-success");
        logButton.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        Button undoButton = new Button(languageManager.getString("button.live.undo.last"));
        undoButton.getStyleClass().addAll("modern-button", "button-default");
        undoButton.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        inputRow.getChildren().addAll(
                fixedLabel("label.live.exercise"), exerciseButton,
                fixedLabel("label.live.weight"), weightField,
                fixedLabel("label.live.reps"), repsField,
                logButton, undoButton);
        Label planHint = new Label(plannedHintText());
        planHint.getStyleClass().add("label-info");
        planHint.setWrapText(true);

        // 休息倒计时
        HBox timerRow = new HBox(12);
        timerRow.setAlignment(Pos.CENTER_LEFT);
        timerLabel.getStyleClass().add("label-bold-13");
        ComboBox<Integer> restCombo = new ComboBox<>(FXCollections.observableArrayList(30, 60, 90, 120, 180));
        restCombo.getSelectionModel().select(Integer.valueOf(restSeconds));
        Button startTimer = new Button(languageManager.getString("button.live.start.timer"));
        startTimer.getStyleClass().addAll("modern-button", "button-primary");
        Button skipTimer = new Button(languageManager.getString("button.live.skip.timer"));
        skipTimer.getStyleClass().addAll("modern-button", "button-default");
        timerRow.getChildren().addAll(
                new Label(languageManager.getString("label.live.rest")), restCombo,
                new Label(languageManager.getString("label.live.rest.unit")), timerLabel,
                startTimer, skipTimer);

        // 已记录列表
        logView.setPrefHeight(260);
        logView.setPlaceholder(new Label(languageManager.getString("label.live.no.sets")));

        summaryLabel.getStyleClass().add("label-info");

        main.getChildren().addAll(topRow, planHint, inputRow, timerRow,
                new Label(languageManager.getString("label.live.logged.sets")), logView, summaryLabel);
        VBox.setVgrow(logView, Priority.ALWAYS);

        dialog.getDialogPane().setContent(main);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.getDialogPane().setPrefWidth(960);
        dialog.getDialogPane().setPrefHeight(600);

        // 交互
        logButton.setOnAction(e -> {
            Exercise exercise = selectedExercise[0];
            if (exercise == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.exercise");
                return;
            }
            Double weight = parseNonNegativeDouble(weightField.getText());
            Integer reps = parsePositiveInt(repsField.getText());
            if (weight == null || reps == null) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.live.invalid");
                return;
            }
            double storageWeight = util.Units.weightToStorage(weight);
            workoutLog.add(exercise, new TrainingSet(storageWeight, reps));
            refreshLogLines();
            saveDraft();
            updateSummary();
            startRestTimer();
        });

        undoButton.setOnAction(e -> {
            Exercise exercise = selectedExercise[0];
            // 按记录身份撤销选中动作的末组；日志行由剩余记录重建，不再移除「全局最后一行」。
            if (exercise == null || workoutLog.undoLast(exercise).isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.live.nothing.to.undo");
                return;
            }
            refreshLogLines();
            saveDraft();
            updateSummary();
        });

        startTimer.setOnAction(e -> startRestTimer());
        skipTimer.setOnAction(e -> stopRestTimer(true));
        restCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                restSeconds = newVal;
                AppPreferences.setInt(REST_SECONDS_KEY, restSeconds);
                if (timeline == null || timeline.getStatus() != javafx.animation.Animation.Status.RUNNING) {
                    updateTimerText();
                }
            }
        });
        updateTimerText();
        updateSummary();

        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK) {
                return null;
            }
            if (workoutLog.isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.live.empty");
                return null;
            }
            LocalDate date = datePicker.getValue() == null ? LocalDate.now() : datePicker.getValue();
            // M1-07：未填写就是未记录（0 哨兵），不再默认 8 冒充实测值
            double rpe = service.RpeRules.parseSessionOrUnrecorded(rpeField.getText());
            List<TrainingRecord> records = new ArrayList<>();
            for (Map.Entry<Exercise, List<TrainingSet>> entry : workoutLog.setsByExercise().entrySet()) {
                for (TrainingSet set : entry.getValue()) {
                    if (set.getRestSeconds() <= 0) {
                        set.setRestSeconds(restSeconds);
                    }
                }
                TrainingRecord record = new TrainingRecord(entry.getKey(), new ArrayList<>(entry.getValue()), rpe, 0);
                record.setRestSeconds(restSeconds);
                records.add(record);
            }
            return new Result(date, records, clientId, launchContext.sourceWorkoutUuid(),
                launchContext.sourcePrescriptionRevision(), launchContext.plannedDate());
        });

        dialog.setOnHidden(event -> {
            if (timeline != null) {
                timeline.stop();
            }
        });

        return dialog.showAndWait();
    }

    private Label fixedLabel(String key) {
        Label label = new Label(languageManager.getString(key));
        label.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        return label;
    }

    private String plannedHintText() {
        if (plannedToday == null || plannedToday.exercises().isEmpty()) {
            return languageManager.getString("label.live.plan.none");
        }
        StringBuilder sb = new StringBuilder();
        for (PlannedWorkoutStore.PlannedExercise exercise : plannedToday.exercises()) {
            if (sb.length() > 0) {
                sb.append("  ·  ");
            }
            sb.append(exercise.name()).append(' ').append(exercise.sets()).append('×')
                    .append(exercise.reps());
            if (exercise.weight() > 0) {
                sb.append(" @ ").append(util.Units.formatWeightCompact(exercise.weight())).append(" kg");
            }
        }
        return java.text.MessageFormat.format(
                languageManager.getString("label.live.plan.today"), sb.toString());
    }

    private Exercise restoreDraft(TextField weightField, TextField repsField) {
        List<WorkoutDraftStore.Entry> draft = WorkoutDraftStore.load();
        if (draft.isEmpty()) {
            return null;
        }
        datePicker.setValue(draft.get(0).date());
        rpeField.setText(service.RpeRules.formatOptional(draft.get(0).rpe()));
        Exercise lastExercise = null;
        for (WorkoutDraftStore.Entry entry : draft) {
            Exercise exercise = plan.getExerciseByName(entry.exercise());
            if (exercise == null) {
                exercise = new Exercise(entry.exercise(), model.MuscleGroup.OTHERS, model.ExerciseType.BODYWEIGHT);
                plan.addExercise(exercise);
            }
            workoutLog.add(exercise, new TrainingSet(entry.weight(), entry.reps()));
            lastExercise = exercise;
        }
        refreshLogLines();
        if (lastExercise != null) {
            prefillFields(lastExercise, weightField, repsField);
        }
        return lastExercise;
    }

    private void prefillFields(Exercise exercise, TextField weightField, TextField repsField) {
        if (plannedToday != null) {
            for (PlannedWorkoutStore.PlannedExercise planned : plannedToday.exercises()) {
                if (planned.name().equalsIgnoreCase(exercise.getName())) {
                    if (planned.weight() > 0) {
                        weightField.setText(util.Units.formatWeightCompact(
                                util.Units.weightToDisplay(planned.weight())));
                    }
                    repsField.setText(String.valueOf(planned.reps()));
                    return;
                }
            }
        }
        TrainingSession latest = null;
        TrainingRecord latestRecord = null;
        for (TrainingSession session : plan.getSessions()) {
            for (TrainingRecord record : session.getRecords()) {
                if (record.getExercise().getName().equalsIgnoreCase(exercise.getName())
                        && (latest == null || session.getDate().isAfter(latest.getDate()))) {
                    latest = session;
                    latestRecord = record;
                }
            }
        }
        if (latestRecord != null && !latestRecord.getSets().isEmpty()) {
            TrainingSet first = latestRecord.getSets().get(0);
            if (first.getWeight() > 0) {
                weightField.setText(util.Units.formatWeightCompact(
                        util.Units.weightToDisplay(first.getWeight())));
            }
            repsField.setText(String.valueOf(first.getReps()));
        }
    }

    private void saveDraft() {
        LocalDate date = datePicker.getValue() == null ? LocalDate.now() : datePicker.getValue();
        double rpe = service.RpeRules.parseSessionOrUnrecorded(rpeField.getText());
        List<WorkoutDraftStore.Entry> entries = new ArrayList<>();
        for (LiveWorkoutLog.Entry entry : workoutLog.entries()) {
            entries.add(new WorkoutDraftStore.Entry(date, entry.exercise().getName(),
                    entry.set().getWeight(), entry.set().getReps(), rpe));
        }
        WorkoutDraftStore.save(entries);
    }

    private javafx.scene.control.ListCell<Exercise> exerciseCell() {
        return new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(Exercise item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : ExerciseDisplay.name(item));
            }
        };
    }

    private void updateSummary() {
        StringBuilder summary = new StringBuilder(java.text.MessageFormat.format(
                languageManager.getString("label.live.summary"),
                workoutLog.exerciseCount(), workoutLog.setCount(),
                util.Units.formatVolume(workoutLog.totalVolume())));
        if (plannedToday != null && !plannedToday.exercises().isEmpty()) {
            java.util.Map<String, Integer> plannedByName = new java.util.LinkedHashMap<>();
            int plannedSets = 0;
            for (PlannedWorkoutStore.PlannedExercise exercise : plannedToday.exercises()) {
                plannedSets += exercise.sets();
                plannedByName.merge(exercise.name().toLowerCase(java.util.Locale.ROOT),
                        exercise.sets(), Integer::sum);
            }
            int plannedCompleted = 0;
            int extraSets = 0;
            for (Map.Entry<Exercise, List<TrainingSet>> entry : workoutLog.setsByExercise().entrySet()) {
                int actualSets = entry.getValue().size();
                Integer target = plannedByName.remove(entry.getKey().getName().toLowerCase(java.util.Locale.ROOT));
                if (target == null) {
                    extraSets += actualSets;
                } else {
                    plannedCompleted += Math.min(actualSets, target);
                    extraSets += Math.max(0, actualSets - target);
                }
            }
            int percent = plannedSets <= 0 ? 0
                    : (int) Math.min(100, Math.round(plannedCompleted * 100.0 / plannedSets));
            summary.append("  ·  ").append(java.text.MessageFormat.format(
                    languageManager.getString("label.live.summary.plan"),
                    percent, plannedCompleted, plannedSets, extraSets));
        }
        summaryLabel.setText(summary.toString());
    }

    /** 日志行完全由 workoutLog 推导：追加或撤销后统一重建，避免数据与显示两份状态漂移。 */
    private void refreshLogLines() {
        List<String> lines = new ArrayList<>();
        for (LiveWorkoutLog.Entry entry : workoutLog.entries()) {
            lines.add(formatLogLine(entry));
        }
        logLines.setAll(lines);
        if (!logLines.isEmpty()) {
            logView.scrollTo(logLines.size() - 1);
        }
    }

    private String formatLogLine(LiveWorkoutLog.Entry entry) {
        return String.format(languageManager.getString("label.live.log.line"),
                ExerciseDisplay.name(entry.exercise()),
                workoutLog.ordinalOf(entry),
                util.Units.formatWeightCompact(util.Units.weightToDisplay(entry.set().getWeight())),
                entry.set().getReps());
    }

    private void startRestTimer() {
        stopRestTimer(false);
        remainingSeconds = restSeconds;
        updateTimerText();
        timeline = new Timeline(new KeyFrame(Duration.seconds(1), event -> {
            remainingSeconds--;
            if (remainingSeconds <= 0) {
                stopRestTimer(false);
                remainingSeconds = 0;
                updateTimerText();
                timerLabel.setText(languageManager.getString("live.timer.done"));
                try {
                    java.awt.Toolkit.getDefaultToolkit().beep();
                } catch (Exception ignored) {
                    // 无桌面音频时忽略
                }
                return;
            }
            updateTimerText();
        }));
        timeline.setCycleCount(Timeline.INDEFINITE);
        timeline.play();
    }

    private void stopRestTimer(boolean resetLabel) {
        if (timeline != null) {
            timeline.stop();
            timeline = null;
        }
        if (resetLabel) {
            updateTimerText();
        }
    }

    private void updateTimerText() {
        timerLabel.setText(String.format("%02d:%02d", remainingSeconds / 60, remainingSeconds % 60));
    }

    private Double parseNonNegativeDouble(String text) {
        try {
            double value = Double.parseDouble(text.trim());
            return value >= 0 ? value : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Integer parsePositiveInt(String text) {
        try {
            int value = Integer.parseInt(text.trim());
            return value > 0 ? value : null;
        } catch (Exception e) {
            return null;
        }
    }
}
