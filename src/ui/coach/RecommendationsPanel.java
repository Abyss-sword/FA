package ui.coach;

import application.DomainError;
import application.ProposalService;
import application.RecommendationCoordinator;
import intelligence.Recommendation;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import util.LanguageManager;
import model.TrainingPlan;
import ui.AlertSink;
import ui.Toast;
import ui.components.ConfirmDialog;
import ui.components.SectionHeader;

import java.text.MessageFormat;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * M2 教练页「训练建议」面板：ALG-01~03 建议 + 提案确认闭环。
 *
 * <p>只展示建议与证据摘要；采纳需经 {@link ConfirmDialog} 二次确认，确认后由
 * ProposalService 单事务应用；忽略只改建议/提案状态，不写日程。
 */
public final class RecommendationsPanel {

    private static final Map<String, String> REASON_KEYS = Map.ofEntries(
            Map.entry("ALL_SETS_AT_REP_MAX", "coach.rec.reason.all.sets.repmax"),
            Map.entry("EFFORT_GATE_PASSED", "coach.rec.reason.effort.passed"),
            Map.entry("EFFORT_GATE_FAILED", "coach.rec.reason.effort.failed"),
            Map.entry("HISTORY_GATE_PASSED", "coach.rec.reason.history.passed"),
            Map.entry("HISTORY_GATE_FAILED", "coach.rec.reason.history.failed"),
            Map.entry("LOAD_STEP_MISSING", "coach.rec.reason.load.step.missing"),
            Map.entry("TARGET_LOAD_MISSING", "coach.rec.reason.target.load.missing"),
            Map.entry("LOAD_DERIVED_FROM_HISTORY", "coach.rec.reason.load.derived"),
            Map.entry("INCREASE_ROUNDED_TO_EQUIPMENT_STEP", "coach.rec.reason.rounded"),
            Map.entry("MISSING_HISTORY", "coach.rec.reason.missing.history"),
            Map.entry("NO_COMPARABLE_SESSION", "coach.rec.reason.no.comparable"),
            Map.entry("INCOMPATIBLE_HISTORY", "coach.rec.reason.incompatible"),
            Map.entry("PAIN_REPORTED", "coach.rec.reason.pain"),
            Map.entry("FAILED_SET", "coach.rec.reason.failed.set"),
            Map.entry("REVIEW_LOAD_OR_RECOVERY", "coach.rec.reason.review"),
            Map.entry("ACWR_UNAVAILABLE", "coach.rec.reason.acwr.unavailable"),
            Map.entry("ACWR_DESCRIPTIVE_ONLY", "coach.rec.reason.acwr.descriptive"),
            Map.entry("NO_TRAINING_RECORD", "coach.rec.reason.no.training"),
            Map.entry("TIME_UNKNOWN", "coach.rec.reason.time.unknown"),
            Map.entry("SUBJECTIVE_INPUT_MISSING", "coach.rec.reason.subjective.missing"));

    private final java.util.function.Supplier<Scene> ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final Runnable onChanged;
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final RecommendationCoordinator coordinator = new RecommendationCoordinator();
    private final VBox listBox = new VBox(8);
    private final VBox root = new VBox(8);
    private final SectionHeader titleHeader = new SectionHeader("");
    private final Button generateButton = new Button();
    private final Button refreshButton = new Button();

