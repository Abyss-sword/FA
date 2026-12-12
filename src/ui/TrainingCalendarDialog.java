package ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import service.DietPlanStore;
import service.PlannedWorkoutStore;
import service.TrainingCalendarService;
import util.LanguageManager;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 训练日历 / 热力图：按月查看训练天数与训练量，并展示 7/28 天负荷与 ACWR。
 */
public final class TrainingCalendarDialog {

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final Map<LocalDate, TrainingCalendarService.DayStat> stats = new HashMap<>();
    private final Map<LocalDate, PlannedWorkoutStore.PlannedWorkout> planned = new HashMap<>();
    private final Map<LocalDate, List<DietPlanStore.PlannedMeal>> dietPlans = new HashMap<>();
    private final GridPane calendarGrid = new GridPane();
    private final Label monthLabel = new Label();
    private final Label summaryLabel = new Label();
    private final Label planSummaryLabel = new Label();
    private final Label legendLabel = new Label();
    private final VBox box = new VBox(12);
    private YearMonth month = YearMonth.now();

    private TrainingCalendarDialog(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
    }

    /** 打开训练日历。 */
    public static void show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        new TrainingCalendarDialog(ownerScene, plan, alertSink).showDialog();
    }

    private void showDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("calendar.title"));
        dialog.setHeaderText(languageManager.getString("calendar.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        box.setPadding(new Insets(20));
        box.setPrefWidth(760);
        box.setPrefHeight(560);

        Button prevButton = new Button("◀");
        prevButton.getStyleClass().addAll("modern-button", "button-default");
        prevButton.setOnAction(e -> {
            month = month.minusMonths(1);
            refresh();
        });
        Button nextButton = new Button("▶");
        nextButton.getStyleClass().addAll("modern-button", "button-default");
        nextButton.setOnAction(e -> {
            month = month.plusMonths(1);
            refresh();
        });
        monthLabel.getStyleClass().add("label-title");
        HBox header = new HBox(12, prevButton, monthLabel, nextButton);
        header.setAlignment(Pos.CENTER_LEFT);

        calendarGrid.setHgap(6);
        calendarGrid.setVgap(6);
        for (int i = 0; i < 7; i++) {
            Label weekday = new Label(DayOfWeek.of(i + 1).getDisplayName(TextStyle.SHORT,
                    languageManager.getCurrentLanguage().getLocale()));
            weekday.getStyleClass().add("label-bold-13");
            weekday.setMinWidth(48);
            weekday.setMaxWidth(Double.MAX_VALUE);
            weekday.setAlignment(Pos.CENTER);
            calendarGrid.add(weekday, i, 0);
            GridPane.setHgrow(weekday, Priority.ALWAYS);
        }

        summaryLabel.setWrapText(true);
        summaryLabel.getStyleClass().add("label-info");
        planSummaryLabel.setWrapText(true);
        planSummaryLabel.getStyleClass().add("label-info");
        legendLabel.getStyleClass().add("label-tip");

        box.getChildren().addAll(header, calendarGrid, summaryLabel, planSummaryLabel, legendLabel);
        dialog.getDialogPane().setContent(box);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(800);
        dialog.getDialogPane().setPrefHeight(640);
        refresh();
        dialog.showAndWait();
    }

    private void refresh() {
        monthLabel.setText(month.getYear() + " · " + month.getMonth().getDisplayName(
                TextStyle.FULL, languageManager.getCurrentLanguage().getLocale()));
        stats.clear();
        List<TrainingCalendarService.DayStat> monthStats = TrainingCalendarService.monthStats(plan, month);
        for (TrainingCalendarService.DayStat stat : monthStats) {
            stats.put(stat.date(), stat);
        }
        double maxVolume = monthStats.stream().mapToDouble(TrainingCalendarService.DayStat::volume).max().orElse(0);

        planned.clear();
        for (PlannedWorkoutStore.PlannedWorkout workout : PlannedWorkoutStore.load(plan)) {
            if (YearMonth.from(workout.date()).equals(month)) {
                planned.put(workout.date(), workout);
            }
        }

        dietPlans.clear();
        try {
            for (DietPlanStore.PlannedMeal meal : DietPlanStore.all()) {
                if (YearMonth.from(meal.date()).equals(month)) {
                    dietPlans.computeIfAbsent(meal.date(), key -> new ArrayList<>()).add(meal);
                }
            }
        } catch (RuntimeException ignored) {
            // 饮食数据库尚未初始化时日历仍可展示训练
        }

        calendarGrid.getChildren().removeIf(node -> GridPane.getRowIndex(node) != null
                && GridPane.getRowIndex(node) > 0);
        LocalDate first = month.atDay(1);
        int offset = first.getDayOfWeek().getValue() - 1;
        int days = month.lengthOfMonth();
        LocalDate today = LocalDate.now();
        for (int day = 1; day <= days; day++) {
            LocalDate date = month.atDay(day);
            TrainingCalendarService.DayStat stat = stats.get(date);
            PlannedWorkoutStore.PlannedWorkout plannedWorkout = planned.get(date);
            boolean plannedDay = plannedWorkout != null && !plannedWorkout.exercises().isEmpty();
            Label cell = new Label(String.valueOf(day));
            cell.setMinSize(88, 64);
            cell.setMaxWidth(Double.MAX_VALUE);
            cell.setMaxHeight(Double.MAX_VALUE);
            cell.setAlignment(Pos.TOP_LEFT);
            cell.setPadding(new Insets(6));
            String background = heatColor(stat, maxVolume, date.equals(today));
            String border = plannedDay ? "#4f7cf7" : "derive(-fx-text-base-color, 75%)";
            double borderWidth = plannedDay ? 2 : 1;
            cell.setStyle("-fx-background-color: " + background + ";" + " -fx-background-radius: 8;"
                    + " -fx-border-color: " + border + "; -fx-border-width: " + borderWidth + ";"
                    + " -fx-border-radius: 8; -fx-cursor: hand;");
            String focus = plannedDay ? localizedFocus(plannedWorkout.focus()) : "";
            List<DietPlanStore.PlannedMeal> meals = dietPlans.getOrDefault(date, List.of());
            if (stat != null && stat.trained()) {
                cell.setText(day + "\n" + String.format("%.0f", stat.volume())
                        + (plannedDay ? "\n" + focus : ""));
            } else if (plannedDay) {
                cell.setText(day + "\n" + focus);
            }
            if (!meals.isEmpty()) {
                String mealText = languageManager.getString("calendar.diet.cell")
                        .replace("{0}", String.valueOf(meals.size()));
                cell.setText((cell.getText() == null || cell.getText().isBlank()
                        ? String.valueOf(day) : cell.getText()) + "\n" + mealText);
            }
            StringBuilder tooltip = new StringBuilder();
            if (stat != null && stat.trained()) {
                tooltip.append(java.text.MessageFormat.format(languageManager.getString("calendar.tooltip"),
                        day, stat.sessions(), String.format("%.0f", stat.volume())));
            }
            if (plannedDay) {
                if (tooltip.length() > 0) {
                    tooltip.append("\n");
                }
                tooltip.append(java.text.MessageFormat.format(
                        languageManager.getString("calendar.plan.tooltip"), focus));
            }
            if (!meals.isEmpty()) {
                StringBuilder foods = new StringBuilder();
                for (DietPlanStore.PlannedMeal meal : meals) {
                    if (foods.length() > 0) {
                        foods.append("、");
                    }
                    foods.append(meal.meal()).append(" ").append(meal.food());
                }
                if (tooltip.length() > 0) {
                    tooltip.append("\n");
                }
                tooltip.append(java.text.MessageFormat.format(
                        languageManager.getString("calendar.diet.tooltip"), foods.toString()));
            }
            if (tooltip.length() > 0) {
                cell.setTooltip(new javafx.scene.control.Tooltip(tooltip.toString()));
            }
            final LocalDate clickedDate = date;
            cell.setOnMouseClicked(event -> DayPlanDialog.show(ownerScene, plan, clickedDate));
            int column = (offset + day - 1) % 7;
            int row = 1 + (offset + day - 1) / 7;
            calendarGrid.add(cell, column, row);
            GridPane.setHgrow(cell, Priority.ALWAYS);
        }

        var load = TrainingCalendarService.loadSummary(plan, LocalDate.now());
        summaryLabel.setText(java.text.MessageFormat.format(languageManager.getString("calendar.summary"),
                monthStats.stream().filter(TrainingCalendarService.DayStat::trained).count(),
                String.format("%.0f", monthStats.stream().mapToDouble(TrainingCalendarService.DayStat::volume).sum()),
                String.format("%.0f", load.acute()),
                String.format("%.0f", load.chronicWeekly()),
                load.acwr() <= 0 ? "—" : String.format("%.2f", load.acwr()),
                languageManager.getString(load.levelKey())));
        planSummaryLabel.setText(String.format(languageManager.getString("calendar.plan.summary"),
                planned.size(), dietPlans.size()));
        legendLabel.setText(languageManager.getString("calendar.legend"));
    }

    private String localizedFocus(String focus) {
        if (focus == null || focus.isBlank()) {
            return "";
        }
        String key = "plan.generator.focus." + focus.toLowerCase(Locale.ROOT);
        String value = languageManager.getString(key);
        return value == null || value.equals(key) ? focus : value;
    }

    private String heatColor(TrainingCalendarService.DayStat stat, double maxVolume, boolean today) {
        if (stat == null || !stat.trained()) {
            return today ? "rgba(120,150,255,0.10)" : "transparent";
        }
        double ratio = maxVolume <= 0 ? 0 : stat.volume() / maxVolume;
        if (ratio < 0.34) {
            return "rgba(46,160,67,0.18)";
        }
        if (ratio < 0.67) {
            return "rgba(46,160,67,0.34)";
        }
        return "rgba(46,160,67,0.52)";
    }
}
