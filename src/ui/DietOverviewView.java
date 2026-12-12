package ui;

import application.nutrition.DietDayCompletenessService;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import ui.components.PageHeader;
import util.DateFormats;
import model.DietEntry;
import model.FavoriteFood;
import model.TrainingPlan;
import service.DietGoalCalculator;
import service.DietPlanStore;
import service.NutritionPortion;
import storage.DietStorage;
import storage.RecycleBinStorage;
import util.LanguageManager;

import java.text.MessageFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 「饮食」一级页：今日摄入/目标、四个餐次卡片、内联快速记录、最近/常吃 chips、近 7 天热量走势。
 *
 * <p>M1-10（NU-01）增强：
 * <ul>
 *   <li>快速录入支持「份量 g + 每 100g 营养」，留空份量时退回整份合计旧模式；</li>
 *   <li>最近 14 天记录与常吃食物合并成 chips，点击即可填充；</li>
 *   <li>支持「复制昨日」整日/单餐复制，复制保留完整度标记；</li>
 *   <li>饮食安排可「记为已吃」，写入来源 PLAN 的记录并标记计划完成，避免重复入账；</li>
 *   <li>每条记录可删除（确认后立即刷新）；部分缺失/估算记录有标签，总计卡片附口径说明。</li>
 * </ul>
 *
 * <p>高频录入直接在本页完成，不必再开弹窗；完整编辑仍可打开饮食对话框。</p>
 */
public final class DietOverviewView {

    private static final String[] MEALS = {"breakfast", "lunch", "dinner", "snack"};
    private static final String MEAL_UNSPECIFIED = "unspecified";

    private final TrainingPlan plan;
    private final Runnable openDietDialog;
    private final application.nutrition.DietDayCompletenessService dayCompleteness =
            new application.nutrition.DietDayCompletenessService();
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final DietStorage storage = new DietStorage();
    private final VBox content = new VBox(14);
    /** 3.2：页头（日期/目标/完整记录入口）。 */
    private final PageHeader header = new PageHeader("", null);
    private final Button btnCopyYesterday = new Button();
    private final Button btnOpenFull = new Button();
    /** 快速记录：宏量输入默认收起，减少常驻视觉噪音。 */
    private final ToggleButton moreToggle = new ToggleButton();
    private final VBox macroBox = new VBox(8);

    private final TextField foodField = new TextField();
    private final TextField portionField = new TextField();
    private final TextField caloriesField = new TextField();
    private final TextField proteinField = new TextField();
    private final TextField carbsField = new TextField();
    private final TextField fatField = new TextField();
    private final ComboBox<String> mealCombo = new ComboBox<>();
    private final Label previewLabel = new Label();
    /** 快速录入的就地错误提示：留在输入框下方，改了才消失。 */
    private final Label quickErrorLabel = new Label();

    /** 本次界面会话里已“记为已吃”的计划 id，防止连点重复入账（与 done 状态双重判断）。 */
    private final Set<Long> markedPlanIds = new HashSet<>();

    public DietOverviewView(TrainingPlan plan, Runnable openDietDialog) {
        this.plan = plan;
        this.openDietDialog = openDietDialog;
        content.getStyleClass().add("diet-page");
        moreToggle.getStyleClass().addAll("modern-button", "button-quiet", "modern-button-xs");
        moreToggle.setText(languageManager.getString("diet3.quick.more"));
        moreToggle.selectedProperty().addListener((obs, oldValue, selected) ->
                moreToggle.setText(languageManager.getString(selected
                        ? "diet3.quick.less" : "diet3.quick.more")));
        for (String meal : MEALS) {
            mealCombo.getItems().add(meal);
        }
        mealCombo.setConverter(new javafx.util.StringConverter<String>() {
            @Override
            public String toString(String meal) {
                return meal == null ? "" : mealLabel(meal);
            }

            @Override
            public String fromString(String text) {
                for (String meal : MEALS) {
                    if (mealLabel(meal).equals(text)) {
                        return meal;
                    }
                }
                return "breakfast";
            }
        });
        mealCombo.getSelectionModel().selectFirst();
        mealCombo.setPrefWidth(132);
        mealCombo.setMinWidth(Region.USE_PREF_SIZE);
        configureQuickFields();
        refresh();
    }

    public Node getView() {
        return PageLayout.scroll(content);
    }

    /** 重新加载今日数据并重建页面（新增/删除/复制后立即调用）。 */
    public void refresh() {
        content.getChildren().clear();
        LocalDate today = LocalDate.now();
        List<DietEntry> entries = loadEntries(today);
        List<DietPlanStore.PlannedMeal> planned = loadPlan(today);
        DietGoalCalculator.DietGoal goal = DietGoalCalculator.calculate(plan);
        buildHeader(today, entries, goal);

        content.getChildren().addAll(header, totalsCard(entries, goal));
        content.getChildren().add(quickAddRow());
        content.getChildren().add(mealGrid(entries, planned));
        content.getChildren().add(recentCard());
        content.getChildren().add(trendCard(today));

        updatePreview();
    }

