package intelligence.nutrition;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 同一日多条饮食记录 → 单日合计。
 *
 * <p>日完整度与食物记录完整度分开：任何一条 PARTIAL/未知 → 日 PARTIAL；否则任何 ESTIMATE → 日 ESTIMATE；
 * 只有全部 COMPLETE 才生成 COMPLETE 日。缺失值不按 0 补入事实，只是合计占位由调用方解释。</p>
 */
public final class DailyIntakeAggregator {

    private DailyIntakeAggregator() {
    }

    /** 按日期聚合，返回按日期升序的单日记录。 */
    public static List<DailyIntake> aggregate(List<DailyIntake> records) {
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        Map<LocalDate, List<DailyIntake>> byDate = new TreeMap<>();
        for (DailyIntake record : records) {
            if (record != null) {
                byDate.computeIfAbsent(record.date(), key -> new ArrayList<>()).add(record);
            }
        }
        List<DailyIntake> result = new ArrayList<>();
        for (Map.Entry<LocalDate, List<DailyIntake>> entry : byDate.entrySet()) {
            double calories = 0;
            double protein = 0;
            double fat = 0;
            double carbs = 0;
            boolean anyPartial = false;
            boolean anyEstimate = false;
            for (DailyIntake intake : entry.getValue()) {
                calories += value(intake.caloriesKcal());
                protein += value(intake.proteinG());
                fat += value(intake.fatG());
                carbs += value(intake.carbsG());
                if (!intake.isComplete()) {
                    if (intake.completeness() == IntakeCompleteness.ESTIMATE) {
                        anyEstimate = true;
                    } else {
                        anyPartial = true;
                    }
                }
            }
            IntakeCompleteness dayCompleteness = anyPartial ? IntakeCompleteness.PARTIAL
                    : anyEstimate ? IntakeCompleteness.ESTIMATE : IntakeCompleteness.COMPLETE;
            result.add(new DailyIntake(entry.getKey(), calories, protein, fat, carbs, dayCompleteness));
        }
        return List.copyOf(result);
    }

    private static double value(Double value) {
        return value == null ? 0 : value;
    }
}
