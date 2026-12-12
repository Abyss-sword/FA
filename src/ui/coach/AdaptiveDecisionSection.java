package ui.coach;

import application.adaptive.DecisionBasis;
import application.adaptive.DecisionEvent;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ui.components.EmptyState;
import ui.components.SectionHeader;
import ui.design.ThemeTokens;
import ui.motion.Motion;
import util.SimpleJson;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 决策历史：可选择的不可变列表 + 选中决策的结构化依据。
 *
 * <p>选择由 {@link AdaptiveSelection} 持有，refresh 不会清空详情；默认选中最新一条，
 * 用户选择后保留。证据引用渲染为“类型 · 短 ID”胶囊，不直接显示 JSON。</p>
 */
final class AdaptiveDecisionSection {

    interface Host {
        void selectDecision(String id);

        void evaluateGoal();
    }

    private static final int DECISION_MAX_AGE_DAYS = 14;

    private final Host host;
    private final VBox card = AdaptiveCards.card("adaptive-decisions");
    private final SectionHeader header = new SectionHeader("");
    private final VBox body = new VBox(ThemeTokens.Spacing.MD);
    private final VBox list = new VBox(ThemeTokens.Spacing.XS);
    private final VBox detail = new VBox(ThemeTokens.Spacing.SM);
    private String lastDetailKey = "";

    AdaptiveDecisionSection(Host host) {
        this.host = host;
        header.setTitle(AdaptiveCards.text("adaptive.decisions.title"));
        detail.setId("adaptive-decision-detail");
        detail.getStyleClass().add("adaptive-decision-detail");
        body.getChildren().addAll(list, detail);
        card.getChildren().addAll(header, body);
    }

    Node getView() {
        return card;
    }

    void render(boolean goalExists, List<DecisionEvent> decisions, DecisionEvent selected) {
        header.setTitle(AdaptiveCards.text("adaptive.decisions.title"));
        Label count = AdaptiveCards.chip(
                AdaptiveCards.text("adaptive.decisions.count", decisions == null ? 0 : decisions.size()));
        header.setActions(count);
        body.getChildren().clear();
        if (!goalExists) {
            EmptyState empty = new EmptyState(AdaptiveCards.text("adaptive.decisions.empty"),
                    AdaptiveCards.text("adaptive.decisions.noGoal"));
            empty.getStyleClass().add("adaptive-empty-compact");
            body.getChildren().add(empty);
            lastDetailKey = "";
            return;
        }
        if (decisions == null || decisions.isEmpty()) {
            Button evaluate = new Button(AdaptiveCards.text("adaptive.decisions.empty.evaluate"));
            evaluate.setId("adaptive-evaluate-empty");
            evaluate.getStyleClass().setAll("modern-button", "button-primary");
            evaluate.setMinWidth(90);
            evaluate.setOnAction(event -> host.evaluateGoal());
            EmptyState empty = new EmptyState(AdaptiveCards.text("adaptive.decisions.empty"),
                    AdaptiveCards.text("adaptive.decisions.empty.desc"), evaluate);
            empty.getStyleClass().add("adaptive-empty-compact");
            body.getChildren().add(empty);
            lastDetailKey = "";
            return;
        }
        list.getChildren().clear();
        int index = 0;
        for (DecisionEvent event : decisions) {
            Button row = decisionRow(event, selected != null && selected.id().equals(event.id()), index++);
            list.getChildren().add(row);
        }
        body.getChildren().addAll(list, detail);
        renderDetail(selected);
    }

    private Button decisionRow(DecisionEvent event, boolean selected, int index) {
        Button row = new Button();
        row.setId("adaptive-decision-row-" + index);
        row.setUserData(event.id());
        row.getStyleClass().add("adaptive-decision-row");
        if (selected) {
            row.getStyleClass().add("adaptive-decision-row-selected");
        }
        row.setMaxWidth(Double.MAX_VALUE);
        row.setAlignment(Pos.CENTER_LEFT);
        String title = AdaptiveCards.action(event.action()) + "  "
                + AdaptiveCards.dateTime(event.createdAt()) + "  ·  "
                + AdaptiveCards.confidence(event.basis().confidence());
        row.setText(title + "\n" + reasonText(event));
        row.setWrapText(true);
        row.setTextAlignment(javafx.scene.text.TextAlignment.LEFT);
        row.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        row.setOnAction(action -> host.selectDecision(event.id()));
        return row;
    }