    /** 页头：日期 + 今日摄入/目标 + 低频入口。 */
    private void buildHeader(LocalDate today, List<DietEntry> entries, DietGoalCalculator.DietGoal goal) {
        header.setEyebrow(DateFormats.display(today));
        header.setTitle(languageManager.getString("diet.home.title"));
        double kcal = 0;
        for (DietEntry entry : entries) {
            kcal += entry.calories();
        }
        header.setSubtitle(MessageFormat.format(languageManager.getString("diet3.subtitle"),
                Math.round(goal.calories()), Math.round(kcal)));
        btnCopyYesterday.setText(languageManager.getString("diet.home.copy.yesterday"));
        btnCopyYesterday.getStyleClass().setAll("modern-button", "button-quiet");
        btnCopyYesterday.setOnAction(e -> copyYesterday(null));
        btnOpenFull.setText(languageManager.getString("diet.home.open"));
        btnOpenFull.getStyleClass().setAll("modern-button", "button-secondary");
        btnOpenFull.setOnAction(e -> openDietDialog.run());
        header.setActions(btnCopyYesterday, btnOpenFull);
    }

    // ---- 快速录入 ----

    private void configureQuickFields() {
        foodField.setPromptText(languageManager.getString("diet.home.quick.food"));
        foodField.setPrefWidth(220);
        foodField.setMinWidth(150);
        HBox.setHgrow(foodField, Priority.ALWAYS);
        portionField.setPromptText(languageManager.getString("diet.home.quick.portion"));
        portionField.setPrefWidth(92);
        caloriesField.setPromptText(languageManager.getString("diet.home.quick.calories.per100"));
        caloriesField.setPrefWidth(124);
        proteinField.setPromptText(languageManager.getString("diet.home.quick.protein"));
        proteinField.setPrefWidth(92);
        carbsField.setPromptText(languageManager.getString("diet.home.quick.carbs"));
        carbsField.setPrefWidth(92);
        fatField.setPromptText(languageManager.getString("diet.home.quick.fat"));
        fatField.setPrefWidth(92);
        previewLabel.getStyleClass().add("label-info");
        previewLabel.setWrapText(true);

        // 任一输入变化都实时刷新换算结果；回车直接保存，保证 5 秒内可完成一条常用餐。
        javafx.event.EventHandler<javafx.event.ActionEvent> submit = event -> addQuickEntry();
        for (TextField field : new TextField[] {foodField, portionField, caloriesField,
                proteinField, carbsField, fatField}) {
            field.setOnAction(submit);
            field.textProperty().addListener((obs, oldValue, newValue) -> {
                field.getStyleClass().remove("field-invalid");
                clearQuickError();
                updatePreview();
            });
        }
        quickErrorLabel.getStyleClass().add("field-error-text");
        quickErrorLabel.setWrapText(true);
        clearQuickError();
    }

    private void showQuickError(TextField field, String messageKey) {
        if (!field.getStyleClass().contains("field-invalid")) {
            field.getStyleClass().add("field-invalid");
        }
        quickErrorLabel.setText(languageManager.getString(messageKey));
        quickErrorLabel.setVisible(true);
        quickErrorLabel.setManaged(true);
        field.requestFocus();
        field.selectAll();
    }

    private void clearQuickError() {
        quickErrorLabel.setVisible(false);
        quickErrorLabel.setManaged(false);
    }

    private Node quickAddRow() {
        VBox card = new VBox(8);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(16));

        Label title = new Label(languageManager.getString("diet3.quick.title"));
        title.getStyleClass().add("v2-card-title");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox head = new HBox(8, title, spacer, moreToggle);
        head.setAlignment(Pos.CENTER_LEFT);

        javafx.scene.layout.FlowPane firstRow = new javafx.scene.layout.FlowPane(10, 8);
        firstRow.setAlignment(Pos.CENTER_LEFT);
        Button add = new Button(languageManager.getString("diet.home.quick.add"));
        add.getStyleClass().addAll("modern-button", "button-primary");
        add.setOnAction(e -> addQuickEntry());
        firstRow.getChildren().addAll(foodField, portionField, caloriesField, mealCombo, add);

