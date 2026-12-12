package ui.coach;

import application.adaptive.DecisionEvent;
import application.adaptive.GoalState;
import application.adaptive.OutcomeEvaluation;
import application.adaptive.OutcomePlan;
import application.analysis.core.GoalMetricCatalog;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ui.components.EmptyState;
import ui.components.SectionHeader;
import ui.design.ThemeTokens;

import java.util.ArrayList;
import java.util.List;

/**
 * 结果评价：决策时的期望快照 vs 实际观测，以及手动记录观测值。
 *
 * <p>窗口、目标版本、基线都来自 {@link OutcomePlan} 快照；记录观测时不读当前目标。
 * 数据不足或未执行只显示对应状态，绝不显示“达到”。</p>
 */
final class AdaptiveOutcomeSection {

    interface Host {
        OutcomeEvaluation recordOutcome(Double observedValue, List<String> confounders);

        int evaluateDueOutcomes();

        void evaluateGoal();

        void showInfo(String message);

        void showSuccess(String message);

        void showError(String message);
    }

    private static final List<String> CONFOUNDER_CODES = List.of(
            "TRAINING_INTERRUPTED", "PAIN_OR_INJURY", "EXERCISE_SUBSTITUTED",
            "MEASUREMENT_ERROR", "DIET_CHANGE");

    private final Host host;
    private final VBox card = AdaptiveCards.card("adaptive-outcome-card");
    private final SectionHeader header = new SectionHeader("");
    private final VBox body = new VBox(ThemeTokens.Spacing.MD);

    AdaptiveOutcomeSection(Host host) {
        this.host = host;
        header.setTitle(AdaptiveCards.text("adaptive.outcome.card"));
        card.getChildren().addAll(header, body);
    }

    Node getView() {
        return card;
    }

