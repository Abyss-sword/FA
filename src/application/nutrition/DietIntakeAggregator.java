package application.nutrition;

import intelligence.nutrition.DailyIntake;
import intelligence.nutrition.DailyIntakeAggregator;
import intelligence.nutrition.IntakeCompleteness;
import model.DietEntry;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** DietEntry → 每日 DailyIntake；整日完整度必须由用户确认，不能只凭单条食物 COMPLETE。 */
public final class DietIntakeAggregator {

    private DietIntakeAggregator() {
    }

    public static List<DailyIntake> aggregate(List<DietEntry> entries) {
        return aggregate(entries, Set.of());
    }

    /** 只有 confirmedCompleteDays 中的日期，才允许把全部 COMPLETE 食物视为整日 COMPLETE。 */
    public static List<DailyIntake> aggregate(List<DietEntry> entries, Set<LocalDate> confirmedCompleteDays) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        Set<LocalDate> confirmed = confirmedCompleteDays == null ? Set.of() : confirmedCompleteDays;
        List<DailyIntake> records = new ArrayList<>();
        for (DietEntry entry : entries) {
            if (entry == null || entry.date() == null) {
                continue;
            }
            records.add(new DailyIntake(entry.date(), entry.calories(), entry.protein(),
                    entry.fat(), entry.carbs(), completeness(entry)));
        }
        List<DailyIntake> aggregated = DailyIntakeAggregator.aggregate(records);
        List<DailyIntake> result = new ArrayList<>();
        for (DailyIntake day : aggregated) {
            if (day.isComplete() && !confirmed.contains(day.date())) {
                result.add(new DailyIntake(day.date(), day.caloriesKcal(), day.proteinG(),
                        day.fatG(), day.carbsG(), IntakeCompleteness.PARTIAL));
            } else {
                result.add(day);
            }
        }
        return List.copyOf(result);
    }

    /** 单条食物记录完整度；未知/旧数据按 PARTIAL。 */
    static IntakeCompleteness completeness(DietEntry entry) {
        if (DietEntry.COMPLETE.equals(entry.completeness())) {
            return IntakeCompleteness.COMPLETE;
        }
        if (DietEntry.ESTIMATE.equals(entry.completeness())) {
            return IntakeCompleteness.ESTIMATE;
        }
        return IntakeCompleteness.PARTIAL;
    }
}
