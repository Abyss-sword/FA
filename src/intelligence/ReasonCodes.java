package intelligence;

/**
 * 决策理由码：建议/决策必须可追溯到具体规则分支，UI 与日志按码解释，不靠模型自述。
 */
public final class ReasonCodes {

    /** 没有可比历史。 */
    public static final String MISSING_HISTORY = "MISSING_HISTORY";
    /** 有历史但器械/追踪类型不可比。 */
    public static final String INCOMPATIBLE_HISTORY = "INCOMPATIBLE_HISTORY";
    /** 历史里没有有效工作组。 */
    public static final String NO_COMPARABLE_SESSION = "NO_COMPARABLE_SESSION";
    /** 用户报告疼痛。 */
    public static final String PAIN_REPORTED = "PAIN_REPORTED";
    /** 最近会话出现失败组。 */
    public static final String FAILED_SET = "FAILED_SET";
    /** 最近会话有无效/未完成组。 */
    public static final String INVALID_SET = "INVALID_SET";
    /** 所有必需组达到次数上限。 */
    public static final String ALL_SETS_AT_REP_MAX = "ALL_SETS_AT_REP_MAX";
    /** 未全部达到次数上限。 */
    public static final String NOT_ALL_SETS_AT_REP_MAX = "NOT_ALL_SETS_AT_REP_MAX";
    /** 努力程度达标（RIR 达到目标）。 */
    public static final String EFFORT_GATE_PASSED = "EFFORT_GATE_PASSED";
    /** 努力程度未达标（比目标更接近力竭）。 */
    public static final String EFFORT_GATE_FAILED = "EFFORT_GATE_FAILED";
    /** 必填 RIR 但记录缺失。 */
    public static final String RIR_REQUIRED_MISSING = "RIR_REQUIRED_MISSING";
    /** 用户选择仅次数模式（明确不需要 RIR）。 */
    public static final String REPS_ONLY_MODE = "REPS_ONLY_MODE";
    /** 次数低于处方下限。 */
    public static final String BELOW_REP_RANGE = "BELOW_REP_RANGE";
    /** 连续多次低于下限且主观努力高。 */
    public static final String REPEATED_BELOW_MIN = "REPEATED_BELOW_MIN";
    /** 主观努力高（RIR<=1 或 RPE>=9）。 */
    public static final String HIGH_EFFORT = "HIGH_EFFORT";
    /** 完成组数少于处方组数。 */
    public static final String INCOMPLETE_SETS = "INCOMPLETE_SETS";
    /** 历史门槛通过（至少 1 次可比记录）。 */
    public static final String HISTORY_GATE_PASSED = "HISTORY_GATE_PASSED";
    /** 历史门槛未通过。 */
    public static final String HISTORY_GATE_FAILED = "HISTORY_GATE_FAILED";
    /** 规则为手动，不自动加重。 */
    public static final String MANUAL_RULE = "MANUAL_RULE";
    /** 加重步长无效/缺失。 */
    public static final String LOAD_STEP_MISSING = "LOAD_STEP_MISSING";
    /** 缺少目标重量且历史无法推断。 */
    public static final String TARGET_LOAD_MISSING = "TARGET_LOAD_MISSING";
    /** 目标重量由历史推断（非用户指定）。 */
    public static final String LOAD_DERIVED_FROM_HISTORY = "LOAD_DERIVED_FROM_HISTORY";
    /** 建议加重已按器械步长取整。 */
    public static final String INCREASE_ROUNDED_TO_EQUIPMENT_STEP = "INCREASE_ROUNDED_TO_EQUIPMENT_STEP";
    /** 维持当前重量，先推进次数。 */
    public static final String HOLD_AT_CURRENT_LOAD = "HOLD_AT_CURRENT_LOAD";
    /** 建议复查负荷或恢复情况（不自动减重）。 */
    public static final String REVIEW_LOAD_OR_RECOVERY = "REVIEW_LOAD_OR_RECOVERY";
    /** 追踪类型不支持自动负重进阶（如自重/辅助）。 */
    public static final String UNSUPPORTED_TRACKING_TYPE = "UNSUPPORTED_TRACKING_TYPE";
    /** RIR_GUIDED 但处方没有目标 RIR。 */
    public static final String MISSING_TARGET_RIR = "MISSING_TARGET_RIR";
    /** 实际 RIR 高于目标（偏轻），可加重。 */
    public static final String ABOVE_TARGET_RIR = "ABOVE_TARGET_RIR";
    /** 实际 RIR 低于目标（偏重），建议复查。 */
    public static final String BELOW_TARGET_RIR = "BELOW_TARGET_RIR";
    /** 实际 RIR 落在目标附近，维持。 */
    public static final String RIR_WITHIN_TARGET = "RIR_WITHIN_TARGET";
    /** 双重渐进规则分支。 */
    public static final String RULE_DOUBLE_PROGRESSION = "RULE_DOUBLE_PROGRESSION";
    /** 线性加重规则分支。 */
    public static final String RULE_LINEAR = "RULE_LINEAR";
    /** RIR 引导规则分支。 */
    public static final String RULE_RIR_GUIDED = "RULE_RIR_GUIDED";
    /** 手动规则分支。 */
    public static final String RULE_MANUAL = "RULE_MANUAL";

    private ReasonCodes() {
    }
}
