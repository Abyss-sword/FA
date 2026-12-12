package ui;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TableRow;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import model.DietEntry;
import model.FavoriteFood;
import model.TrainingPlan;
import service.DietGoalCalculator;
import service.DietPlanStore;
import service.NutritionPortion;
import storage.DietStorage;
import util.AppPreferences;
import util.DateFormats;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 饮食记录对话框：手动录入食物、常吃食物快捷填充、每日摄入 vs 目标、近 7 天趋势。
 *
 * <p>完全离线：不内置大食物库，热量/营养素由用户填写或来自“常吃食物”。
 */
public final class DietDialog {

    private static final String PREF_CALORIES = "diet.goal.calories";
    private static final String PREF_PROTEIN = "diet.goal.protein";
    private static final String PREF_CARBS = "diet.goal.carbs";
    private static final String PREF_FAT = "diet.goal.fat";

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final DietStorage storage = new DietStorage();
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private final TableView<DietEntry> entryTable = new TableView<>();
    private final DietPlanStore planStore = new DietPlanStore();
    private final TableView<DietPlanStore.PlannedMeal> planTable = new TableView<>();
    private final ListView<String> trendList = new ListView<>();
    private final Label summaryLabel = new Label();
    private final ProgressBar calorieProgress = new ProgressBar(0);
    private final TextField goalCalories = new TextField();
    private final TextField goalProtein = new TextField();
    private final TextField goalCarbs = new TextField();
    private final TextField goalFat = new TextField();
    private DatePicker datePicker;
    private DatePicker planFilterDate;

    private record DayTotal(LocalDate date, double calories, double protein, double carbs, double fat) {
    }

    private DietDialog(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
    }

