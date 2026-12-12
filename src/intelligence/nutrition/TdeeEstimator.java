package intelligence.nutrition;

import intelligence.DataCompleteness;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * TDEE 候选估计（ALG-04）：在 21–28 日窗口内用
 * {@code candidate = mean_intake - k * slope_kg_per_day}，k≈7700 kcal/kg。
 *
 * <p>规范门槛（缺一即暂停更新，不硬算）：</p>
 * <ul>
 *   <li>体重记录跨度 ≥ 21 天；</li>
 *   <li>每周 ≥ 4 次体重记录；</li>
 *   <li>≥ 80% 完整饮食日；</li>
 *   <li>体重记录无超过 7 天的断档；</li>
 *   <li>无快速水分波动（相邻记录变化 > 1.5 kg 视为异常并暂停）；</li>
 *   <li>至少 3 个不同体重记录日以估计稳健斜率。</li>
 * </ul>
 *
 * <p>k 是工程启发式：短期水分/糖原/组成变化不满足“1 kg 体脂=7700 kcal”的恒定能量假设，
 * 因此输出必须携带不确定区间与阻断原因。</p>
 */
public final class TdeeEstimator {

    private final NutritionPolicy policy;

    public TdeeEstimator() {
        this(NutritionPolicy.defaults());
    }

    public TdeeEstimator(NutritionPolicy policy) {
        this.policy = policy == null ? NutritionPolicy.defaults() : policy;
    }

    /** 估算输入：窗口截止日 + 体重序列 + 每日摄入（可空 list 视为无数据）。 */
    public record Input(LocalDate windowEnd, List<WeightSample> weights, List<DailyIntake> intakes) {
        public Input {
            if (windowEnd == null) {
                throw new IllegalArgumentException("TDEE 窗口截止日不能为空");
            }
            weights = weights == null ? List.of() : List.copyOf(weights);
            intakes = intakes == null ? List.of() : List.copyOf(intakes);
        }
    }

