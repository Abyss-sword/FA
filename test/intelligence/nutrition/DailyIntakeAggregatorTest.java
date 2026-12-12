package intelligence.nutrition;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M5-0：同日多条摄入聚合与日完整度规则。 */
class DailyIntakeAggregatorTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);

    @Test
    @DisplayName("同一天多条完整记录求和；日完整度仍为 COMPLETE")
    void sumsCompleteRecords() {
        List<DailyIntake> result = DailyIntakeAggregator.aggregate(List.of(
                DailyIntake.complete(DAY, 600, 40, 15, 60),
                DailyIntake.complete(DAY, 700, 45, 20, 65)));
        assertEquals(1, result.size());
        assertEquals(1300, result.get(0).caloriesKcal(), 1e-9);
        assertEquals(85, result.get(0).proteinG(), 1e-9);
        assertEquals(35, result.get(0).fatG(), 1e-9);
        assertEquals(125, result.get(0).carbsG(), 1e-9);
        assertEquals(IntakeCompleteness.COMPLETE, result.get(0).completeness());
    }

    @Test
    @DisplayName("同日有 PARTIAL 记录时整日 PARTIAL；ESTIMATE 次之")
    void partialDominatesEstimate() {
        List<DailyIntake> partial = DailyIntakeAggregator.aggregate(List.of(
                DailyIntake.complete(DAY, 600, 40, 15, 60),
                DailyIntake.partial(DAY, 200.0)));
        assertEquals(800, partial.get(0).caloriesKcal(), 1e-9);
        assertEquals(IntakeCompleteness.PARTIAL, partial.get(0).completeness());

        List<DailyIntake> estimate = DailyIntakeAggregator.aggregate(List.of(
                DailyIntake.complete(DAY, 600, 40, 15, 60),
                DailyIntake.estimate(DAY, 300.0)));
        assertEquals(IntakeCompleteness.ESTIMATE, estimate.get(0).completeness());
    }

    @Test
    @DisplayName("不同日期保持独立并按日期排序")
    void keepsDifferentDaysSeparate() {
        List<DailyIntake> result = DailyIntakeAggregator.aggregate(List.of(
                DailyIntake.complete(DAY.plusDays(1), 500, 30, 10, 50),
                DailyIntake.complete(DAY, 400, 20, 10, 40)));
        assertEquals(2, result.size());
        assertEquals(DAY, result.get(0).date());
        assertEquals(DAY.plusDays(1), result.get(1).date());
    }
}