    void render(DecisionEvent selected, boolean goalExists, List<OutcomeEvaluation> outcomes) {
        header.setTitle(AdaptiveCards.text("adaptive.outcome.card"));
        Button evaluateDue = new Button(AdaptiveCards.text("adaptive.outcome.evaluateDue"));
        evaluateDue.setId("adaptive-evaluate-outcomes");
        evaluateDue.getStyleClass().setAll("modern-button", "button-default");
        evaluateDue.setMinWidth(90);
        evaluateDue.setOnAction(event -> evaluateDue());
        header.setActions(evaluateDue);
        body.getChildren().clear();
        if (selected == null) {
            body.getChildren().add(empty("adaptive.outcome.empty.noDecision",
                    "adaptive.decisions.selectHint", null, null));
            return;
        }
        if (!selected.isIntervention()) {
            body.getChildren().add(empty("adaptive.outcome.empty.notIntervention",
                    "adaptive.outcome.empty.notIntervention.desc", null, null));
            return;
        }
        OutcomeEvaluation outcome = outcomes == null || outcomes.isEmpty() ? null : outcomes.get(0);
        if (outcome == null) {
            if (goalExists) {
                body.getChildren().add(empty("adaptive.outcome.empty.noOutcome",
                        "adaptive.outcome.empty.noOutcome.desc", "adaptive.progress.evaluate",
                        host::evaluateGoal));
            } else {
                body.getChildren().add(empty("adaptive.outcome.empty.noOutcome",
                        "adaptive.outcome.empty.noOutcome.desc", null, null));
            }
            return;
        }

        FlowPane badges = AdaptiveCards.chipRow();
        badges.getChildren().add(AdaptiveCards.badge(AdaptiveCards.outcomeStatus(outcome.status()),
                statusTone(outcome.status())));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text("adaptive.outcome.execution") + " "
                        + AdaptiveCards.execution(outcome.plan().executionState()),
                executionTone(outcome.plan().executionState())));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.metricLabel(outcome.expectedMetric()), AdaptiveCards.Tone.INFO));
        body.getChildren().add(badges);
        String hint = statusHint(outcome.status());
        if (!hint.isBlank()) {
            body.getChildren().add(AdaptiveCards.note(hint));
        }

        String unit = unitOf(selected);
        OutcomePlan plan = outcome.plan();
        body.getChildren().add(heading("adaptive.outcome.expected"));
        GridPane expected = AdaptiveCards.keyValueGrid();
        int row = 0;
        if (plan.expectedTargetValue() != null || (plan.expectedRangeLow() == null
                && plan.expectedRangeHigh() == null)) {
            AdaptiveCards.addKeyValue(expected, row++, AdaptiveCards.text("adaptive.outcome.target"),
                    AdaptiveCards.amount(plan.expectedTargetValue(), unit));
        }
        if (plan.expectedRangeLow() != null || plan.expectedRangeHigh() != null) {
            AdaptiveCards.addKeyValue(expected, row++, AdaptiveCards.text("adaptive.outcome.range"),
                    AdaptiveCards.range(plan.expectedRangeLow(), plan.expectedRangeHigh(), unit));
        }
        AdaptiveCards.addKeyValue(expected, row++, AdaptiveCards.text("adaptive.outcome.baseline"),
                plan.baselineValue() == null ? "—" : AdaptiveCards.amount(plan.baselineValue(), unit));
        AdaptiveCards.addKeyValue(expected, row++, AdaptiveCards.text("adaptive.outcome.window"),
                windowText(plan));
        Label expectedDataset = AdaptiveCards.kvValue(AdaptiveCards.shortVersion(plan.datasetVersion()));
        AdaptiveCards.installTooltip(expectedDataset, plan.datasetVersion());
        AdaptiveCards.addKeyValue(expected, row++, AdaptiveCards.text("adaptive.outcome.dataset"),
                expectedDataset);
        AdaptiveCards.addKeyValue(expected, row++, AdaptiveCards.text("adaptive.outcome.policy"),
                plan.policyVersion() == null || plan.policyVersion().isBlank() ? "—" : plan.policyVersion());
        AdaptiveCards.addKeyValue(expected, row++, AdaptiveCards.text("adaptive.outcome.execution"),
                AdaptiveCards.execution(plan.executionState()));
        body.getChildren().add(expected);
        body.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.outcome.window.locked")));

        body.getChildren().add(heading("adaptive.outcome.actual"));
        GridPane actual = AdaptiveCards.keyValueGrid();
        int actualRow = 0;
        AdaptiveCards.addKeyValue(actual, actualRow++, AdaptiveCards.text("adaptive.outcome.observedValue"),
                outcome.observedValue() == null ? AdaptiveCards.text("adaptive.outcome.valueMissing")
                        : AdaptiveCards.amount(outcome.observedValue(), unit));
        AdaptiveCards.addKeyValue(actual, actualRow++, AdaptiveCards.text("adaptive.outcome.observedAt"),
                outcome.observedAt() == null || outcome.observedAt().isBlank() ? "—"
                        : AdaptiveCards.dateTime(outcome.observedAt()));
        AdaptiveCards.addKeyValue(actual, actualRow++, AdaptiveCards.text("adaptive.outcome.interventionDelta"),
                outcome.interventionDelta() == null ? "—"
                        : (outcome.interventionDelta() >= 0 ? "+" : "")
                        + AdaptiveCards.amount(outcome.interventionDelta(), unit));
        AdaptiveCards.addKeyValue(actual, actualRow++, AdaptiveCards.text("adaptive.outcome.goalAchievement"),
                outcome.goalAchievement() == null || outcome.goalAchievement().isBlank() ? "—"
                        : AdaptiveCards.achievement(outcome.goalAchievement()));
        FlowPane confounders = AdaptiveCards.chipRow();
        for (String confounder : outcome.confounders()) {
            confounders.getChildren().add(AdaptiveCards.chip(AdaptiveCards.confounder(confounder)));
        }
        AdaptiveCards.addKeyValue(actual, actualRow++, AdaptiveCards.text("adaptive.outcome.confounders"),
                confounders.getChildren().isEmpty()
                        ? AdaptiveCards.kvValue(AdaptiveCards.text("adaptive.outcome.confounders.none"))
                        : confounders);
        body.getChildren().add(actual);

        body.getChildren().add(heading("adaptive.outcome.conclusion"));
        body.getChildren().add(AdaptiveCards.rationale(outcome.conclusion()));
        if (!outcome.limitations().isEmpty()) {
            body.getChildren().add(heading("adaptive.outcome.limitations"));
            FlowPane limitations = AdaptiveCards.chipRow();
            for (String limitation : outcome.limitations()) {
                limitations.getChildren().add(AdaptiveCards.chip(AdaptiveCards.limitation(limitation)));
            }
            body.getChildren().add(limitations);
        }
        if (!plan.evidenceRefs().isEmpty()) {
            body.getChildren().add(heading("adaptive.decisions.evidence"));
            FlowPane evidence = AdaptiveCards.chipRow();
            for (String ref : plan.evidenceRefs()) {
                evidence.getChildren().add(AdaptiveCards.evidenceChip(ref));
            }
            body.getChildren().add(evidence);
        }
        body.getChildren().add(recordForm(selected, plan, unit));
    }

    private Node recordForm(DecisionEvent selected, OutcomePlan plan, String unit) {
        VBox form = new VBox(ThemeTokens.Spacing.SM);
        form.getStyleClass().add("adaptive-record-form");
        form.getChildren().add(heading("adaptive.outcome.record"));
        Label hint = AdaptiveCards.note(AdaptiveCards.text("adaptive.outcome.record.hint"));
        form.getChildren().add(hint);
        Label window = AdaptiveCards.note(AdaptiveCards.text("adaptive.outcome.window") + " "
                + windowText(plan));
        form.getChildren().add(window);
        TextField value = new TextField();
        value.setId("adaptive-outcome-value");
        value.setMaxWidth(Double.MAX_VALUE);
        value.setPromptText(AdaptiveCards.text("adaptive.outcome.valueMissing"));
        Label unitLabel = AdaptiveCards.chip(AdaptiveCards.unit(unit));
        HBox valueLine = AdaptiveCards.line(value, unitLabel);
        HBox.setHgrow(value, Priority.ALWAYS);
        Label error = AdaptiveCards.errorLabel();
        value.textProperty().addListener((obs, oldValue, newValue) ->
                AdaptiveCards.clearInvalid(value, error));
        form.getChildren().addAll(valueLine, error);

        FlowPane confounderBoxes = new FlowPane();
        confounderBoxes.setHgap(12);
        confounderBoxes.setVgap(4);
        List<CheckBox> boxes = new ArrayList<>();
        for (String code : CONFOUNDER_CODES) {
            CheckBox box = new CheckBox(AdaptiveCards.confounder(code));
            box.setId("adaptive-outcome-confounder-" + code.toLowerCase(java.util.Locale.ROOT));
            boxes.add(box);
            confounderBoxes.getChildren().add(box);
        }
        form.getChildren().add(confounderBoxes);
        Button record = new Button(AdaptiveCards.text("adaptive.outcome.record"));
        record.setId("adaptive-outcome-record");
        record.getStyleClass().setAll("modern-button", "button-primary");
        record.setMinWidth(90);
        record.setOnAction(event -> record(value, error, boxes));
        form.getChildren().add(AdaptiveCards.line(record, AdaptiveCards.spacer()));
        return form;
    }

    private void record(TextField value, Label error, List<CheckBox> boxes) {
        AdaptiveCards.clearInvalid(value, error);
        Double observed = null;
        String text = value.getText() == null ? "" : value.getText().trim().replace(',', '.');
        if (!text.isBlank()) {
            try {
                observed = Double.parseDouble(text);
            } catch (NumberFormatException invalid) {
                AdaptiveCards.markInvalid(value, error,
                        AdaptiveCards.text("adaptive.outcome.record.invalid"));
                return;
            }
        }
        List<String> confounders = new ArrayList<>();
        for (CheckBox box : boxes) {
            if (box.isSelected()) {
                String id = box.getId();
                String code = id == null ? "" : id.substring(id.lastIndexOf('-') + 1);
                confounders.add(code.toUpperCase(java.util.Locale.ROOT));
            }
        }
        try {
            OutcomeEvaluation outcome = host.recordOutcome(observed, confounders);
            if (observed == null) {
                host.showInfo(AdaptiveCards.text("adaptive.outcome.record.noValue"));
            } else {
                host.showSuccess(AdaptiveCards.text("adaptive.outcome.record.saved",
                        AdaptiveCards.outcomeStatus(outcome.status())));
            }
        } catch (RuntimeException failure) {
            String message = failure.getMessage() == null ? "" : failure.getMessage();
            AdaptiveCards.showError(error, message);
            host.showError(message);
        }
    }

    private void evaluateDue() {
        try {
            int count = host.evaluateDueOutcomes();
            if (count == 0) {
                host.showInfo(AdaptiveCards.text("adaptive.outcome.noneDue"));
            } else {
                host.showInfo(AdaptiveCards.text("adaptive.outcome.evaluatedDue", count));
            }
        } catch (RuntimeException failure) {
            host.showError(failure.getMessage() == null ? "" : failure.getMessage());
        }
    }

    private static Label heading(String key) {
        Label label = new Label(AdaptiveCards.text(key));
        label.getStyleClass().add("adaptive-detail-heading");
        return label;
    }

    private static EmptyState empty(String titleKey, String descriptionKey, String actionKey,
                                     Runnable action) {
        EmptyState empty;
        if (actionKey != null && action != null) {
            Button button = new Button(AdaptiveCards.text(actionKey));
            button.getStyleClass().setAll("modern-button", "button-primary");
            button.setMinWidth(90);
            button.setOnAction(event -> action.run());
            empty = new EmptyState(AdaptiveCards.text(titleKey), AdaptiveCards.text(descriptionKey), button);
        } else {
            empty = new EmptyState(AdaptiveCards.text(titleKey), AdaptiveCards.text(descriptionKey));
        }
        empty.getStyleClass().add("adaptive-empty-compact");
        return empty;
    }

    private static String unitOf(DecisionEvent selected) {
        String unit = selected.basis().metricUnit();
        if (unit != null && !unit.isBlank()) {
            return unit;
        }
        return GoalMetricCatalog.unitOf(selected.basis().metricId());
    }

    private static String windowText(OutcomePlan plan) {
        String start = plan.observedWindowStart();
        String end = plan.observedWindowEnd();
        if ((start == null || start.isBlank()) && (end == null || end.isBlank())) {
            return "—";
        }
        return AdaptiveCards.date(start) + " – " + AdaptiveCards.date(end);
    }

    private static String statusHint(String status) {
        return switch (status == null ? "" : status) {
            case OutcomeEvaluation.WAITING -> AdaptiveCards.text("adaptive.outcome.statusHint.waiting");
            case OutcomeEvaluation.NOT_EXECUTED -> AdaptiveCards.text("adaptive.outcome.statusHint.notExecuted");
            case OutcomeEvaluation.INSUFFICIENT -> AdaptiveCards.text("adaptive.outcome.statusHint.insufficient");
            case OutcomeEvaluation.CONFOUNDED -> AdaptiveCards.text("adaptive.outcome.statusHint.confounded");
            default -> "";
        };
    }

    private static AdaptiveCards.Tone statusTone(String status) {
        return switch (status == null ? "" : status) {
            case OutcomeEvaluation.MET -> AdaptiveCards.Tone.SUCCESS;
            case OutcomeEvaluation.PARTIALLY_MET -> AdaptiveCards.Tone.WARNING;
            case OutcomeEvaluation.NOT_MET, OutcomeEvaluation.CONFOUNDED -> AdaptiveCards.Tone.DANGER;
            case OutcomeEvaluation.NOT_EXECUTED -> AdaptiveCards.Tone.NEUTRAL;
            default -> AdaptiveCards.Tone.WARNING;
        };
    }

    private static AdaptiveCards.Tone executionTone(String execution) {
        return switch (execution == null ? "" : execution) {
            case OutcomePlan.EXECUTION_APPLIED -> AdaptiveCards.Tone.SUCCESS;
            case OutcomePlan.EXECUTION_REJECTED, OutcomePlan.EXECUTION_CONFLICT -> AdaptiveCards.Tone.DANGER;
            case OutcomePlan.EXECUTION_NOT_EXECUTED -> AdaptiveCards.Tone.NEUTRAL;
            default -> AdaptiveCards.Tone.WARNING;
        };
    }
}