    /** 估算 TDEE 候选。 */
    public TdeeEstimate estimate(Input input) {
        Objects.requireNonNull(input, "TDEE 输入不能为空");
        int windowDays = policy.tdeeWindowDays();
        LocalDate end = input.windowEnd();
        LocalDate start = end.minusDays(windowDays - 1L);
        Set<String> blockers = new LinkedHashSet<>();
        List<String> anomalies = new ArrayList<>();

        List<WeightSample> windowWeights = new ArrayList<>();
        for (WeightSample sample : WeightSmoother.validSamples(input.weights(), end)) {
            if (!sample.date().isBefore(start)) {
                windowWeights.add(sample);
            }
        }
        TreeMap<LocalDate, List<Double>> weightsByDate = new TreeMap<>();
        for (WeightSample sample : windowWeights) {
            weightsByDate.computeIfAbsent(sample.date(), key -> new ArrayList<>()).add(sample.weightKg());
        }
        TreeMap<LocalDate, Double> dailyWeights = new TreeMap<>();
        for (var entry : weightsByDate.entrySet()) {
            dailyWeights.put(entry.getKey(), WeightSmoother.median(entry.getValue()));
        }

        // 输入可能是逐餐记录；先按日聚合，避免同日多条只保留最后一条。
        TreeMap<LocalDate, DailyIntake> completeByDate = new TreeMap<>();
        for (DailyIntake intake : DailyIntakeAggregator.aggregate(input.intakes())) {
            if (intake == null || intake.date().isBefore(start) || intake.date().isAfter(end)) {
                continue;
            }
            if (intake.isComplete()) {
                completeByDate.put(intake.date(), intake);
            }
        }
        Set<LocalDate> completeDays = completeByDate.keySet();
        double completeDietRatio = completeDays.size() / (double) windowDays;

        int spanDays = 0;
        if (!dailyWeights.isEmpty()) {
            spanDays = (int) ChronoUnit.DAYS.between(dailyWeights.firstKey(), dailyWeights.lastKey());
        }
        double weighInsPerWeek = spanDays > 0 ? dailyWeights.size() / (spanDays / 7.0) : 0.0;

        if (dailyWeights.isEmpty()) {
            blockers.add(NutritionFlags.TDEE_NO_WEIGHT_SAMPLES);
        }
        if (dailyWeights.size() < WeightSmoother.MIN_DISTINCT_DAYS_FOR_SLOPE) {
            blockers.add(NutritionFlags.TDEE_SLOPE_UNAVAILABLE);
        }
        if (spanDays < NutritionAlgorithmVersion.TDEE_WINDOW_DAYS_MIN) {
            blockers.add(NutritionFlags.TDEE_SPAN_BELOW_MIN);
        }
        if (spanDays > 0 && weighInsPerWeek < policy.minWeighInsPerWeek()) {
            blockers.add(NutritionFlags.TDEE_WEIGH_INS_BELOW_MIN);
        }
        if (completeDays.isEmpty()) {
            blockers.add(NutritionFlags.TDEE_NO_COMPLETE_DIET_DAYS);
        } else if (completeDietRatio < policy.minCompleteDietDayRatio()) {
            blockers.add(NutritionFlags.TDEE_DIET_COMPLETENESS_BELOW_MIN);
        }
        checkWeightGaps(dailyWeights, blockers, anomalies);

        WeightSmoother.Slope slope = WeightSmoother.theilSenSlope(windowWeights);
        Double meanIntake = null;
        if (!completeByDate.isEmpty()) {
            List<Double> calories = new ArrayList<>(completeByDate.size());
            for (DailyIntake intake : completeByDate.values()) {
                calories.add(intake.caloriesKcal());
            }
            meanIntake = WeightSmoother.mean(calories);
        }

        Double candidate = null;
        Double low = null;
        Double high = null;
        String uncertaintyNote = null;
        if (blockers.isEmpty() && meanIntake != null && slope != null) {
            double value = meanIntake - NutritionAlgorithmVersion.KCAL_PER_KG_BODY_MASS * slope.kgPerDay();
            if (!Double.isFinite(value) || value <= 0) {
                blockers.add(NutritionFlags.TDEE_IMPLAUSIBLE_CANDIDATE);
            } else {
                candidate = value;
                double slopeBand = NutritionAlgorithmVersion.KCAL_PER_KG_BODY_MASS * slope.madKgPerDay();
                double band = Math.min(NutritionAlgorithmVersion.TDEE_UNCERTAINTY_MAX_KCAL,
                        Math.max(policy.tdeeUncertaintyBaseKcal(), slopeBand));
                low = Math.max(0.0, candidate - band);
                high = candidate + band;
                uncertaintyNote = "区间为启发式带宽（记录误差 + k 与体重趋势离散度），不是概率置信区间；"
                        + "k=7700 kcal/kg 假设短期水分/组成变化不计，实际建议还需门槛与用户确认。";
            }
        }

        DataCompleteness completeness;
        if (!blockers.isEmpty() || candidate == null) {
            completeness = DataCompleteness.INSUFFICIENT;
        } else if (completeDietRatio >= NutritionAlgorithmVersion.TDEE_FULL_DIET_RATIO
                && weighInsPerWeek >= policy.minWeighInsPerWeek()
                        + NutritionAlgorithmVersion.TDEE_FULL_WEIGH_IN_MARGIN
                && anomalies.isEmpty()) {
            completeness = DataCompleteness.FULL;
        } else {
            completeness = DataCompleteness.PARTIAL;
        }

        List<String> sourceIds = new ArrayList<>();
        sourceIds.add("tdee-window:" + start + ".." + end);
        for (LocalDate date : dailyWeights.keySet()) {
            sourceIds.add("weight:" + date);
        }
        for (LocalDate date : completeDays) {
            sourceIds.add("diet:" + date);
        }
        if (sourceIds.size() > NutritionAlgorithmVersion.MAX_EVIDENCE_REFS) {
            sourceIds = new ArrayList<>(sourceIds.subList(0, NutritionAlgorithmVersion.MAX_EVIDENCE_REFS));
        }
        return new TdeeEstimate(completeness, candidate, low, high, uncertaintyNote, meanIntake,
                slope == null ? null : slope.kgPerDay(), NutritionAlgorithmVersion.KCAL_PER_KG_BODY_MASS,
                start, end, windowDays, spanDays, windowWeights.size(), weighInsPerWeek, completeDays.size(),
                completeDietRatio, List.copyOf(blockers), List.copyOf(anomalies),
                NutritionAlgorithmVersion.ALG_04, List.copyOf(sourceIds));
    }

    /** 体重断档与快速波动检查：异常显式记录，快速波动直接阻断更新。 */
    private void checkWeightGaps(TreeMap<LocalDate, Double> dailyWeights, Set<String> blockers,
                                 List<String> anomalies) {
        LocalDate previousDate = null;
        Double previousWeight = null;
        for (var entry : dailyWeights.entrySet()) {
            if (previousDate != null) {
                long gap = ChronoUnit.DAYS.between(previousDate, entry.getKey());
                if (gap > policy.maxWeightGapDays()) {
                    blockers.add(NutritionFlags.TDEE_WEIGHT_GAP_TOO_LONG);
                }
                double delta = entry.getValue() - previousWeight;
                if (Math.abs(delta) > policy.rapidWeightJumpKg()) {
                    if (gap <= NutritionAlgorithmVersion.RAPID_WEIGHT_SHORT_GAP_DAYS) {
                        blockers.add(NutritionFlags.TDEE_RAPID_WEIGHT_FLUCTUATION);
                        anomalies.add("快速体重波动 " + previousDate + " → " + entry.getKey()
                                + "：" + String.format(java.util.Locale.ROOT, "%+.1f", delta) + " kg");
                    } else {
                        anomalies.add("长间隔体重变化 " + previousDate + " → " + entry.getKey()
                                + "：" + String.format(java.util.Locale.ROOT, "%+.1f", delta)
                                + " kg（间隔 " + gap + " 天，不按快速水分波动处理）");
                    }
                }
            }
            previousDate = entry.getKey();
            previousWeight = entry.getValue();
        }
    }
}
