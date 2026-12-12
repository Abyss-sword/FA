package ui;

import javafx.scene.Scene;
import javafx.scene.control.Dialog;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import model.DietEntry;
import service.DietPlanStore;
import service.PlannedWorkoutStore;
import storage.DietStorage;
import util.LanguageManager;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.List;
import java.util.Optional;

/** 日历点击某天时：同时展示当日训练计划与实际训练记录。 */
public final class DayPlanDialog {

    private DayPlanDialog() {
    }

    public static void show(Scene ownerScene, TrainingPlan plan, LocalDate date) {
        LanguageManager language = LanguageManager.getInstance();
        Locale locale = language.getCurrentLanguage().getLocale();
        String dateText = date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd", locale))
                + " " + date.getDayOfWeek().getDisplayName(TextStyle.FULL, locale);

        StringBuilder markdown = new StringBuilder();
        markdown.append("## ").append(dateText).append("\n\n");

        markdown.append("### ").append(language.getString("dayplan.planned")).append("\n");
        Optional<PlannedWorkoutStore.PlannedWorkout> planned =
                PlannedWorkoutStore.onDate(plan.getName(), date);
        if (planned.isEmpty() || planned.get().exercises().isEmpty()) {
            markdown.append("- ").append(language.getString("dayplan.none")).append("\n");
        } else {
            PlannedWorkoutStore.PlannedWorkout workout = planned.get();
            if (workout.focus() != null && !workout.focus().isBlank()) {
                markdown.append("- ").append(localizedFocus(language, workout.focus())).append("\n");
            }
            for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                markdown.append("- ").append(exercise.name()).append("  ")
                        .append(exercise.sets()).append("组 × ").append(exercise.reps()).append("次");
                if (exercise.weight() > 0) {
                    markdown.append(" · ").append(String.format(Locale.ROOT, "%.0f", exercise.weight()))
                            .append(" kg");
                }
                markdown.append(" · RPE ").append(String.format(Locale.ROOT, "%.1f", exercise.rpe()))
                        .append("\n");
            }
        }

        markdown.append("\n### ").append(language.getString("dayplan.actual")).append("\n");
        // 当日实际训练聚合全部非空会话：同日可能并存自由训练与不同来源日程会话，不能只看第一条。
        List<TrainingSession> actualSessions = new java.util.ArrayList<>();
        for (TrainingSession candidate : plan.getSessionsByDate(date)) {
            if (candidate != null && !candidate.isEmpty()) {
                actualSessions.add(candidate);
            }
        }
        if (actualSessions.isEmpty()) {
            markdown.append("- ").append(language.getString("dayplan.none")).append("\n");
        } else {
            boolean multiple = actualSessions.size() > 1;
            for (TrainingSession session : actualSessions) {
                // 多条会话时先输出非空会话标题（复用已有标题文本，不新增 i18n 键）。
                if (multiple && session.getTitle() != null && !session.getTitle().isBlank()) {
                    markdown.append("- ").append(session.getTitle()).append("\n");
                }
                for (TrainingRecord record : session.getRecords()) {
                    markdown.append("- ").append(record.getExercise().getName())
                            .append("  RPE ").append(String.format(Locale.ROOT, "%.1f", record.getRpe()))
                            .append("\n");
                    for (TrainingSet set : record.getSets()) {
                        markdown.append("  - ").append(util.Units.formatWeightCompact(set.getWeight()))
                                .append(" kg × ").append(set.getReps()).append(" reps\n");
                    }
                }
            }
        }

        markdown.append("\n### ").append(language.getString("dayplan.diet")).append("\n");
        List<DietPlanStore.PlannedMeal> plannedMeals = DietPlanStore.entriesBetween(date, date);
        if (plannedMeals.isEmpty()) {
            markdown.append("- ").append(language.getString("dayplan.none")).append("\n");
        } else {
            for (DietPlanStore.PlannedMeal meal : plannedMeals) {
                markdown.append("- ").append(meal.meal()).append(" · ").append(meal.food())
                        .append(" · ").append(Math.round(meal.calories())).append(" kcal")
                        .append(meal.done() ? " ✓" : "").append("\n");
            }
        }

        markdown.append("\n### ").append(language.getString("dayplan.diet.actual")).append("\n");
        List<DietEntry> dietEntries;
        try {
            dietEntries = new DietStorage().entriesOn(date);
        } catch (RuntimeException ex) {
            dietEntries = List.of();
        }
        if (dietEntries.isEmpty()) {
            markdown.append("- ").append(language.getString("dayplan.none")).append("\n");
        } else {
            for (DietEntry entry : dietEntries) {
                markdown.append("- ").append(entry.name()).append(" · ")
                        .append(Math.round(entry.calories())).append(" kcal\n");
            }
        }

        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(language.getString("dayplan.title"));
        dialog.setHeaderText(java.text.MessageFormat.format(
                language.getString("dayplan.header"), dateText));
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        RichTextPane pane = new RichTextPane();
        pane.setText(markdown.toString());
        pane.setPrefHeight(420);
        dialog.getDialogPane().setContent(pane.getView());
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(720);
        dialog.getDialogPane().setPrefHeight(520);
        dialog.showAndWait();
    }

    private static String localizedFocus(LanguageManager language, String focus) {
        String key = "plan.generator.focus." + focus.toLowerCase(Locale.ROOT);
        String value = language.getString(key);
        return value == null || value.equals(key) ? focus : value;
    }
}
