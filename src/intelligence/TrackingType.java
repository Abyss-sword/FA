package intelligence;

/**
 * 动作追踪类型（EX-01 动作库的稳定枚举）：决定“重量×次数”口径是否适用。
 */
public enum TrackingType {
    /** 负重×次数：可计算负重吨位与 e1RM。 */
    WEIGHT_REPS("负重次数", true),
    /** 自重×次数：不计入负重吨位，按次数/变式进阶。 */
    BODYWEIGHT_REPS("自重次数", false),
    /** 辅助负重×次数：辅助重量不是外部负荷，不计入吨位。 */
    ASSISTED_REPS("辅助次数", false),
    /** 纯时长（如平板支撑）。 */
    DURATION("时长", false),
    /** 距离+时间（如跑步）。 */
    DISTANCE_TIME("距离时间", false),
    /** 等长动作。 */
    ISOMETRIC("等长", false),
    /** 自定义/未知类型：不套用负重口径。 */
    CUSTOM("自定义", false);

    private final String description;
    private final boolean loadComparable;

    TrackingType(String description, boolean loadComparable) {
        this.description = description;
        this.loadComparable = loadComparable;
    }

    public String getDescription() {
        return description;
    }

    /** 是否可以按 weightKg×reps 的负重口径统计。 */
    public boolean supportsLoadKg() {
        return loadComparable;
    }

    /** 是否按次数记录（可做次数/e1RM 相关判断）。 */
    public boolean isRepBased() {
        return this == WEIGHT_REPS || this == BODYWEIGHT_REPS || this == ASSISTED_REPS;
    }
}
