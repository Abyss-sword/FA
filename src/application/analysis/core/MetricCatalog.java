package application.analysis.core;

import java.util.List;

/** 3.3-A 基础指标定义注册表。新增指标必须先在此声明口径与最小样本。 */
public final class MetricCatalog {

    public static final MetricDefinition EFFECTIVE_SETS = new MetricDefinition(
            "effective_sets", AnalysisRules.RULE_VERSION, "有效工作组", "set",
            "count(completed non-warmup sets in completed session)",
            List.of("set.state", "set.warmup", "session.status"), 1);
    public static final MetricDefinition EFFECTIVE_VOLUME = new MetricDefinition(
            "effective_volume_kg", AnalysisRules.RULE_VERSION, "有效训练量", "kg",
            "sum(weightKg * reps) over effective sets",
            List.of("set.weight", "set.reps", "set.state", "set.warmup"), 1);
    public static final MetricDefinition AVERAGE_RPE = new MetricDefinition(
            "average_rpe", AnalysisRules.RULE_VERSION, "平均 RPE", "rpe",
            "mean(valid set.rpe else record.rpe) over effective sets; unknown excluded",
            List.of("set.rpe", "record.rpe"), 1);
    public static final MetricDefinition EFFECTIVE_SESSIONS = new MetricDefinition(
            "effective_sessions", AnalysisRules.RULE_VERSION, "有效训练次数", "session",
            "count(distinct completed sessions with >=1 effective set)",
            List.of("session.date", "session.status", "set.state"), 1);
    public static final MetricDefinition TRAINING_DAYS = new MetricDefinition(
            "training_days", AnalysisRules.RULE_VERSION, "训练日数", "day",
            "count(distinct dates with >=1 effective set)",
            List.of("session.date", "set.state"), 1);
    public static final MetricDefinition EFFECTIVE_EXERCISES = new MetricDefinition(
            "effective_exercises", AnalysisRules.RULE_VERSION, "有效动作数", "exercise",
            "count(distinct exercises with >=1 effective set)",
            List.of("exercise.name", "set.state"), 1);
    public static final MetricDefinition EXERCISE_VOLUME = new MetricDefinition(
            "exercise_volume_kg", AnalysisRules.RULE_VERSION, "动作训练量", "kg",
            "sum(weightKg * reps) over effective sets for one exercise",
            List.of("exercise.name", "set.weight", "set.reps"), 1);
    /** 力量目标主指标：同动作、同变体可比最好 e1RM（Epley；2–10 次；1 次按实测；失败/高次数不估计）。 */
    public static final MetricDefinition STRENGTH_E1RM = new MetricDefinition(
            "strength_e1rm_kg", AnalysisRules.RULE_VERSION, "力量估算 1RM", "kg",
            "best Epley e1RM over effective sets of one exercise (2-10 reps; 1 rep measured; "
                    + "failed/high-rep sets excluded); >=2 estimable sets else N/A; "
                    + "never compare across exercises/equipment",
            List.of("exercise.id", "exercise.name", "exercise.exerciseType", "set.weight", "set.reps",
                    "set.rir", "set.rpe", "set.failed", "set.state", "set.warmup"), 2);
    /** 同动作窗口内最大有效工作重量（不等于 e1RM，不做次数换算）。 */
    public static final MetricDefinition STRENGTH_TOP_WEIGHT = new MetricDefinition(
            "strength_top_weight_kg", AnalysisRules.RULE_VERSION, "力量最大工作重量", "kg",
            "max(weightKg) over effective sets of one exercise with weightKg>0 and reps>0; "
                    + "never compare across exercises/equipment",
            List.of("exercise.id", "exercise.name", "set.weight", "set.reps", "set.state", "set.warmup"), 1);
    /** 处方达成率：完成计划组 / 截止日应完成计划组（与 MetricService.compliance 同一口径）。 */
    public static final MetricDefinition PRESCRIPTION_COMPLIANCE = new MetricDefinition(
            "prescription_compliance_ratio", AnalysisRules.RULE_VERSION, "计划遵从度", "ratio",
            "completed planned sets / due planned sets until cutoff (skipped sets stay in denominator); "
                    + "no plan or zero due sets -> N/A, never 0",
            List.of("planned_workout.date", "planned_workout_exercise.sets", "set.state", "set.warmup",
                    "set.reps", "session.date", "session.status"), 1);
    /** 体重（身体测量来源；缺失不补值、不按 0）。 */
    public static final MetricDefinition BODY_WEIGHT = new MetricDefinition(
            "body_weight_kg", AnalysisRules.RULE_VERSION, "体重", "kg",
            "body weight measurements in window (source: body measurement; missing values not imputed)",
            List.of("measurement.kind", "measurement.date", "measurement.value", "measurement.unit"), 1);

    private MetricCatalog() {
    }
}
