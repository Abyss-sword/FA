package ui.coach;

import application.adaptive.GoalProgress;
import application.adaptive.GoalState;
import application.adaptive.PersonalBaseline;
import application.analysis.core.GoalMetricCatalog;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import storage.Database;
import ui.components.EmptyState;
import ui.components.MetricCard;
import ui.components.SectionHeader;
import ui.design.ThemeTokens;
import ui.motion.Motion;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 目标工作区：目标编辑、目标进度与评估入口。
 *
 * <p>指标只能从 {@link GoalMetricCatalog} 选择，单位由目录决定，方向按指标允许集约束；
 * 数据不足时显示“数据不足”而不是 0。所有错误就地显示在字段下方。</p>
 */
final class AdaptiveGoalWorkspace {

    /** 面板回调：服务调用与刷新由面板统一处理，本类只负责表单与展示。 */
    interface Host {
        void evaluateGoal();

        void generateBaseline();

        /** @return false 表示保存被服务拒绝（面板已提示），表单保留用户输入。 */
        boolean saveGoal(GoalState goal);

        List<model.Exercise> planExercises();
    }

    private static final List<String> GOAL_TYPES = List.of(
            GoalMetricCatalog.GOAL_STRENGTH, GoalMetricCatalog.GOAL_HYPERTROPHY,
            GoalMetricCatalog.GOAL_FAT_LOSS, GoalMetricCatalog.GOAL_RECOVERY,
            GoalMetricCatalog.GOAL_CONSISTENCY);

    private static final List<String> DIRECTIONS = List.of(
            GoalState.DIRECTION_UP, GoalState.DIRECTION_DOWN, GoalState.DIRECTION_MAINTAIN);

