package intelligence;

/**
 * 算法版本与可配置参数的唯一来源（M2 ALG-01~03）。
 *
 * <p>所有指标与建议输出都携带版本号，便于缓存失效、审计和回溯；
 * 参数集中在本类，后续调整参数时必须同步升级版本号。
 */
public final class AlgorithmVersion {

    /** 本包整体算法版本（Metric.algorithmVersion 默认值）。 */
    public static final String CURRENT = "M2-ALG-01..03 v1";
    /** ALG-01 训练表现与训练量。 */
    public static final String ALG_01 = "M2-ALG-01 v1";
    /** ALG-02 自适应进阶。 */
    public static final String ALG_02 = "M2-ALG-02 v2";
    /** ALG-03 恢复与负荷。 */
    public static final String ALG_03 = "M2-ALG-03 v1";

    /** 增肌剂量等效组系数 alpha（启发式敏感性分析，不代表精确肌肉刺激）。 */
    public static final double DEFAULT_ALPHA = 0.5;
    /** e1RM 的 Epley 有效次数区间（单次实际成功重量另按实测处理）。 */
    public static final int E1RM_MIN_REPS = 2;
    public static final int E1RM_MAX_REPS = 10;
    /** 单次实际成功重量直接作为实测 e1RM 的次数。 */
    public static final int E1RM_MEASURED_REPS = 1;
    /** ACWR 描述性指标窗口（天）。 */
    public static final int ACWR_ACUTE_DAYS = 7;
    public static final int ACWR_CHRONIC_DAYS = 28;
    public static final int ACWR_MIN_HISTORY_DAYS = 28;
    /** 建议默认有效期（天）。 */
    public static final int RECOMMENDATION_VALIDITY_DAYS = 7;
    /** 进阶默认加重步长（kg；器械步长可由 PrescriptionInput.equipmentStepKg 覆盖）。 */
    public static final double DEFAULT_LOAD_STEP_KG = 2.5;
    /** FeatureService 数据充分性阈值：至少 3 个可比会话才给基线，6 个才算充分。 */
    public static final int FEATURE_MIN_SESSIONS = 3;
    public static final int FEATURE_FULL_SESSIONS = 6;
    /** 进阶决策默认回看的最近可比会话数。 */
    public static final int RECENT_SESSIONS_FOR_DECISION = 3;
    /** 个人基线默认分位（0.5 = 中位数，不伪造分布假设）。 */
    public static final double BASELINE_PERCENTILE = 0.5;
    /** 数值输出保留小数位（kg/比值）。 */
    public static final int ROUNDING_SCALE = 2;

    private AlgorithmVersion() {
    }
}
