package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.JsonText;

import java.time.LocalDate;
import java.util.List;

/**
 * TDEE 候选估计输出（ALG-04）：候选值 + 口径 + 门槛阻断原因 + 不确定区间 + 来源。
 *
 * <p>诚实化约定：candidateKcalPerDay==null 表示“数据不满足门槛，暂停更新”，
 * 此时 blockers 必须非空，绝不把 0 或粗略值冒充候选。</p>
 *
 * @param dataCompleteness        数据充分度
 * @param candidateKcalPerDay     TDEE 候选（kcal/天），不可计算时为 null
 * @param uncertaintyLowKcalPerDay  不确定区间下限（启发式，非概率置信区间）
 * @param uncertaintyHighKcalPerDay 不确定区间上限
 * @param uncertaintyNote         不确定来源说明
 * @param meanIntakeKcalPerDay    完整饮食日的平均摄入（kcal/天），不可计算时 null
 * @param slopeKgPerDay           稳健体重趋势（kg/天），不可计算时 null
 * @param kKcalPerKg              工程启发式系数（7700）
 * @param windowStart/windowEnd   窗口
 * @param windowDays              窗口天数（21–28）
 * @param spanDays                体重记录跨度（天）
 * @param weightSampleCount       窗口内有效体重样本数
 * @param weighInsPerWeek         折算每周体重记录次数
 * @param completeDietDays        完整饮食日数
 * @param completeDietRatio       完整饮食日占比
 * @param blockers                门槛阻断原因（见 {@link NutritionFlags}）
 * @param anomalies               检测到的异常说明（人类可读，仅供审计）
 * @param algorithmVersion        算法版本
 * @param sourceIds               来源（weight:日期 / diet:日期 / tdee-window:…）
 */
public record TdeeEstimate(DataCompleteness dataCompleteness, Double candidateKcalPerDay,
                           Double uncertaintyLowKcalPerDay, Double uncertaintyHighKcalPerDay,
                           String uncertaintyNote, Double meanIntakeKcalPerDay, Double slopeKgPerDay,
                           double kKcalPerKg, LocalDate windowStart, LocalDate windowEnd, int windowDays,
                           int spanDays, int weightSampleCount, double weighInsPerWeek, int completeDietDays,
                           double completeDietRatio, List<String> blockers, List<String> anomalies,
                           String algorithmVersion, List<String> sourceIds) {

    public TdeeEstimate {
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        if (dataCompleteness == DataCompleteness.INSUFFICIENT && candidateKcalPerDay != null) {
            throw new IllegalArgumentException("数据不足时不能给出 TDEE 候选值");
        }
        if (candidateKcalPerDay == null && (uncertaintyLowKcalPerDay != null || uncertaintyHighKcalPerDay != null)) {
            throw new IllegalArgumentException("没有候选值时不能给出不确定区间");
        }
        if (candidateKcalPerDay != null && !Double.isFinite(candidateKcalPerDay)) {
            throw new IllegalArgumentException("TDEE 候选必须是有限数或 null");
        }
        windowDays = Math.max(0, windowDays);
        spanDays = Math.max(0, spanDays);
        weightSampleCount = Math.max(0, weightSampleCount);
        completeDietDays = Math.max(0, completeDietDays);
        completeDietRatio = Double.isFinite(completeDietRatio) ? Math.max(0.0, completeDietRatio) : 0.0;
        weighInsPerWeek = Double.isFinite(weighInsPerWeek) ? Math.max(0.0, weighInsPerWeek) : 0.0;
        blockers = blockers == null ? List.of() : List.copyOf(blockers);
        anomalies = anomalies == null ? List.of() : List.copyOf(anomalies);
        sourceIds = sourceIds == null ? List.of() : List.copyOf(sourceIds);
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? NutritionAlgorithmVersion.ALG_04 : algorithmVersion.trim();
    }

    /** 是否通过门槛、可给出候选。 */
    public boolean isAvailable() {
        return candidateKcalPerDay != null;
    }

    /** 是否有任何门槛阻断。 */
    public boolean hasBlockers() {
        return !blockers.isEmpty();
    }

    /** 序列化为 JSON（字段顺序固定；不可计算值输出 null，不写 0）。 */
    public String toJson() {
        return JsonText.object()
                .string("dataCompleteness", dataCompleteness.name())
                .number("candidateKcalPerDay", candidateKcalPerDay)
                .number("uncertaintyLowKcalPerDay", uncertaintyLowKcalPerDay)
                .number("uncertaintyHighKcalPerDay", uncertaintyHighKcalPerDay)
                .string("uncertaintyNote", uncertaintyNote)
                .number("meanIntakeKcalPerDay", meanIntakeKcalPerDay)
                .number("slopeKgPerDay", slopeKgPerDay)
                .number("kKcalPerKg", kKcalPerKg)
                .string("windowStart", windowStart == null ? null : windowStart.toString())
                .string("windowEnd", windowEnd == null ? null : windowEnd.toString())
                .number("windowDays", windowDays)
                .number("spanDays", spanDays)
                .number("weightSampleCount", weightSampleCount)
                .number("weighInsPerWeek", weighInsPerWeek)
                .number("completeDietDays", completeDietDays)
                .number("completeDietRatio", completeDietRatio)
                .strings("blockers", blockers)
                .strings("anomalies", anomalies)
                .string("algorithmVersion", algorithmVersion)
                .strings("sourceIds", sourceIds)
                .build();
    }
}