    /** 类型下拉项：code 用于持久化，label 随语言刷新。 */
    private record TypeChoice(String code, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    /** 指标下拉项：显示标签 + 单位，用户不需要手输 metricId。 */
    private record MetricChoice(GoalMetricCatalog.MetricOption option, String label) {
        @Override
        public String toString() {
            String unit = AdaptiveCards.unit(option.unit());
            return unit.isBlank() ? label : label + " · " + unit;
        }
    }

    private record DirectionChoice(String code, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private record ScopeChoice(String key, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private final Host host;
    private final VBox card = AdaptiveCards.card("adaptive-goal-card");
    private final SectionHeader header = new SectionHeader("");
    private final VBox summary = new VBox(ThemeTokens.Spacing.SM);
    private final VBox progressBox = new VBox(ThemeTokens.Spacing.MD);
    private final TitledPane editor;

    private final ComboBox<TypeChoice> goalType = new ComboBox<>();
    private final ComboBox<MetricChoice> metric = new ComboBox<>();
    private final ComboBox<DirectionChoice> direction = new ComboBox<>();
    private final ComboBox<ScopeChoice> scope = new ComboBox<>();
    private final TextField valueField = new TextField();
    private final TextField rangeLowField = new TextField();
    private final TextField rangeHighField = new TextField();
    private final TextField minChangeField = new TextField();
    private final TextField horizonField = new TextField();
    private final Label unitValue = new Label("—");
    private final Label generalError = AdaptiveCards.errorLabel();
    private final Label metricError = AdaptiveCards.errorLabel();
    private final Label directionError = AdaptiveCards.errorLabel();
    private final Label scopeError = AdaptiveCards.errorLabel();
    private final Label valueError = AdaptiveCards.errorLabel();
    private final Label rangeError = AdaptiveCards.errorLabel();
    private final Label minChangeError = AdaptiveCards.errorLabel();
    private final Label horizonError = AdaptiveCards.errorLabel();
    private final VBox valueBox;
    private final VBox rangeBox;
    private final Button saveButton = new Button();
    private final Button evaluateButton = new Button();
    private final Button baselineButton = new Button();
    private final Label formHint = AdaptiveCards.note("");
    private final Map<Label, String> keyedLabels = new LinkedHashMap<>();

    private boolean rebuilding;
    private boolean editorInitialized;
    private String appliedGoalKey;
    private GoalState goal;

    AdaptiveGoalWorkspace(Host host) {
        this.host = host;
        card.getChildren().addAll(header, summary, progressBox);
        header.setTitle(AdaptiveCards.text("adaptive.goal.card"));

        goalType.setMaxWidth(Double.MAX_VALUE);
        goalType.setId("adaptive-goal-type");
        metric.setMaxWidth(Double.MAX_VALUE);
        metric.setId("adaptive-goal-metric");
        direction.setMaxWidth(Double.MAX_VALUE);
        direction.setId("adaptive-goal-direction");
        scope.setMaxWidth(Double.MAX_VALUE);
        scope.setId("adaptive-goal-scope");
        valueField.setId("adaptive-goal-value");
        rangeLowField.setId("adaptive-goal-range-low");
        rangeHighField.setId("adaptive-goal-range-high");
        minChangeField.setId("adaptive-goal-min-change");
        horizonField.setId("adaptive-goal-horizon");

        valueBox = field("adaptive.goal.value", valueField, valueError);
        rangeBox = rangeField();

        GridPane grid = new GridPane();
        grid.setHgap(ThemeTokens.Spacing.MD);
        grid.setVgap(ThemeTokens.Spacing.MD);
        ColumnConstraints left = new ColumnConstraints();
        left.setPercentWidth(38);
        ColumnConstraints right = new ColumnConstraints();
        right.setPercentWidth(62);
        grid.getColumnConstraints().addAll(left, right);
        grid.setMaxWidth(Double.MAX_VALUE);
        grid.add(field("adaptive.goal.type", goalType, null), 0, 0);
        grid.add(field("adaptive.goal.metric", metric, metricError), 1, 0);
        grid.add(field("adaptive.goal.scope", scope, scopeError), 0, 1, 2, 1);
        grid.add(field("adaptive.goal.direction", direction, directionError), 0, 2);
        VBox unitBox = new VBox(ThemeTokens.Spacing.XS);
        Label unitLabel = fieldLabel("adaptive.goal.unit");
        unitValue.getStyleClass().add("adaptive-unit-value");
        unitBox.getChildren().addAll(unitLabel, unitValue);
        grid.add(unitBox, 1, 2);
        grid.add(valueBox, 0, 3, 2, 1);
        grid.add(rangeBox, 0, 3, 2, 1);
        grid.add(field("adaptive.goal.minChange", minChangeField, minChangeError), 0, 4);
        grid.add(field("adaptive.goal.horizon", horizonField, horizonError), 1, 4);

        horizonField.setText("8");
        minChangeField.setPromptText(AdaptiveCards.text("adaptive.goal.minChange.hint"));
        formHint.setText(AdaptiveCards.text("adaptive.goal.hint"));

        saveButton.setId("adaptive-goal-save");
        saveButton.getStyleClass().addAll("modern-button", "button-primary");
        saveButton.setMinWidth(90);
        saveButton.setOnAction(event -> save());

        HBox actions = AdaptiveCards.line(saveButton, AdaptiveCards.spacer());
        VBox form = new VBox(ThemeTokens.Spacing.MD, grid, formHint, generalError, actions);
        form.getStyleClass().add("adaptive-form");

        editor = new TitledPane(AdaptiveCards.text("adaptive.goal.edit.title"), form);
        editor.getStyleClass().add("adaptive-goal-editor");
        editor.setExpanded(true);

        card.getChildren().add(editor);
        installListeners();
    }

    Node getView() {
        return card;
    }

    /** 面板刷新/语言切换后重绘（goal 相同则保留用户正在输入的表单内容）。 */
    void render(GoalState currentGoal, GoalProgress progress, PersonalBaseline baseline,
                boolean baselineExpired) {
        this.goal = currentGoal;
        header.setTitle(AdaptiveCards.text("adaptive.goal.card"));
        renderSummary(currentGoal);
        renderProgress(currentGoal, progress, baseline, baselineExpired);
        String key = currentGoal == null ? "none"
                : currentGoal.id() + "@" + currentGoal.revision() + "#" + currentGoal.updatedAt();
        boolean changed = appliedGoalKey == null || !appliedGoalKey.equals(key);
        if (changed) {
            appliedGoalKey = key;
            prefill(currentGoal);
            if (currentGoal == null) {
                editor.setExpanded(true);
            } else if (!editorInitialized) {
                editor.setExpanded(false);
            }
            editorInitialized = true;
        }
        refreshTexts();
    }

    /** 语言切换：更新所有静态标签与下拉项，保留当前选择与已输入数值。 */
    private void refreshTexts() {
        for (Map.Entry<Label, String> entry : keyedLabels.entrySet()) {
            entry.getKey().setText(AdaptiveCards.text(entry.getValue()));
        }
        formHint.setText(AdaptiveCards.text("adaptive.goal.hint"));
        String typeCode = goalType.getValue() == null ? GoalMetricCatalog.GOAL_STRENGTH
                : goalType.getValue().code();
        String metricId = metric.getValue() == null ? null : metric.getValue().option().metricId();
        String directionCode = direction.getValue() == null ? null : direction.getValue().code();
        String scopeKey = scope.getValue() == null ? null : scope.getValue().key();
        rebuildTypes(typeCode);
        rebuildMetrics(typeCode, metricId);
        rebuildDirections(directionCode);
        rebuildScope(scopeKey);
        String canonicalUnit = metric.getValue() == null ? ""
                : GoalMetricCatalog.unitOf(metric.getValue().option().metricId());
        unitValue.setText(canonicalUnit.isBlank() ? "—" : AdaptiveCards.unit(canonicalUnit));
        editor.setText(AdaptiveCards.text("adaptive.goal.edit.title"));
        saveButton.setText(AdaptiveCards.text("adaptive.save.goal"));
        minChangeField.setPromptText(AdaptiveCards.text("adaptive.goal.minChange.hint"));
        applyDirectionVisibility();
    }

    private void rebuildTypes(String keepCode) {
        List<TypeChoice> items = new ArrayList<>();
        for (String code : GOAL_TYPES) {
            items.add(new TypeChoice(code, AdaptiveCards.goalType(code)));
        }
        rebuilding = true;
        goalType.getItems().setAll(items);
        TypeChoice selected = null;
        for (TypeChoice item : items) {
            if (keepCode != null && keepCode.equals(item.code())) {
                selected = item;
                break;
            }
        }
        if (selected == null && !items.isEmpty()) {
            selected = items.get(0);
        }
        goalType.setValue(selected);
        rebuilding = false;
    }

    // ------------------------------------------------------------------
    // 目标摘要 / 进度
    // ------------------------------------------------------------------

    private void renderSummary(GoalState currentGoal) {
        summary.getChildren().clear();
        boolean visible = currentGoal != null;
        summary.setVisible(visible);
        summary.setManaged(visible);
        if (!visible) {
            return;
        }
        FlowPane badges = AdaptiveCards.chipRow();
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.goalType(currentGoal.goalType()), AdaptiveCards.Tone.PRIMARY));
        badges.getChildren().add(AdaptiveCards.badge(
                metricBadgeText(currentGoal), AdaptiveCards.Tone.INFO));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.direction(currentGoal.targetDirection()), AdaptiveCards.Tone.NEUTRAL));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text("adaptive.goal.version", currentGoal.revision()),
                AdaptiveCards.Tone.NEUTRAL));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text(currentGoal.active() ? "adaptive.goal.state.active"
                        : "adaptive.goal.state.inactive"),
                currentGoal.active() ? AdaptiveCards.Tone.SUCCESS : AdaptiveCards.Tone.NEUTRAL));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.achievement(currentGoal.achievementState()),
                achievementTone(currentGoal.achievementState())));
        summary.getChildren().add(badges);
        summary.getChildren().add(AdaptiveCards.note(
                AdaptiveCards.text("adaptive.goal.updated",
                        AdaptiveCards.dateTime(currentGoal.updatedAt()))));
    }

    private void renderProgress(GoalState currentGoal, GoalProgress progress,
                                PersonalBaseline baseline, boolean baselineExpired) {
        progressBox.getChildren().clear();
        SectionHeader progressHeader = new SectionHeader(AdaptiveCards.text("adaptive.progress.title"));
        evaluateButton.setText(AdaptiveCards.text("adaptive.progress.evaluate"));
        evaluateButton.setId("adaptive-evaluate");
        evaluateButton.getStyleClass().setAll("modern-button", "button-primary");
        evaluateButton.setMinWidth(90);
        evaluateButton.setOnAction(event -> host.evaluateGoal());
        evaluateButton.setDisable(currentGoal == null);
        baselineButton.setText(AdaptiveCards.text("adaptive.generate.baseline"));
        baselineButton.setId("adaptive-generate-baseline");
        baselineButton.getStyleClass().setAll("modern-button", "button-default");
        baselineButton.setMinWidth(90);
        baselineButton.setOnAction(event -> host.generateBaseline());
        baselineButton.setDisable(currentGoal == null);
        progressBox.getChildren().add(progressHeader);
        progressBox.getChildren().add(AdaptiveCards.line(evaluateButton, baselineButton,
                AdaptiveCards.spacer()));

        if (currentGoal == null) {
            Button start = new Button(AdaptiveCards.text("adaptive.goal.start"));
            start.setId("adaptive-goal-start");
            start.getStyleClass().addAll("modern-button", "button-primary");
            start.setMinWidth(90);
            start.setOnAction(event -> {
                editor.setExpanded(true);
                goalType.requestFocus();
            });
            EmptyState empty = new EmptyState(AdaptiveCards.text("adaptive.goal.none"),
                    AdaptiveCards.text("adaptive.goal.none.desc"), start);
            empty.getStyleClass().add("adaptive-empty-compact");
            progressBox.getChildren().add(empty);
            return;
        }

        boolean available = progress != null && progress.observationAvailable();
        Double currentValue = progress == null ? null : progress.currentValue();
        String unit = progress == null ? "" : progress.metricUnit();
        FlowPane statusBadges = AdaptiveCards.chipRow();
        statusBadges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.achievement(progress == null ? currentGoal.achievementState()
                        : progress.achievementState()),
                achievementTone(progress == null ? currentGoal.achievementState()
                        : progress.achievementState())));
        if (!available) {
            statusBadges.getChildren().add(AdaptiveCards.badge(
                    AdaptiveCards.text("adaptive.progress.insufficient"), AdaptiveCards.Tone.DANGER));
        }
        statusBadges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text("adaptive.progress.confidence") + " "
                        + AdaptiveCards.confidence(progress == null ? "LOW" : progress.confidence()),
                AdaptiveCards.Tone.NEUTRAL));

        String valueText = available
                ? ("ratio".equals(unit) ? String.format(Locale.ROOT, "%.2f", currentValue)
                        : AdaptiveCards.number(currentValue))
                : "—";
        String hint;
        if (!available) {
            hint = AdaptiveCards.text("adaptive.progress.insufficient.desc");
        } else {
            Double gap = progress.distanceToTarget();
            boolean reached = gap != null && Math.abs(gap) < 1e-9;
            if (reached) {
                hint = AdaptiveCards.text("adaptive.progress.reached");
            } else if (gap != null) {
                hint = AdaptiveCards.text("adaptive.progress.remaining",
                        AdaptiveCards.number(Math.abs(gap)), AdaptiveCards.unit(unit));
            } else {
                hint = AdaptiveCards.text("adaptive.progress.none");
            }
        }
        MetricCard current = new MetricCard(AdaptiveCards.text("adaptive.progress.current"),
                valueText, available ? AdaptiveCards.unit(unit) : "", hint);
        current.setAccent(available
                ? toneToAccent(achievementTone(progress == null ? currentGoal.achievementState()
                        : progress.achievementState()))
                : MetricCard.Accent.DANGER);
        progressBox.getChildren().addAll(current, statusBadges);

        double ratio = progress == null ? 0 : progress.completionRatio();
        if (available) {
            Label ratioLabel = new Label(AdaptiveCards.text("adaptive.progress.ratio"));
            ratioLabel.getStyleClass().add("adaptive-kv-key");
            Label ratioValue = new Label(AdaptiveCards.percent(ratio));
            ratioValue.getStyleClass().add("adaptive-progress-value");
            HBox ratioLine = AdaptiveCards.line(ratioLabel, AdaptiveCards.spacer(), ratioValue);
            ProgressBar bar = AdaptiveCards.progressBar(ratio);
            progressBox.getChildren().addAll(ratioLine, bar);
            Motion.progress(bar, ratio);
            if (progress != null && !progress.limitations().isEmpty()) {
                FlowPane limitations = AdaptiveCards.chipRow();
                for (String item : progress.limitations()) {
                    limitations.getChildren().add(AdaptiveCards.chip(AdaptiveCards.limitation(item)));
                }
                progressBox.getChildren().add(AdaptiveCards.line(
                        AdaptiveCards.kvKey(AdaptiveCards.text("adaptive.progress.limitations")),
                        limitations));
            }
        }

        GridPane grid = AdaptiveCards.keyValueGrid();
        int row = 0;
        if (baseline != null && baseline.value() != null) {
            String baselineText = AdaptiveCards.amount(baseline.value(), baseline.unit());
            if (baselineExpired) {
                baselineText = baselineText + " · " + AdaptiveCards.text("adaptive.baseline.expired");
            }
            AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.progress.baseline"),
                    baselineText);
            if (baseline.validUntil() != null) {
                AdaptiveCards.addKeyValue(grid, row++,
                        AdaptiveCards.text("adaptive.baseline.validUntilLabel"),
                        AdaptiveCards.date(baseline.validUntil()));
            }
        } else {
            AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.progress.baseline"),
                    AdaptiveCards.text("adaptive.baseline.none"));
        }
        if (currentGoal.maintain()) {
            AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.progress.targetRange"),
                    AdaptiveCards.range(currentGoal.bandLow(), currentGoal.bandHigh(),
                            currentGoal.targetUnit()));
        } else {
            AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.progress.target"),
                    AdaptiveCards.amount(currentGoal.targetValue(), currentGoal.targetUnit()));
        }
        Double gap = progress == null ? null : progress.distanceToTarget();
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.progress.gap"),
                gap == null ? "—" : AdaptiveCards.amount(Math.abs(gap), unit));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.progress.window"),
                blankToDash(progress == null ? "" : progress.currentWindow()));
        Label dataset = AdaptiveCards.kvValue(AdaptiveCards.shortVersion(
                progress == null ? "" : progress.datasetVersion()));
        AdaptiveCards.installTooltip(dataset, progress == null ? "" : progress.datasetVersion());
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.progress.dataset"), dataset);
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.progress.confidence"),
                AdaptiveCards.confidence(progress == null ? "LOW" : progress.confidence()));
        progressBox.getChildren().add(grid);
        if (!available) {
            progressBox.getChildren().add(AdaptiveCards.note(
                    AdaptiveCards.text("adaptive.progress.insufficient.desc")));
        }
    }

    // ------------------------------------------------------------------
    // 表单
    // ------------------------------------------------------------------

    private void installListeners() {
        goalType.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (rebuilding || newValue == null) {
                return;
            }
            rebuildMetrics(newValue.code(), null);
            rebuildScope(null);
            rebuildDirections(null);
            applyDirectionVisibility();
            AdaptiveCards.clearInvalid(goalType, null);
        });
        metric.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (rebuilding || newValue == null) {
                return;
            }
            unitValue.setText(AdaptiveCards.unit(GoalMetricCatalog.unitOf(newValue.option().metricId())));
            rebuilding = true;
            rebuildScope(scope.getValue() == null ? null : scope.getValue().key());
            rebuilding = false;
            rebuildDirections(null);
            applyDirectionVisibility();
            AdaptiveCards.clearInvalid(metric, metricError);
        });
        direction.valueProperty().addListener((obs, oldValue, newValue) -> {
            if (rebuilding) {
                return;
            }
            applyDirectionVisibility();
            AdaptiveCards.clearInvalid(direction, directionError);
        });
        scope.valueProperty().addListener((obs, oldValue, newValue) ->
                AdaptiveCards.clearInvalid(scope, scopeError));
        valueField.textProperty().addListener((obs, oldValue, newValue) ->
                AdaptiveCards.clearInvalid(valueField, valueError));
        rangeLowField.textProperty().addListener((obs, oldValue, newValue) -> {
            AdaptiveCards.clearInvalid(rangeLowField, null);
            AdaptiveCards.clearInvalid(rangeHighField, null);
            AdaptiveCards.clearError(rangeError);
        });
        rangeHighField.textProperty().addListener((obs, oldValue, newValue) -> {
            AdaptiveCards.clearInvalid(rangeLowField, null);
            AdaptiveCards.clearInvalid(rangeHighField, null);
            AdaptiveCards.clearError(rangeError);
        });
        minChangeField.textProperty().addListener((obs, oldValue, newValue) ->
                AdaptiveCards.clearInvalid(minChangeField, minChangeError));
        horizonField.textProperty().addListener((obs, oldValue, newValue) ->
                AdaptiveCards.clearInvalid(horizonField, horizonError));
    }

    private void rebuildMetrics(String typeCode, String keepMetricId) {
        String keep = keepMetricId;
        if (keep == null && metric.getValue() != null) {
            keep = metric.getValue().option().metricId();
        }
        rebuilding = true;
        List<MetricChoice> items = new ArrayList<>();
        for (GoalMetricCatalog.MetricOption option : GoalMetricCatalog.forGoalType(typeCode)) {
            items.add(new MetricChoice(option, AdaptiveCards.metricLabel(option)));
        }
        metric.getItems().setAll(items);
        MetricChoice selected = null;
        for (MetricChoice item : items) {
            if (keep != null && keep.equals(item.option().metricId())) {
                selected = item;
                break;
            }
        }
        if (selected == null && !items.isEmpty()) {
            selected = items.get(0);
        }
        metric.setValue(selected);
        unitValue.setText(selected == null ? "—"
                : AdaptiveCards.unit(GoalMetricCatalog.unitOf(selected.option().metricId())));
        rebuilding = false;
    }

    private void rebuildDirections(String keepCode) {
        String keep = keepCode;
        if (keep == null && direction.getValue() != null) {
            keep = direction.getValue().code();
        }
        List<DirectionChoice> items = new ArrayList<>();
        if (metric.getValue() != null) {
            for (String code : DIRECTIONS) {
                if (metric.getValue().option().directions().contains(code)) {
                    items.add(new DirectionChoice(code, AdaptiveCards.direction(code)));
                }
            }
        }
        rebuilding = true;
        direction.getItems().setAll(items);
        DirectionChoice selected = null;
        for (DirectionChoice item : items) {
            if (keep != null && keep.equals(item.code())) {
                selected = item;
                break;
            }
        }
        if (selected == null && !items.isEmpty()) {
            selected = items.get(0);
        }
        direction.setValue(selected);
        rebuilding = false;
    }

    private void rebuildScope(String keepKey) {
        String keep = keepKey;
        if (keep == null && scope.getValue() != null) {
            keep = scope.getValue().key();
        }
        String metricId = metric.getValue() == null ? "" : metric.getValue().option().metricId();
        boolean needsScope = metricNeedsScope(metricId);
        boolean requireExercise = metricRequiresExercise(metricId);
        List<ScopeChoice> items = new ArrayList<>();
        if (!requireExercise) {
            items.add(new ScopeChoice("", AdaptiveCards.text("adaptive.goal.scope.all")));
        }
        for (model.Exercise exercise : planExercises()) {
            items.add(new ScopeChoice(exercise.getName(), exercise.getName()));
        }
        rebuilding = true;
        scope.getItems().setAll(items);
        scope.setDisable(!needsScope);
        ScopeChoice selected = null;
        for (ScopeChoice item : items) {
            if (keep != null && keep.equals(item.key())) {
                selected = item;
                break;
            }
        }
        if (selected == null && !items.isEmpty()) {
            selected = items.get(0);
        }
        scope.setValue(selected);
        rebuilding = false;
    }

    private List<model.Exercise> planExercises() {
        return host.planExercises();
    }

    private void applyDirectionVisibility() {
        boolean maintain = direction.getValue() != null
                && GoalState.DIRECTION_MAINTAIN.equals(direction.getValue().code());
        valueBox.setVisible(!maintain);
        valueBox.setManaged(!maintain);
        rangeBox.setVisible(maintain);
        rangeBox.setManaged(maintain);
    }

    private void prefill(GoalState state) {
        rebuilding = true;
        clearErrors();
        String typeCode = state == null || state.goalType().isBlank()
                ? GoalMetricCatalog.GOAL_STRENGTH : state.goalType();
        rebuilding = false;
        rebuildTypes(typeCode);
        if (state == null) {
            rebuildMetrics(goalType.getValue() == null ? GoalMetricCatalog.GOAL_STRENGTH
                    : goalType.getValue().code(), null);
            rebuildScope(null);
            rebuildDirections(null);
            unitValue.setText(metric.getValue() == null ? "—"
                    : AdaptiveCards.unit(GoalMetricCatalog.unitOf(
                            metric.getValue().option().metricId())));
            valueField.setText("");
            rangeLowField.setText("");
            rangeHighField.setText("");
            minChangeField.setText("");
            horizonField.setText("8");
            applyDirectionVisibility();
            return;
        }
        rebuildMetrics(typeCode, state.targetMetricId());
        rebuildScope(state.targetScope());
        rebuildDirections(state.targetDirection());
        unitValue.setText(AdaptiveCards.unit(state.targetUnit()));
        valueField.setText(state.maintain() ? "" : AdaptiveCards.number(state.targetValue()));
        rangeLowField.setText(state.targetRangeLow() == null ? ""
                : AdaptiveCards.number(state.targetRangeLow()));
        rangeHighField.setText(state.targetRangeHigh() == null ? ""
                : AdaptiveCards.number(state.targetRangeHigh()));
        minChangeField.setText(state.minMeaningfulChange() == null ? ""
                : AdaptiveCards.number(state.minMeaningfulChange()));
        horizonField.setText(String.valueOf(state.horizonWeeks()));
        applyDirectionVisibility();
    }

    private void save() {
        clearErrors();
        AdaptiveCards.clearError(generalError);
        boolean ok = true;
        String typeCode = goalType.getValue() == null ? "" : goalType.getValue().code();
        String metricId = metric.getValue() == null ? "" : metric.getValue().option().metricId();
        String directionCode = direction.getValue() == null ? "" : direction.getValue().code();
        String unit = metricId.isBlank() ? "" : GoalMetricCatalog.unitOf(metricId);
        String scopeKey = scope.getValue() == null ? "" : scope.getValue().key();
        if (metricId.isBlank() || !GoalMetricCatalog.allows(typeCode, metricId)) {
            AdaptiveCards.markInvalid(metric, metricError, AdaptiveCards.text("adaptive.goal.invalid.metric"));
            ok = false;
        }
        if (directionCode.isBlank() || metric.getValue() == null
                || !metric.getValue().option().directions().contains(directionCode)) {
            AdaptiveCards.markInvalid(direction, directionError,
                    AdaptiveCards.text("adaptive.goal.invalid.direction"));
            ok = false;
        }
        if (metricRequiresExercise(metricId) && scopeKey.isBlank()) {
            AdaptiveCards.markInvalid(scope, scopeError,
                    AdaptiveCards.text("adaptive.goal.invalid.scope"));
            ok = false;
        }
        if (unit.isBlank()) {
            AdaptiveCards.showError(generalError, AdaptiveCards.text("adaptive.goal.invalid.unit"));
            ok = false;
        }
        boolean maintain = GoalState.DIRECTION_MAINTAIN.equals(directionCode);
        Double targetValue = null;
        Double low = null;
        Double high = null;
        Double minChange = null;
        if (maintain) {
            low = parseNumber(rangeLowField);
            high = parseNumber(rangeHighField);
            if (low == null || high == null) {
                AdaptiveCards.markInvalid(rangeLowField, null, null);
                AdaptiveCards.markInvalid(rangeHighField, null, null);
                AdaptiveCards.showError(rangeError, AdaptiveCards.text("adaptive.goal.invalid.range"));
                ok = false;
            } else if (low >= high) {
                AdaptiveCards.markInvalid(rangeLowField, null, null);
                AdaptiveCards.markInvalid(rangeHighField, null, null);
                AdaptiveCards.showError(rangeError, AdaptiveCards.text("adaptive.goal.invalid.rangeOrder"));
                ok = false;
            }
        } else {
            targetValue = parseNumber(valueField);
            if (targetValue == null) {
                AdaptiveCards.markInvalid(valueField, valueError,
                        AdaptiveCards.text("adaptive.goal.invalid.value"));
                ok = false;
            } else if (targetValue <= 0) {
                AdaptiveCards.markInvalid(valueField, valueError,
                        AdaptiveCards.text("adaptive.goal.invalid.valuePositive"));
                ok = false;
            }
        }
        if (!minChangeField.getText().isBlank()) {
            minChange = parseNumber(minChangeField);
            if (minChange == null || minChange < 0) {
                AdaptiveCards.markInvalid(minChangeField, minChangeError,
                        AdaptiveCards.text("adaptive.goal.invalid.minChange"));
                ok = false;
            }
        }
        Integer weeks = parseWeeks(horizonField.getText());
        if (weeks == null) {
            AdaptiveCards.markInvalid(horizonField, horizonError,
                    AdaptiveCards.text("adaptive.goal.invalid.horizon"));
            ok = false;
        }
        if (!ok) {
            focusFirstInvalid();
            return;
        }
        String now = Instant.now().toString();
        GoalState state = new GoalState(goal == null ? "goal:" + UUID.randomUUID() : goal.id(),
                Database.DEFAULT_PROFILE_ID, typeCode, metricId, directionCode, scopeKey,
                targetValue, weeks, goal == null ? "{}" : goal.constraintsJson(),
                goal == null ? 1 : goal.priority(),
                goal == null ? "MODERATE" : goal.confidence(), "ACTIVE",
                goal == null ? 1 : goal.revision(),
                goal == null ? now : goal.createdAt(), now, unit, low, high, minChange,
                goal == null ? GoalState.ACHIEVEMENT_NOT_STARTED : goal.achievementState(),
                goal == null ? null : goal.achievedAt());
        if (host.saveGoal(state)) {
            editor.setExpanded(false);
        }
    }

    private void focusFirstInvalid() {
        for (Node node : List.of(metric, direction, scope, valueField, rangeLowField, horizonField,
                minChangeField)) {
            if (node instanceof javafx.scene.control.Control control
                    && control.getStyleClass().contains("field-invalid")) {
                control.requestFocus();
                return;
            }
        }
    }

    private void clearErrors() {
        AdaptiveCards.clearInvalid(goalType, null);
        AdaptiveCards.clearInvalid(metric, metricError);
        AdaptiveCards.clearInvalid(direction, directionError);
        AdaptiveCards.clearInvalid(scope, scopeError);
        AdaptiveCards.clearInvalid(valueField, valueError);
        AdaptiveCards.clearInvalid(rangeLowField, null);
        AdaptiveCards.clearInvalid(rangeHighField, null);
        AdaptiveCards.clearInvalid(minChangeField, minChangeError);
        AdaptiveCards.clearInvalid(horizonField, horizonError);
        AdaptiveCards.clearError(rangeError);
        AdaptiveCards.clearError(generalError);
    }

    /** 表单标签登记到 key 表，语言切换时统一刷新。 */
    private Label fieldLabel(String key) {
        Label label = new Label(AdaptiveCards.text(key));
        label.getStyleClass().add("adaptive-field-label");
        keyedLabels.put(label, key);
        return label;
    }

    private VBox field(String labelKey, Node control, Label error) {
        Label text = fieldLabel(labelKey);
        VBox box = new VBox(ThemeTokens.Spacing.XS);
        if (control instanceof javafx.scene.layout.Region region) {
            region.setMaxWidth(Double.MAX_VALUE);
        }
        box.getChildren().add(text);
        box.getChildren().add(control);
        if (error != null) {
            box.getChildren().add(error);
        }
        return box;
    }

    private VBox rangeField() {
        Label label = fieldLabel("adaptive.goal.range");
        HBox inputs = new HBox(ThemeTokens.Spacing.SM);
        VBox lowBox = new VBox(2, fieldLabel("adaptive.goal.range.low"), rangeLowField);
        VBox highBox = new VBox(2, fieldLabel("adaptive.goal.range.high"), rangeHighField);
        for (VBox box : List.of(lowBox, highBox)) {
            box.getStyleClass().add("adaptive-range-box");
            HBox.setHgrow(box, Priority.ALWAYS);
        }
        rangeLowField.setMaxWidth(Double.MAX_VALUE);
        rangeHighField.setMaxWidth(Double.MAX_VALUE);
        inputs.getChildren().addAll(lowBox, highBox);
        VBox box = new VBox(ThemeTokens.Spacing.XS, label, inputs, rangeError);
        return box;
    }

    private static Double parseNumber(TextField field) {
        try {
            String text = field.getText() == null ? "" : field.getText().trim().replace(',', '.');
            if (text.isBlank()) {
                return null;
            }
            double value = Double.parseDouble(text);
            return Double.isFinite(value) ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static Integer parseWeeks(String text) {
        try {
            int weeks = Integer.parseInt(text == null ? "" : text.trim());
            return weeks >= 1 && weeks <= 104 ? weeks : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static boolean metricNeedsScope(String metricId) {
        return metricRequiresExercise(metricId) || "effective_volume_kg".equals(metricId)
                || "effective_sets".equals(metricId);
    }

    private static boolean metricRequiresExercise(String metricId) {
        return metricId != null && metricId.startsWith("strength_");
    }

    private static String metricBadgeText(GoalState state) {
        String label = AdaptiveCards.metricLabel(state.targetMetricId());
        return state.targetScope() == null || state.targetScope().isBlank()
                ? label : label + " · " + state.targetScope();
    }

    private static String blankToDash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    private static AdaptiveCards.Tone achievementTone(String achievement) {
        if (achievement == null) {
            return AdaptiveCards.Tone.NEUTRAL;
        }
        return switch (achievement) {
            case GoalState.ACHIEVEMENT_ACHIEVED -> AdaptiveCards.Tone.SUCCESS;
            case GoalState.ACHIEVEMENT_MISSED -> AdaptiveCards.Tone.DANGER;
            case GoalState.ACHIEVEMENT_PARTIALLY -> AdaptiveCards.Tone.WARNING;
            case GoalState.ACHIEVEMENT_IN_PROGRESS -> AdaptiveCards.Tone.INFO;
            default -> AdaptiveCards.Tone.NEUTRAL;
        };
    }

    private static MetricCard.Accent toneToAccent(AdaptiveCards.Tone tone) {
        return switch (tone) {
            case SUCCESS -> MetricCard.Accent.SUCCESS;
            case WARNING -> MetricCard.Accent.WARNING;
            case DANGER -> MetricCard.Accent.DANGER;
            case INFO -> MetricCard.Accent.INFO;
            case PRIMARY -> MetricCard.Accent.PRIMARY;
            default -> MetricCard.Accent.NEUTRAL;
        };
    }
}