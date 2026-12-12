package ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Polyline;
import model.TrainingPlan;
import model.TrainingSession;
import service.PlannedWorkoutStore;
import ui.components.EmptyState;
import ui.components.PageHeader;
import ui.components.SectionHeader;
import ui.shell.Icons;
import ui.today.TodayStatusResolver;
import util.DateFormats;
import util.LanguageManager;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * 「今日」= 每日行动中心（3.2）。
 *
 * <p>一屏回答四个问题：今天练什么（hero）、本周节奏如何（7 天条）、营养/身体是否跟上（两张 KPI 卡）、
 * 教练有什么建议（1–2 条可解释条目）。主 CTA 唯一；历史与详情在下方紧凑列表或跳转到对应页面。
 *
 * <p>状态判定仍委托 {@link TodayStatusResolver}；营养/身体摘要由宿主 {@link MainView} 通过
 * {@link Actions#summary()} 提供（页面不直接读数据库，保持可测试）。
 */
public final class TodayView {

    /** 首页按钮回调。 */
    public record Actions(Runnable startLive, Runnable addRecord, Runnable openDiet,
                          Runnable openPlan, Runnable arrangeWeek, Runnable openAnalysis,
                          Runnable openBody, Runnable openRecords, Runnable repeatLast,
                          Supplier<DraftSummary> draftSummary, Supplier<Summary> summary) {
    }

    /** 可恢复训练草稿摘要（专注训练）。 */
    public record DraftSummary(boolean present, int setCount, LocalDate date, int exerciseCount) {
        public static DraftSummary none() {
            return new DraftSummary(false, 0, null, 0);
        }
    }

    /** 当日营养与身体摘要（缺失值用 null，不补 0）。 */
    public record Nutrition(double kcal, double protein, double carbs, double fat,
                            double kcalGoal, double proteinGoal, double carbsGoal, double fatGoal,
                            boolean hasEntries) {
        public static Nutrition empty() {
            return new Nutrition(0, 0, 0, 0, 0, 0, 0, 0, false);
        }
    }

    /** 身体摘要：最近体重、较上次变化、最近 6 次体重序列。 */
    public record Body(Double weightKg, Double deltaKg, LocalDate date, List<Double> recentWeights) {
        public static Body empty() {
            return new Body(null, null, null, List.of());
        }
    }

    /** 首页数据包。 */
    public record Summary(Nutrition nutrition, Body body) {
        public static Summary empty() {
            return new Summary(Nutrition.empty(), Body.empty());
        }
    }

    private static final DateTimeFormatter DATE_ZH = DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日");
    private static final double CONTENT_MAX = 1240;

    private final TrainingPlan plan;
    private final Actions actions;
    private final LanguageManager language = LanguageManager.getInstance();
    private final VBox content = new VBox(14);
    private final ScrollPane scroll;
    private boolean stacked;

    public TodayView(TrainingPlan plan, Actions actions) {
        this.plan = plan;
        this.actions = actions;
        content.getStyleClass().add("today-page");
        content.setMaxWidth(CONTENT_MAX);
        scroll = PageLayout.scroll(content);
        scroll.getStyleClass().add("today-scroll");
        content.widthProperty().addListener((obs, oldWidth, newWidth) -> {
            boolean nowStacked = newWidth.doubleValue() < 900;
            if (nowStacked != stacked) {
                stacked = nowStacked;
                refresh();
            }
        });
        refresh();
    }

    public Node getView() {
        return scroll;
    }

    /** 数据或语言变化后重建首页。 */
    public void refresh() {
        content.getChildren().clear();
        Locale locale = language.getCurrentLanguage().getLocale();
        LocalDate today = LocalDate.now();

        List<PlannedWorkoutStore.PlannedWorkout> schedule = PlannedWorkoutStore.load(plan);
        DraftSummary draft = actions.draftSummary() == null ? DraftSummary.none() : actions.draftSummary().get();
        if (draft == null) {
            draft = DraftSummary.none();
        }
        Summary summary = actions.summary() == null ? Summary.empty() : actions.summary().get();
        if (summary == null) {
            summary = Summary.empty();
        }
        TodayStatusResolver.Status status = TodayStatusResolver.resolve(
                plan, today, draft.present(), draft.setCount(), schedule);

        content.getChildren().add(header(today, status, locale));

        VBox left = new VBox(14);
        left.getChildren().addAll(heroCard(today, status, draft, schedule), weekCard(today, status, schedule), adviceCard(status));
        VBox right = new VBox(14);
        right.getChildren().addAll(nutritionCard(summary.nutrition()), bodyCard(summary.body()));
        HBox.setHgrow(left, Priority.ALWAYS);

        if (stacked) {
            content.getChildren().addAll(left, right);
            right.setMaxWidth(Double.MAX_VALUE);
            left.setMaxWidth(Double.MAX_VALUE);
        } else {
            left.setMinWidth(0);
            left.setPrefWidth(0);
            right.setMinWidth(300);
            right.setPrefWidth(360);
            right.setMaxWidth(380);
            HBox row = new HBox(14, left, right);
            row.setAlignment(Pos.TOP_LEFT);
            content.getChildren().add(row);
        }

        content.getChildren().add(recentSection());
        if (plan.getSessions().isEmpty()) {
            Button first = new Button(language.getString("today.record"));
            first.getStyleClass().addAll("modern-button", "button-primary");
            first.setOnAction(e -> actions.addRecord().run());
            content.getChildren().add(new EmptyState(language.getString("today.empty.title"),
                    language.getString("today.empty.hint"), first));
        }
    }

    // ---------------- 页头 ----------------

    private PageHeader header(LocalDate today, TodayStatusResolver.Status status, Locale locale) {
        PageHeader header = new PageHeader(greetingText(),
                java.text.MessageFormat.format(language.getString("today3.subtitle"),
                        status.weekTrained(), status.weekPlanned()));
        String date = "zh".equals(locale.getLanguage())
                ? today.format(DATE_ZH) + "  ·  " + today.getDayOfWeek().getDisplayName(TextStyle.FULL, locale)
                : today.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG).withLocale(locale))
                        + "  ·  " + today.getDayOfWeek().getDisplayName(TextStyle.FULL, locale);
        header.setEyebrow(date);

        Button week = new Button(language.getString("today3.header.week"));
        week.getStyleClass().addAll("modern-button", "button-quiet");
        week.setOnAction(e -> actions.openPlan().run());

        Button diet = new Button(language.getString("today.diet"));
        diet.getStyleClass().addAll("modern-button", "button-secondary");
        diet.setOnAction(e -> actions.openDiet().run());

        Button primary = new Button(primaryLabel(status.primaryAction()), icon("play"));
        primary.getStyleClass().addAll("modern-button", "button-primary");
        primary.setId("today-primary-action");
        primary.setOnAction(e -> primaryAction(status.primaryAction()).run());

        header.setActions(week, diet, primary);
        return header;
    }

    private String greetingText() {
        int hour = LocalTime.now().getHour();
        String key = hour < 11 ? "today.greeting.morning"
                : hour < 18 ? "today.greeting.afternoon" : "today.greeting.evening";
        return language.getString(key) + "，" + language.getString("today3.greeting.tail");
    }

    // ---------------- 今日训练 hero ----------------

    private VBox heroCard(LocalDate today, TodayStatusResolver.Status status, DraftSummary draft,
                          List<PlannedWorkoutStore.PlannedWorkout> schedule) {
        VBox card = new VBox(10);
        card.getStyleClass().add("v2-card-hero");
        card.setMinWidth(0);

        HBox head = new HBox(8);
        head.getStyleClass().add("today-hero-head");
        Label overline = new Label(language.getString("today.plan.title"));
        overline.getStyleClass().add("v2-card-title");
        head.getChildren().add(overline);
        if (status.plannedFocus() != null && !status.plannedFocus().isBlank()) {
            head.getChildren().add(pill(localizedFocus(status.plannedFocus()), "v2-pill-accent"));
        }
        if (status.hasDraft()) {
            head.getChildren().add(pill(language.getString("today3.pill.draft"), "v2-pill-warning"));
        }
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        head.getChildren().add(spacer);
        card.getChildren().add(head);

        PlannedWorkoutStore.PlannedWorkout planned = plannedToday(schedule, today);
        Label headline = new Label(headlineText(status, planned));
        headline.getStyleClass().add("today-hero-title");
        headline.setWrapText(true);
        card.getChildren().add(headline);

        if (planned != null && planned.exercises() != null && !planned.exercises().isEmpty()) {
            FlowPane chips = new FlowPane(8, 8);
            chips.getStyleClass().add("today-chips");
            int shown = 0;
            for (PlannedWorkoutStore.PlannedExercise exercise : planned.exercises()) {
                if (shown++ >= 4) {
                    break;
                }
                chips.getChildren().add(chip(exercise));
            }
            card.getChildren().add(chips);
            Label detail = new Label(java.text.MessageFormat.format(language.getString("today3.hero.detail"),
                    status.plannedSetsToday(), planned.exercises().size(), estimateMinutes(status.plannedSetsToday())));
            detail.getStyleClass().add("v2-muted");
            detail.setWrapText(true);
            card.getChildren().add(detail);
        } else if (status.hasDraft()) {
            Label detail = new Label(java.text.MessageFormat.format(language.getString("today.draft.detail"),
                    draft.date() == null ? DateFormats.display(today) : DateFormats.display(draft.date()),
                    draft.exerciseCount()));
            detail.getStyleClass().add("v2-muted");
            detail.setWrapText(true);
            card.getChildren().add(detail);
        } else {
            Label detail = new Label(language.getString("today.plan.none"));
            detail.getStyleClass().add("v2-muted");
            detail.setWrapText(true);
            card.getChildren().add(detail);
        }

        FlowPane buttons = new FlowPane(10, 8);
        buttons.getStyleClass().add("today-hero-actions");
        Button primary = new Button(primaryLabel(status.primaryAction()), icon("play"));
        primary.getStyleClass().addAll("modern-button", "button-primary");
        primary.setOnAction(e -> primaryAction(status.primaryAction()).run());
        Button arrange = new Button(language.getString("today.plan.arrange"));
        arrange.getStyleClass().addAll("modern-button", "button-secondary");
        arrange.setOnAction(e -> actions.openPlan().run());
        buttons.getChildren().addAll(primary, arrange);
        if (!plan.getSessions().isEmpty() && actions.repeatLast() != null) {
            Button repeat = new Button(language.getString("today.repeat.last"));
            repeat.getStyleClass().addAll("modern-button", "button-quiet");
            repeat.setOnAction(e -> actions.repeatLast().run());
            buttons.getChildren().add(repeat);
        }
        card.getChildren().add(buttons);
        return card;
    }

    private Node chip(PlannedWorkoutStore.PlannedExercise exercise) {
        String text = exercise.name() + "  " + exercise.sets() + "×" + exercise.reps();
        if (exercise.weight() > 0) {
            text += " @" + formatWeight(exercise.weight());
        }
        Label chip = new Label(text);
        chip.getStyleClass().add("v2-chip");
        return chip;
    }

    private String formatWeight(double kg) {
        return util.Units.formatWeightCompact(kg) + " " + util.Units.weightUnit();
    }

    private int estimateMinutes(int sets) {
        return Math.max(10, sets * 4 + 10);
    }

    private String headlineText(TodayStatusResolver.Status status, PlannedWorkoutStore.PlannedWorkout planned) {
        if (status.hasDraft()) {
            return language.getString("today.draft.headline")
                    .replace("{0}", String.valueOf(status.draftSetCount()));
        }
        if (planned != null) {
            String focus = localizedFocus(planned.focus());
            return focus.isBlank()
                    ? language.getString("today.plan.none.short")
                    : java.text.MessageFormat.format(language.getString("today.headline.planned"), focus);
        }
        return language.getString("today.plan.none.short");
    }

    // ---------------- 本周节奏 ----------------

    private VBox weekCard(LocalDate today, TodayStatusResolver.Status status,
                          List<PlannedWorkoutStore.PlannedWorkout> schedule) {
        VBox card = new VBox(10);
        card.getStyleClass().add("v2-card");

        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label(language.getString("today.week"));
        title.getStyleClass().add("v2-card-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label badge = new Label(java.text.MessageFormat.format(language.getString("today3.week.badge"),
                status.weekTrained()));
        badge.getStyleClass().addAll("v2-pill", "v2-pill-success");
        head.getChildren().addAll(title, spacer, badge);
        card.getChildren().add(head);

        HBox strip = new HBox(6);
        strip.getStyleClass().add("today-week");
        LocalDate monday = today.with(DayOfWeek.MONDAY);
        for (int i = 0; i < 7; i++) {
            LocalDate day = monday.plusDays(i);
            strip.getChildren().add(weekDay(day, today, status, schedule));
        }
        card.getChildren().add(strip);

        ProgressBar bar = new ProgressBar(status.weekProgress());
        bar.setMaxWidth(Double.MAX_VALUE);
        bar.getStyleClass().add("v2-bar");
        card.getChildren().add(bar);

        HBox foot = new HBox(8);
        foot.setAlignment(Pos.CENTER_LEFT);
        Label progress = new Label(java.text.MessageFormat.format(language.getString("today3.week.progress"),
                status.weekTrained(), Math.max(status.weekPlanned(), status.weekTrained())));
        progress.getStyleClass().add("v2-muted");
        Region spacer2 = new Region();
        HBox.setHgrow(spacer2, Priority.ALWAYS);
        Button arrange = new Button(language.getString("today.week.arrange"));
        arrange.getStyleClass().addAll("modern-button", "button-quiet");
        arrange.setId("today-week-arrange");
        arrange.setOnAction(e -> actions.arrangeWeek().run());
        foot.getChildren().addAll(progress, spacer2, arrange);
        card.getChildren().add(foot);
        return card;
    }

    private Node weekDay(LocalDate day, LocalDate today, TodayStatusResolver.Status status,
                         List<PlannedWorkoutStore.PlannedWorkout> schedule) {
        boolean trained = hasSession(day);
        boolean planned = hasPlanned(schedule, day);
        boolean isToday = day.equals(today);
        VBox cell = new VBox(2);
        cell.getStyleClass().add("today-week-day");
        cell.setAlignment(Pos.CENTER);
        Label dow = new Label(day.getDayOfWeek().getDisplayName(TextStyle.NARROW, Locale.getDefault()));
        dow.getStyleClass().add("dow");
        Label state = new Label(isToday ? language.getString("today3.week.today")
                : trained ? language.getString("today3.week.trained")
                : planned ? language.getString("today3.week.planned")
                : language.getString("today3.week.rest"));
        state.getStyleClass().add("state");
        HBox.setHgrow(cell, Priority.ALWAYS);
        cell.getChildren().addAll(dow, state);
        if (trained) {
            cell.getStyleClass().add("today-week-day-done");
        }
        if (planned && !trained) {
            cell.getStyleClass().add("today-week-day-planned");
        }
        if (isToday) {
            cell.getStyleClass().add("today-week-day-today");
        }
        return cell;
    }

    // ---------------- 营养 / 身体 / 建议 ----------------

    private VBox nutritionCard(Nutrition nutrition) {
        VBox card = new VBox(10);
        card.getStyleClass().add("v2-card");
        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label(language.getString("today3.nutrition.title"));
        title.getStyleClass().add("v2-card-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label goal = new Label(java.text.MessageFormat.format(language.getString("today3.nutrition.goal"),
                Math.round(nutrition.kcalGoal())));
        goal.getStyleClass().addAll("v2-pill", "v2-pill");
        head.getChildren().addAll(title, spacer, goal);
        card.getChildren().add(head);

        HBox kpi = new HBox(6);
        kpi.setAlignment(Pos.BASELINE_LEFT);
        Label value = new Label(String.valueOf(Math.round(nutrition.kcal())));
        value.getStyleClass().add("v2-number");
        Label unit = new Label(language.getString("today3.nutrition.kcal"));
        unit.getStyleClass().add("v2-number-unit");
        Region spacer2 = new Region();
        HBox.setHgrow(spacer2, Priority.ALWAYS);
        double remaining = Math.max(0, nutrition.kcalGoal() - nutrition.kcal());
        Label left = new Label(java.text.MessageFormat.format(language.getString("today3.nutrition.remaining"),
                Math.round(remaining)));
        left.getStyleClass().add("v2-muted");
        kpi.getChildren().addAll(value, unit, spacer2, left);
        card.getChildren().add(kpi);

        double ratio = nutrition.kcalGoal() <= 0 ? 0 : Math.min(1, nutrition.kcal() / nutrition.kcalGoal());
        ProgressBar bar = new ProgressBar(ratio);
        bar.setMaxWidth(Double.MAX_VALUE);
        bar.getStyleClass().add("v2-bar");
        card.getChildren().add(bar);

        VBox macros = new VBox(8);
        macros.getChildren().addAll(
                macroRow(language.getString("today3.nutrition.protein"), nutrition.protein(), nutrition.proteinGoal()),
                macroRow(language.getString("today3.nutrition.carbs"), nutrition.carbs(), nutrition.carbsGoal()),
                macroRow(language.getString("today3.nutrition.fat"), nutrition.fat(), nutrition.fatGoal()));
        card.getChildren().add(macros);

        HBox actionsRow = new HBox(8);
        Button add = new Button(language.getString("today3.nutrition.add"));
        add.getStyleClass().addAll("modern-button", "button-secondary", "modern-button-sm");
        add.setOnAction(e -> actions.openDiet().run());
        Button diary = new Button(language.getString("today3.nutrition.diary"));
        diary.getStyleClass().addAll("modern-button", "button-quiet", "modern-button-sm");
        diary.setOnAction(e -> actions.openDiet().run());
        actionsRow.getChildren().addAll(add, diary);
        card.getChildren().add(actionsRow);
        return card;
    }

    private Node macroRow(String label, double value, double goal) {
        HBox row = new HBox(8);
        row.setAlignment(Pos.CENTER_LEFT);
        Label name = new Label(label);
        name.getStyleClass().add("v2-macro-label");
        ProgressBar bar = new ProgressBar(goal <= 0 ? 0 : Math.min(1, value / goal));
        bar.setMaxWidth(Double.MAX_VALUE);
        bar.getStyleClass().add("v2-bar");
        HBox.setHgrow(bar, Priority.ALWAYS);
        Label val = new Label(Math.round(value) + " / " + Math.round(goal) + " g");
        val.getStyleClass().add("v2-macro-value");
        row.getChildren().addAll(name, bar, val);
        return row;
    }

    private VBox bodyCard(Body body) {
        VBox card = new VBox(8);
        card.getStyleClass().add("v2-card");
        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label(language.getString("today3.body.title"));
        title.getStyleClass().add("v2-card-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label when = new Label(body.date() == null ? "—"
                : java.text.MessageFormat.format(language.getString("today3.body.last"),
                        DateFormats.display(body.date())));
        when.getStyleClass().addAll("v2-pill");
        head.getChildren().addAll(title, spacer, when);
        card.getChildren().add(head);

        HBox kpi = new HBox(6);
        kpi.setAlignment(Pos.BASELINE_LEFT);
        Label value = new Label(body.weightKg() == null ? "—" : util.Units.formatWeight(body.weightKg()));
        value.getStyleClass().add("v2-number");
        Label unit = new Label(util.Units.weightUnit());
        unit.getStyleClass().add("v2-number-unit");
        Region spacer2 = new Region();
        HBox.setHgrow(spacer2, Priority.ALWAYS);
        Label delta = new Label(deltaText(body.deltaKg()));
        delta.getStyleClass().add(body.deltaKg() != null && body.deltaKg() > 0 ? "v2-pill-warning" : "v2-pill-success");
        delta.getStyleClass().add("v2-pill");
        kpi.getChildren().addAll(value, unit, spacer2, delta);
        card.getChildren().add(kpi);

        if (body.recentWeights() != null && body.recentWeights().size() >= 2) {
            card.getChildren().add(sparkline(body.recentWeights()));
        } else {
            Label hint = new Label(language.getString("today3.body.need.more"));
            hint.getStyleClass().add("v2-muted");
            card.getChildren().add(hint);
        }

        Button record = new Button(language.getString("today3.body.record"));
        record.getStyleClass().addAll("modern-button", "button-secondary", "modern-button-sm");
        record.setOnAction(e -> actions.openBody().run());
        card.getChildren().add(record);
        return card;
    }

    private String deltaText(Double deltaKg) {
        if (deltaKg == null) {
            return "—";
        }
        double rounded = Math.round(deltaKg * 10) / 10.0;
        if (rounded == 0) {
            return language.getString("today3.body.delta.flat");
        }
        String sign = rounded > 0 ? "+" : "−";
        return sign + util.Units.formatWeight(Math.abs(rounded)) + " " + util.Units.weightUnit()
                + "  " + language.getString("today3.body.delta.since.last");
    }

    /** 体重 sparkline：只画趋势，不标轴；数据为空时不画。 */
    private Pane sparkline(List<Double> weights) {
        Pane pane = new Pane();
        pane.setPrefHeight(36);
        pane.setMinHeight(36);
        pane.getStyleClass().add("today-spark");
        Runnable draw = () -> {
            pane.getChildren().clear();
            double width = Math.max(120, pane.getWidth() - 8);
            double height = 32;
            double min = weights.stream().mapToDouble(Double::doubleValue).min().orElse(0);
            double max = weights.stream().mapToDouble(Double::doubleValue).max().orElse(1);
            double span = Math.max(0.5, max - min);
            double stepX = width / Math.max(1, weights.size() - 1);
            Polyline line = new Polyline();
            line.getStyleClass().add("today-spark-line");
            for (int i = 0; i < weights.size(); i++) {
                double x = 4 + i * stepX;
                double y = 4 + (max - weights.get(i)) / span * (height - 8);
                line.getPoints().addAll(x, y);
                if (i == weights.size() - 1) {
                    Circle dot = new Circle(x, y, 3);
                    dot.getStyleClass().add("today-spark-dot");
                    pane.getChildren().add(dot);
                }
            }
            pane.getChildren().add(0, line);
        };
        pane.widthProperty().addListener((obs, oldValue, newValue) -> draw.run());
        draw.run();
        return pane;
    }

    private VBox adviceCard(TodayStatusResolver.Status status) {
        VBox card = new VBox(8);
        card.getStyleClass().add("v2-card");
        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label(language.getString("today3.advice.title"));
        title.getStyleClass().add("v2-card-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Button all = new Button(language.getString("today3.advice.all"));
        all.getStyleClass().addAll("modern-button", "button-quiet", "modern-button-xs");
        all.setOnAction(e -> actions.openAnalysis().run());
        head.getChildren().addAll(title, spacer, all);
        card.getChildren().add(head);

        List<TodayStatusResolver.Suggestion> suggestions = status.suggestions();
        if (suggestions.isEmpty()) {
            Label empty = new Label(language.getString("today3.advice.empty"));
            empty.getStyleClass().add("v2-muted");
            empty.setWrapText(true);
            card.getChildren().add(empty);
        } else {
            int shown = 0;
            for (TodayStatusResolver.Suggestion suggestion : suggestions) {
                if (shown++ >= 2) {
                    break;
                }
                card.getChildren().add(adviceRow(suggestion));
            }
        }
        Button ask = new Button(language.getString("today3.advice.ask"));
        ask.getStyleClass().addAll("modern-button", "button-quiet", "modern-button-sm");
        ask.setOnAction(e -> actions.openAnalysis().run());
        card.getChildren().add(ask);
        return card;
    }

    private Node adviceRow(TodayStatusResolver.Suggestion suggestion) {
        HBox row = new HBox(10);
        row.getStyleClass().add("today-advice");
        row.setAlignment(Pos.TOP_LEFT);
        Node icon = Icons.of(suggestion.insufficientData() ? "info" : "spark", 14);
        VBox text = new VBox(2);
        Label title = new Label(suggestionText(suggestion));
        title.getStyleClass().add("today-list-title");
        title.setWrapText(true);
        Label reason = new Label(language.getString("today3.advice.reason")
                + suggestionReason(suggestion));
        reason.getStyleClass().add("today-list-meta");
        reason.setWrapText(true);
        text.getChildren().addAll(title, reason);
        HBox.setHgrow(text, Priority.ALWAYS);
        row.getChildren().addAll(icon, text);
        return row;
    }

    private String suggestionReason(TodayStatusResolver.Suggestion suggestion) {
        return switch (suggestion.kind()) {
            case TODAY_PLANNED -> language.getString("today3.reason.planned");
            case WEEK_NOT_STARTED -> language.getString("today3.reason.week.not.started");
            case NEED_MORE_DATA -> language.getString("today3.reason.need.more.data");
            case LONG_BREAK -> language.getString("today3.reason.long.break");
            case WEEK_GOAL_MET -> language.getString("today3.reason.week.goal.met");
        };
    }

    // ---------------- 最近训练 ----------------

    private VBox recentSection() {
        VBox section = new VBox(8);
        Button viewAll = new Button(language.getString("today.recent.viewall"));
        viewAll.getStyleClass().addAll("modern-button", "button-quiet", "modern-button-xs");
        viewAll.setOnAction(e -> actions.openRecords().run());
        SectionHeader header = new SectionHeader(language.getString("today.recent.title"), viewAll);
        section.getChildren().add(header);

        VBox card = new VBox(2);
        card.getStyleClass().add("v2-card");
        List<TrainingSession> sessions = new ArrayList<>(plan.getSessions());
        sessions.sort((a, b) -> b.getDate().compareTo(a.getDate()));
        int shown = 0;
        for (TrainingSession session : sessions) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            if (shown++ >= 3) {
                break;
            }
            card.getChildren().add(recentRow(session));
        }
        if (shown == 0) {
            Label empty = new Label(language.getString("today.recent.empty"));
            empty.getStyleClass().add("v2-muted");
            card.getChildren().add(empty);
        }
        section.getChildren().add(card);
        return section;
    }

    private Node recentRow(TrainingSession session) {
        HBox row = new HBox(12);
        row.getStyleClass().add("today-list-row");
        row.setAlignment(Pos.CENTER_LEFT);
        Label date = new Label(DateFormats.shortDate(session.getDate()));
        date.getStyleClass().addAll("v2-pill", "v2-pill");
        VBox main = new VBox(1);
        main.getStyleClass().add("today-list-main");
        StringBuilder names = new StringBuilder();
        int sets = 0;
        for (model.TrainingRecord record : session.getRecords()) {
            if (names.length() > 0) {
                names.append(" · ");
            }
            names.append(record.getExercise().getName());
            sets += record.getSets() == null ? 0 : record.getSets().size();
        }
        Label title = new Label(session.getTitle() == null || session.getTitle().isBlank()
                ? language.getString("today.recent.item") : session.getTitle());
        title.getStyleClass().add("today-list-title");
        Label meta = new Label(java.text.MessageFormat.format(language.getString("today3.recent.meta"),
                sets, names.toString()));
        meta.getStyleClass().add("today-list-meta");
        main.getChildren().addAll(title, meta);
        HBox.setHgrow(main, Priority.ALWAYS);
        Label volume = new Label(java.text.MessageFormat.format(language.getString("today3.recent.volume"),
                Math.round(session.getTotalVolume())));
        volume.getStyleClass().add("today-list-tail");
        Button open = new Button(language.getString("today3.recent.open"));
        open.getStyleClass().addAll("modern-button", "button-quiet", "modern-button-xs");
        open.setOnAction(e -> actions.openRecords().run());
        row.getChildren().addAll(date, main, volume, open);
        return row;
    }

    // ---------------- 小工具 ----------------

    private static PlannedWorkoutStore.PlannedWorkout plannedToday(
            List<PlannedWorkoutStore.PlannedWorkout> schedule, LocalDate today) {
        if (schedule == null) {
            return null;
        }
        for (PlannedWorkoutStore.PlannedWorkout workout : schedule) {
            if (workout != null && today.equals(workout.date())) {
                return workout;
            }
        }
        return null;
    }

    private static boolean hasPlanned(List<PlannedWorkoutStore.PlannedWorkout> schedule, LocalDate day) {
        if (schedule == null) {
            return false;
        }
        for (PlannedWorkoutStore.PlannedWorkout workout : schedule) {
            if (workout != null && day.equals(workout.date())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasSession(LocalDate day) {
        for (TrainingSession session : plan.getSessions()) {
            if (session != null && !session.isEmpty() && day.equals(session.getDate())) {
                return true;
            }
        }
        return false;
    }

    private String localizedFocus(String focus) {
        if (focus == null || focus.isBlank()) {
            return "";
        }
        String key = "plan.generator.focus." + focus.toLowerCase(Locale.ROOT);
        String localized = language.getString(key);
        return localized.equals(key) ? focus : localized;
    }

    private String primaryLabel(TodayStatusResolver.PrimaryAction action) {
        return switch (action) {
            case CONTINUE_DRAFT -> language.getString("today3.cta.continue");
            case START_PLANNED -> language.getString("today3.cta.start");
            case START_FREE -> language.getString("today3.cta.free");
            case CREATE_PLAN -> language.getString("today3.cta.create");
        };
    }

    private Runnable primaryAction(TodayStatusResolver.PrimaryAction action) {
        return switch (action) {
            case CONTINUE_DRAFT -> actions.startLive();
            case START_PLANNED, START_FREE -> actions.startLive();
            case CREATE_PLAN -> actions.openPlan();
        };
    }

    private String suggestionText(TodayStatusResolver.Suggestion suggestion) {
        String text = switch (suggestion.kind()) {
            case TODAY_PLANNED -> language.getString("today.suggest.today.planned")
                    .replace("{0}", String.valueOf(suggestion.value()));
            case WEEK_NOT_STARTED -> language.getString("today.suggest.week.not.started")
                    .replace("{0}", String.valueOf(suggestion.value()));
            case NEED_MORE_DATA -> language.getString("today.suggest.need.more.data")
                    .replace("{0}", String.valueOf(suggestion.value()));
            case LONG_BREAK -> language.getString("today.suggest.long.break")
                    .replace("{0}", String.valueOf(suggestion.value()));
            case WEEK_GOAL_MET -> language.getString("today.suggest.week.goal.met")
                    .replace("{0}", String.valueOf(suggestion.value()));
        };
        if (suggestion.insufficientData()) {
            return text + "  ·  " + language.getString("today.suggest.insufficient");
        }
        return text;
    }

    private static Node icon(String name) {
        return Icons.of(name, 16);
    }

    private static Label pill(String text, String styleClass) {
        Label label = new Label(text);
        label.getStyleClass().add("v2-pill");
        if (styleClass != null && !styleClass.isBlank()) {
            label.getStyleClass().add(styleClass);
        }
        return label;
    }
}
