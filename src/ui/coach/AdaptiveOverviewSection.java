package ui.coach;

import application.ProposalService;
import application.adaptive.DecisionEvent;
import application.adaptive.GoalProgress;
import application.adaptive.GoalState;
import application.adaptive.OutcomeEvaluation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ui.components.SectionHeader;
import ui.design.ThemeTokens;
import ui.motion.Motion;
import util.SimpleJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 自适应首屏概览与事件时间线：把“下一步做什么”放在最上面，
 * 并把决策→提案→结果串成一条可读时间线，而不是只给一张大表单。
 */
final class AdaptiveOverviewSection {

    interface Host {
        void selectDecision(String id);

        void evaluateGoal();
    }

    private final Host host;
    private final VBox summary = AdaptiveCards.card("adaptive-summary");
    private final SectionHeader summaryHeader = new SectionHeader("");
    private final Label nextStep = new Label();
    private final Label progress = new Label();
    private final FlowPane chips = AdaptiveCards.chipRow();
    private final Button openDecision = new Button();
    private final Button evaluate = new Button();

    private final VBox timelineCard = AdaptiveCards.card("adaptive-timeline-card");
    private final SectionHeader timelineHeader = new SectionHeader("");
    private final VBox timeline = new VBox(ThemeTokens.Spacing.XS);

    AdaptiveOverviewSection(Host host) {
        this.host = host;
        summaryHeader.setTitle(AdaptiveCards.text("adaptive.summary.title"));
        nextStep.setId("adaptive-summary-next-step");
        nextStep.setWrapText(true);
        nextStep.getStyleClass().add("adaptive-summary-next-step");
        progress.setId("adaptive-summary-progress");
        progress.setWrapText(true);
        progress.getStyleClass().add("adaptive-muted");
        openDecision.setId("adaptive-summary-open-decision");
        openDecision.getStyleClass().setAll("modern-button", "button-default");
        openDecision.setOnAction(event -> {
            DecisionEvent selected = (DecisionEvent) openDecision.getUserData();
            if (selected != null) host.selectDecision(selected.id());
        });
        evaluate.setId("adaptive-summary-evaluate");
        evaluate.getStyleClass().setAll("modern-button", "button-primary");
        evaluate.setOnAction(event -> host.evaluateGoal());
        HBox actions = AdaptiveCards.line(openDecision, evaluate, AdaptiveCards.spacer());
        summary.getChildren().addAll(summaryHeader, nextStep, progress, chips, actions);

        timelineHeader.setTitle(AdaptiveCards.text("adaptive.timeline.title"));
        timeline.setId("adaptive-timeline");
        timeline.getStyleClass().add("adaptive-timeline");
        timelineCard.getChildren().addAll(timelineHeader, timeline);
    }

    Node getSummaryView() {
        return summary;
    }

    Node getTimelineView() {
        return timelineCard;
    }

    void renderSummary(GoalState goal, GoalProgress goalProgress, DecisionEvent selected,
                       int pendingProposals) {
        summaryHeader.setTitle(AdaptiveCards.text("adaptive.summary.title"));
        openDecision.setText(AdaptiveCards.text("adaptive.summary.view"));
        evaluate.setText(AdaptiveCards.text("adaptive.summary.evaluate"));
        chips.getChildren().clear();
        openDecision.setUserData(selected);
        openDecision.setDisable(selected == null);
        evaluate.setDisable(goal == null);
        if (goal == null) {
            nextStep.setText(AdaptiveCards.text("adaptive.summary.noGoal"));
            progress.setText("");
            return;
        }
        if (goalProgress != null) {
            chips.getChildren().add(AdaptiveCards.chip(AdaptiveCards.achievement(
                    goalProgress.achievementState())));
            chips.getChildren().add(AdaptiveCards.chip(AdaptiveCards.text(
                    "adaptive.summary.progress", Math.round(goalProgress.completionRatio() * 100))));
            progress.setText(valueLine(goalProgress));
        } else {
            progress.setText(AdaptiveCards.text("adaptive.summary.progressPending"));
        }
        if (pendingProposals > 0) {
            chips.getChildren().add(AdaptiveCards.chip(AdaptiveCards.text(
                    "adaptive.summary.pending", pendingProposals)));
        }
        if (selected == null) {
            nextStep.setText(AdaptiveCards.text("adaptive.summary.noDecision"));
            return;
        }
        nextStep.setText(nextStepText(goal, selected));
    }