        Label optionalLabel = new Label(languageManager.getString("diet3.quick.macros.hint"));
        optionalLabel.getStyleClass().add("label-info");
        HBox macroRow = new HBox(10, optionalLabel, proteinField, carbsField, fatField);
        macroRow.setAlignment(Pos.CENTER_LEFT);
        VBox macroSection = new VBox(8, macroRow);
        macroSection.setVisible(false);
        macroSection.setManaged(false);
        moreToggle.selectedProperty().addListener((obs, oldValue, selected) ->
                ui.motion.Motion.collapse(macroSection, selected));
        // macroBox 只是占位容器，宏量输入直接复用同一批控件，保持原有的校验/换算逻辑。
        macroBox.getChildren().setAll(macroSection);

        card.getChildren().addAll(head, firstRow, quickErrorLabel, macroBox, previewLabel);
        return card;
    }

    /** 根据份量是否填写切换提示文案并刷新换算预览。 */
    private void updatePreview() {
        boolean hasPortion = !trim(portionField.getText()).isEmpty();
        caloriesField.setPromptText(languageManager.getString(hasPortion
                ? "diet.home.quick.calories.per100" : "diet.home.quick.calories.total"));
        Double calories = parseOptional(caloriesField.getText());
        if (calories == null || calories < 0) {
            previewLabel.setText(languageManager.getString("diet.home.quick.per100.hint"));
            return;
        }
        if (!hasPortion) {
            previewLabel.setText(MessageFormat.format(
                    languageManager.getString("diet.home.quick.result.total"),
                    formatFoodNumber(calories),
                    formatOrDash(parseOptional(proteinField.getText())),
                    formatOrDash(parseOptional(carbsField.getText())),
                    formatOrDash(parseOptional(fatField.getText()))));
            return;
        }
        Double portion = parseOptional(portionField.getText());
        if (portion == null || portion <= 0) {
            previewLabel.setText(languageManager.getString("diet.home.quick.portion.invalid"));
            return;
        }
        NutritionPortion result = NutritionPortion.fromPer100(calories,
                parseOptional(proteinField.getText()),
                parseOptional(carbsField.getText()),
                parseOptional(fatField.getText()), portion);
        previewLabel.setText(MessageFormat.format(
                languageManager.getString("diet.home.quick.result"),
                formatFoodNumber(result.calories()),
                formatOrDash(result.protein()),
                formatOrDash(result.carbs()),
                formatOrDash(result.fat())));
    }

    private void addQuickEntry() {
        String food = trim(foodField.getText());
        if (food.isEmpty()) {
            showQuickError(foodField, "diet.home.quick.food.required");
            return;
        }
        Double calories = parseOptional(caloriesField.getText());
        if (calories == null || calories <= 0) {
            showQuickError(caloriesField, "diet.home.quick.calories.required");
            return;
        }
        String portionText = trim(portionField.getText());
        Double portion = parseOptional(portionText);
        if (!portionText.isEmpty() && (portion == null || portion <= 0)) {
            showQuickError(portionField, "diet.home.quick.portion.invalid");
            return;
        }
        Double protein = parseOptional(proteinField.getText());
        Double carbs = parseOptional(carbsField.getText());
        Double fat = parseOptional(fatField.getText());
        String meal = mealCombo.getValue() == null ? "breakfast" : mealCombo.getValue();
        LocalDate today = LocalDate.now();
        try {
            DietEntry entry;
            if (portionText.isEmpty()) {
                NutritionPortion totals = NutritionPortion.total(calories, protein, carbs, fat);
                entry = DietEntry.newEntry(today, meal, food, totals.calories(), totals.protein(),
                        totals.carbs(), totals.fat(), DietEntry.BASIS_TOTAL, null,
                        totals.completeness(), DietEntry.PROVENANCE_MANUAL);
            } else {
                NutritionPortion result = NutritionPortion.fromPer100(calories, protein, carbs, fat, portion);
                entry = DietEntry.newEntry(today, meal, food, result.calories(), result.protein(),
                        result.carbs(), result.fat(), DietEntry.BASIS_PER_100G, portion,
                        result.completeness(), DietEntry.PROVENANCE_MANUAL);
            }
            storage.addEntry(entry);
        } catch (RuntimeException e) {
            Toast.error(content.getScene(), languageManager.getString("diet.home.quick.failed"));
            return;
        }
        foodField.clear();
        portionField.clear();
        caloriesField.clear();
        proteinField.clear();
        carbsField.clear();
        fatField.clear();
        Toast.success(content.getScene(), languageManager.getString("diet.home.quick.saved"));
        refresh();
    }

    // ---- 最近 / 常吃 ----

    private Node recentCard() {
        VBox card = new VBox(8);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(14));
        Label titleLabel = new Label(languageManager.getString("diet.home.recent"));
        titleLabel.getStyleClass().add("label-bold-13");

        List<Node> chips = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        for (FavoriteFood favorite : loadFavorites()) {
            String key = nameKey(favorite.name());
            if (key.isEmpty() || !seenNames.add(key)) {
                continue;
            }
            chips.add(chipButton(favorite.name() + " · " + Math.round(favorite.calories()) + " kcal",
                    () -> fillFromFavorite(favorite)));
        }
        for (DietEntry entry : loadRecent()) {
            String key = nameKey(entry.name());
            if (key.isEmpty() || !seenNames.add(key)) {
                continue;
            }
            chips.add(chipButton(recentChipText(entry), () -> fillFromEntry(entry)));
        }
        if (chips.isEmpty()) {
            Label empty = new Label(languageManager.getString("diet.home.recent.none"));
            empty.getStyleClass().add("label-info");
            card.getChildren().addAll(titleLabel, empty);
            return card;
        }
        FlowPane chipPane = new FlowPane(8, 8);
        chipPane.getChildren().addAll(chips);
        card.getChildren().addAll(titleLabel, chipPane);
        return card;
    }

    /** 最近记录的 chip 文案：按每 100g 记录的显示每 100g 热量，其余显示整份热量。 */
    private String recentChipText(DietEntry entry) {
        if (DietEntry.BASIS_PER_100G.equals(entry.basis())
                && entry.portionGrams() != null && entry.portionGrams() > 0) {
            double per100 = entry.calories() * 100.0 / entry.portionGrams();
            return entry.name() + " · " + formatFoodNumber(per100) + " kcal/100g";
        }
        return entry.name() + " · " + Math.round(entry.calories()) + " kcal";
    }

    private Button chipButton(String text, Runnable action) {
        Button chip = new Button(text);
        chip.getStyleClass().addAll("modern-button", "button-quiet");
        chip.setOnAction(e -> action.run());
        return chip;
    }

    private void fillFromFavorite(FavoriteFood favorite) {
        foodField.setText(favorite.name());
        portionField.clear();
        caloriesField.setText(formatFoodNumber(favorite.calories()));
        proteinField.setText(formatFoodNumber(favorite.protein()));
        carbsField.setText(formatFoodNumber(favorite.carbs()));
        fatField.setText(formatFoodNumber(favorite.fat()));
        foodField.requestFocus();
        updatePreview();
    }

    /**
     * 用最近记录填充表单：PER_100G 口径反推每 100g 数值并回填份量，
     * 其余按整份合计回填；若原记录是部分缺失，缺失的 0 不当作真实 0（留空）。
     */
    private void fillFromEntry(DietEntry entry) {
        foodField.setText(entry.name());
        boolean partial = DietEntry.PARTIAL.equals(entry.completeness());
        if (DietEntry.BASIS_PER_100G.equals(entry.basis()) && entry.portionGrams() != null
                && entry.portionGrams() > 0) {
            double portion = entry.portionGrams();
            double factor = 100.0 / portion;
            portionField.setText(formatFoodNumber(portion));
            caloriesField.setText(formatFoodNumber(entry.calories() * factor));
            setMacroField(proteinField, entry.protein() * factor, partial);
            setMacroField(carbsField, entry.carbs() * factor, partial);
            setMacroField(fatField, entry.fat() * factor, partial);
        } else {
            portionField.clear();
            caloriesField.setText(formatFoodNumber(entry.calories()));
            setMacroField(proteinField, entry.protein(), partial);
            setMacroField(carbsField, entry.carbs(), partial);
            setMacroField(fatField, entry.fat(), partial);
        }
        mealCombo.setValue(knownMeal(entry.meal()));
        foodField.requestFocus();
        updatePreview();
    }

    private static void setMacroField(TextField field, double value, boolean partial) {
        if (partial && value == 0) {
            field.clear();
        } else {
            field.setText(formatFoodNumber(value));
        }
    }

    // ---- 总计 ----

    private Node totalsCard(List<DietEntry> entries, DietGoalCalculator.DietGoal goal) {
        double calories = 0, protein = 0, carbs = 0, fat = 0;
        for (DietEntry entry : entries) {
            calories += entry.calories();
            protein += entry.protein();
            carbs += entry.carbs();
            fat += entry.fat();
        }
        long incomplete = entries.stream().filter(DietEntry::hasIncompleteNutrition).count();

        VBox card = new VBox(10);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(16));
        Label cardTitle = new Label(languageManager.getString("diet.home.today"));
        cardTitle.getStyleClass().add("label-bold-13");

        HBox header = new HBox(10, cardTitle);
        header.setAlignment(Pos.CENTER_LEFT);

        HBox metrics = new HBox(26,
                metric(calories, goal.calories(), "kcal"),
                metric(protein, goal.protein(), languageManager.getString("diet.macro.protein")),
                metric(carbs, goal.carbs(), languageManager.getString("diet.macro.carbs")),
                metric(fat, goal.fat(), languageManager.getString("diet.macro.fat")));
        metrics.setAlignment(Pos.CENTER_LEFT);
        card.getChildren().addAll(header, metrics);
        if (incomplete > 0) {
            Label note = new Label(MessageFormat.format(
                    languageManager.getString("diet.home.incomplete.note"), incomplete));
            note.getStyleClass().add("label-info");
            note.setWrapText(true);
            card.getChildren().add(note);
        }

        LocalDate today = LocalDate.now();
        String currentDayHash = DietDayCompletenessService.dayContentHash(entries);
        boolean confirmed = dayCompleteness.isConfirmedComplete(today, currentDayHash);
        Label dayStatus = new Label(languageManager.getString(confirmed
                ? "diet.day.complete.status.confirmed" : "diet.day.complete.status.unconfirmed"));
        dayStatus.setWrapText(true);
        dayStatus.getStyleClass().add("label-info");
        Button completeToggle = new Button(languageManager.getString(confirmed
                ? "diet.day.complete.undo" : "diet.day.complete.confirm"));
        completeToggle.getStyleClass().addAll("modern-button", "button-default");
        completeToggle.setDisable(entries.isEmpty());
        completeToggle.setOnAction(e -> {
            if (dayCompleteness.isConfirmedComplete(today, currentDayHash)) {
                dayCompleteness.clear(today);
            } else {
                dayCompleteness.confirmComplete(today, currentDayHash);
            }
            refresh();
        });
        HBox dayRow = new HBox(10, dayStatus, completeToggle);
        dayRow.setAlignment(Pos.CENTER_LEFT);
        card.getChildren().add(dayRow);
        if (entries.isEmpty()) {
            Label emptyHint = new Label(languageManager.getString("diet.day.complete.empty"));
            emptyHint.getStyleClass().add("label-info");
            card.getChildren().add(emptyHint);
        }
        return card;
    }

    private VBox metric(double value, double target, String unit) {
        Label number = new Label(Math.round(value) + " / " + Math.round(target));
        number.getStyleClass().add("metric-number");
        Label caption = new Label(unit);
        caption.getStyleClass().add("today-week-stats");
        ProgressBar bar = new ProgressBar(target <= 0 ? 0 : Math.min(1, value / target));
        bar.getStyleClass().add("v2-bar");
        bar.setPrefWidth(130);
        bar.setMaxWidth(Double.MAX_VALUE);
        Label remaining = new Label(MessageFormat.format(languageManager.getString("diet3.remaining"),
                Math.round(Math.max(0, target - value))));
        remaining.getStyleClass().add("label-info");
        VBox box = new VBox(3, number, caption, bar, remaining);
        box.setMinWidth(128);
        return box;
    }

    // ---- 餐次卡片 ----

    private Node mealGrid(List<DietEntry> entries, List<DietPlanStore.PlannedMeal> planned) {
        Map<String, List<DietEntry>> byMeal = new LinkedHashMap<>();
        for (String meal : MEALS) {
            byMeal.put(meal, new ArrayList<>());
        }
        for (DietEntry entry : entries) {
            byMeal.computeIfAbsent(mealKey(entry.meal()), key -> new ArrayList<>()).add(entry);
        }
        List<String> order = new ArrayList<>(Arrays.asList(MEALS));
        for (String key : byMeal.keySet()) {
            if (!order.contains(key) && !byMeal.get(key).isEmpty()) {
                order.add(key);
            }
        }
        // 只有饮食安排、还没有记录的自定义餐次也要出卡片，否则「记为已吃」入口会消失。
        for (DietPlanStore.PlannedMeal mealPlan : planned) {
            String key = mealKey(mealPlan.meal());
            if (!order.contains(key)) {
                order.add(key);
            }
        }

        javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
        grid.setHgap(12);
        grid.setVgap(12);
        for (int column = 0; column < 2; column++) {
            javafx.scene.layout.ColumnConstraints constraints = new javafx.scene.layout.ColumnConstraints();
            constraints.setPercentWidth(50);
            constraints.setHgrow(Priority.ALWAYS);
            grid.getColumnConstraints().add(constraints);
        }
        for (int index = 0; index < order.size(); index++) {
            String meal = order.get(index);
            List<DietEntry> mealEntries = byMeal.getOrDefault(meal, List.of());
            VBox card = mealCard(meal, mealTitle(meal, mealEntries, planned), mealEntries, planned);
            card.setMaxWidth(Double.MAX_VALUE);
            grid.add(card, index % 2, index / 2);
        }
        return grid;
    }

    private VBox mealCard(String mealKey, String title, List<DietEntry> mealEntries,
                          List<DietPlanStore.PlannedMeal> planned) {
        double kcal = 0;
        for (DietEntry entry : mealEntries) {
            kcal += entry.calories();
        }
        VBox card = new VBox(6);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(14));
        card.setMinWidth(0);
        card.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(card, Priority.ALWAYS);

        Label name = new Label(title);
        name.getStyleClass().add("label-bold-13");
        Label summary = new Label(MessageFormat.format(
                languageManager.getString("diet.home.meal.summary"),
                mealEntries.size(), Math.round(kcal)));
        summary.getStyleClass().add("today-week-stats");
        card.getChildren().addAll(name, summary);

        int shown = 0;
        for (DietEntry entry : mealEntries) {
            if (shown >= 4) {
                Label more = new Label(MessageFormat.format(
                        languageManager.getString("diet.home.meal.more"), mealEntries.size() - shown));
                more.getStyleClass().add("label-info");
                card.getChildren().add(more);
                break;
            }
            card.getChildren().add(entryRow(entry));
            shown++;
        }

        for (DietPlanStore.PlannedMeal mealPlan : planned) {
            if (!mealKey(mealPlan.meal()).equals(mealKey)) {
                continue;
            }
            card.getChildren().add(planRow(mealPlan));
        }

        HBox actions = new HBox(6);
        actions.setAlignment(Pos.CENTER_LEFT);
        Button copyMeal = new Button(languageManager.getString("diet.home.copy.meal"));
        copyMeal.getStyleClass().addAll("modern-button", "button-quiet");
        copyMeal.setOnAction(e -> copyYesterday(mealKey));
        actions.getChildren().add(copyMeal);
        if (isKnownMeal(mealKey)) {
            Button quick = new Button("+");
            quick.getStyleClass().addAll("modern-button", "button-quiet");
            quick.setOnAction(e -> {
                mealCombo.getSelectionModel().select(mealKey);
                foodField.requestFocus();
            });
            actions.getChildren().add(quick);
        }
        card.getChildren().add(actions);
        return card;
    }

    /** 每条已记录行：名称/热量/份量 + 缺失标签 + 行内删除。 */
    private Node entryRow(DietEntry entry) {
        String text = "· " + entry.name() + "  " + Math.round(entry.calories()) + " kcal";
        if (entry.portionGrams() != null && entry.portionGrams() > 0) {
            text += "  " + formatFoodNumber(entry.portionGrams()) + " g";
        }
        Label line = new Label(text);
        line.getStyleClass().add("label-12");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(6, line);
        row.setAlignment(Pos.CENTER_LEFT);
        String tagText = completenessLabel(entry);
        if (tagText != null) {
            Label tag = new Label(tagText);
            tag.getStyleClass().add("label-info");
            row.getChildren().add(tag);
        }
        Button delete = new Button("×");
        delete.getStyleClass().addAll("modern-button", "button-quiet", "button-icon");
        String deleteHint = MessageFormat.format(
                languageManager.getString("diet.home.delete.hint"), entry.name());
        delete.setTooltip(new javafx.scene.control.Tooltip(deleteHint));
        delete.setAccessibleText(deleteHint);
        delete.setOnAction(e -> deleteEntry(entry));
        row.getChildren().addAll(spacer, delete);
        return row;
    }

    /** 计划餐行：未吃显示「记为已吃」，已吃显示状态。 */
    private Node planRow(DietPlanStore.PlannedMeal mealPlan) {
        Label line = new Label(languageManager.getString("diet.home.plan.prefix")
                + " · " + mealPlan.food());
        line.getStyleClass().add("label-info");
        HBox row = new HBox(6, line);
        row.setAlignment(Pos.CENTER_LEFT);
        if (mealPlan.done() || markedPlanIds.contains(mealPlan.id())) {
            Label done = new Label(languageManager.getString("diet.plan.status.done"));
            done.getStyleClass().add("label-info");
            row.getChildren().add(done);
        } else {
            Button mark = new Button(languageManager.getString("diet.home.plan.mark"));
            mark.getStyleClass().addAll("modern-button", "button-quiet");
            mark.setOnAction(e -> markPlanEaten(mealPlan));
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            row.getChildren().addAll(spacer, mark);
        }
        return row;
    }

    private void markPlanEaten(DietPlanStore.PlannedMeal mealPlan) {
        if (mealPlan.done() || markedPlanIds.contains(mealPlan.id())) {
            Toast.show(content.getScene(), languageManager.getString("message.diet.plan.already.done"));
            return;
        }
        try {
            DietEntry entry = DietEntry.newEntry(mealPlan.date(), mealPlan.meal(), mealPlan.food(),
                    mealPlan.calories(), mealPlan.protein(), mealPlan.carbs(), mealPlan.fat(),
                    DietEntry.BASIS_TOTAL, null, planCompleteness(mealPlan),
                    DietEntry.PROVENANCE_PLAN);
            storage.addEntry(entry);
            DietPlanStore.markDone(mealPlan.id());
            markedPlanIds.add(mealPlan.id());
        } catch (RuntimeException e) {
            Toast.error(content.getScene(), languageManager.getString("diet.home.plan.failed"));
            return;
        }
        refresh();
    }

    /** 计划里只填了热量、宏量全为默认 0 时，按“缺失”而不是真实 0 记录。 */
    private static String planCompleteness(DietPlanStore.PlannedMeal mealPlan) {
        boolean macroLikelyMissing = mealPlan.protein() == 0 && mealPlan.carbs() == 0
                && mealPlan.fat() == 0 && mealPlan.calories() > 0;
        return macroLikelyMissing ? DietEntry.PARTIAL : DietEntry.COMPLETE;
    }

    // ---- 复制昨日 ----

    /**
     * 把昨天的记录复制到今天。
     *
     * @param mealKey 仅复制该餐次；null 表示整日复制。复制保留口径/份量/完整度，来源改为 COPY。
     */
    private void copyYesterday(String mealKey) {
        LocalDate today = LocalDate.now();
        List<DietEntry> yesterday = loadEntries(today.minusDays(1));
        List<DietEntry> selected = new ArrayList<>();
        for (DietEntry entry : yesterday) {
            if (mealKey == null || mealKey(entry.meal()).equals(mealKey)) {
                selected.add(entry);
            }
        }
        if (selected.isEmpty()) {
            Toast.show(content.getScene(), languageManager.getString("diet.home.copy.empty"));
            return;
        }
        try {
            for (DietEntry entry : selected) {
                storage.addEntry(entry.copyAs(today, DietEntry.PROVENANCE_COPY));
            }
        } catch (RuntimeException e) {
            Toast.error(content.getScene(), languageManager.getString("diet.home.copy.failed"));
            return;
        }
        Toast.success(content.getScene(), MessageFormat.format(
                languageManager.getString("diet.home.copy.done"), selected.size()));
        refresh();
    }

    // ---- 删除 ----

    /**
     * 删除一条记录：直接删除并刷新，提示条里给「撤销」。
     *
     * <p>删除本身可逆，所以不再弹确认框：撤销按原样写回这条记录（保留口径/份量/完整度/来源）。
     * 同时仍写入回收站，提示条消失后还能从回收站恢复。
     */
    void deleteEntry(DietEntry entry) {
        try {
            new service.RecycleBinService().captureDietEntry(entry);
        } catch (RuntimeException ignored) {
            // 回收站写入失败不影响删除
        }
        try {
            storage.deleteEntry(entry.id());
        } catch (RuntimeException e) {
            Toast.error(content.getScene(), languageManager.getString("diet.home.delete.failed"));
            return;
        }
        refresh();
        Toast.showWithAction(content.getScene(),
                MessageFormat.format(languageManager.getString("diet.home.deleted"), entry.name()),
                languageManager.getString("action.undo"), () -> restoreEntry(entry));
    }

    /** 撤销删除：按原日期和来源写回。 */
    void restoreEntry(DietEntry entry) {
        try {
            storage.addEntry(entry.copyAs(entry.date(), entry.provenance()));
        } catch (RuntimeException e) {
            Toast.error(content.getScene(), languageManager.getString("diet.home.restore.failed"));
            return;
        }
        dropRecycleSnapshot(entry);
        refresh();
        Toast.success(content.getScene(), languageManager.getString("diet.home.restored"));
    }

    /**
     * 撤销后把刚才写进回收站的那份快照拿掉：记录已经回来了，留着快照的话以后从回收站再恢复一次
     * 会多出一条重复记录。只移除最近一条同日期同名称的饮食快照。
     */
    private static void dropRecycleSnapshot(DietEntry entry) {
        try {
            service.RecycleBinService recycleBin = new service.RecycleBinService();
            String label = entry.date() + " · " + entry.name();
            for (RecycleBinStorage.RecycleItem item : recycleBin.list()) {
                if (RecycleBinStorage.TYPE_DIET.equals(item.type()) && label.equals(item.label())) {
                    recycleBin.purge(item.id());
                    return;
                }
            }
        } catch (RuntimeException ignored) {
            // 清不掉快照只会让回收站多一条，不影响已恢复的记录
        }
    }

    // ---- 趋势 ----

    private Node trendCard(LocalDate today) {
        VBox card = new VBox(10);
        card.getStyleClass().add("today-card");
        card.setPadding(new Insets(16));
        Label title = new Label(languageManager.getString("diet.home.trend"));
        title.getStyleClass().add("label-bold-13");

        List<DietEntry> week;
        try {
            week = storage.entriesBetween(today.minusDays(6), today);
        } catch (RuntimeException e) {
            week = List.of();
        }
        Map<LocalDate, Double> byDay = new LinkedHashMap<>();
        for (int i = 6; i >= 0; i--) {
            byDay.put(today.minusDays(i), 0.0);
        }
        for (DietEntry entry : week) {
            byDay.computeIfPresent(entry.date(), (date, value) -> value + entry.calories());
        }
        double max = 1;
        for (double value : byDay.values()) {
            max = Math.max(max, value);
        }

        HBox bars = new HBox(14);
        bars.setAlignment(Pos.BOTTOM_LEFT);
        for (Map.Entry<LocalDate, Double> day : byDay.entrySet()) {
            double kcal = day.getValue();
            Region bar = new Region();
            bar.getStyleClass().add("diet-bar");
            bar.setPrefWidth(34);
            bar.setMinHeight(3);
            bar.setPrefHeight(kcal <= 0 ? 3 : 12 + 68 * (kcal / max));
            Label value = new Label(kcal <= 0 ? "" : String.valueOf(Math.round(kcal)));
            value.getStyleClass().add("today-week-stats");
            Label dayLabel = new Label(String.valueOf(day.getKey().getDayOfMonth()));
            dayLabel.getStyleClass().add("today-week-stats");
            VBox column = new VBox(4, value, bar, dayLabel);
            column.setAlignment(Pos.BOTTOM_CENTER);
            bars.getChildren().add(column);
        }
        card.getChildren().addAll(title, bars);
        return card;
    }

    // ---- 数据加载与工具方法 ----

    private List<DietEntry> loadEntries(LocalDate date) {
        try {
            return storage.entriesOn(date);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private List<DietPlanStore.PlannedMeal> loadPlan(LocalDate date) {
        try {
            return DietPlanStore.entriesBetween(date, date);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private List<FavoriteFood> loadFavorites() {
        try {
            return storage.favorites();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private List<DietEntry> loadRecent() {
        try {
            return storage.recentEntries(14, 8);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    /** 餐次统一成内部代码，兼容历史数据里的本地化名称（早餐/午餐/晚餐/加餐）。 */
    private static String canonicalMeal(String meal) {
        if (meal == null) {
            return "";
        }
        String key = meal.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "breakfast", "早餐" -> "breakfast";
            case "lunch", "午餐" -> "lunch";
            case "dinner", "晚餐" -> "dinner";
            case "snack", "加餐" -> "snack";
            default -> key;
        };
    }

    private static String mealKey(String meal) {
        String key = canonicalMeal(meal);
        return key.isEmpty() ? MEAL_UNSPECIFIED : key;
    }

    private static boolean isKnownMeal(String mealKey) {
        return Arrays.asList(MEALS).contains(mealKey);
    }

    private static String knownMeal(String meal) {
        String key = canonicalMeal(meal);
        return isKnownMeal(key) ? key : "breakfast";
    }

    private String mealTitle(String mealKey, List<DietEntry> mealEntries,
                             List<DietPlanStore.PlannedMeal> planned) {
        if (isKnownMeal(mealKey)) {
            return mealLabel(mealKey);
        }
        if (MEAL_UNSPECIFIED.equals(mealKey)) {
            return languageManager.getString("diet.meal.unspecified");
        }
        for (DietEntry entry : mealEntries) {
            if (entry.meal() != null && !entry.meal().isBlank()) {
                return entry.meal().trim();
            }
        }
        for (DietPlanStore.PlannedMeal mealPlan : planned) {
            if (mealKey(mealPlan.meal()).equals(mealKey)
                    && mealPlan.meal() != null && !mealPlan.meal().isBlank()) {
                return mealPlan.meal().trim();
            }
        }
        return mealKey;
    }

    private String completenessLabel(DietEntry entry) {
        if (DietEntry.PARTIAL.equals(entry.completeness())) {
            return languageManager.getString("diet.completeness.partial");
        }
        if (DietEntry.ESTIMATE.equals(entry.completeness())) {
            return languageManager.getString("diet.completeness.estimate");
        }
        return null;
    }

    private String mealLabel(String meal) {
        String key = "diet.meal." + meal;
        String value = languageManager.getString(key);
        return value == null || value.equals(key) ? meal : value;
    }

    private static String nameKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static Double parseOptional(String text) {
        String value = trim(text);
        if (value.isEmpty()) {
            return null;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String formatOrDash(Double value) {
        return value == null ? "—" : formatFoodNumber(value);
    }

    private static String formatFoodNumber(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf(Math.round(value));
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
