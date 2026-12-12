package ui.coach;

import intelligence.DataCompleteness;
import intelligence.nutrition.DecisionSummary;
import intelligence.nutrition.DietWeekSummary;
import intelligence.nutrition.NutritionAlgorithmVersion;
import intelligence.nutrition.PlannedExerciseSnapshot;
import intelligence.nutrition.PlannedWorkoutSnapshot;
import intelligence.nutrition.PrEvent;
import intelligence.nutrition.ReviewBasis;
import intelligence.nutrition.ReviewWindow;
import intelligence.nutrition.WeeklyReview;
import intelligence.nutrition.WeeklyReviewRequest;
import intelligence.nutrition.WeeklyReviewService;
import intelligence.nutrition.WeeklySuggestion;
import intelligence.nutrition.WeightTrend;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import model.BodyMeasurement;
import model.DietEntry;
import model.TrainingPlan;
import model.TrainingSession;
import service.PlannedWorkoutStore;
import storage.BodyDataStorage;
import storage.DietStorage;
import ui.Toast;
import ui.components.EmptyState;
import ui.components.InlineError;
import ui.components.MetricCard;
import ui.components.SectionHeader;
import util.LanguageManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * M3 收口：教练页「本周周报」面板（ALG-05 的用户入口）。
 *
 * <p>数据编排：训练会话取自 {@code plan.getSessions()}（窗口前的历史用于计算 PR 基线）；
 * 饮食取最近 14 天；身体测量取最近 8 周（周报内部只使用窗口末日前 28 天）；计划日程取
 * {@link PlannedWorkoutStore#load(TrainingPlan)}。所有数值由 {@link WeeklyReviewService} 计算，
 * 本类只做展示与本地化，不自行推算趋势。</p>
 *
 * <p>诚实化约定：缺失数据一律显示「—」并给出缺失原因，绝不显示为 0 或“持平”；
 * PR 只在窗口之前确有历史基线时计数；未采纳建议只汇总状态、不做归因。窗口口径
 * （自然周 / 滚动 7 日）显式可见、可切换。</p>
 *
 * <p>语言切换：宿主在 {@code LanguageManager} 语言变化后调用 {@link #refresh()}（或
 * {@link #updateTexts()}），本类不注册全局监听器，因此没有需要释放的监听资源。</p>
 */
public final class WeeklyReviewPanel {

    /** 建议码到 i18n key 的映射；未收录的码原样显示（不隐藏数据层事实）。 */
    private static final Map<String, String> SUGGESTION_KEYS = Map.ofEntries(
            Map.entry("SUGGESTION_DIET_RECORDING_INCOMPLETE", "coach.weekly.suggestion.diet.incomplete"),
            Map.entry("SUGGESTION_PLANNED_COMPLETION_LOW", "coach.weekly.suggestion.plan.low"),
            Map.entry("SUGGESTION_WEIGHT_SAMPLES_INSUFFICIENT", "coach.weekly.suggestion.weight.samples"),
            Map.entry("SUGGESTION_DECISIONS_PENDING", "coach.weekly.suggestion.decisions.pending"),
            Map.entry("SUGGESTION_NO_SESSIONS_RECORDED", "coach.weekly.suggestion.no.sessions"));

    /** 警告码到 i18n key 的映射；未收录的码原样显示。 */
    private static final Map<String, String> WARNING_KEYS = Map.ofEntries(
            Map.entry("WINDOW_ONLY_DATA", "coach.weekly.warning.window.only"),
            Map.entry("WEIGHT_TREND_INSUFFICIENT", "coach.weekly.warning.weight.insufficient"),
            Map.entry("DIET_RECORDS_INSUFFICIENT", "coach.weekly.warning.diet.insufficient"),
            Map.entry("NO_PLANNED_WORKOUTS", "coach.weekly.warning.no.plan"),
            Map.entry("NO_DUE_PLANNED_SETS", "coach.weekly.warning.no.due.sets"),
            Map.entry("NO_DECISION_HISTORY", "coach.weekly.warning.no.decisions"),
            Map.entry("DIET_LEGACY_COMPLETENESS_UNKNOWN", "coach.weekly.warning.diet.legacy"));

    /** 饮食回看天数（任务口径：近 14 天，覆盖自然周 + 缓冲）。 */
    private static final int DIET_LOOKBACK_DAYS = 14;
    /** 身体测量回看周数（周报内部只用窗口末日前 28 天）。 */
    private static final int BODY_LOOKBACK_WEEKS = 8;

    private final TrainingPlan plan;
    private final Supplier<Scene> ownerScene;
    private final Runnable onChanged;
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final WeeklyReviewService reviewService = new WeeklyReviewService();
    private final DietStorage dietStorage = new DietStorage();
    private final BodyDataStorage bodyDataStorage = new BodyDataStorage();

    private final VBox root = new VBox(8);
    private final VBox content = new VBox(10);
    private final HBox controls = new HBox(8);
    private ComboBox<ReviewBasis> basisBox;
    private final Button refreshButton = new Button();
    private final Button recordButton = new Button();
    private final SectionHeader header = new SectionHeader("");
    private final Label basisLabel = new Label();

    private Runnable openTrainingAction;
    private WeeklyReview lastReview;

    /** 只带刷新回调的构造（记录训练入口由 {@link #setOpenTrainingAction(Runnable)} 注入）。 */
    public WeeklyReviewPanel(TrainingPlan plan, Runnable onChanged) {
        this(plan, null, onChanged);
    }

    /**
     * 完整构造。
     *
     * @param plan        当前训练计划（训练会话从 plan.getSessions() 读取，可空）
     * @param ownerScene  宿主场景提供者，用于可选提示；可空
     * @param onChanged   数据变化回调（例如记录训练后刷新宿主页面）；可空
     */
    public WeeklyReviewPanel(TrainingPlan plan, Supplier<Scene> ownerScene, Runnable onChanged) {
        this.plan = plan;
        this.ownerScene = ownerScene;
        this.onChanged = onChanged;
        initBasisBox();
        build();
        refresh();
    }

    /** 根节点（插入教练页）。 */
    public VBox getView() {
        return root;
    }

    /** 注入「去记录训练」入口；为空时按钮退化为刷新回调。 */
    public void setOpenTrainingAction(Runnable openTrainingAction) {
        this.openTrainingAction = openTrainingAction;
    }

    /** 当前统计口径；null 时重置为默认自然周。 */
    public void setBasis(ReviewBasis basis) {
        basisBox.setValue(basis == null ? ReviewBasis.NATURAL_WEEK : basis);
    }

    /** 最近一次生成的周报；尚无结果（未刷新或失败）时为 null。 */
    public WeeklyReview getLastReview() {
        return lastReview;
    }

    /** 重新读取数据并渲染；语言切换后由宿主调用。 */
    public void refresh() {
        content.getChildren().clear();
        try {
            WeeklyReview review = generateReview();
            lastReview = review;
            render(review);
        } catch (RuntimeException ex) {
            lastReview = null;
            content.getChildren().add(new InlineError(
                    format("coach.weekly.failed", messageOf(ex)),
                    text("coach.weekly.retry"),
                    this::refresh));
        }
    }

    /** 语言切换时更新静态文案并用最近一次结果重渲染（不重新读库）。 */
    public void updateTexts() {
        applyTexts();
        if (lastReview != null) {
            render(lastReview);
        }
    }

    // ------------------------------------------------------------------
    // 数据编排
    // ------------------------------------------------------------------

    private WeeklyReview generateReview() {
        LocalDate today = LocalDate.now();
        ZoneId zone = ZoneId.systemDefault();
        ReviewBasis basis = basisBox.getValue() == null ? ReviewBasis.NATURAL_WEEK : basisBox.getValue();
        ReviewWindow window = ReviewWindow.resolve(basis, today, zone);
        List<TrainingSession> sessions = plan == null ? List.of() : new ArrayList<>(plan.getSessions());
        List<DietEntry> dietEntries = dietStorage.entriesBetween(
                today.minusDays(DIET_LOOKBACK_DAYS - 1L), today);
        List<BodyMeasurement> measurements = recentMeasurements(today);
        List<PlannedWorkoutSnapshot> planned = plannedSnapshots();
        WeeklyReviewRequest request = new WeeklyReviewRequest(basis, today, zone, sessions, dietEntries,
                measurements, planned, List.of(), LocalDateTime.now());
        return reviewService.review(request);
    }

    /** 最近 8 周身体测量（按日期升序，只保留有日期的记录）。 */
    private List<BodyMeasurement> recentMeasurements(LocalDate today) {
        LocalDate from = today.minusWeeks(BODY_LOOKBACK_WEEKS);
        List<BodyMeasurement> result = new ArrayList<>();
        for (BodyMeasurement measurement : bodyDataStorage.loadAllBodyData()) {
            if (measurement == null || measurement.getDate() == null) {
                continue;
            }
            if (!measurement.getDate().isBefore(from) && !measurement.getDate().isAfter(today)) {
                result.add(measurement);
            }
        }
        result.sort((left, right) -> left.getDate().compareTo(right.getDate()));
        return result;
    }

    /** 计划日程快照：旧接口 planned_workout 镜像（含组数），窗口过滤交给周报服务。 */
    private List<PlannedWorkoutSnapshot> plannedSnapshots() {
        List<PlannedWorkoutSnapshot> result = new ArrayList<>();
        for (PlannedWorkoutStore.PlannedWorkout workout : PlannedWorkoutStore.load(plan)) {
            if (workout == null || workout.date() == null) {
                continue;
            }
            List<PlannedExerciseSnapshot> exercises = new ArrayList<>();
            if (workout.exercises() != null) {
                for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                    if (exercise == null || exercise.name() == null || exercise.name().isBlank()) {
                        continue;
                    }
                    Double weight = exercise.weight() > 0 ? exercise.weight() : null;
                    Integer reps = exercise.reps() > 0 ? exercise.reps() : null;
                    exercises.add(new PlannedExerciseSnapshot(exercise.name(),
                            Math.max(0, exercise.sets()), reps, weight));
                }
            }
            result.add(new PlannedWorkoutSnapshot(workout.date(), workout.name(), null, exercises));
        }
        return result;
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    private void build() {
        refreshButton.setOnAction(event -> refresh());
        recordButton.setOnAction(event -> openTraining());
        basisLabel.getStyleClass().add("label-info");
        controls.getChildren().addAll(basisLabel, basisBox, recordButton, refreshButton);
        controls.setAlignment(Pos.CENTER_LEFT);
        HBox headerRow = new HBox(8, header, spacer(), controls);
        headerRow.setAlignment(Pos.CENTER_LEFT);
        root.setPadding(new Insets(8, 0, 8, 0));
        root.getChildren().addAll(headerRow, content);
        applyTexts();
    }

    private void applyTexts() {
        header.setTitle(text("coach.weekly.title"));
        basisLabel.setText(text("coach.weekly.basis.label"));
        refreshButton.setText(text("coach.weekly.refresh"));
        recordButton.setText(text("coach.weekly.record"));
        replaceBasisBox();
    }

    private void initBasisBox() {
        basisBox = createBasisBox();
        installBasisListener(basisBox);
    }

    private ComboBox<ReviewBasis> createBasisBox() {
        ComboBox<ReviewBasis> box = new ComboBox<>();
        box.getItems().addAll(ReviewBasis.NATURAL_WEEK, ReviewBasis.ROLLING_7D);
        box.setConverter(basisConverter());
        box.setValue(ReviewBasis.NATURAL_WEEK);
        return box;
    }

    private void installBasisListener(ComboBox<ReviewBasis> box) {
        box.valueProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue != null && newValue != oldValue) {
                refresh();
            }
        });
    }

    /** 语言切换时替换下拉框（ComboBox 展示文案需要新控件实例才会用新文案）。 */
    private void replaceBasisBox() {
        ReviewBasis selected = basisBox == null ? null : basisBox.getValue();
        int index = basisBox == null ? -1 : controls.getChildren().indexOf(basisBox);
        ComboBox<ReviewBasis> replacement = createBasisBox();
        replacement.setValue(selected);
        installBasisListener(replacement);
        if (index >= 0) {
            controls.getChildren().set(index, replacement);
        }
        basisBox = replacement;
    }

    private StringConverter<ReviewBasis> basisConverter() {
        return new StringConverter<>() {
            @Override
            public String toString(ReviewBasis item) {
                return item == null ? "" : text("coach.weekly.basis." + item.name());
            }

            @Override
            public ReviewBasis fromString(String string) {
                return null;
            }
        };
    }

    private void render(WeeklyReview review) {
        content.getChildren().clear();
        content.getChildren().add(windowLine(review));
        content.getChildren().add(statusLine(review));
        addEmptyStateIfNeeded(review);
        content.getChildren().add(metricsSection(review));
        addPersonalRecords(review);
        addDietDetail(review);
        addWeightDetail(review);
        addSuggestions(review);
        addWarnings(review);
        addDecisionSummary(review);
        Label nonAttribution = new Label(text("coach.weekly.non.attribution"));
        nonAttribution.setWrapText(true);
        nonAttribution.getStyleClass().add("label-info");
        content.getChildren().add(nonAttribution);
    }

    private Label windowLine(WeeklyReview review) {
        ReviewWindow window = review.window();
        Label line = new Label(format("coach.weekly.window", window.start(), window.end(),
                text("coach.weekly.basis." + window.basis().name())));
        line.getStyleClass().add("label-bold-13");
        line.setWrapText(true);
        return line;
    }

    private Label statusLine(WeeklyReview review) {
        Label line = new Label(format("coach.weekly.status", completenessText(review.dataCompleteness()),
                review.algorithmVersion(), review.evidenceRefs().size()));
        line.getStyleClass().add("label-info");
        line.setWrapText(true);
        return line;
    }

    private void addEmptyStateIfNeeded(WeeklyReview review) {
        if (review.dataCompleteness() == DataCompleteness.INSUFFICIENT) {
            content.getChildren().add(emptyState("coach.weekly.insufficient.title",
                    "coach.weekly.insufficient.description"));
        } else if (review.sessionCount() == 0) {
            content.getChildren().add(emptyState("coach.weekly.empty.title",
                    "coach.weekly.empty.description"));
        }
    }

    private EmptyState emptyState(String titleKey, String descriptionKey) {
        Button action = new Button(text("coach.weekly.record"));
        action.getStyleClass().addAll("modern-button", "button-primary");
        action.setMinWidth(90);
        action.setOnAction(event -> openTraining());
        return new EmptyState(text(titleKey), text(descriptionKey), action);
    }

    private VBox metricsSection(WeeklyReview review) {
        VBox section = new VBox(6);
        section.getChildren().add(new SectionHeader(text("coach.weekly.section.metrics")));
        FlowPane cards = new FlowPane(10, 10);
        boolean hasTraining = review.sessionCount() > 0;

        MetricCard sets = new MetricCard(text("coach.weekly.metric.sets"),
                hasTraining ? String.valueOf(review.workingSetCount()) : unavailable());
        sets.setHint(hasTraining ? text("coach.weekly.hint.sets.scope")
                : text("coach.weekly.hint.no.training"));
        cards.getChildren().add(sets);

        Integer plannedSets = review.plannedWorkingSetCount();
        MetricCard planned = new MetricCard(text("coach.weekly.metric.planned.sets"),
                plannedSets == null ? unavailable() : String.valueOf(plannedSets));
        if (plannedSets == null) {
            planned.setHint(text("coach.weekly.hint.no.plan"));
        } else if (plannedSets == 0) {
            planned.setHint(text("coach.weekly.hint.no.due.sets"));
        }
        cards.getChildren().add(planned);

        Double ratio = review.plannedCompletionRatio();
        MetricCard completion = new MetricCard(text("coach.weekly.metric.completion"),
                ratio == null ? unavailable() : percent(ratio));
        if (ratio == null) {
            completion.setHint(plannedSets == null ? text("coach.weekly.hint.no.plan")
                    : text("coach.weekly.hint.no.due.sets"));
        }
        cards.getChildren().add(completion);

        Double volume = review.volumeKg();
        MetricCard volumeCard = new MetricCard(text("coach.weekly.metric.volume"),
                volume == null ? unavailable() : formatNumber(volume, 0),
                volume == null ? null : text("coach.weekly.unit.kg"));
        volumeCard.setHint(volume == null ? text("coach.weekly.hint.no.training")
                : text("coach.weekly.hint.volume.scope"));
        cards.getChildren().add(volumeCard);

        MetricCard prs = new MetricCard(text("coach.weekly.metric.prs"),
                hasTraining ? String.valueOf(review.newPersonalRecordCount()) : unavailable());
        prs.setHint(hasTraining ? text("coach.weekly.hint.pr.scope")
                : text("coach.weekly.hint.no.training"));
        cards.getChildren().add(prs);

        cards.getChildren().add(dietCard(review));
        cards.getChildren().add(weightCard(review));
        section.getChildren().add(cards);
        return section;
    }

    private MetricCard dietCard(WeeklyReview review) {
        DietWeekSummary diet = review.diet();
        MetricCard card = new MetricCard(text("coach.weekly.metric.diet"), unavailable());
        if (diet == null) {
            card.setHint(text("coach.weekly.hint.diet.unknown"));
            return card;
        }
        card.setValue(format("coach.weekly.diet.value", diet.completeDays(), diet.windowDays(),
                percent(diet.completenessRatio())));
        if (diet.recordedDays() == 0) {
            card.setHint(text("coach.weekly.hint.diet.none"));
        } else if (diet.completeDays() < diet.recordedDays()) {
            card.setHint(text("coach.weekly.hint.diet.partial"));
        } else {
            card.setHint(text("coach.weekly.hint.diet.scope"));
        }
        return card;
    }

    private MetricCard weightCard(WeeklyReview review) {
        WeightTrend trend = review.weightTrend();
        MetricCard card = new MetricCard(text("coach.weekly.metric.weight"), unavailable());
        if (trend == null || trend.weeklySlopeKgPerDay() == null) {
            int samples = trend == null ? 0 : trend.weeklyWindowSampleCount();
            card.setHint(format("coach.weekly.hint.weight.insufficient", samples,
                    NutritionAlgorithmVersion.MIN_WEIGHT_SAMPLES_FOR_WEEKLY_TREND));
            return card;
        }
        double weekly = trend.weeklySlopeKgPerDay() * 7.0;
        card.setValue((weekly > 0 ? "+" : "") + formatNumber(weekly, 2));
        card.setUnit(text("coach.weekly.unit.kg.week"));
        if (trend.latestSmoothedKg() != null) {
            card.setHint(format("coach.weekly.hint.weight.latest",
                    formatNumber(trend.latestSmoothedKg(), 1)));
        }
        return card;
    }

    private void addPersonalRecords(WeeklyReview review) {
        if (review.sessionCount() == 0) {
            return;
        }
        VBox section = new VBox(4);
        section.getChildren().add(new SectionHeader(text("coach.weekly.section.prs")));
        if (review.personalRecords().isEmpty()) {
            Label none = new Label(text("coach.weekly.pr.none"));
            none.setWrapText(true);
            none.getStyleClass().add("label-info");
            section.getChildren().add(none);
        } else {
            for (PrEvent event : review.personalRecords()) {
                section.getChildren().add(prLine(event));
            }
        }
        content.getChildren().add(section);
    }

    private Label prLine(PrEvent event) {
        String previous = event.previousBestKg() == null ? text("coach.weekly.pr.no.baseline")
                : formatNumber(event.previousBestKg(), 1) + " " + text("coach.weekly.unit.kg");
        String key = PrEvent.CATEGORY_E1RM.equals(event.category())
                ? "coach.weekly.pr.e1rm" : "coach.weekly.pr.weight";
        Label line = new Label(format(key, event.exerciseName(), formatNumber(event.valueKg(), 1), previous));
        line.setWrapText(true);
        return line;
    }

    private void addDietDetail(WeeklyReview review) {
        DietWeekSummary diet = review.diet();
        if (diet == null || diet.recordedDays() == 0) {
            return;
        }
        VBox section = new VBox(4);
        section.getChildren().add(new SectionHeader(text("coach.weekly.section.diet")));
        Label summary = new Label(format("coach.weekly.diet.detail", diet.recordedDays(),
                diet.completeDays(), diet.partialDays()));
        summary.setWrapText(true);
        section.getChildren().add(summary);
        if (diet.meanCaloriesOnCompleteDays() != null) {
            Label mean = new Label(format("coach.weekly.diet.mean",
                    formatNumber(diet.meanCaloriesOnCompleteDays(), 0)));
            mean.setWrapText(true);
            section.getChildren().add(mean);
        }
        content.getChildren().add(section);
    }

    private void addWeightDetail(WeeklyReview review) {
        WeightTrend trend = review.weightTrend();
        if (trend == null || (trend.latestSmoothedKg() == null && trend.weeklySlopeKgPerDay() == null)) {
            return;
        }
        VBox section = new VBox(4);
        section.getChildren().add(new SectionHeader(text("coach.weekly.section.weight")));
        if (trend.latestSmoothedKg() != null) {
            Label latest = new Label(format("coach.weekly.weight.latest",
                    formatNumber(trend.latestSmoothedKg(), 1),
                    trend.latestSampleDate() == null ? "-" : trend.latestSampleDate()));
            latest.setWrapText(true);
            section.getChildren().add(latest);
        }
        if (trend.weeklySlopeKgPerDay() != null) {
            Label slope = new Label(format("coach.weekly.weight.slope",
                    formatNumber(trend.weeklySlopeKgPerDay() * 7.0, 2)));
            slope.setWrapText(true);
            section.getChildren().add(slope);
        }
        content.getChildren().add(section);
    }

    private void addSuggestions(WeeklyReview review) {
        if (review.suggestions().isEmpty()) {
            return;
        }
        VBox section = new VBox(4);
        section.getChildren().add(new SectionHeader(text("coach.weekly.section.suggestions")));
        for (WeeklySuggestion suggestion : review.suggestions()) {
            Label line = new Label("· " + suggestionText(suggestion));
            line.setWrapText(true);
            section.getChildren().add(line);
        }
        content.getChildren().add(section);
    }

    private void addWarnings(WeeklyReview review) {
        if (review.warnings().isEmpty()) {
            return;
        }
        LinkedHashSet<String> texts = new LinkedHashSet<>();
        for (String code : review.warnings()) {
            texts.add(warningText(code));
        }
        texts.removeIf(String::isBlank);
        if (texts.isEmpty()) {
            return;
        }
        VBox section = new VBox(4);
        section.getChildren().add(new SectionHeader(text("coach.weekly.section.warnings")));
        Label line = new Label(String.join(text("coach.weekly.warning.separator"), texts));
        line.setWrapText(true);
        line.getStyleClass().add("label-warning");
        section.getChildren().add(line);
        content.getChildren().add(section);
    }

    private void addDecisionSummary(WeeklyReview review) {
        DecisionSummary summary = review.decisionSummary();
        VBox section = new VBox(4);
        section.getChildren().add(new SectionHeader(text("coach.weekly.section.decisions")));
        Label line = new Label(summary.isEmpty() ? text("coach.weekly.decisions.none")
                : format("coach.weekly.decisions", summary.accepted(), summary.rejected(),
                summary.deferred(), summary.pending(), summary.expired(), summary.total()));
        line.setWrapText(true);
        section.getChildren().add(line);
        content.getChildren().add(section);
    }

    // ------------------------------------------------------------------
    // 动作与工具
    // ------------------------------------------------------------------

    private void openTraining() {
        Runnable action = openTrainingAction;
        if (action != null) {
            action.run();
            return;
        }
        Scene scene = ownerScene == null ? null : ownerScene.get();
        if (scene != null) {
            Toast.show(scene, text("coach.weekly.record.hint"));
        }
        if (onChanged != null) {
            onChanged.run();
        }
    }

    private String suggestionText(WeeklySuggestion suggestion) {
        String key = SUGGESTION_KEYS.get(suggestion.code());
        return key == null ? suggestion.code() : text(key);
    }

    private String warningText(String code) {
        if (code == null || code.isBlank()) {
            return "";
        }
        String key = WARNING_KEYS.get(code);
        return key == null ? code : text(key);
    }

    private String completenessText(DataCompleteness completeness) {
        DataCompleteness value = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
        return text("coach.common.completeness." + value.name());
    }

    private String unavailable() {
        return text("coach.common.value.unavailable");
    }

    private static String percent(double ratio) {
        return String.format(Locale.ROOT, "%.0f%%", ratio * 100.0);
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

    private static Region spacer() {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        return spacer;
    }

    private String text(String key) {
        return languageManager.getString(key);
    }

    private String format(String key, Object... args) {
        return java.text.MessageFormat.format(text(key), args);
    }
}