package ui.coach;

import application.ProposalService;
import application.ProposalService.ApplyOutcome;
import application.ProposalService.ExerciseChoice;
import application.ProposalService.ProposalView;
import application.ProposalService.WorkoutChoice;
import application.adaptive.AdaptivePolicy;
import application.adaptive.DecisionEvent;
import application.adaptive.GoalState;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import storage.ProposalStorage;
import ui.components.ConfirmDialog;
import ui.components.EmptyState;
import ui.components.SectionHeader;
import ui.design.ThemeTokens;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import util.SimpleJson;
import java.util.function.Supplier;

/**
 * 专业建议与提案：日程 → 动作 → 目标重量 → 前后对照 → 生成/确认/拒绝/反向提案。
 *
 * <p>当前重量、revision、日程/动作都来自 ProposalService 的只读视图，不允许用户手输内部 ID。
 * 应用结果以 {@link ApplyOutcome#status()} 为准：只有 APPLIED 才是本次真正写入。</p>
 */
final class AdaptiveProposalSection {

    interface Host {
        void evaluateGoal();

        void selectLatestProposable();

        void refresh();

        /** 创建提案；失败抛 RuntimeException（错误 message 可能含稳定 reasonCode）。 */
        void createProposal(String workoutUuid, String exerciseName, double toWeightKg);

        ApplyOutcome applyProposal(String proposalId);

        void rejectProposal(String proposalId);

        void createReversal();

        void showInfo(String message);

        void showSuccess(String message);

        void showError(String message);
    }

    private final Host host;
    private final Supplier<Scene> ownerScene;
    private final ProposalStorage proposalStorage = new ProposalStorage();
    private final VBox card = AdaptiveCards.card("adaptive-proposal-card");
    private final SectionHeader header = new SectionHeader("");
    private final VBox body = new VBox(ThemeTokens.Spacing.MD);

    private String decisionKey = "";
    private String selectedWorkoutUuid;
    private String selectedExerciseName;
    private String targetText;
    private boolean targetEdited;

    AdaptiveProposalSection(Host host, Supplier<Scene> ownerScene) {
        this.host = host;
        this.ownerScene = ownerScene;
        header.setTitle(AdaptiveCards.text("adaptive.proposal.card"));
        card.getChildren().addAll(header, body);
    }

    Node getView() {
        return card;
    }

