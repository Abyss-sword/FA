package application.nutrition;

import static org.junit.jupiter.api.Assertions.assertEquals;

import intelligence.nutrition.DailyIntake;
import intelligence.nutrition.IntakeCompleteness;
import java.time.LocalDate;
import java.util.List;
import model.DietEntry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M5-0：食物记录完整度与整日完整度分离，多餐/多条记录正确求和。 */
class DietIntakeAggregatorTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);

    private static DietEntry entry(String meal, String completeness, double kcal) {
        return DietEntry.newEntry(DAY, meal, meal + "食物", kcal, kcal * 0.1, kcal * 0.15,
                kcal * 0.05, DietEntry.BASIS_TOTAL, null, completeness, DietEntry.PROVENANCE_MANUAL);
    }

    @Test
    @DisplayName("同日多餐多条记录求和；全部 COMPLETE 才生成 COMPLETE 日")
    void aggregatesMealsAndKeepsDayCompleteness() {
        List<DailyIntake> result = DietIntakeAggregator.aggregate(List.of(
                entry("breakfast", DietEntry.COMPLETE, 500),
                entry("lunch", DietEntry.COMPLETE, 700),
                entry("dinner", DietEntry.COMPLETE, 600)), java.util.Set.of(DAY));
        assertEquals(1, result.size());
        assertEquals(1800, result.get(0).caloriesKcal(), 1e-9);
        assertEquals(IntakeCompleteness.COMPLETE, result.get(0).completeness());
    }

    @Test
    @DisplayName("全部食物 COMPLETE 但用户未确认整日 → PARTIAL")
    void completeFoodsWithoutDayConfirmationArePartial() {
        List<DailyIntake> result = DietIntakeAggregator.aggregate(List.of(
                entry("breakfast", DietEntry.COMPLETE, 500),
                entry("lunch", DietEntry.COMPLETE, 700)));
        assertEquals(IntakeCompleteness.PARTIAL, result.get(0).completeness());
    }

    @Test
    @DisplayName("一条 PARTIAL 记录使整日 PARTIAL；未知完整度也不冒充完整")
    void partialFoodMakesPartialDay() {
        List<DailyIntake> result = DietIntakeAggregator.aggregate(List.of(
                entry("breakfast", DietEntry.COMPLETE, 500),
                entry("lunch", DietEntry.PARTIAL, 300),
                entry("snack", null, 100)));
        assertEquals(900, result.get(0).caloriesKcal(), 1e-9);
        assertEquals(IntakeCompleteness.PARTIAL, result.get(0).completeness());
    }
}