    void renderTimeline(List<DecisionEvent> decisions, DecisionEvent selected,
                        List<ProposalService.ProposalView> proposals,
                        List<OutcomeEvaluation> outcomes) {
        timelineHeader.setTitle(AdaptiveCards.text("adaptive.timeline.title"));
        timeline.getChildren().clear();
        List<TimelineEntry> entries = new ArrayList<>();
        int decisionCount = 0;
        for (DecisionEvent decision : decisions == null ? List.<DecisionEvent>of() : decisions) {
            if (decisionCount++ >= 8) break;
            entries.add(new TimelineEntry(AdaptiveCards.text("adaptive.timeline.decision")
                    + " · " + AdaptiveCards.action(decision.action()),
                    AdaptiveCards.dateTime(decision.createdAt()) + "  ·  "
                            + firstReason(decision), AdaptiveCards.Tone.NEUTRAL));
        }
        if (selected != null) {
            for (ProposalService.ProposalView proposal : proposals == null
                    ? List.<ProposalService.ProposalView>of() : proposals) {
                entries.add(new TimelineEntry(AdaptiveCards.text("adaptive.timeline.proposal")
                        + " · " + AdaptiveCards.proposalState(proposal.state()),
                        proposal.payload() == null ? "—"
                                : proposal.payload().exerciseName() + "  "
                                + proposal.payload().fromWeightKg() + " → "
                                + proposal.payload().toWeightKg() + " kg",
                        AdaptiveCards.Tone.INFO));
            }
            for (OutcomeEvaluation outcome : outcomes == null
                    ? List.<OutcomeEvaluation>of() : outcomes) {
                entries.add(new TimelineEntry(AdaptiveCards.text("adaptive.timeline.outcome")
                        + " · " + AdaptiveCards.outcomeStatus(outcome.status()),
                        outcome.conclusion(), adaptiveTone(outcome.status())));
            }
        }
        if (entries.isEmpty()) {
            timeline.getChildren().add(AdaptiveCards.note(
                    AdaptiveCards.text("adaptive.timeline.empty")));
            return;
        }
        int index = 0;
        for (TimelineEntry entry : entries) {
            Label dot = new Label("●");
            dot.getStyleClass().add("adaptive-timeline-dot");
            Label title = new Label(entry.title());
            title.getStyleClass().add("adaptive-timeline-title");
            title.setWrapText(true);
            Label detail = new Label(entry.detail());
            detail.getStyleClass().add("adaptive-timeline-detail");
            detail.setWrapText(true);
            VBox body = new VBox(2, title, detail);
            HBox.setHgrow(body, Priority.ALWAYS);
            HBox row = new HBox(ThemeTokens.Spacing.SM, dot, body);
            row.setId("adaptive-timeline-row-" + index++);
            row.setAlignment(Pos.TOP_LEFT);
            row.getStyleClass().add("adaptive-timeline-row");
            timeline.getChildren().add(row);
        }
    }

    private static String nextStepText(GoalState goal, DecisionEvent decision) {
        Map<String, Object> suggestion = suggestion(decision);
        if (suggestion != null && "ACTIONABLE".equals(SimpleJson.string(suggestion, "status"))) {
            return AdaptiveCards.text("adaptive.summary.suggestion",
                    SimpleJson.string(suggestion, "exerciseName"),
                    format(SimpleJson.number(suggestion, "fromWeightKg", 0)),
                    format(SimpleJson.number(suggestion, "suggestedToWeightKg", 0)),
                    format(SimpleJson.number(suggestion, "allowedMinWeightKg", 0)),
                    format(SimpleJson.number(suggestion, "allowedMaxWeightKg", 0)));
        }
        return AdaptiveCards.text("adaptive.summary.action", AdaptiveCards.action(decision.action()),
                firstReason(decision));
    }

    private static Map<String, Object> suggestion(DecisionEvent event) {
        try {
            Object raw = SimpleJson.asObject(SimpleJson.parse(event.proposedChangeJson()))
                    .get("loadSuggestion");
            return raw instanceof Map<?, ?> ? SimpleJson.asObject(raw) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String valueLine(GoalProgress progress) {
        if (!progress.observationAvailable() || progress.currentValue() == null) {
            return AdaptiveCards.text("adaptive.summary.noObservation");
        }
        String current = format(progress.currentValue()) + " " + progress.metricUnit();
        if (progress.targetValue() == null) return current;
        return current + "  →  " + format(progress.targetValue()) + " " + progress.metricUnit();
    }

    private static String firstReason(DecisionEvent decision) {
        return decision.reasonCodes() == null || decision.reasonCodes().isEmpty()
                ? "—" : AdaptiveCards.reason(decision.reasonCodes().get(0));
    }

    private static String format(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private static AdaptiveCards.Tone adaptiveTone(String status) {
        if (OutcomeEvaluation.MET.equals(status)) return AdaptiveCards.Tone.SUCCESS;
        if (OutcomeEvaluation.NOT_MET.equals(status) || OutcomeEvaluation.CONFOUNDED.equals(status)) {
            return AdaptiveCards.Tone.WARNING;
        }
        if (OutcomeEvaluation.NOT_EXECUTED.equals(status)) return AdaptiveCards.Tone.NEUTRAL;
        return AdaptiveCards.Tone.INFO;
    }

    private record TimelineEntry(String title, String detail, AdaptiveCards.Tone tone) {
    }
}
