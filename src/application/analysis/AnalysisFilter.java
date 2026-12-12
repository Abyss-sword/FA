package application.analysis;

import intelligence.ExerciseMeta;
import model.MuscleGroup;

/**
 * 深度分析过滤条件（3.0 规范 §3.5）：按动作、肌群、计划版本过滤；三者均可空（=不过滤）。
 *
 * <p>各视图对过滤的支持范围不同，分析服务会在结果 warnings 中显式说明被忽略的过滤条件，
 * 不会静默改变口径：</p>
 * <ul>
 *   <li>BODY：动作/肌群/计划版本均无对应维度，忽略并告警；</li>
 *   <li>STRENGTH：动作 + 肌群 + 计划版本（计划版本按“该日期日程的 plan_version_id”匹配）；</li>
 *   <li>MUSCLE_VOLUME：肌群 + 计划版本；动作过滤改为只统计命中的动作；</li>
 *   <li>LOAD_RECOVERY：计划版本、动作/肌群（作用于负荷明细的可比组）；</li>
 *   <li>CYCLE_REVIEW：计划版本（日程快照）、动作（计划/实际组数），肌群忽略。</li>
 * </ul>
 */
public record AnalysisFilter(String exerciseName, MuscleGroup muscleGroup, String planVersionId) {

    public AnalysisFilter {
        exerciseName = blankToNull(exerciseName);
        planVersionId = blankToNull(planVersionId);
    }

    /** 不过滤。 */
    public static AnalysisFilter none() {
        return new AnalysisFilter(null, null, null);
    }

    /** 只按动作过滤。 */
    public static AnalysisFilter ofExercise(String exerciseName) {
        return new AnalysisFilter(exerciseName, null, null);
    }

    /** 只按肌群过滤。 */
    public static AnalysisFilter ofMuscle(MuscleGroup muscleGroup) {
        return new AnalysisFilter(null, muscleGroup, null);
    }

    /** 只按计划版本过滤。 */
    public static AnalysisFilter ofPlanVersion(String planVersionId) {
        return new AnalysisFilter(null, null, planVersionId);
    }

    /** 追加/替换动作过滤。 */
    public AnalysisFilter withExercise(String newExerciseName) {
        return new AnalysisFilter(newExerciseName, muscleGroup, planVersionId);
    }

    /** 追加/替换肌群过滤。 */
    public AnalysisFilter withMuscleGroup(MuscleGroup newMuscleGroup) {
        return new AnalysisFilter(exerciseName, newMuscleGroup, planVersionId);
    }

    /** 追加/替换计划版本过滤。 */
    public AnalysisFilter withPlanVersion(String newPlanVersionId) {
        return new AnalysisFilter(exerciseName, muscleGroup, newPlanVersionId);
    }

    /** 是否没有任何过滤条件。 */
    public boolean isEmpty() {
        return exerciseName == null && muscleGroup == null && planVersionId == null;
    }

    /** 是否含动作过滤。 */
    public boolean hasExercise() {
        return exerciseName != null;
    }

    /** 是否含肌群过滤。 */
    public boolean hasMuscleGroup() {
        return muscleGroup != null;
    }

    /** 是否含计划版本过滤。 */
    public boolean hasPlanVersion() {
        return planVersionId != null;
    }

    /** 动作名是否命中（无过滤时恒 true；忽略首尾空白与大小写）。 */
    public boolean matchesExercise(String name) {
        if (exerciseName == null) {
            return true;
        }
        return name != null && exerciseName.equalsIgnoreCase(name.trim());
    }

    /** 动作元数据是否命中肌群过滤：主肌群或次肌群包含该肌群才命中；无过滤时恒 true。 */
    public boolean matchesMeta(ExerciseMeta meta) {
        if (muscleGroup == null) {
            return true;
        }
        if (meta == null) {
            return false;
        }
        return meta.primaryMuscles().contains(muscleGroup) || meta.secondaryMuscles().contains(muscleGroup);
    }

    /** 计划版本是否命中（无过滤时恒 true）。 */
    public boolean matchesPlanVersion(String versionId) {
        if (planVersionId == null) {
            return true;
        }
        return planVersionId.equals(versionId);
    }

    /** 缓存键/导出口径：稳定、可读（空字段保持为空）。 */
    public String cacheKey() {
        return "ex=" + escape(exerciseName) + "|muscle=" + (muscleGroup == null ? "" : muscleGroup.name())
                + "|version=" + escape(planVersionId);
    }

    /** 人类可读过滤口径（中文；导出/日志用）。 */
    public String describe() {
        if (isEmpty()) {
            return "无过滤";
        }
        StringBuilder builder = new StringBuilder();
        if (exerciseName != null) {
            builder.append("动作=").append(exerciseName);
        }
        if (muscleGroup != null) {
            if (builder.length() > 0) {
                builder.append("；");
            }
            builder.append("肌群=").append(muscleGroup.getDescription());
        }
        if (planVersionId != null) {
            if (builder.length() > 0) {
                builder.append("；");
            }
            builder.append("计划版本=").append(planVersionId);
        }
        return builder.toString();
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("|", "/");
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