    void render(DecisionEvent selected, GoalState goal, AdaptivePolicy policy,
                List<WorkoutChoice> workouts, List<ProposalView> proposals) {
        header.setTitle(AdaptiveCards.text("adaptive.proposal.card"));
        body.getChildren().clear();
        if (selected == null) {
            body.getChildren().add(empty("adaptive.proposal.empty",
                    "adaptive.decisions.selectHint", null, null));
            return;
        }
        String key = selected.id() + "@" + (goal == null ? 0 : goal.revision());
        if (!key.equals(decisionKey)) {
            decisionKey = key;
            selectedWorkoutUuid = null;
            selectedExerciseName = null;
            targetText = null;
            targetEdited = false;
        }
        if (goal == null) {
            body.getChildren().add(empty("adaptive.proposal.noGoal",
                    "adaptive.decisions.noGoal", null, () -> { }));
            return;
        }
        if (!"PROPOSE_CHANGE".equals(selected.action())) {
            body.getChildren().add(empty("adaptive.proposal.notProposable",
                    "adaptive.proposal.notProposable.desc",
                    "adaptive.proposal.selectDecision", this::selectProposable));
            return;
        }
        if (AdaptiveDecisionSection.expired(selected)) {
            body.getChildren().add(empty("adaptive.proposal.expired",
                    "adaptive.proposal.expired.desc", "adaptive.progress.evaluate",
                    host::evaluateGoal));
            return;
        }
        Integer basisRevision = selected.basis().goalRevision();
        if (basisRevision != null && basisRevision != goal.revision()) {
            Button evaluate = button("adaptive.progress.evaluate", "button-primary", host::evaluateGoal);
            EmptyState stale = new EmptyState(AdaptiveCards.text("adaptive.proposal.stale"),
                    AdaptiveCards.text("adaptive.proposal.stale.desc", goal.revision(), basisRevision),
                    evaluate);
            stale.getStyleClass().add("adaptive-empty-compact");
            body.getChildren().add(stale);
            return;
        }
        List<ProposalView> safeProposals = proposals == null ? List.of() : proposals;
        ProposalView latest = safeProposals.isEmpty() ? null : safeProposals.get(0);
        if (latest == null) {
            renderCreationForm(selected, policy, workouts, true);
            return;
        }
        renderProposalSummary(latest, workouts);
        boolean awaiting = ProposalStorageState.AWAITING.equals(latest.state());
        boolean applied = ProposalStorageState.APPLIED.equals(latest.state());
        boolean reversal = ProposalService.ORIGIN_REVERSAL.equals(originOf(latest));
        if (awaiting) {
            if (reversal) {
                body.getChildren().add(AdaptiveCards.note(
                        AdaptiveCards.text("adaptive.proposal.reversal.pending.desc")));
            }
            Button apply = button("adaptive.proposal.confirm", "button-primary",
                    () -> apply(latest, workouts));
            apply.setId("adaptive-proposal-apply");
            Button reject = button("adaptive.proposal.reject", "button-danger",
                    () -> reject(latest));
            reject.setId("adaptive-proposal-reject");
            body.getChildren().add(AdaptiveCards.line(apply, reject, AdaptiveCards.spacer()));
        } else if (applied) {
            if (reversal) {
                body.getChildren().add(AdaptiveCards.note(
                        AdaptiveCards.text("adaptive.proposal.reversal.applied")));
            } else {
                Button reversalButton = button("adaptive.proposal.reversal", "button-default",
                        this::createReversal);
                reversalButton.setId("adaptive-proposal-reversal");
                body.getChildren().add(AdaptiveCards.line(reversalButton, AdaptiveCards.spacer()));
                body.getChildren().add(AdaptiveCards.note(
                        AdaptiveCards.text("adaptive.proposal.reversal.note")));
            }
        } else {
            body.getChildren().add(AdaptiveCards.note(
                    AdaptiveCards.text("adaptive.proposal.state") + " "
                            + AdaptiveCards.proposalState(latest.state())));
            renderCreationForm(selected, policy, workouts, false);
        }
    }

    // ------------------------------------------------------------------
    // 提案摘要 / 状态
    // ------------------------------------------------------------------

