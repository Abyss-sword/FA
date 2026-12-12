package ui.coach;

import application.adaptive.AdaptivePolicy;
import application.adaptive.GoalState;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import ui.components.EmptyState;
import ui.components.SectionHeader;
import ui.design.ThemeTokens;

/**
 * 当前策略卡：版本、白名单动作、变化上限、冷却期、置信要求、护栏与评估窗口。
 *
 * <p>策略参数完全展示而不是隐藏；旧“策略回滚”语义已移除，卡片底部明确指向反向提案。</p>
 */
final class AdaptivePolicySection {

    interface Host {
        void resetPolicy();
    }

    private final Host host;
    private final VBox card = AdaptiveCards.card("adaptive-policy-card");
    private final SectionHeader header = new SectionHeader("");
    private final Button resetButton = new Button();
    private final VBox body = new VBox(ThemeTokens.Spacing.MD);

    AdaptivePolicySection(Host host) {
        this.host = host;
        header.setTitle(AdaptiveCards.text("adaptive.policy.title"));
        resetButton.setId("adaptive-policy-reset");
        resetButton.getStyleClass().setAll("modern-button", "button-default");
        resetButton.setMinWidth(90);
        resetButton.setOnAction(event -> host.resetPolicy());
        header.setActions(resetButton);
        card.getChildren().addAll(header, body);
    }

    Node getView() {
        return card;
    }

    void render(GoalState goal, AdaptivePolicy policy) {
        header.setTitle(AdaptiveCards.text("adaptive.policy.title"));
        resetButton.setText(AdaptiveCards.text("adaptive.policy.reset"));
        resetButton.setDisable(goal == null || policy == null);
        body.getChildren().clear();
        if (goal == null || policy == null) {
            EmptyState empty = new EmptyState(AdaptiveCards.text("adaptive.policy.title"),
                    AdaptiveCards.text("adaptive.policy.empty"));
            empty.getStyleClass().add("adaptive-empty-compact");
            body.getChildren().add(empty);
            return;
        }

        FlowPane badges = AdaptiveCards.chipRow();
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text("adaptive.policy.version") + " " + policy.version(),
                AdaptiveCards.Tone.PRIMARY));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text(policy.enabled() ? "adaptive.policy.enabled.on"
                        : "adaptive.policy.enabled.off"),
                policy.enabled() ? AdaptiveCards.Tone.SUCCESS : AdaptiveCards.Tone.DANGER));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text("adaptive.policy.maxChange") + " "
                        + AdaptiveCards.percent(policy.maxChangePerCycle()),
                AdaptiveCards.Tone.INFO));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text("adaptive.policy.cooldownValue", policy.minCooldownDays()),
                AdaptiveCards.Tone.NEUTRAL));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text("adaptive.policy.confidence") + " "
                        + AdaptiveCards.confidence(policy.minConfidence().name()),
                AdaptiveCards.Tone.NEUTRAL));
        badges.getChildren().add(AdaptiveCards.badge(
                AdaptiveCards.text("adaptive.policy.windowValue", policy.evaluationWindowDays()),
                AdaptiveCards.Tone.NEUTRAL));
        body.getChildren().add(badges);

        GridPane grid = AdaptiveCards.keyValueGrid();
        int row = 0;
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.policy.version"),
                policy.version());
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.policy.enabled"),
                AdaptiveCards.text(policy.enabled() ? "adaptive.policy.enabled.on"
                        : "adaptive.policy.enabled.off"));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.policy.maxChange"),
                AdaptiveCards.percent(policy.maxChangePerCycle()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.policy.cooldown"),
                AdaptiveCards.text("adaptive.policy.cooldownValue", policy.minCooldownDays()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.policy.confidence"),
                AdaptiveCards.confidence(policy.minConfidence().name()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.policy.window"),
                AdaptiveCards.text("adaptive.policy.windowValue", policy.evaluationWindowDays()));
        FlowPane actions = AdaptiveCards.chipRow();
        for (String action : policy.allowedActions()) {
            actions.getChildren().add(AdaptiveCards.chip(AdaptiveCards.action(action)));
        }
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.policy.allowed"), actions);
        body.getChildren().add(grid);

        SectionHeader guardrailsHeader = new SectionHeader(AdaptiveCards.text("adaptive.policy.guardrails"));
        body.getChildren().add(guardrailsHeader);
        AdaptivePolicy.Guardrails guardrails = policy.guardrails();
        if (!guardrails.valid()) {
            body.getChildren().add(AdaptiveCards.badge(
                    AdaptiveCards.text("adaptive.policy.guardrail.invalid"), AdaptiveCards.Tone.DANGER));
        } else {
            GridPane guard = AdaptiveCards.keyValueGrid();
            int guardRow = 0;
            AdaptiveCards.addKeyValue(guard, guardRow++,
                    AdaptiveCards.text("adaptive.policy.guardrail.maxWeightKg"),
                    guardrails.maxWeightIncreaseKg() > 0
                            ? AdaptiveCards.amount(guardrails.maxWeightIncreaseKg(), "kg") : "—");
            AdaptiveCards.addKeyValue(guard, guardRow++,
                    AdaptiveCards.text("adaptive.policy.guardrail.maxWeightPct"),
                    guardrails.maxWeightIncreasePct() > 0
                            ? AdaptiveCards.number(guardrails.maxWeightIncreasePct()) + "%" : "—");
            AdaptiveCards.addKeyValue(guard, guardRow++,
                    AdaptiveCards.text("adaptive.policy.guardrail.maxVolumePct"),
                    guardrails.maxWeeklyVolumeIncreasePct() > 0
                            ? AdaptiveCards.number(guardrails.maxWeeklyVolumeIncreasePct()) + "%" : "—");
            AdaptiveCards.addKeyValue(guard, guardRow++,
                    AdaptiveCards.text("adaptive.policy.guardrail.minSessions"),
                    String.valueOf(guardrails.minEffectiveSessionsForChange()));
            AdaptiveCards.addKeyValue(guard, guardRow++,
                    AdaptiveCards.text("adaptive.policy.guardrail.maxMisses"),
                    String.valueOf(guardrails.maxConsecutiveMisses()));
            AdaptiveCards.addKeyValue(guard, guardRow++,
                    AdaptiveCards.text("adaptive.policy.guardrail.requireGoal"),
                    AdaptiveCards.text(guardrails.requireActiveGoal()
                            ? "adaptive.yes" : "adaptive.no"));
            FlowPane painFlags = AdaptiveCards.chipRow();
            for (String flag : guardrails.painFlags()) {
                painFlags.getChildren().add(AdaptiveCards.chip(flag));
            }
            AdaptiveCards.addKeyValue(guard, guardRow,
                    AdaptiveCards.text("adaptive.policy.guardrail.painFlags"),
                    painFlags.getChildren().isEmpty() ? AdaptiveCards.kvValue("—") : painFlags);
            body.getChildren().add(guard);
        }
        body.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.policy.rollback.note")));
    }
}