    private void renderDetail(DecisionEvent event) {
        detail.getChildren().clear();
        if (event == null) {
            detail.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.decisions.selectHint")));
            lastDetailKey = "";
            return;
        }
        String key = event.id() + "#" + event.basis().metricId() + "#" + event.proposedChangeJson();
        boolean animate = lastDetailKey != null && !lastDetailKey.equals(key);
        lastDetailKey = key;

        HBox head = AdaptiveCards.line(
                AdaptiveCards.badge(AdaptiveCards.action(event.action()), actionTone(event.action())),
                AdaptiveCards.spacer(),
                AdaptiveCards.chip(AdaptiveCards.dateTime(event.createdAt())));
        detail.getChildren().add(head);

        FlowPane reasons = AdaptiveCards.chipRow();
        for (String code : event.reasonCodes()) {
            reasons.getChildren().add(AdaptiveCards.chip(AdaptiveCards.reason(code)));
        }
        if (!reasons.getChildren().isEmpty()) {
            detail.getChildren().add(detailHeading("adaptive.decisions.reasonCodes"));
            detail.getChildren().add(reasons);
        }

        DecisionBasis basis = event.basis();
        if (basis.rationale() != null && !basis.rationale().isBlank()) {
            detail.getChildren().add(detailHeading("adaptive.decisions.rationale"));
            detail.getChildren().add(AdaptiveCards.rationale(basis.rationale()));
        }

        GridPane grid = AdaptiveCards.keyValueGrid();
        int row = 0;
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.metric"),
                AdaptiveCards.metricLabel(basis.metricId()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.metricValue"),
                basis.metricValue() == null ? "—"
                        : AdaptiveCards.amount(basis.metricValue(), basis.metricUnit()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.metricWindow"),
                blankToDash(basis.metricWindow()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.baseline"),
                basis.baselineValue() == null ? "—"
                        : AdaptiveCards.amount(basis.baselineValue(), basis.metricUnit()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.confidence"),
                AdaptiveCards.confidence(basis.confidence()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.goalRevision"),
                basis.goalRevision() == null ? "—"
                        : AdaptiveCards.text("adaptive.goal.version", basis.goalRevision()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.direction"),
                basis.suggestedDirection().isBlank() ? "—"
                        : AdaptiveCards.direction(basis.suggestedDirection()));
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.actor"),
                event.actor());
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.algorithm"),
                blankToDash(event.algorithmVersion()));
        Label dataset = AdaptiveCards.kvValue(AdaptiveCards.shortVersion(basis.datasetVersion()));
        AdaptiveCards.installTooltip(dataset, basis.datasetVersion());
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.dataset"), dataset);
        AdaptiveCards.addKeyValue(grid, row++, AdaptiveCards.text("adaptive.decisions.policyParams"),
                policyParamsNode(basis.policyParamsJson()));
        detail.getChildren().add(grid);

        detail.getChildren().add(detailHeading("adaptive.decisions.evidence"));
        if (basis.evidenceRefs().isEmpty()) {
            detail.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.decisions.evidence.none")));
        } else {
            FlowPane evidence = AdaptiveCards.chipRow();
            for (String ref : basis.evidenceRefs()) {
                evidence.getChildren().add(AdaptiveCards.evidenceChip(ref));
            }
            detail.getChildren().add(evidence);
        }
        if (basis.equals(DecisionBasis.unknown())) {
            detail.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.decisions.legacy")));
        }
        if (!"PROPOSE_CHANGE".equals(event.action())) {
            detail.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.decisions.notProposable")));
        } else if (expired(event)) {
            detail.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.decisions.expired")));
        }
        detail.getChildren().add(AdaptiveCards.note(AdaptiveCards.text("adaptive.decisions.risk.text")));
        if (animate) {
            Motion.detailIn(detail);
        }
    }

    private Node policyParamsNode(String json) {
        if (json == null || json.isBlank() || "{}".equals(json.trim())) {
            return AdaptiveCards.kvValue("—");
        }
        try {
            Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(json));
            FlowPane chips = AdaptiveCards.chipRow();
            String version = SimpleJson.string(map, "version");
            if (version != null && !version.isBlank()) {
                chips.getChildren().add(AdaptiveCards.chip(
                        AdaptiveCards.text("adaptive.policy.version") + " " + version));
            }
            double maxChange = SimpleJson.number(map, "maxChangePerCycle", -1);
            if (maxChange >= 0) {
                chips.getChildren().add(AdaptiveCards.chip(
                        AdaptiveCards.text("adaptive.policy.maxChange") + " "
                                + AdaptiveCards.percent(maxChange)));
            }
            double cooldown = SimpleJson.number(map, "minCooldownDays", -1);
            if (cooldown >= 0) {
                chips.getChildren().add(AdaptiveCards.chip(
                        AdaptiveCards.text("adaptive.policy.cooldownValue",
                                AdaptiveCards.number(cooldown))));
            }
            String confidence = SimpleJson.string(map, "requiredConfidence");
            if (confidence != null && !confidence.isBlank()) {
                chips.getChildren().add(AdaptiveCards.chip(
                        AdaptiveCards.text("adaptive.policy.confidence") + " "
                                + AdaptiveCards.confidence(confidence)));
            }
            double window = SimpleJson.number(map, "evaluationWindowDays", -1);
            if (window >= 0) {
                chips.getChildren().add(AdaptiveCards.chip(
                        AdaptiveCards.text("adaptive.policy.windowValue",
                                AdaptiveCards.number(window))));
            }
            return chips.getChildren().isEmpty() ? AdaptiveCards.kvValue("—") : chips;
        } catch (RuntimeException malformed) {
            return AdaptiveCards.kvValue("—");
        }
    }

    private static Label detailHeading(String key) {
        Label label = new Label(AdaptiveCards.text(key));
        label.getStyleClass().add("adaptive-detail-heading");
        return label;
    }

    private static Label timeLabel(String iso) {
        Label label = new Label(AdaptiveCards.dateTime(iso));
        label.getStyleClass().add("adaptive-row-time");
        return label;
    }

    private static String reasonText(DecisionEvent event) {
        if (event.reasonCodes().isEmpty()) {
            return AdaptiveCards.text("adaptive.decisions.reason") + " —";
        }
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < Math.min(2, event.reasonCodes().size()); i++) {
            if (i > 0) {
                text.append(" · ");
            }
            text.append(AdaptiveCards.reason(event.reasonCodes().get(i)));
        }
        if (event.reasonCodes().size() > 2) {
            text.append(" · ").append("+").append(event.reasonCodes().size() - 2);
        }
        return text.toString();
    }

    static boolean expired(DecisionEvent event) {
        if (event == null || event.createdAt() == null || event.createdAt().isBlank()) {
            return false;
        }
        try {
            return Instant.parse(event.createdAt())
                    .plus(Duration.ofDays(DECISION_MAX_AGE_DAYS)).isBefore(Instant.now());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static String blankToDash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    private static AdaptiveCards.Tone actionTone(String action) {
        return switch (action) {
            case "PROPOSE_CHANGE" -> AdaptiveCards.Tone.PRIMARY;
            case "HOLD", "REVERSAL_PROPOSED" -> AdaptiveCards.Tone.INFO;
            case "CONFIRM" -> AdaptiveCards.Tone.SUCCESS;
            case "REJECT", "APPLY_CONFLICT", "APPLY_FAILED" -> AdaptiveCards.Tone.DANGER;
            case "COLLECT_MORE_DATA", "REVIEW" -> AdaptiveCards.Tone.WARNING;
            default -> AdaptiveCards.Tone.NEUTRAL;
        };
    }
}