    private void renderProposalSummary(ProposalView proposal, List<WorkoutChoice> workouts) {
        FlowPane badges = AdaptiveCards.chipRow();
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.proposalState(proposal.state()), stateTone(proposal.state())));
        String origin = originOf(proposal);
        if (origin != null && !origin.isBlank()) {
            badges.getChildren().add(AdaptiveCards.badge(AdaptiveCards.origin(origin),
                    "REVERSAL".equals(origin) ? AdaptiveCards.Tone.WARNING : AdaptiveCards.Tone.INFO));
        }
        body.getChildren().add(badges);

        ProposalService.ScheduleAdjustment payload = proposal.payload();
        if (payload == null) {
            body.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.proposal.stale")));
            return;
        }
        GridPane grid = AdaptiveCards.keyValueGrid();
        int row = 0;
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.workout"),
                workoutLabel(payload.workoutUuid(), workouts));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.exercise"),
                payload.exerciseName());
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.compare"),
                AdaptiveCards.text("adaptive.proposal.compare.line",
                        AdaptiveCards.number(payload.fromWeightKg()),
                        AdaptiveCards.number(payload.toWeightKg()), AdaptiveCards.unit("kg")));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.delta"),
                deltaText(payload.fromWeightKg(), payload.toWeightKg()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.revision"),
                AdaptiveCards.text("adaptive.proposal.revisionValue", payload.expectedRevision()));
        body.getChildren().add(grid);
    }

    private void renderCreationForm(DecisionEvent selected, AdaptivePolicy policy,
                                    List<WorkoutChoice> workouts, boolean showEmptyState) {
        if (workouts == null || workouts.isEmpty()) {
            Button refresh = button("adaptive.proposal.refreshSchedule", "button-default", host::refresh);
            refresh.setId("adaptive-proposal-refresh-workouts");
            EmptyState empty = new EmptyState(AdaptiveCards.text("adaptive.proposal.workout.empty"),
                    AdaptiveCards.text("adaptive.proposal.workout.empty.desc"), refresh);
            empty.getStyleClass().add("adaptive-empty-compact");
            body.getChildren().add(empty);
            return;
        }
        Map<String, Object> suggestion = loadSuggestion(selected);
        if (suggestion == null || !"ACTIONABLE".equals(
                SimpleJson.string(suggestion, "status"))) {
            body.getChildren().add(AdaptiveCards.note(
                    AdaptiveCards.text("adaptive.proposal.engineMissing")));
            return;
        }
        String suggestedWorkout = SimpleJson.string(suggestion, "workoutUuid");
        String suggestedExercise = SimpleJson.string(suggestion, "exerciseName");
        WorkoutChoice boundWorkout = workoutByUuid(workouts, suggestedWorkout);
        if (boundWorkout == null) {
            body.getChildren().add(AdaptiveCards.note(
                    AdaptiveCards.text("adaptive.proposal.engineScheduleMissing")));
            return;
        }
        workouts = List.of(boundWorkout);
        selectedWorkoutUuid = boundWorkout.workoutUuid();
        selectedExerciseName = suggestedExercise;
        if (targetText == null || !targetEdited) {
            targetText = AdaptiveCards.number(SimpleJson.number(
                    suggestion, "suggestedToWeightKg", 0));
        }
        WorkoutChoice workout = workoutByUuid(workouts, selectedWorkoutUuid);
        if (workout == null) {
            workout = workouts.get(0);
            selectedWorkoutUuid = workout.workoutUuid();
            selectedExerciseName = null;
            targetText = null;
            targetEdited = false;
        }
        ExerciseChoice exercise = exerciseByName(workout.exercises(), selectedExerciseName);
        if (exercise == null && !workout.exercises().isEmpty()) {
            exercise = workout.exercises().get(0);
            selectedExerciseName = exercise.exerciseName();
            if (!targetEdited) {
                targetText = AdaptiveCards.number(exercise.currentWeightKg());
            }
        }
        if (exercise == null) {
            body.getChildren().add(empty("adaptive.proposal.exercise.empty",
                    "adaptive.proposal.exercise.empty.desc", "adaptive.proposal.refreshSchedule",
                    host::refresh));
            return;
        }

        Label workoutError = AdaptiveCards.errorLabel();
        Label exerciseError = AdaptiveCards.errorLabel();
        Label weightError = AdaptiveCards.errorLabel();

        ComboBox<WorkoutChoice> workoutBox = new ComboBox<>();
        workoutBox.setId("adaptive-proposal-workout");
        workoutBox.setMaxWidth(Double.MAX_VALUE);
        workoutBox.getItems().setAll(workouts);
        workoutBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(WorkoutChoice choice) {
                return choice == null ? "" : AdaptiveCards.date(choice.date()) + " · " + choice.name();
            }

            @Override
            public WorkoutChoice fromString(String value) {
                return null;
            }
        });
        workoutBox.setValue(workout);
        final WorkoutChoice[] workoutRef = {workout};
        final ExerciseChoice[] exerciseRef = {exercise};
        ComboBox<ExerciseChoice> exerciseBox = new ComboBox<>();
        exerciseBox.setId("adaptive-proposal-exercise");
        exerciseBox.setMaxWidth(Double.MAX_VALUE);
        exerciseBox.getItems().setAll(workout.exercises());
        exerciseBox.setConverter(new StringConverter<>() {
            @Override
            public String toString(ExerciseChoice choice) {
                return choice == null ? "" : AdaptiveCards.text("adaptive.proposal.exercise.item",
                        choice.exerciseName(), AdaptiveCards.amount(choice.currentWeightKg(), "kg"),
                        choice.plannedSets(), choice.reps());
            }

            @Override
            public ExerciseChoice fromString(String value) {
                return null;
            }
        });
        exerciseBox.setValue(exercise);

        Label currentWeight = AdaptiveCards.kvValue(
                AdaptiveCards.amount(exerciseRef[0].currentWeightKg(), "kg"));
        currentWeight.getStyleClass().add("adaptive-current-weight");
        TextField target = new TextField(targetText == null
                ? AdaptiveCards.number(exerciseRef[0].currentWeightKg()) : targetText);
        target.setId("adaptive-proposal-target");
        target.setMaxWidth(Double.MAX_VALUE);
        Label targetUnit = AdaptiveCards.chip(AdaptiveCards.unit("kg"));
        HBox targetLine = AdaptiveCards.line(target, targetUnit);
        HBox.setHgrow(target, Priority.ALWAYS);
        Label comparison = AdaptiveCards.kvValue("");
        comparison.getStyleClass().add("adaptive-comparison");
        comparison.setId("adaptive-proposal-comparison");
        Label delta = AdaptiveCards.kvValue("");
        delta.getStyleClass().add("adaptive-comparison");
        delta.setId("adaptive-proposal-delta");
        Label revision = AdaptiveCards.chip(
                AdaptiveCards.text("adaptive.proposal.revisionValue", workout.revision()));
        refreshComparison(comparison, delta, exerciseRef[0], target.getText());

        target.textProperty().addListener((obs, oldValue, newValue) -> {
            targetText = newValue;
            targetEdited = true;
            AdaptiveCards.clearInvalid(target, weightError);
            refreshComparison(comparison, delta, exerciseRef[0], newValue);
        });
        workoutBox.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (newValue == null) {
                return;
            }
            workoutRef[0] = newValue;
            selectedWorkoutUuid = newValue.workoutUuid();
            selectedExerciseName = newValue.exercises().isEmpty()
                    ? null : newValue.exercises().get(0).exerciseName();
            targetEdited = false;
            targetText = newValue.exercises().isEmpty() ? null
                    : AdaptiveCards.number(newValue.exercises().get(0).currentWeightKg());
            revision.setText(AdaptiveCards.text("adaptive.proposal.revisionValue", newValue.revision()));
            AdaptiveCards.clearInvalid(workoutBox, workoutError);
            exerciseBox.getItems().setAll(newValue.exercises());
            if (!newValue.exercises().isEmpty()) {
                exerciseBox.setValue(newValue.exercises().get(0));
            } else {
                exerciseRef[0] = null;
                currentWeight.setText("—");
                target.setText("");
                comparison.setText("—");
                delta.setText("—");
            }
        });
        exerciseBox.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (newValue == null) {
                return;
            }
            selectedExerciseName = newValue.exerciseName();
            exerciseRef[0] = newValue;
            targetText = AdaptiveCards.number(newValue.currentWeightKg());
            target.setText(targetText);
            targetEdited = false;
            currentWeight.setText(AdaptiveCards.amount(newValue.currentWeightKg(), "kg"));
            AdaptiveCards.clearInvalid(exerciseBox, exerciseError);
            refreshComparison(comparison, delta, newValue, target.getText());
        });

        GridPane grid = AdaptiveCards.keyValueGrid();
        int row = 0;
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.workout"), workoutBox);
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.exercise"), exerciseBox);
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.currentWeight"),
                currentWeight);
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.targetWeight"),
                targetLine);
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.compare"),
                comparison);
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.delta"), delta);
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.proposal.revision"), revision);
        body.getChildren().add(grid);
        body.getChildren().addAll(workoutError, exerciseError, weightError);
        if (policy != null) {
            body.getChildren().add(AdaptiveCards.note(AdaptiveCards.text(
                    "adaptive.proposal.policyLimit", AdaptiveCards.percent(policy.maxChangePerCycle()))));
        }
        body.getChildren().add(AdaptiveCards.note(AdaptiveCards.text(
                "adaptive.proposal.engineBinding",
                SimpleJson.string(suggestion, "exerciseName"),
                AdaptiveCards.number(SimpleJson.number(suggestion, "suggestedToWeightKg", 0)),
                AdaptiveCards.number(SimpleJson.number(suggestion, "allowedMinWeightKg", 0)),
                AdaptiveCards.number(SimpleJson.number(suggestion, "allowedMaxWeightKg", 0)))));
        exerciseBox.setDisable(true);
        workoutBox.setDisable(true);
        body.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.proposal.create.hint")));
        Button create = button("adaptive.proposal.create", "button-primary",
                () -> create(selected, workoutBox, exerciseBox, target, weightError));
        create.setId("adaptive-proposal-create");
        body.getChildren().add(AdaptiveCards.line(create, AdaptiveCards.spacer()));
        if (showEmptyState) {
            Button start = button("adaptive.proposal.start", "button-default", workoutBox::requestFocus);
            EmptyState empty = new EmptyState(AdaptiveCards.text("adaptive.proposal.noProposal"),
                    AdaptiveCards.text("adaptive.proposal.noProposal.desc"), start);
            empty.getStyleClass().add("adaptive-empty-compact");
            body.getChildren().add(0, empty);
        }
    }

    private void refreshComparison(Label comparison, Label delta,
                                   ExerciseChoice exercise, String targetValue) {
        if (exercise == null) {
            comparison.setText("—");
            delta.setText("—");
            return;
        }
        comparison.setText(AdaptiveCards.text("adaptive.proposal.compare.line",
                AdaptiveCards.number(exercise.currentWeightKg()),
                blankToDash(targetValue), AdaptiveCards.unit("kg")));
        Double parsed = parse(targetValue);
        if (parsed == null) {
            delta.setText("—");
            return;
        }
        double change = parsed - exercise.currentWeightKg();
        String percent = exercise.currentWeightKg() > 0
                ? AdaptiveCards.signedPercent(change / exercise.currentWeightKg()) : "—";
        delta.setText(AdaptiveCards.text("adaptive.proposal.compare.delta",
                (change > 0 ? "+" : "") + AdaptiveCards.number(change),
                AdaptiveCards.unit("kg"), percent));
    }

    // ------------------------------------------------------------------
    // 动作
    // ------------------------------------------------------------------

    private void create(DecisionEvent selected, ComboBox<WorkoutChoice> workoutBox,
                        ComboBox<ExerciseChoice> exerciseBox, TextField target, Label weightError) {
        AdaptiveCards.clearError(weightError);
        WorkoutChoice workout = workoutBox.getValue();
        ExerciseChoice exercise = exerciseBox.getValue();
        if (workout == null || exercise == null) {
            AdaptiveCards.showError(weightError, AdaptiveCards.text("adaptive.proposal.invalid.exercise"));
            return;
        }
        Double parsed = parse(target.getText());
        if (parsed == null || parsed <= 0 || !Double.isFinite(parsed)) {
            AdaptiveCards.markInvalid(target, weightError,
                    AdaptiveCards.text("adaptive.proposal.invalid.weight"));
            return;
        }
        if (Math.abs(parsed - exercise.currentWeightKg()) < 1e-9) {
            AdaptiveCards.markInvalid(target, weightError,
                    AdaptiveCards.text("adaptive.proposal.invalid.same"));
            return;
        }
        String direction = selected.basis().suggestedDirection();
        boolean mismatch = ("UP".equals(direction) && parsed < exercise.currentWeightKg())
                || ("DOWN".equals(direction) && parsed > exercise.currentWeightKg());
        if (mismatch) {
            AdaptiveCards.markInvalid(target, weightError,
                    AdaptiveCards.text("adaptive.proposal.invalid.direction",
                            AdaptiveCards.direction(direction)));
            return;
        }
        try {
            host.createProposal(workout.workoutUuid(), exercise.exerciseName(), parsed);
            host.showSuccess(AdaptiveCards.text("adaptive.proposal.created"));
        } catch (RuntimeException failure) {
            String message = failure.getMessage() == null ? "" : failure.getMessage();
            String localized = localizeRejection(message);
            AdaptiveCards.showError(weightError, localized);
            host.showError(localized);
        }
    }

    private void apply(ProposalView proposal, List<WorkoutChoice> workouts) {
        ProposalService.ScheduleAdjustment payload = proposal.payload();
        if (payload == null) {
            host.showError(AdaptiveCards.text("adaptive.proposal.apply.failed"));
            return;
        }
        String workout = workoutLabel(payload.workoutUuid(), workouts);
        String body = AdaptiveCards.text("adaptive.proposal.confirm.body", workout,
                payload.exerciseName(), AdaptiveCards.number(payload.fromWeightKg()),
                AdaptiveCards.number(payload.toWeightKg()));
        if (!ConfirmDialog.show(ownerScene.get(),
                AdaptiveCards.text("adaptive.proposal.confirm.title"), body,
                AdaptiveCards.text("adaptive.proposal.confirm.accept"),
                AdaptiveCards.text("button.cancel"))) {
            return;
        }
        try {
            ApplyOutcome outcome = host.applyProposal(proposal.id());
            switch (outcome.status()) {
                case APPLIED -> host.showSuccess(AdaptiveCards.text("adaptive.proposal.apply.applied"));
                case ALREADY_APPLIED -> host.showInfo(AdaptiveCards.text("adaptive.proposal.apply.already"));
                case CONFLICT -> host.showError(AdaptiveCards.text("adaptive.proposal.apply.conflict"));
                case NOT_FOUND -> host.showError(AdaptiveCards.text("adaptive.proposal.apply.notFound"));
                case REJECTED -> host.showError(AdaptiveCards.text("adaptive.proposal.apply.rejected"));
                case FAILED -> host.showError(AdaptiveCards.text("adaptive.proposal.apply.failed"));
            }
        } catch (RuntimeException failure) {
            host.showError(AdaptiveCards.text("adaptive.proposal.apply.failed") + " "
                    + (failure.getMessage() == null ? "" : failure.getMessage()));
        }
    }

    private void reject(ProposalView proposal) {
        if (!ConfirmDialog.show(ownerScene.get(),
                AdaptiveCards.text("adaptive.proposal.reject.confirm.title"),
                AdaptiveCards.text("adaptive.proposal.reject.confirm.body"),
                AdaptiveCards.text("adaptive.proposal.reject.confirm.accept"),
                AdaptiveCards.text("button.cancel"))) {
            return;
        }
        try {
            host.rejectProposal(proposal.id());
            host.showInfo(AdaptiveCards.text("adaptive.proposal.rejected"));
        } catch (RuntimeException failure) {
            host.showError(AdaptiveCards.text("adaptive.proposal.apply.failed") + " "
                    + (failure.getMessage() == null ? "" : failure.getMessage()));
        }
    }

    private void createReversal() {
        try {
            host.createReversal();
            host.showInfo(AdaptiveCards.text("adaptive.proposal.reversal.created"));
        } catch (RuntimeException failure) {
            host.showError(AdaptiveCards.text("adaptive.proposal.apply.failed") + " "
                    + (failure.getMessage() == null ? "" : failure.getMessage()));
        }
    }

    private void selectProposable() {
        host.selectLatestProposable();
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private Button button(String key, String variant, Runnable action) {
        Button button = new Button(AdaptiveCards.text(key));
        button.getStyleClass().setAll("modern-button", variant);
        button.setMinWidth(90);
        button.setOnAction(event -> {
            try {
                action.run();
            } catch (RuntimeException failure) {
                host.showError(failure.getMessage() == null ? "" : failure.getMessage());
            }
        });
        return button;
    }

    private EmptyState empty(String titleKey, String descriptionKey, String actionKey, Runnable action) {
        EmptyState empty;
        if (actionKey != null && action != null) {
            Button button = button(actionKey, "button-primary", action);
            empty = new EmptyState(AdaptiveCards.text(titleKey), AdaptiveCards.text(descriptionKey), button);
        } else {
            empty = new EmptyState(AdaptiveCards.text(titleKey), AdaptiveCards.text(descriptionKey));
        }
        empty.getStyleClass().add("adaptive-empty-compact");
        return empty;
    }

    private static String workoutLabel(String uuid, List<WorkoutChoice> workouts) {
        if (workouts != null) {
            for (WorkoutChoice choice : workouts) {
                if (choice.workoutUuid().equals(uuid)) {
                    return AdaptiveCards.date(choice.date()) + " · " + choice.name();
                }
            }
        }
        return "—";
    }

    private static WorkoutChoice workoutByUuid(List<WorkoutChoice> workouts, String uuid) {
        if (uuid == null) {
            return null;
        }
        for (WorkoutChoice choice : workouts) {
            if (uuid.equals(choice.workoutUuid())) {
                return choice;
            }
        }
        return null;
    }

    private static ExerciseChoice exerciseByName(List<ExerciseChoice> exercises, String name) {
        if (name == null) {
            return null;
        }
        for (ExerciseChoice choice : exercises) {
            if (name.equals(choice.exerciseName())) {
                return choice;
            }
        }
        return null;
    }

    private static String deltaText(double from, double to) {
        double change = to - from;
        String percent = from > 0 ? AdaptiveCards.signedPercent(change / from) : "—";
        return AdaptiveCards.text("adaptive.proposal.compare.delta",
                (change > 0 ? "+" : "") + AdaptiveCards.number(change),
                AdaptiveCards.unit("kg"), percent);
    }

    private static Double parse(String text) {
        try {
            String value = text == null ? "" : text.trim().replace(',', '.');
            return value.isBlank() ? null : Double.parseDouble(value);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static String blankToDash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    private static AdaptiveCards.Tone stateTone(String state) {
        return switch (state == null ? "" : state) {
            case ProposalStorageState.AWAITING -> AdaptiveCards.Tone.WARNING;
            case ProposalStorageState.APPLIED -> AdaptiveCards.Tone.SUCCESS;
            case ProposalStorageState.CONFLICT -> AdaptiveCards.Tone.DANGER;
            case ProposalStorageState.REJECTED -> AdaptiveCards.Tone.NEUTRAL;
            default -> AdaptiveCards.Tone.NEUTRAL;
        };
    }

    /** ProposalView 不携带归属（契约保持形状不变）；来源从提案存储只读补查。 */
    private String originOf(ProposalView proposal) {
        if (proposal == null || proposal.id() == null) {
            return "";
        }
        try {
            return proposalStorage.find(proposal.id()).map(ProposalStorage.StoredProposal::origin).orElse("");
        } catch (RuntimeException failure) {
            return "";
        }
    }

    private static String localizeRejection(String message) {
        if (message == null || message.isBlank()) {
            return AdaptiveCards.text("adaptive.proposal.reject.UNKNOWN");
        }
        int start = message.indexOf('[');
        int end = message.indexOf(']', start + 1);
        if (start >= 0 && end > start) {
            String code = message.substring(start + 1, end).trim();
            String key = "adaptive.proposal.reject." + code;
            String value = AdaptiveCards.textOr(key, "");
            if (!value.isBlank()) {
                return value;
            }
        }
        return message;
    }

    private static final class ProposalStorageState {
        static final String AWAITING = "AWAITING_CONFIRMATION";
        static final String APPLIED = "APPLIED";
        static final String CONFLICT = "CONFLICT";
        static final String REJECTED = "REJECTED";

        private ProposalStorageState() {
        }
    }

    private static Map<String, Object> loadSuggestion(DecisionEvent event) {
        try {
            Object raw = SimpleJson.asObject(SimpleJson.parse(event.proposedChangeJson()))
                    .get("loadSuggestion");
            return raw instanceof Map<?, ?> ? SimpleJson.asObject(raw) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}