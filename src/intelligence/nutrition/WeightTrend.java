package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.JsonText;

import java.time.LocalDate;
import java.util.List;

/**
 * 体重平滑/趋势输出：只在真实记录日给点，不补齐缺失日；周趋势样本不足时斜率必须为 null。
 *
 * @param method               平滑方法标识（见 {@link WeightSmoothing}）
 * @param asOf                 统计截止日（含）
 * @param points               真实记录日的原始值与平滑值（按日期升序，不含插补点）
 * @param latestSmoothedKg     最新平滑值（没有数据时为 null）
 * @param latestSampleDate     最新真实记录日期（没有数据时为 null）
 * @param weeklySlopeKgPerDay  最近 7 日稳健斜率（kg/天）；样本不足时为 null
 * @param weeklyWindowSampleCount 最近 7 日的有效记录日数
 * @param dataCompleteness     数据充分度
 * @param qualityFlags         质量标记（见 {@link NutritionFlags}）
 * @param sourceIds            来源（weight:日期）
 * @param algorithmVersion     算法版本
 */
public record WeightTrend(String method, LocalDate asOf, List<Point> points, Double latestSmoothedKg,
                          LocalDate latestSampleDate, Double weeklySlopeKgPerDay, int weeklyWindowSampleCount,
                          DataCompleteness dataCompleteness, List<String> qualityFlags,
                          List<String> sourceIds, String algorithmVersion) {

    public WeightTrend {
        method = method == null || method.isBlank() ? WeightSmoother.METHOD_MEDIAN : method.trim();
        points = points == null ? List.of() : List.copyOf(points);
        weeklyWindowSampleCount = Math.max(0, weeklyWindowSampleCount);
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        qualityFlags = qualityFlags == null ? List.of() : List.copyOf(qualityFlags);
        sourceIds = sourceIds == null ? List.of() : List.copyOf(sourceIds);
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? NutritionAlgorithmVersion.ALG_04 : algorithmVersion.trim();
    }

    /** 是否可显示周趋势（至少 4 个有效样本且斜率可计算）。 */
    public boolean hasWeeklyTrend() {
        return weeklySlopeKgPerDay != null;
    }

    /** 单点：原始值/平滑值与参与平滑的样本数；rawKg 只在真实记录日存在。 */
    public record Point(LocalDate date, Double rawKg, Double smoothedKg, int windowSampleCount) {
        public Point {
            if (date == null) {
                throw new IllegalArgumentException("体重趋势点日期不能为空");
            }
            windowSampleCount = Math.max(0, windowSampleCount);
        }
    }

    /** 序列化为 JSON（字段顺序固定；不可计算值输出 null，不写 0）。 */
    public String toJson() {
        return JsonText.object()
                .string("method", method)
                .string("asOf", asOf == null ? null : asOf.toString())
                .field("points", pointsJson())
                .number("latestSmoothedKg", latestSmoothedKg)
                .string("latestSampleDate", latestSampleDate == null ? null : latestSampleDate.toString())
                .number("weeklySlopeKgPerDay", weeklySlopeKgPerDay)
                .number("weeklyWindowSampleCount", weeklyWindowSampleCount)
                .string("dataCompleteness", dataCompleteness.name())
                .strings("qualityFlags", qualityFlags)
                .strings("sourceIds", sourceIds)
                .string("algorithmVersion", algorithmVersion)
                .build();
    }

    private String pointsJson() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < points.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Point point = points.get(i);
            sb.append(JsonText.object()
                    .string("date", point.date().toString())
                    .number("rawKg", point.rawKg())
                    .number("smoothedKg", point.smoothedKg())
                    .number("windowSampleCount", point.windowSampleCount())
                    .build());
        }
        return sb.append(']').toString();
    }
}
