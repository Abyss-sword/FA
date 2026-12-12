package intelligence;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 指标质量标记常量：所有“被排除/不确定/口径限制”都显式标注，不用 0 静默吞掉。
 */
public final class QualityFlags {

    /** 热身组未计入。 */
    public static final String WARMUP_EXCLUDED = "WARMUP_EXCLUDED";
    /** 负重动作重量未知（0 或空），未计入吨位。 */
    public static final String UNKNOWN_WEIGHT = "UNKNOWN_WEIGHT";
    /** 高次数组缺少努力程度信息，不做 e1RM 估计。 */
    public static final String HIGH_REP_RPE_MISSING = "HIGH_REP_RPE_MISSING";
    /** 旧数据只有日期、时间未知。 */
    public static final String TIME_UNKNOWN = "TIME_UNKNOWN";
    /** 组/记录缺少 RIR。 */
    public static final String RIR_MISSING = "RIR_MISSING";
    /** 自重动作不计入负重吨位。 */
    public static final String BODYWEIGHT_EXCLUDED = "BODYWEIGHT_EXCLUDED";
    /** 辅助负重不计入负重吨位。 */
    public static final String ASSISTED_EXCLUDED = "ASSISTED_EXCLUDED";
    /** 动作类型不支持负重吨位口径。 */
    public static final String NOT_WEIGHTED_TRACKING = "NOT_WEIGHTED_TRACKING";
    /** 未完成/跳过组未计入。 */
    public static final String INCOMPLETE_SET_EXCLUDED = "INCOMPLETE_SET_EXCLUDED";
    /** 失败组未计入口径。 */
    public static final String FAILED_SET = "FAILED_SET";
    /** 次数非法/缺失。 */
    public static final String INVALID_REPS = "INVALID_REPS";
    /** 单次实际成功重量作为实测 e1RM（未用 Epley 放大）。 */
    public static final String SINGLE_MEASURED = "SINGLE_MEASURED";
    /** 会话状态不是 COMPLETED，未计入。 */
    public static final String SESSION_NOT_COMPLETED = "SESSION_NOT_COMPLETED";
    /** 没有可比历史。 */
    public static final String NO_HISTORY = "NO_HISTORY";
    /** 历史跨度/样本不足。 */
    public static final String INSUFFICIENT_HISTORY = "INSUFFICIENT_HISTORY";
    /** 器械未知，比较时按“可比但不确定”处理。 */
    public static final String EQUIPMENT_UNKNOWN = "EQUIPMENT_UNKNOWN";
    /** 器械或追踪类型不同，已从可比历史排除。 */
    public static final String EQUIPMENT_OR_TRACKING_MISMATCH = "EQUIPMENT_OR_TRACKING_MISMATCH";
    /** 同一指标混合了多个动作。 */
    public static final String MIXED_EXERCISES = "MIXED_EXERCISES";
    /** 同一指标混合了多种器械。 */
    public static final String MIXED_EQUIPMENT = "MIXED_EQUIPMENT";
    /** 动作未命中动作元数据，无法映射肌群。 */
    public static final String MUSCLE_UNKNOWN = "MUSCLE_UNKNOWN";
    /** 等效组计算已禁用（alpha 不参与）。 */
    public static final String EQUIVALENT_DISABLED = "EQUIVALENT_DISABLED";
    /** 会话 RPE 由记录级 RPE 均值推导（非直接会话 RPE）。 */
    public static final String RPE_FROM_RECORD_AVERAGE = "RPE_FROM_RECORD_AVERAGE";
    /** 会话 RPE 缺失。 */
    public static final String SESSION_RPE_MISSING = "SESSION_RPE_MISSING";
    /** 训练时长未知（缺少开始/结束时间）。 */
    public static final String DURATION_UNKNOWN = "DURATION_UNKNOWN";
    /** 结束时间晚于当前时间，时间数据异常。 */
    public static final String TIME_IN_FUTURE = "TIME_IN_FUTURE";
    /** 训练计划/日程为空。 */
    public static final String NO_PLAN = "NO_PLAN";
    /** 有日程但截止日期前没有应完成组，遵从度 N/A。 */
    public static final String NO_DUE_PLANNED_SETS = "NO_DUE_PLANNED_SETS";
    /** 慢性负荷为 0，ACWR 不可计算（不是低风险）。 */
    public static final String CHRONIC_LOAD_ZERO = "CHRONIC_LOAD_ZERO";
    /** 计划与实际动作名称对不上，未能匹配完成组。 */
    public static final String UNMATCHED_PLANNED_EXERCISE = "UNMATCHED_PLANNED_EXERCISE";
    /** 用户报告疼痛。 */
    public static final String PAIN_REPORTED = "PAIN_REPORTED";
    /** 组失败。 */
    public static final String FAILED_SETS_PRESENT = "FAILED_SETS_PRESENT";
    /** 完成组数少于处方组数。 */
    public static final String INCOMPLETE_SETS = "INCOMPLETE_SETS";
    /** 规则为手动，不自动给加重建议。 */
    public static final String MANUAL_RULE = "MANUAL_RULE";
    /** 缺少目标 RIR（RIR_GUIDED 需要）。 */
    public static final String MISSING_TARGET_RIR = "MISSING_TARGET_RIR";
    /** 缺少目标重量且历史无法推断。 */
    public static final String MISSING_TARGET_LOAD = "MISSING_TARGET_LOAD";
    /** 休息间隔明显短于上次（仅描述，不推断恢复）。 */
    public static final String SHORT_REST = "SHORT_REST";
    /** 数据充足度只覆盖会话数，不覆盖训练内容一致性。 */
    public static final String COVERAGE_LIMITED = "COVERAGE_LIMITED";

    private QualityFlags() {
    }

    /** 小工具：构造只读标记集合；null/空串忽略。 */
    public static Set<String> of(String... flags) {
        if (flags == null || flags.length == 0) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String flag : flags) {
            if (flag != null && !flag.isBlank()) {
                result.add(flag);
            }
        }
        return Collections.unmodifiableSet(result);
    }
}
