package application.analysis.core;

import model.Exercise;

import java.util.List;
import java.util.function.Function;

/**
 * 数据集构建时的只读补充数据：计划版本、动作库稳定 ID、身体测量、饮食。
 *
 * <p>3.3 硬化（A 数据安全）：{@link AnalysisDatasetBuilder} 只依赖本对象，
 * 不直接访问数据库；生产侧由 {@code JdbcDatasetEnrichment.load(plan)} 组装，
 * 单测可传空实现或显式数据，避免把分析逻辑绑定到数据目录。</p>
 *
 * @param planInfo         计划身份与最新 plan_version；未知用 {@link AnalysisDataset.PlanInfo#empty()}
 * @param catalogExerciseId 动作名 → 动作库 exercise_id；未知返回空串，绝不注册新动作
 * @param measurements     身体测量（按日期窗在 dataset.window 时裁剪）
 * @param diets            饮食记录（按日期窗在 dataset.window 时裁剪）
 */
public record AnalysisDatasetEnrichment(AnalysisDataset.PlanInfo planInfo,
                                        Function<Exercise, String> catalogExerciseId,
                                        List<AnalysisDataset.MeasurementInfo> measurements,
                                        List<AnalysisDataset.DietInfo> diets) {

    public AnalysisDatasetEnrichment {
        planInfo = planInfo == null ? AnalysisDataset.PlanInfo.empty() : planInfo;
        catalogExerciseId = catalogExerciseId == null ? exercise -> "" : catalogExerciseId;
        measurements = measurements == null ? List.of() : List.copyOf(measurements);
        diets = diets == null ? List.of() : List.copyOf(diets);
    }

    public static AnalysisDatasetEnrichment empty() {
        return new AnalysisDatasetEnrichment(AnalysisDataset.PlanInfo.empty(), exercise -> "",
                List.of(), List.of());
    }

    /** 动作库稳定 ID；未知动作返回空串（保持稳定 ID 契约，不伪造）。 */
    public String catalogIdFor(Exercise exercise) {
        if (exercise == null) {
            return "";
        }
        String value = catalogExerciseId.apply(exercise);
        return value == null ? "" : value.trim();
    }
}