    /** 打开饮食记录对话框。 */
    public static void show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        new DietDialog(ownerScene, plan, alertSink).showDialog();
    }

    private void showDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.diet.title"));
        dialog.setHeaderText(languageManager.getString("dialog.diet.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox main = new VBox(14);
        main.setPadding(new Insets(20));
        main.setPrefWidth(880);

        // 日期
        HBox dateRow = new HBox(10);
        dateRow.setAlignment(Pos.CENTER_LEFT);
        datePicker = new DatePicker(LocalDate.now());
        Button todayButton = new Button(languageManager.getString("button.diet.today"));
        todayButton.getStyleClass().addAll("modern-button", "button-default");
        todayButton.setOnAction(e -> {
            datePicker.setValue(LocalDate.now());
            reloadEntries();
        });
        Button queryButton = new Button(languageManager.getString("button.diet.query"));
        queryButton.getStyleClass().addAll("modern-button", "button-primary");
        queryButton.setOnAction(e -> reloadEntries());
        dateRow.getChildren().addAll(new Label(languageManager.getString("label.diet.query.date")),
                datePicker, queryButton, todayButton);

        // 录入行：常吃食物 + 名称 + 营养
        GridPane inputGrid = new GridPane();
        inputGrid.setHgap(10);
        inputGrid.setVgap(8);

        ComboBox<FavoriteFood> favoriteCombo = new ComboBox<>();
        favoriteCombo.setPromptText(languageManager.getString("label.diet.favorite"));
        favoriteCombo.setPrefWidth(220);
        ComboBox<String> mealCombo = new ComboBox<>(FXCollections.observableArrayList(
                languageManager.getString("diet.meal.breakfast"),
                languageManager.getString("diet.meal.lunch"),
                languageManager.getString("diet.meal.dinner"),
                languageManager.getString("diet.meal.snack")));
        mealCombo.setEditable(true);
        mealCombo.setValue(languageManager.getString("diet.meal.breakfast"));
        mealCombo.setPrefWidth(145);
        favoriteCombo.setCellFactory(list -> favoriteCell());
        favoriteCombo.setButtonCell(favoriteCell());

        TextField nameField = new TextField();
        nameField.setId("diet-name");
        nameField.setPromptText(languageManager.getString("label.diet.food.name"));
        nameField.setPrefWidth(180);
        TextField calorieField = numberField("kcal");
        calorieField.setId("diet-calories");
        TextField proteinField = numberField("P(g)");
        proteinField.setId("diet-protein");
        TextField carbField = numberField("C(g)");
        carbField.setId("diet-carbs");
        TextField fatField = numberField("F(g)");
        fatField.setId("diet-fat");
        CheckBox saveFavorite = new CheckBox(languageManager.getString("label.diet.save.favorite"));

        Button addButton = new Button(languageManager.getString("button.diet.add"));
        addButton.setId("diet-add");
        addButton.getStyleClass().addAll("modern-button", "button-success");

        inputGrid.add(new Label(languageManager.getString("label.diet.favorite")), 0, 0);
        inputGrid.add(favoriteCombo, 1, 0);
        inputGrid.add(new Label(languageManager.getString("label.diet.food.name")), 2, 0);
        inputGrid.add(nameField, 3, 0);
        inputGrid.add(new Label(languageManager.getString("label.diet.calories")), 0, 1);
        inputGrid.add(calorieField, 1, 1);
        inputGrid.add(new Label(languageManager.getString("label.diet.protein")), 2, 1);
        inputGrid.add(proteinField, 3, 1);
        inputGrid.add(new Label(languageManager.getString("label.diet.carbs")), 0, 2);
        inputGrid.add(carbField, 1, 2);
        inputGrid.add(new Label(languageManager.getString("label.diet.fat")), 2, 2);
        inputGrid.add(fatField, 3, 2);
        inputGrid.add(new Label(languageManager.getString("label.diet.meal")), 0, 3);
        inputGrid.add(mealCombo, 1, 3);
        inputGrid.add(saveFavorite, 2, 3);
        inputGrid.add(addButton, 3, 3);
        // 标签不允许被压窄：英文「Calories (kcal)」比中文长，否则会显示成省略号
        for (javafx.scene.Node child : inputGrid.getChildren()) {
            if (child instanceof Label label) {
                label.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
            }
        }

        // 当天记录表
        entryTable.setPrefHeight(160);
        entryTable.setPlaceholder(new Label(languageManager.getString("label.diet.no.entries")));
        TableColumn<DietEntry, String> mealCol = new TableColumn<>(languageManager.getString("label.diet.meal"));
        mealCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                displayMeal(cell.getValue().meal())));
        mealCol.setPrefWidth(80);
        TableColumn<DietEntry, String> nameCol = new TableColumn<>(languageManager.getString("label.diet.food.name"));
        nameCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(cell.getValue().name()));
        nameCol.setPrefWidth(220);
        TableColumn<DietEntry, String> calCol = new TableColumn<>(languageManager.getString("label.diet.calories"));
        calCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                String.format("%.0f", cell.getValue().calories())));
        // 表头「Calories (kcal)」比中文长，列太窄会显示成省略号
        calCol.setPrefWidth(132);
        calCol.setMinWidth(132);
        TableColumn<DietEntry, String> pCol = new TableColumn<>("P");
        pCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                String.format("%.0f", cell.getValue().protein())));
        TableColumn<DietEntry, String> cCol = new TableColumn<>("C");
        cCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                String.format("%.0f", cell.getValue().carbs())));
        TableColumn<DietEntry, String> fCol = new TableColumn<>("F");
        fCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                String.format("%.0f", cell.getValue().fat())));
        entryTable.getColumns().addAll(mealCol, nameCol, calCol, pCol, cCol, fCol);

        entryTable.setRowFactory(table -> {
            TableRow<DietEntry> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getButton() == javafx.scene.input.MouseButton.PRIMARY
                        && !row.isEmpty() && row.getItem() != null) {
                    showEntryActions(row, row.getItem(), event);
                }
            });
            return row;
        });

        // 目标编辑
        GridPane goalGrid = new GridPane();
        goalGrid.setHgap(8);
        goalGrid.setVgap(6);
        goalCalories.setPrefWidth(80);
        goalProtein.setPrefWidth(80);
        goalCarbs.setPrefWidth(80);
        goalFat.setPrefWidth(80);
        Button saveGoal = new Button(languageManager.getString("button.diet.save.goal"));
        saveGoal.getStyleClass().addAll("modern-button", "button-primary");
        Button autoGoal = new Button(languageManager.getString("button.diet.auto.goal"));
        autoGoal.getStyleClass().addAll("modern-button", "button-default");
        goalGrid.add(new Label(languageManager.getString("label.diet.goal.calories")), 0, 0);
        goalGrid.add(goalCalories, 1, 0);
        goalGrid.add(new Label(languageManager.getString("label.diet.protein")), 2, 0);
        goalGrid.add(goalProtein, 3, 0);
        goalGrid.add(new Label(languageManager.getString("label.diet.carbs")), 4, 0);
        goalGrid.add(goalCarbs, 5, 0);
        goalGrid.add(new Label(languageManager.getString("label.diet.fat")), 6, 0);
        goalGrid.add(goalFat, 7, 0);
        goalGrid.add(saveGoal, 8, 0);
        goalGrid.add(autoGoal, 9, 0);

        calorieProgress.setPrefWidth(260);
        Button todayDetail = new Button(languageManager.getString("button.diet.detail"));
        todayDetail.getStyleClass().addAll("modern-button", "button-default");
        todayDetail.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        todayDetail.setOnAction(e -> showDayDetail(datePicker.getValue()));
        Label todayLabel = new Label(languageManager.getString("label.diet.today"));
        todayLabel.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        HBox summaryRow = new HBox(12, todayLabel, calorieProgress, todayDetail);
        summaryRow.setAlignment(Pos.CENTER_LEFT);
        summaryLabel.setWrapText(true);
        summaryLabel.setMaxWidth(Double.MAX_VALUE);
        VBox summaryBox = new VBox(6, summaryRow, summaryLabel);

        trendList.setPrefHeight(110);
        Label trendTitle = new Label(languageManager.getString("label.diet.trend"));
        trendTitle.getStyleClass().add("label-bold-13");
        Button trendDetail = new Button(languageManager.getString("button.diet.detail"));
        trendDetail.getStyleClass().addAll("modern-button", "button-default");
        trendDetail.setOnAction(e -> showTrendDetail());
        HBox trendHeader = new HBox(10, trendTitle, trendDetail);
        trendHeader.setAlignment(Pos.CENTER_LEFT);

        main.getChildren().addAll(dateRow, inputGrid,
                new Label(languageManager.getString("label.diet.entries")), entryTable,
                new Label(languageManager.getString("label.diet.goal")), goalGrid,
                summaryBox, trendHeader, trendList);

        ScrollPane recordScroll = new ScrollPane(main);
        recordScroll.setFitToWidth(true);
        recordScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        recordScroll.getStyleClass().add("diet-record-scroll");

        TabPane tabs = new TabPane();
        tabs.getStyleClass().add("diet-tabs");
        Tab recordTab = new Tab(languageManager.getString("dialog.diet.tab.record"), recordScroll);
        recordTab.setClosable(false);
        Tab planTab = new Tab(languageManager.getString("dialog.diet.tab.plan"), createPlanPage());
        planTab.setClosable(false);
        tabs.getTabs().addAll(recordTab, planTab);

        dialog.getDialogPane().setContent(tabs);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(1000);
        dialog.getDialogPane().setPrefHeight(820);

        // 初始化目标
        loadGoalFields();
        // 初始化常吃食物
        reloadFavorites(favoriteCombo);
        favoriteCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal != null) {
                nameField.setText(newVal.name());
                calorieField.setText(formatNumber(newVal.calories()));
                proteinField.setText(formatNumber(newVal.protein()));
                carbField.setText(formatNumber(newVal.carbs()));
                fatField.setText(formatNumber(newVal.fat()));
            }
        });

        addButton.setOnAction(e -> {
            String name = nameField.getText() == null ? "" : nameField.getText().trim();
            if (name.isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.diet.name.required");
                return;
            }
            double calories = parseDouble(calorieField.getText(), 0);
            // 留空的宏量按“缺失”处理，不冒充真实 0：记录标 PARTIAL，缺失项只是占位。
            Double protein = parseOptional(proteinField.getText());
            Double carbs = parseOptional(carbField.getText());
            Double fat = parseOptional(fatField.getText());
            LocalDate date = datePicker.getValue() == null ? LocalDate.now() : datePicker.getValue();
            String meal = mealCombo.getEditor().getText();
            if (meal == null || meal.isBlank()) {
                meal = mealCombo.getValue();
            }
            NutritionPortion totals = NutritionPortion.total(calories, protein, carbs, fat);
            storage.addEntry(DietEntry.newEntry(date, meal, name, totals.calories(),
                    totals.protein(), totals.carbs(), totals.fat(), DietEntry.BASIS_TOTAL, null,
                    totals.completeness(), DietEntry.PROVENANCE_MANUAL));
            if (saveFavorite.isSelected()) {
                storage.saveFavorite(new FavoriteFood(0, name, calories,
                        protein == null ? 0 : protein, carbs == null ? 0 : carbs,
                        fat == null ? 0 : fat));
                reloadFavorites(favoriteCombo);
            }
            nameField.clear();
            calorieField.clear();
            proteinField.clear();
            carbField.clear();
            fatField.clear();
            reloadEntries();
        });

        saveGoal.setOnAction(e -> {
            AppPreferences.setDouble(PREF_CALORIES, parseDouble(goalCalories.getText(), 0));
            AppPreferences.setDouble(PREF_PROTEIN, parseDouble(goalProtein.getText(), 0));
            AppPreferences.setDouble(PREF_CARBS, parseDouble(goalCarbs.getText(), 0));
            AppPreferences.setDouble(PREF_FAT, parseDouble(goalFat.getText(), 0));
            reloadEntries();
        });
        autoGoal.setOnAction(e -> {
            DietGoalCalculator.DietGoal goal = DietGoalCalculator.calculate(plan);
            goalCalories.setText(formatNumber(goal.calories()));
            goalProtein.setText(formatNumber(goal.protein()));
            goalCarbs.setText(formatNumber(goal.carbs()));
            goalFat.setText(formatNumber(goal.fat()));
            AppPreferences.setDouble(PREF_CALORIES, 0);
            AppPreferences.setDouble(PREF_PROTEIN, 0);
            AppPreferences.setDouble(PREF_CARBS, 0);
            AppPreferences.setDouble(PREF_FAT, 0);
            reloadEntries();
        });

        datePicker.valueProperty().addListener((obs, oldVal, newVal) -> reloadEntries());
        reloadEntries();

        dialog.showAndWait();
    }

    /** 饮食安排页：按日期安排餐次，支持删除和“记录为已吃”。 */
    private VBox createPlanPage() {
        VBox page = new VBox(12);
        page.setPadding(new Insets(16));

        Label hint = new Label(languageManager.getString("dialog.diet.plan.hint"));
        hint.getStyleClass().add("label-tip");
        hint.setWrapText(true);

        DatePicker planDate = new DatePicker(LocalDate.now().plusDays(1));
        planDate.setPrefWidth(145);
        ComboBox<String> mealCombo = new ComboBox<>(FXCollections.observableArrayList(
                "breakfast", "lunch", "dinner", "snack"));
        mealCombo.setValue("breakfast");
        mealCombo.setPrefWidth(110);
        mealCombo.setCellFactory(list -> mealCell());
        mealCombo.setButtonCell(mealCell());
        TextField planName = new TextField();
        planName.setPromptText(languageManager.getString("label.diet.plan.food"));
        planName.setPrefWidth(200);
        TextField planCalories = numberField("kcal");
        TextField planProtein = numberField("P(g)");
        TextField planCarbs = numberField("C(g)");
        TextField planFat = numberField("F(g)");

        planFilterDate = new DatePicker();
        planFilterDate.setPromptText(languageManager.getString("label.diet.plan.filter"));
        planFilterDate.setPrefWidth(145);
        Button allDates = new Button(languageManager.getString("button.diet.plan.all"));
        allDates.getStyleClass().addAll("modern-button", "button-default");
        allDates.setOnAction(e -> {
            planFilterDate.setValue(null);
            reloadPlanEntries();
        });
        HBox filterRow = new HBox(8, new Label(languageManager.getString("label.diet.plan.filter")),
                planFilterDate, allDates);
        filterRow.setAlignment(Pos.CENTER_LEFT);
        planFilterDate.valueProperty().addListener((obs, oldValue, newValue) -> reloadPlanEntries());

        HBox row1 = new HBox(8, new Label(languageManager.getString("label.diet.plan.date")), planDate,
                new Label(languageManager.getString("label.diet.plan.meal")), mealCombo,
                new Label(languageManager.getString("label.diet.plan.food")), planName);
        row1.setAlignment(Pos.CENTER_LEFT);
        HBox row2 = new HBox(8, new Label(languageManager.getString("label.diet.calories")), planCalories,
                new Label(languageManager.getString("label.diet.protein")), planProtein,
                new Label(languageManager.getString("label.diet.carbs")), planCarbs,
                new Label(languageManager.getString("label.diet.fat")), planFat);
        row2.setAlignment(Pos.CENTER_LEFT);
        for (HBox planRow : new HBox[] {row1, row2}) {
            for (javafx.scene.Node child : planRow.getChildren()) {
                if (child instanceof Label label) {
                    label.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
                }
            }
        }
        Button addPlan = new Button(languageManager.getString("button.diet.plan.add"));
        addPlan.getStyleClass().addAll("modern-button", "button-success");
        row2.getChildren().add(addPlan);

        planTable.setPrefHeight(330);
        planTable.setPlaceholder(new Label(languageManager.getString("label.diet.plan.no.entries")));
        TableColumn<DietPlanStore.PlannedMeal, String> dateCol = new TableColumn<>(
                languageManager.getString("label.diet.plan.date"));
        dateCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                DateFormats.shortDate(cell.getValue().date())));
        dateCol.setPrefWidth(100);
        TableColumn<DietPlanStore.PlannedMeal, String> mealCol = new TableColumn<>(
                languageManager.getString("label.diet.plan.meal"));
        mealCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                mealLabel(cell.getValue().meal())));
        mealCol.setPrefWidth(90);
        TableColumn<DietPlanStore.PlannedMeal, String> foodCol = new TableColumn<>(
                languageManager.getString("label.diet.plan.food"));
        foodCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().food()));
        foodCol.setPrefWidth(180);
        TableColumn<DietPlanStore.PlannedMeal, String> calCol = new TableColumn<>(
                languageManager.getString("label.diet.calories"));
        calCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                String.format("%.0f", cell.getValue().calories())));
        calCol.setMinWidth(132);
        TableColumn<DietPlanStore.PlannedMeal, String> pCol = new TableColumn<>("P");
        pCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                String.format("%.0f", cell.getValue().protein())));
        TableColumn<DietPlanStore.PlannedMeal, String> cCol = new TableColumn<>("C");
        cCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                String.format("%.0f", cell.getValue().carbs())));
        TableColumn<DietPlanStore.PlannedMeal, String> fCol = new TableColumn<>("F");
        fCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                String.format("%.0f", cell.getValue().fat())));
        TableColumn<DietPlanStore.PlannedMeal, String> statusCol = new TableColumn<>(
                languageManager.getString("label.diet.plan.status"));
        statusCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                languageManager.getString(cell.getValue().done()
                        ? "diet.plan.status.done" : "diet.plan.status.pending")));
        planTable.getColumns().addAll(dateCol, mealCol, foodCol, calCol, pCol, cCol, fCol, statusCol);
        planTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        planTable.setRowFactory(tv -> {
            TableRow<DietPlanStore.PlannedMeal> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !row.isEmpty()) {
                    DietPlanDetailDialog.show(ownerScene, row.getItem());
                }
            });
            return row;
        });

        Button deletePlan = new Button(languageManager.getString("button.diet.plan.delete"));
        deletePlan.getStyleClass().addAll("modern-button", "button-danger");
        Button completePlan = new Button(languageManager.getString("button.diet.plan.complete"));
        completePlan.getStyleClass().addAll("modern-button", "button-primary");
        HBox buttons = new HBox(10, completePlan, deletePlan);
        buttons.setAlignment(Pos.CENTER_LEFT);

        addPlan.setOnAction(e -> {
            String name = planName.getText() == null ? "" : planName.getText().trim();
            if (name.isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.diet.plan.name.required");
                return;
            }
            planStore.add(planDate.getValue() == null ? LocalDate.now() : planDate.getValue(),
                    mealCombo.getValue(), name,
                    parseDouble(planCalories.getText(), 0), parseDouble(planProtein.getText(), 0),
                    parseDouble(planCarbs.getText(), 0), parseDouble(planFat.getText(), 0));
            planName.clear();
            planCalories.clear();
            planProtein.clear();
            planCarbs.clear();
            planFat.clear();
            reloadPlanEntries();
        });
        deletePlan.setOnAction(e -> {
            DietPlanStore.PlannedMeal selected = planTable.getSelectionModel().getSelectedItem();
            if (selected == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.diet.select.plan");
                return;
            }
            planStore.delete(selected.id());
            reloadPlanEntries();
        });
        completePlan.setOnAction(e -> {
            DietPlanStore.PlannedMeal selected = planTable.getSelectionModel().getSelectedItem();
            if (selected == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.diet.select.plan");
                return;
            }
            if (selected.done()) {
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.info", "message.diet.plan.already.done");
                return;
            }
            storage.addEntry(DietEntry.newEntry(selected.date(), selected.meal(), selected.food(),
                    selected.calories(), selected.protein(), selected.carbs(), selected.fat(),
                    DietEntry.BASIS_TOTAL, null, DietEntry.COMPLETE, DietEntry.PROVENANCE_PLAN));
            planStore.markDone(selected.id());
            reloadPlanEntries();
            reloadEntries();
        });

        page.getChildren().addAll(hint, filterRow, row1, row2, new Label(languageManager.getString("label.diet.plan.table")),
                planTable, buttons);
        VBox.setVgrow(planTable, Priority.ALWAYS);
        reloadPlanEntries();
        return page;
    }

    private void reloadPlanEntries() {
        if (planFilterDate != null && planFilterDate.getValue() != null) {
            LocalDate day = planFilterDate.getValue();
            planTable.setItems(FXCollections.observableArrayList(
                    planStore.entriesBetween(day, day)));
        } else {
            planTable.setItems(FXCollections.observableArrayList(planStore.all()));
        }
    }

    private String mealLabel(String meal) {
        if (meal == null || meal.isBlank()) {
            return "";
        }
        String key = "diet.meal." + meal;
        String value = languageManager.getString(key);
        return value == null || value.equals(key) ? meal : value;
    }

    private javafx.scene.control.ListCell<String> mealCell() {
        return new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : mealLabel(item));
            }
        };
    }

    private void reloadFavorites(ComboBox<FavoriteFood> combo) {
        try {
            List<FavoriteFood> favorites = storage.favorites();
            combo.setItems(FXCollections.observableArrayList(favorites));
        } catch (RuntimeException ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.diet.storage.error", ex.getMessage());
        }
    }

    private javafx.scene.control.ListCell<FavoriteFood> favoriteCell() {
        return new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(FavoriteFood item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : item.name() + " (" + String.format("%.0f", item.calories()) + " kcal)");
            }
        };
    }

    private void reloadEntries() {
        LocalDate date = datePicker.getValue() == null ? LocalDate.now() : datePicker.getValue();
        try {
            List<DietEntry> entries = storage.entriesOn(date);
            entries.sort(java.util.Comparator.comparingInt((DietEntry e) -> mealOrder(e.meal()))
                    .thenComparingLong(DietEntry::id));
            entryTable.setItems(FXCollections.observableArrayList(entries));
            updateSummary(entries);
            updateTrend();
        } catch (RuntimeException ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.diet.storage.error", ex.getMessage());
        }
    }

    private void updateSummary(List<DietEntry> entries) {
        double calories = 0;
        double protein = 0;
        double carbs = 0;
        double fat = 0;
        for (DietEntry entry : entries) {
            calories += entry.calories();
            protein += entry.protein();
            carbs += entry.carbs();
            fat += entry.fat();
        }
        double goalCal = parseDouble(goalCalories.getText(), 0);
        double goalPro = parseDouble(goalProtein.getText(), 0);
        double goalCarb = parseDouble(goalCarbs.getText(), 0);
        double goalFatValue = parseDouble(goalFat.getText(), 0);
        double ratio = goalCal <= 0 ? 0 : Math.min(1.5, calories / goalCal);
        calorieProgress.setProgress(ratio);
        summaryLabel.setText(java.text.MessageFormat.format(languageManager.getString("label.diet.summary"),
                String.format("%.0f", calories), String.format("%.0f", goalCal),
                String.format("%.0f", protein), String.format("%.0f", goalPro),
                String.format("%.0f", carbs), String.format("%.0f", goalCarb),
                String.format("%.0f", fat), String.format("%.0f", goalFatValue)));
    }

    private void showDayDetail(LocalDate date) {
        if (date == null) {
            return;
        }
        List<DietEntry> entries = storage.entriesOn(date);
        VBox content = new VBox(8);
        content.setPadding(new Insets(14));
        content.getChildren().add(titleLabel(languageManager.getString("dialog.diet.day.detail.title")
                + " · " + DateFormats.display(date)));
        double calories = 0;
        double protein = 0;
        double carbs = 0;
        double fat = 0;
        for (DietEntry entry : entries) {
            calories += entry.calories();
            protein += entry.protein();
            carbs += entry.carbs();
            fat += entry.fat();
            Label line = new Label(String.format("%s  ·  %s  ·  %.0f kcal  ·  P %.0f  C %.0f  F %.0f",
                    displayMeal(entry.meal()), entry.name(), entry.calories(), entry.protein(),
                    entry.carbs(), entry.fat()));
            line.setWrapText(true);
            content.getChildren().add(line);
        }
        if (entries.isEmpty()) {
            content.getChildren().add(new Label(languageManager.getString("label.diet.no.entries")));
        } else {
            Label total = new Label(String.format(languageManager.getString("dialog.diet.day.detail.total"),
                    calories, protein, carbs, fat));
            total.getStyleClass().add("label-bold-13");
            content.getChildren().add(total);
        }
        showDetailWindow(languageManager.getString("dialog.diet.day.detail.title"), content);
    }

    private void showTrendDetail() {
        LocalDate end = LocalDate.now();
        LocalDate start = end.minusDays(6);
        List<DietEntry> entries = storage.entriesBetween(start, end);
        Map<LocalDate, double[]> totals = new LinkedHashMap<>();
        for (int i = 0; i < 7; i++) {
            totals.put(start.plusDays(i), new double[4]);
        }
        for (DietEntry entry : entries) {
            double[] values = totals.get(entry.date());
            if (values != null) {
                values[0] += entry.calories();
                values[1] += entry.protein();
                values[2] += entry.carbs();
                values[3] += entry.fat();
            }
        }
        VBox content = new VBox(8);
        content.setPadding(new Insets(14));
        content.getChildren().add(titleLabel(languageManager.getString("dialog.diet.trend.detail.title")
                + " · " + DateFormats.display(start) + " ~ " + DateFormats.display(end)));
        for (Map.Entry<LocalDate, double[]> e : totals.entrySet()) {
            double[] v = e.getValue();
            Label line = new Label(String.format("%s    %.0f kcal    P %.0f  C %.0f  F %.0f",
                    DateFormats.display(e.getKey()), v[0], v[1], v[2], v[3]));
            line.setWrapText(true);
            content.getChildren().add(line);
        }
        showDetailWindow(languageManager.getString("dialog.diet.trend.detail.title"), content);
    }

    private Label titleLabel(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("label-title");
        label.setWrapText(true);
        return label;
    }

    private void showDetailWindow(String title, VBox content) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(title);
        dialog.setHeaderText(null);
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        dialog.getDialogPane().setContent(scroll);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(620);
        dialog.getDialogPane().setPrefHeight(520);
        dialog.showAndWait();
    }

    private String displayMeal(String meal) {
        if (meal == null || meal.isBlank()) {
            return languageManager.getString("diet.meal.unspecified");
        }
        return mealLabel(meal);
    }

    private int mealOrder(String meal) {
        if (meal == null) {
            return 9;
        }
        String key = meal.toLowerCase(java.util.Locale.ROOT);
        return switch (key) {
            case "早餐", "breakfast" -> 0;
            case "午餐", "lunch" -> 1;
            case "晚餐", "dinner" -> 2;
            case "加餐", "snack" -> 3;
            default -> 4;
        };
    }

    private void showEntryActions(TableRow<DietEntry> row, DietEntry entry, javafx.scene.input.MouseEvent event) {
        javafx.scene.control.MenuItem view = new javafx.scene.control.MenuItem(
                languageManager.getString("button.diet.detail"));
        view.setOnAction(e -> showEntryDetail(entry));
        javafx.scene.control.MenuItem delete = new javafx.scene.control.MenuItem(
                languageManager.getString("button.diet.delete"));
        delete.setOnAction(e -> deleteEntry(entry));
        javafx.scene.control.ContextMenu menu = new javafx.scene.control.ContextMenu(view, delete);
        menu.show(row, event.getScreenX(), event.getScreenY());
        StyleSupport.transparentPopup(menu);
    }

    private void showEntryDetail(DietEntry entry) {
        VBox content = new VBox(6);
        content.setPadding(new Insets(14));
        content.getChildren().addAll(
                titleLabel(languageManager.getString("button.diet.detail") + " · " + displayMeal(entry.meal())),
                new Label(entry.name()),
                new Label(String.format("%.0f kcal  ·  P %.0f g  C %.0f g  F %.0f g",
                        entry.calories(), entry.protein(), entry.carbs(), entry.fat())));
        if (entry.portionGrams() != null && entry.portionGrams() > 0) {
            content.getChildren().add(new Label(java.text.MessageFormat.format(
                    languageManager.getString("label.diet.portion"), formatGrams(entry.portionGrams()))));
        }
        String completenessText = completenessText(entry);
        if (completenessText != null) {
            Label tag = new Label(completenessText);
            tag.getStyleClass().add("label-info");
            content.getChildren().add(tag);
        }
        showDetailWindow(languageManager.getString("button.diet.detail"), content);
    }

    /** 部分缺失 / 估算标签；完整或旧数据（null）返回 null，不显示标签。 */
    private String completenessText(DietEntry entry) {
        if (DietEntry.PARTIAL.equals(entry.completeness())) {
            return languageManager.getString("diet.completeness.partial");
        }
        if (DietEntry.ESTIMATE.equals(entry.completeness())) {
            return languageManager.getString("diet.completeness.estimate");
        }
        return null;
    }

    private String formatGrams(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.format("%.0f g", value);
        }
        return String.format("%.1f g", value);
    }

    private void deleteEntry(DietEntry entry) {
        try {
            new service.RecycleBinService().captureDietEntry(entry);
        } catch (RuntimeException ignored) {
            // 回收站写入失败不影响删除
        }
        storage.deleteEntry(entry.id());
        reloadEntries();
    }

    private void updateTrend() {
        LocalDate end = LocalDate.now();
        LocalDate start = end.minusDays(6);
        List<DietEntry> all;
        try {
            all = storage.entriesBetween(start, end);
        } catch (RuntimeException ex) {
            return;
        }
        Map<LocalDate, DayTotal> totals = new LinkedHashMap<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            totals.put(d, new DayTotal(d, 0, 0, 0, 0));
        }
        for (DietEntry entry : all) {
            DayTotal old = totals.get(entry.date());
            if (old != null) {
                totals.put(entry.date(), new DayTotal(entry.date(),
                        old.calories() + entry.calories(), old.protein() + entry.protein(),
                        old.carbs() + entry.carbs(), old.fat() + entry.fat()));
            }
        }
        List<String> lines = new ArrayList<>();
        for (DayTotal total : totals.values()) {
            lines.add(String.format(languageManager.getString("label.diet.trend.line"),
                    DateFormats.shortDate(total.date()),
                    String.format("%.0f", total.calories()),
                    String.format("%.0f", total.protein()),
                    String.format("%.0f", total.carbs()),
                    String.format("%.0f", total.fat())));
        }
        trendList.setItems(FXCollections.observableArrayList(lines));
    }

    private void loadGoalFields() {
        DietGoalCalculator.DietGoal auto = DietGoalCalculator.calculate(plan);
        goalCalories.setText(formatNumber(pref(PREF_CALORIES, auto.calories())));
        goalProtein.setText(formatNumber(pref(PREF_PROTEIN, auto.protein())));
        goalCarbs.setText(formatNumber(pref(PREF_CARBS, auto.carbs())));
        goalFat.setText(formatNumber(pref(PREF_FAT, auto.fat())));
    }

    private double pref(String key, double autoValue) {
        double value = AppPreferences.getDouble(key, 0);
        return value > 0 ? value : autoValue;
    }

    private TextField numberField(String prompt) {
        TextField field = new TextField();
        field.setPromptText(prompt);
        field.setPrefWidth(90);
        return field;
    }

    private double parseDouble(String text, double fallback) {
        try {
            return text == null || text.trim().isEmpty() ? fallback : Double.parseDouble(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** 解析可空数字：空白返回 null（表示未填写），非法输入也返回 null。 */
    private Double parseOptional(String text) {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) {
            return null;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String formatNumber(double value) {
        return String.format("%.0f", value);
    }
}
