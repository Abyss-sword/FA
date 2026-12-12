package ui;

import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import service.DietPlanStore;
import util.DateFormats;
import util.LanguageManager;

import java.util.Locale;

/** 饮食安排详情（双击安排列表行打开）。 */
public final class DietPlanDetailDialog {

    private DietPlanDetailDialog() {
    }

    public static void show(Scene ownerScene, DietPlanStore.PlannedMeal meal) {
        if (meal == null) {
            return;
        }
        LanguageManager language = LanguageManager.getInstance();
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(language.getString("label.diet.plan.detail"));
        dialog.setHeaderText(language.getString("label.diet.plan.detail.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        GridPane grid = new GridPane();
        grid.setHgap(16);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));
        grid.setPrefWidth(440);
        addRow(grid, 0, language.getString("label.diet.plan.date"), DateFormats.shortDate(meal.date()));
        addRow(grid, 1, language.getString("label.diet.plan.meal"), mealLabel(language, meal.meal()));
        addRow(grid, 2, language.getString("label.diet.plan.food"), meal.food());
        addRow(grid, 3, language.getString("label.diet.calories"),
                String.format(Locale.ROOT, "%.0f kcal", meal.calories()));
        addRow(grid, 4, language.getString("label.diet.protein"),
                String.format(Locale.ROOT, "%.0f g", meal.protein()));
        addRow(grid, 5, language.getString("label.diet.carbs"),
                String.format(Locale.ROOT, "%.0f g", meal.carbs()));
        addRow(grid, 6, language.getString("label.diet.fat"),
                String.format(Locale.ROOT, "%.0f g", meal.fat()));
        addRow(grid, 7, language.getString("label.diet.plan.status"),
                language.getString(meal.done() ? "diet.plan.status.done" : "diet.plan.status.pending"));

        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.showAndWait();
    }

    private static void addRow(GridPane grid, int row, String labelText, String valueText) {
        Label label = new Label(labelText);
        label.getStyleClass().add("label-bold-13");
        Label value = new Label(valueText == null ? "" : valueText);
        value.setWrapText(true);
        grid.add(label, 0, row);
        grid.add(value, 1, row);
    }

    private static String mealLabel(LanguageManager language, String meal) {
        if (meal == null || meal.isBlank()) {
            return "";
        }
        String key = "diet.meal." + meal;
        String value = language.getString(key);
        return value == null || value.equals(key) ? meal : value;
    }
}