    public RecommendationsPanel(java.util.function.Supplier<Scene> ownerScene, TrainingPlan plan,
                                AlertSink alertSink, Runnable onChanged) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
        this.onChanged = onChanged;
        build();
    }

    /** 根节点（插入教练页顶部）。 */
    public VBox getView() {
        return root;
    }

    private void build() {
        generateButton.getStyleClass().addAll("modern-button", "button-default");
        generateButton.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        generateButton.setOnAction(event -> generate());
        refreshButton.getStyleClass().addAll("modern-button", "button-quiet");
        refreshButton.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        refreshButton.setOnAction(event -> refresh());
        titleHeader.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        HBox header = new HBox(8, titleHeader, spacer(), generateButton, refreshButton);
        header.setAlignment(Pos.CENTER_LEFT);
        root.setPadding(new Insets(8, 0, 8, 0));
        root.getChildren().addAll(header, listBox);
        updateTexts();
    }

    /** 语言切换后刷新标题、按钮与列表文案。 */
    public void updateTexts() {
        titleHeader.setTitle(text("coach.rec.title"));
        generateButton.setText(text("coach.rec.generate"));
        refreshButton.setText(text("coach.rec.refresh"));
        refresh();
    }
    /** 重新加载 ACTIVE 建议。 */
    public void refresh() {
        listBox.getChildren().clear();
        List<RecommendationCoordinator.ActiveRecommendation> active = coordinator.listActive();
        if (active.isEmpty()) {
            Label empty = new Label(text("coach.rec.empty"));
            empty.getStyleClass().add("label-info");
            empty.setWrapText(true);
            listBox.getChildren().add(empty);
            return;
        }
        for (RecommendationCoordinator.ActiveRecommendation item : active) {
            listBox.getChildren().add(card(item));
        }
    }

    private void generate() {
        try {
            RecommendationCoordinator.GenerationReport report = coordinator.generate(plan,
                    LocalDate.now(), 14);
            Toast.show(ownerScene.get(), format("coach.rec.generated",
                    report.progressionCreated() + report.loadRecoveryCreated(),
                    report.skippedDuplicates()));
            refresh();
            if (onChanged != null) {
                onChanged.run();
            }
        } catch (RuntimeException ex) {
            alertSink.show(javafx.scene.control.Alert.AlertType.ERROR, "alert.title.error",
                    "coach.rec.failed", ex.getMessage());
        }
    }

    private VBox card(RecommendationCoordinator.ActiveRecommendation item) {
        Recommendation recommendation = item.recommendation();
        Label type = new Label(text("coach.rec.type." + recommendation.type().name()));
        type.getStyleClass().add("label-subtitle");
        Label summary = new Label(recommendation.summary());
        summary.setWrapText(true);
        Label meta = new Label(format("coach.rec.meta",
                recommendation.decision(),
                text("coach.rec.confidence." + recommendation.confidenceClass().name()))
                + " · " + format("coach.rec.evidence", recommendation.evidenceRefs().size()));
        meta.getStyleClass().add("label-info");
        VBox card = new VBox(4, type, summary, meta);
        card.getStyleClass().add("panel");
        card.setPadding(new Insets(8));
        if (!recommendation.reasonCodes().isEmpty()) {
            Label reasons = new Label(reasonText(recommendation.reasonCodes()));
            reasons.getStyleClass().add("label-info");
            reasons.setWrapText(true);
            card.getChildren().add(reasons);
        }
        HBox actions = new HBox(8);
        if (item.hasProposal()) {
            Button accept = new Button(text("coach.rec.accept"));
            accept.getStyleClass().addAll("modern-button", "button-primary");
            accept.setOnAction(event -> accept(item));
            actions.getChildren().add(accept);
        } else {
            Label note = new Label(text("coach.rec.no.proposal"));
            note.getStyleClass().add("label-info");
            actions.getChildren().add(note);
        }
        Button dismiss = new Button(text("coach.rec.dismiss"));
        dismiss.getStyleClass().addAll("modern-button", "button-quiet");
        dismiss.setOnAction(event -> dismiss(item));
        actions.getChildren().add(dismiss);
        card.getChildren().add(actions);
        return card;
    }

    private void accept(RecommendationCoordinator.ActiveRecommendation item) {
        ProposalService.ProposalView view = coordinator.proposalView(item.proposalId()).orElse(null);
        String detail;
        if (view != null && view.payload() != null) {
            detail = format("coach.rec.confirm.detail", view.payload().exerciseName(),
                    formatKg(view.payload().fromWeightKg()), formatKg(view.payload().toWeightKg()));
        } else {
            detail = item.recommendation().summary();
        }
        boolean confirmed = ConfirmDialog.show(ownerScene.get(), text("coach.rec.confirm.title"),
                detail, text("coach.rec.accept"), text("button.cancel"));
        if (!confirmed) {
            return;
        }
        try {
            coordinator.accept(item.proposalId());
            Toast.show(ownerScene.get(), text("coach.rec.applied"));
            refresh();
            if (onChanged != null) {
                onChanged.run();
            }
        } catch (DomainError conflict) {
            if (conflict.getCode() == DomainError.Code.CONFLICT) {
                alertSink.show(javafx.scene.control.Alert.AlertType.WARNING, "alert.title.warning",
                        "coach.rec.conflict");
                refresh();
            } else {
                alertSink.show(javafx.scene.control.Alert.AlertType.ERROR, "alert.title.error",
                        "coach.rec.failed", conflict.getMessage());
            }
        }
    }

    private void dismiss(RecommendationCoordinator.ActiveRecommendation item) {
        try {
            coordinator.dismiss(item.proposalId(), item.recommendation().id());
            Toast.show(ownerScene.get(), text("coach.rec.dismissed"));
            refresh();
            if (onChanged != null) {
                onChanged.run();
            }
        } catch (RuntimeException ex) {
            alertSink.show(javafx.scene.control.Alert.AlertType.ERROR, "alert.title.error",
                    "coach.rec.failed", ex.getMessage());
        }
    }

    private String reasonText(List<String> codes) {
        StringBuilder sb = new StringBuilder();
        for (String code : codes) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            String key = REASON_KEYS.get(code);
            sb.append(key == null ? code : text(key));
        }
        return sb.toString();
    }

    private String formatKg(double kg) {
        String text = String.format(java.util.Locale.ROOT, "%.1f", kg);
        return text.endsWith(".0") ? text.substring(0, text.length() - 2) : text;
    }

    private static Region spacer() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private String text(String key) {
        return languageManager.getString(key);
    }

    private String format(String key, Object... args) {
        return MessageFormat.format(text(key), args);
    }
}