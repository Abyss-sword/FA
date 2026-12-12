package intelligence.nutrition;

import intelligence.DataCompleteness;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/**
 * 体重平滑与稳健趋势（ALG-04）：7 日中位数/均值/按日间隔折算的 EMA，缺失不插零。
 *
 * <p>稳健斜率使用 Theil–Sen（所有日期对的斜率中位数），对单日水分波动不敏感；
 * 但稳健不等于正确：仍要求至少 4 个有效周样本才输出周趋势。</p>
 */
public final class WeightSmoother {

    /** 7 日滑动中位数方法标识。 */
    public static final String METHOD_MEDIAN = "TRAILING_7D_MEDIAN";
    /** 7 日滑动均值方法标识。 */
    public static final String METHOD_MEAN = "TRAILING_7D_MEAN";
    /** 按日间隔折算的 EMA 方法标识。 */
    public static final String METHOD_EMA = "GAP_AWARE_EMA_7D";

    /** 判定趋势所需的最少不同记录日数（Theil–Sen 需要至少 3 个点）。 */
    public static final int MIN_DISTINCT_DAYS_FOR_SLOPE = NutritionAlgorithmVersion.MIN_DISTINCT_WEIGHT_DAYS_FOR_SLOPE;

    private WeightSmoother() {
    }

    /**
     * 分析体重序列：逐真实记录日给出平滑值，并计算最近 7 日稳健斜率。
     *
     * @param samples  体重记录（可含 null/非法值，会被显式排除）
     * @param asOf     统计截止日（含），不能为空
     * @param smoothing 平滑方法，null 时使用 7 日中位数
     * @return 趋势输出；没有任何有效样本时 dataCompleteness=INSUFFICIENT 且斜率 null
     */
    public static WeightTrend analyze(List<WeightSample> samples, LocalDate asOf, WeightSmoothing smoothing) {
        if (asOf == null) {
            throw new IllegalArgumentException("体重趋势截止日不能为空");
        }
        WeightSmoothing method = smoothing == null ? WeightSmoothing.MEDIAN_7D : smoothing;
        Set<String> flags = new LinkedHashSet<>();
        List<WeightSample> valid = validSamples(samples, asOf);
        if (valid.isEmpty()) {
            flags.add(NutritionFlags.NO_WEIGHT_SAMPLES);
            return new WeightTrend(method.methodCode(), asOf, List.of(), null, null, null, 0,
                    DataCompleteness.INSUFFICIENT, List.copyOf(flags), List.of(),
                    NutritionAlgorithmVersion.ALG_04);
        }
        TreeMap<LocalDate, List<Double>> byDate = new TreeMap<>();
        for (WeightSample sample : valid) {
            byDate.computeIfAbsent(sample.date(), key -> new ArrayList<>()).add(sample.weightKg());
        }
        List<WeightTrend.Point> points = new ArrayList<>();
        List<LocalDate> dates = new ArrayList<>(byDate.keySet());
        double ema = Double.NaN;
        LocalDate previous = null;
        for (LocalDate date : dates) {
            List<Double> daily = byDate.get(date);
            double raw = median(daily);
            Double smoothed;
            if (method == WeightSmoothing.EMA_7D) {
                if (previous == null) {
                    ema = raw;
                } else {
                    long gapDays = Math.max(1, ChronoUnit.DAYS.between(previous, date));
                    double alpha = 1.0 - Math.pow(1.0 - NutritionAlgorithmVersion.EMA_ALPHA, gapDays);
                    ema = alpha * raw + (1.0 - alpha) * ema;
                }
                previous = date;
                smoothed = ema;
            } else {
                List<Double> window = windowValues(byDate, date);
                smoothed = method == WeightSmoothing.MEAN_7D ? mean(window) : median(window);
            }
            int windowCount = windowValues(byDate, date).size();
            points.add(new WeightTrend.Point(date, raw, smoothed, windowCount));
        }
        LocalDate weeklyStart = asOf.minusDays(NutritionAlgorithmVersion.WEEKLY_TREND_WINDOW_DAYS - 1L);
        List<WeightSample> weekly = new ArrayList<>();
        int weeklyDistinctDays = 0;
        for (LocalDate date : dates) {
            if (!date.isBefore(weeklyStart) && !date.isAfter(asOf)) {
                weeklyDistinctDays++;
                for (double value : byDate.get(date)) {
                    weekly.add(new WeightSample(date, value));
                }
            }
        }
        Double weeklySlope = null;
        if (weeklyDistinctDays >= NutritionAlgorithmVersion.MIN_WEIGHT_SAMPLES_FOR_WEEKLY_TREND) {
            Slope slope = theilSenSlope(weekly);
            weeklySlope = slope == null ? null : slope.kgPerDay();
        }
        if (weeklySlope == null) {
            flags.add(NutritionFlags.WEIGHT_TREND_INSUFFICIENT_SAMPLES);
        }
        if (valid.size() > dates.size()) {
            flags.add(NutritionFlags.SAME_DAY_WEIGHTS_AGGREGATED);
        }
        if (samples != null) {
            for (WeightSample sample : samples) {
                if (sample != null && sample.weightKg() != null && !sample.isValid()) {
                    flags.add(NutritionFlags.WEIGHT_SAMPLE_OUT_OF_RANGE);
                    break;
                }
            }
        }
        DataCompleteness completeness = weeklyDistinctDays >= NutritionAlgorithmVersion.MIN_WEIGHT_SAMPLES_FOR_WEEKLY_TREND
                ? DataCompleteness.FULL : DataCompleteness.PARTIAL;
        WeightTrend.Point latestPoint = points.get(points.size() - 1);
        List<String> sourceIds = new ArrayList<>();
        LocalDate sourceStart = asOf.minusDays(27);
        for (LocalDate date : dates) {
            if (!date.isBefore(sourceStart) && !date.isAfter(asOf)) {
                sourceIds.add("weight:" + date);
            }
        }
        return new WeightTrend(method.methodCode(), asOf, points, latestPoint.smoothedKg(),
                latestPoint.date(), weeklySlope, weeklyDistinctDays, completeness,
                List.copyOf(flags), cap(sourceIds), NutritionAlgorithmVersion.ALG_04);
    }

