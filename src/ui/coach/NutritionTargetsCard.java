package ui.coach;

import application.nutrition.NutritionPlanService;
import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import intelligence.DataCompleteness;
import intelligence.nutrition.DynamicNutritionService;
import intelligence.nutrition.NutritionAssessment;
import intelligence.nutrition.NutritionDecision;
import intelligence.nutrition.NutritionProfile;
import intelligence.nutrition.NutritionTargets;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import model.BodyMeasurement;
import storage.BodyDataStorage;
import ui.components.EmptyState;
import ui.components.InlineError;
import ui.components.MetricCard;
import ui.components.SectionHeader;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * M3 收口：教练页「营养目标」卡片（ALG-04 的用户入口）。
 *
 * <p>只用 {@link DynamicNutritionService#initialEstimate(NutritionProfile, Double)} 做冷启动初始估计：
 * 没有营养档案时按空档案处理，最新体重来自 {@link BodyDataStorage#getLatestBodyData()}；
 * 缺少体重时诚实返回 INSUFFICIENT 并明确提示「不假设默认体重（如 70kg）」，不显示 0 或虚构目标。</p>
 *
 * <p>安全边界：本卡片不提供自动减脂处方。目标数值只是基于用户自愿提供信息的估计，
 * 不是医学处方；孕期/哺乳期、医疗状况或进食障碍风险只显示转介提示。目标更新与趋势校准
 * 属于后续确认流程，本卡片不自动写入任何目标。</p>
 *
 * <p>语言切换：宿主在语言变化后调用 {@link #refresh()}（或 {@link #updateTexts()}）。</p>
 */
public final class NutritionTargetsCard {

    /** 警告码到 i18n key 的映射；未收录的码原样显示（不隐藏数据层事实）。 */
    private static final Map<String, String> WARNING_KEYS = Map.ofEntries(
            Map.entry("INITIAL_ESTIMATE", "coach.nutrition.warning.initial"),
            Map.entry("COLD_START_MAINTENANCE_ONLY", "coach.nutrition.warning.maintenance.only"),
            Map.entry("ROUGH_START_WEIGHT_X30", "coach.nutrition.warning.rough.start"),
            Map.entry("NO_WEIGHT_NO_ASSUMPTION", "coach.nutrition.warning.no.weight"),
            Map.entry("SEX_UNSPECIFIED_FALLBACK", "coach.nutrition.warning.sex.unknown"),
            Map.entry("ACTIVITY_UNSPECIFIED_FALLBACK", "coach.nutrition.warning.activity.unknown"),
            Map.entry("GOAL_DEFAULTED_MAINTENANCE", "coach.nutrition.warning.goal.default"),
            Map.entry("CALORIE_FLOOR_APPLIED", "coach.nutrition.warning.calorie.floor"),
            Map.entry("UNCERTAINTY_HEURISTIC_ONLY", "coach.nutrition.warning.uncertainty"),
            Map.entry("MINOR_SUPERVISION_RECOMMENDED", "coach.nutrition.warning.minor.supervision"),
            Map.entry("MEDICAL_REFERRAL", "coach.nutrition.warning.medical.referral"),
            Map.entry("PREGNANCY_REFERRAL", "coach.nutrition.warning.pregnancy.referral"),
            Map.entry("EATING_DISORDER_REFERRAL", "coach.nutrition.warning.eating.referral"),
            Map.entry("MINOR_FAT_LOSS_BLOCKED", "coach.nutrition.warning.minor.blocked"),
            Map.entry("MEDICAL_FAT_LOSS_BLOCKED", "coach.nutrition.warning.medical.blocked"),
            Map.entry("SAFETY_MAINTENANCE_ONLY", "coach.nutrition.warning.safety.maintenance"),
            Map.entry("KEPT_CURRENT_INSUFFICIENT_DATA", "coach.nutrition.warning.kept.current"),
            Map.entry("PAUSED_BY_CONTEXT", "coach.nutrition.warning.paused"),
            Map.entry("WEEKLY_ADJUSTMENT_CAPPED", "coach.nutrition.warning.adjustment.capped"),
            Map.entry("MANUAL_OVERRIDES_APPLIED", "coach.nutrition.warning.manual.overrides"));

    private final NutritionProfile explicitProfile;
    private final Supplier<Scene> sceneSupplier;
    private NutritionProfile profile;
    private final NutritionPlanService planService = new NutritionPlanService();
    private final BodyDataStorage bodyDataStorage = new BodyDataStorage();
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private final VBox root = new VBox(8);
    private final VBox content = new VBox(10);
    private final SectionHeader header = new SectionHeader("");
    private final Button recalcButton = new Button();
    private final Button profileButton = new Button();
    private final Button generateButton = new Button();
    private final Button confirmButton = new Button();
    private final Button rejectButton = new Button();
    private final Button historyButton = new Button();
    private final HBox actionsRow = new HBox(8);

    private NutritionAssessment lastAssessment;
    private Double lastWeightKg;
    private LocalDate lastWeightDate;

    /** 从 Fitness Profile 读取档案 + 最新体重的默认卡片。 */
    public NutritionTargetsCard() {
        this(null, null);
    }

    /** 宿主提供场景，用于打开「健身档案/目标」设置对话框。 */
    public NutritionTargetsCard(Supplier<Scene> sceneSupplier) {
        this(null, sceneSupplier);
    }

    /** 指定档案覆盖（测试/嵌入）；null 时每次 refresh 从 FitnessProfileStore 读取。 */
    public NutritionTargetsCard(NutritionProfile profile, Supplier<Scene> sceneSupplier) {
        this.explicitProfile = profile;
        this.profile = profile == null ? NutritionProfile.empty() : profile;
        this.sceneSupplier = sceneSupplier;
        build();
        refresh();
    }

    /** 根节点（插入教练页或饮食页）。 */
    public VBox getView() {
        return root;
    }

    /** 最近一次评估结果；尚未刷新或失败时为 null。 */
    public NutritionAssessment getLastAssessment() {
        return lastAssessment;
    }

    /** 重新读取最新体重并重算初始估计。 */
    public void refresh() {
        content.getChildren().clear();
        try {
            readLatestWeight();
            if (explicitProfile == null) {
                FitnessProfile stored = FitnessProfileStore.load();
                profile = stored.nutrition();
                // 持续评估：档案 + 近 28 天体重 + 近 30 天饮食 + 当前生效目标（ALG-04）。
                lastAssessment = planService.evaluate(LocalDate.now());
            } else {
                lastAssessment = new DynamicNutritionService().initialEstimate(profile, lastWeightKg);
            }
            render(lastAssessment);
            renderActions();
        } catch (RuntimeException ex) {
            lastAssessment = null;
            content.getChildren().add(new InlineError(
                    format("coach.nutrition.failed", messageOf(ex)),
                    text("coach.weekly.retry"),
                    this::refresh));
        }
    }

    /** 语言切换时更新静态文案并用最近一次结果重渲染（不重新读库）。 */
    public void updateTexts() {
        applyTexts();
        if (lastAssessment != null) {
            render(lastAssessment);
        }
    }

    // ------------------------------------------------------------------
    // 数据与渲染
    // ------------------------------------------------------------------

    private void readLatestWeight() {
        BodyMeasurement latest = bodyDataStorage.getLatestBodyData();
        lastWeightKg = latest == null ? null : latest.getWeight();
        lastWeightDate = latest == null ? null : latest.getDate();
    }

    private void build() {
        recalcButton.setOnAction(event -> refresh());
        profileButton.setOnAction(event -> ui.profile.FitnessProfileDialog.show(
                sceneSupplier == null ? null : sceneSupplier.get(), this::refresh));
        profileButton.getStyleClass().add("modern-button");
        generateButton.getStyleClass().add("modern-button");
        confirmButton.getStyleClass().addAll("modern-button", "button-success");
        rejectButton.getStyleClass().add("modern-button");
        historyButton.getStyleClass().add("modern-button");
        generateButton.setOnAction(event -> generateProposal());
        confirmButton.setOnAction(event -> confirmPending());
        rejectButton.setOnAction(event -> rejectPending());
        historyButton.setOnAction(event -> showHistory());
        actionsRow.setAlignment(Pos.CENTER_LEFT);
        actionsRow.getChildren().addAll(generateButton, confirmButton, rejectButton, historyButton);
        HBox headerRow = new HBox(8, header, spacer(), profileButton, recalcButton);
        headerRow.setAlignment(Pos.CENTER_LEFT);
        root.setPadding(new Insets(8, 0, 8, 0));
        root.getChildren().addAll(headerRow, content, actionsRow);
        applyTexts();
    }

    private void applyTexts() {
        header.setTitle(text("coach.nutrition.title"));
        recalcButton.setText(text("coach.nutrition.recalculate"));
        profileButton.setText(text("profile.button"));
        generateButton.setText(text("coach.nutrition.generate"));
        confirmButton.setText(text("coach.nutrition.confirm"));
        rejectButton.setText(text("coach.nutrition.reject"));
        historyButton.setText(text("coach.nutrition.history"));
        renderActions();
    }

    /** 根据最近一次持续评估生成调整提案（不自动生效）。 */
    private void generateProposal() {
        if (lastAssessment == null || lastAssessment.targets() == null) {
            info(text("coach.nutrition.generate.unavailable"));
            return;
        }
        var proposal = planService.proposeAdjustment(lastAssessment, lastAssessment.summary());
        if (proposal.isEmpty()) {
            info(text("coach.nutrition.generate.nochange"));
            return;
        }
        info(format("coach.nutrition.generate.created",
                formatNumber(proposal.get().targets().caloriesKcal(), 0)));
        refresh();
    }

    private void confirmPending() {
        var pending = planService.pending();
        if (pending.isEmpty()) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.setTitle(text("coach.nutrition.confirm"));
        confirm.setHeaderText(text("coach.nutrition.confirm.header"));
        confirm.setContentText(format("coach.nutrition.confirm.body",
                formatNumber(pending.get().targets().caloriesKcal(), 0),
                formatNumber(pending.get().targets().proteinG(), 0)));
        if (confirm.showAndWait().filter(button -> button == ButtonType.OK).isEmpty()) {
            return;
        }
        planService.confirm(pending.get().id());
        refresh();
    }

    private void rejectPending() {
        var pending = planService.pending();
        if (pending.isEmpty()) {
            return;
        }
        planService.reject(pending.get().id());
        refresh();
    }

    private void renderActions() {
        var pending = planService.pending();
        boolean hasPending = pending.isPresent();
        confirmButton.setVisible(hasPending);
        confirmButton.setManaged(hasPending);
        rejectButton.setVisible(hasPending);
        rejectButton.setManaged(hasPending);
        generateButton.setDisable(hasPending || lastAssessment == null
                || lastAssessment.targets() == null);
        historyButton.setDisable(planService.history().isEmpty());
    }

    private void showHistory() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(text("coach.nutrition.history"));
        ui.StyleSupport.applyDialogStyles(dialog, sceneSupplier == null ? null : sceneSupplier.get());
        VBox list = new VBox(8);
        var entries = planService.history();
        for (var entry : entries) {
            Label line = new Label(entry.status() + " · " + entry.targets().caloriesKcal() + " kcal · "
                    + entry.targets().proteinG() + "P / " + entry.targets().fatG() + "F / "
                    + entry.targets().carbsG() + "C · " + entry.source());
            line.setWrapText(true);
            HBox row = new HBox(8, line);
            HBox.setHgrow(line, Priority.ALWAYS);
            if (NutritionPlanService.STATUS_SUPERSEDED.equals(entry.status())
                    || NutritionPlanService.STATUS_ACTIVE.equals(entry.status())) {
                Button rollback = new Button(text("coach.nutrition.rollback"));
                rollback.getStyleClass().add("modern-button");
                rollback.setOnAction(event -> {
                    var proposal = planService.proposeRollback(entry.id());
                    info(text("coach.nutrition.rollback.created"));
                    dialog.close();
                    refresh();
                });
                row.getChildren().add(rollback);
            }
            list.getChildren().add(row);
        }
        dialog.getDialogPane().setContent(new javafx.scene.control.ScrollPane(list));
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.showAndWait();
    }

    private void info(String message) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle(text("coach.nutrition.title"));
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }

    private void render(NutritionAssessment assessment) {
        content.getChildren().clear();
        content.getChildren().add(statusLine(assessment));
        NutritionTargets targets = assessment.targets();
        if (targets == null) {
            content.getChildren().add(new EmptyState(text("coach.nutrition.insufficient.title"),
                    text("coach.nutrition.insufficient.description")));
        } else {
            content.getChildren().add(metrics(targets));
            if (targets.initialEstimate()) {
                content.getChildren().add(hintLabel("coach.nutrition.initial.note", "label-info"));
            }
            content.getChildren().add(uncertaintyLine(targets));
        }
        content.getChildren().add(weightSourceLine());
        if (assessment.decision() == NutritionDecision.REFERRAL_RECOMMENDED) {
            content.getChildren().add(hintLabel("coach.nutrition.referral", "label-warning"));
        }
        addWarnings(assessment);
        content.getChildren().add(hintLabel("coach.nutrition.safety", "label-info"));
    }

    private Label statusLine(NutritionAssessment assessment) {
        Label line = new Label(format("coach.nutrition.status",
                text("coach.nutrition.decision." + assessment.decision().name()),
                completenessText(assessment.dataCompleteness()), assessment.algorithmVersion()));
        line.setWrapText(true);
        line.getStyleClass().add("label-bold-13");
        return line;
    }

    private FlowPane metrics(NutritionTargets targets) {
        FlowPane cards = new FlowPane(10, 10);
        cards.getChildren().add(new MetricCard(text("coach.nutrition.calories"),
                formatNumber(targets.caloriesKcal(), 0), text("coach.nutrition.unit.kcal")));
        cards.getChildren().add(new MetricCard(text("coach.nutrition.protein"),
                formatNumber(targets.proteinG(), 1), text("coach.nutrition.unit.grams")));
        cards.getChildren().add(new MetricCard(text("coach.nutrition.fat"),
                formatNumber(targets.fatG(), 1), text("coach.nutrition.unit.grams")));
        cards.getChildren().add(new MetricCard(text("coach.nutrition.carbs"),
                formatNumber(targets.carbsG(), 1), text("coach.nutrition.unit.grams")));
        return cards;
    }

    private Label uncertaintyLine(NutritionTargets targets) {
        Label line = new Label(targets.hasUncertainty()
                ? format("coach.nutrition.uncertainty", formatNumber(targets.uncertaintyLowKcal(), 0),
                formatNumber(targets.uncertaintyHighKcal(), 0))
                : text("coach.nutrition.uncertainty.none"));
        line.setWrapText(true);
        line.getStyleClass().add("label-info");
        return line;
    }

    private Label weightSourceLine() {
        Label line = new Label(lastWeightKg == null
                ? text("coach.nutrition.no.weight")
                : format("coach.nutrition.weight.source", formatNumber(lastWeightKg, 1),
                lastWeightDate == null ? "-" : lastWeightDate));
        line.setWrapText(true);
        line.getStyleClass().add("label-info");
        return line;
    }

    private void addWarnings(NutritionAssessment assessment) {
        LinkedHashSet<String> texts = new LinkedHashSet<>();
        for (String code : assessment.warnings()) {
            String key = WARNING_KEYS.get(code);
            String value = key == null ? code : text(key);
            if (value != null && !value.isBlank()) {
                texts.add(value);
            }
        }
        if (texts.isEmpty()) {
            return;
        }
        Label line = new Label(format("coach.nutrition.warnings.line",
                String.join(text("coach.nutrition.warning.separator"), texts)));
        line.setWrapText(true);
        line.getStyleClass().add("label-warning");
        content.getChildren().add(line);
    }

    private Label hintLabel(String key, String styleClass) {
        Label label = new Label(text(key));
        label.setWrapText(true);
        label.getStyleClass().add(styleClass);
        return label;
    }

    private static Region spacer() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private String completenessText(DataCompleteness completeness) {
        DataCompleteness value = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
        return text("coach.common.completeness." + value.name());
    }

    private static String formatNumber(double value, int decimals) {
        String text = String.format(Locale.ROOT, "%." + decimals + "f", value);
        if (decimals > 0 && text.contains(".")) {
            text = text.replaceAll("0+$", "").replaceAll("\\.$", "");
        }
        return text.equals("-0") ? "0" : text;
    }

    private static String messageOf(RuntimeException ex) {
        if (ex == null) {
            return "";
        }
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    private String text(String key) {
        return languageManager.getString(key);
    }

    private String format(String key, Object... args) {
        return java.text.MessageFormat.format(text(key), args);
    }
}