    /**
     * 稳健斜率（Theil–Sen）：先按同日中位数聚合，再取所有日期对斜率的中位数。
     *
     * @return 不同日期少于 {@link #MIN_DISTINCT_DAYS_FOR_SLOPE} 时返回 null（不硬算）
     */
    public static Slope theilSenSlope(List<WeightSample> samples) {
        List<WeightSample> valid = validSamples(samples, null);
        if (valid.isEmpty()) {
            return null;
        }
        TreeMap<LocalDate, List<Double>> byDate = new TreeMap<>();
        for (WeightSample sample : valid) {
            byDate.computeIfAbsent(sample.date(), key -> new ArrayList<>()).add(sample.weightKg());
        }
        if (byDate.size() < MIN_DISTINCT_DAYS_FOR_SLOPE) {
            return null;
        }
        List<LocalDate> dates = new ArrayList<>(byDate.keySet());
        List<Double> pairSlopes = new ArrayList<>();
        for (int i = 0; i < dates.size(); i++) {
            for (int j = i + 1; j < dates.size(); j++) {
                long days = ChronoUnit.DAYS.between(dates.get(i), dates.get(j));
                if (days <= 0) {
                    continue;
                }
                double first = median(byDate.get(dates.get(i)));
                double second = median(byDate.get(dates.get(j)));
                pairSlopes.add((second - first) / days);
            }
        }
        if (pairSlopes.isEmpty()) {
            return null;
        }
        double slope = median(pairSlopes);
        List<Double> deviations = new ArrayList<>(pairSlopes.size());
        for (double pairSlope : pairSlopes) {
            deviations.add(Math.abs(pairSlope - slope));
        }
        double mad = median(deviations) * NutritionAlgorithmVersion.MAD_TO_SIGMA_FACTOR;
        return new Slope(slope, mad, byDate.size());
    }

    /** 稳健斜率结果：斜率 + 离散度（MAD×1.4826，仅用于扩张不确定区间）。 */
    public record Slope(double kgPerDay, double madKgPerDay, int distinctDays) {
    }

    /** 分位数（线性插值，p∈[0,1]）；空集合返回 null。 */
    public static Double percentile(List<Double> values, double percentile) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        List<Double> sorted = new ArrayList<>(values.size());
        for (Double value : values) {
            if (value != null && Double.isFinite(value)) {
                sorted.add(value);
            }
        }
        if (sorted.isEmpty()) {
            return null;
        }
        sorted.sort(Double::compareTo);
        double clamped = Math.max(0.0, Math.min(1.0, percentile));
        double rank = clamped * (sorted.size() - 1);
        int low = (int) Math.floor(rank);
        int high = (int) Math.ceil(rank);
        if (low == high) {
            return sorted.get(low);
        }
        double weight = rank - low;
        return sorted.get(low) + (sorted.get(high) - sorted.get(low)) * weight;
    }

    /** 中位数。 */
    public static Double median(List<Double> values) {
        return percentile(values, 0.5);
    }

    /** 均值；空集合返回 null。 */
    public static Double mean(List<Double> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        double sum = 0.0;
        int count = 0;
        for (Double value : values) {
            if (value != null && Double.isFinite(value)) {
                sum += value;
                count++;
            }
        }
        return count == 0 ? null : sum / count;
    }

    /** 过滤有效体重样本（可选截止日），按日期升序返回。 */
    public static List<WeightSample> validSamples(List<WeightSample> samples, LocalDate asOf) {
        List<WeightSample> result = new ArrayList<>();
        if (samples == null) {
            return result;
        }
        for (WeightSample sample : samples) {
            if (sample == null || !sample.isValid()) {
                continue;
            }
            if (asOf != null && sample.date().isAfter(asOf)) {
                continue;
            }
            result.add(sample);
        }
        result.sort((left, right) -> left.date().compareTo(right.date()));
        return result;
    }

    private static List<Double> windowValues(TreeMap<LocalDate, List<Double>> byDate, LocalDate date) {
        List<Double> values = new ArrayList<>();
        LocalDate start = date.minusDays(NutritionAlgorithmVersion.SMOOTHING_WINDOW_DAYS - 1L);
        for (var entry : byDate.subMap(start, true, date, true).entrySet()) {
            values.addAll(entry.getValue());
        }
        return values;
    }

    private static List<String> cap(List<String> values) {
        if (values.size() <= NutritionAlgorithmVersion.MAX_EVIDENCE_REFS) {
            return List.copyOf(values);
        }
        return List.copyOf(values.subList(values.size() - NutritionAlgorithmVersion.MAX_EVIDENCE_REFS, values.size()));
    }
}
