package model;

/**
 * 训练目标（与营养目标分离）：减脂期间也可以维持力量。
 *
 * <p>营养目标只决定能量/宏量；训练目标决定进阶规则与加重策略，两者不再互相推导。</p>
 */
public enum TrainingGoal {
    /** 增肌/围度优先。 */
    HYPERTROPHY,
    /** 力量优先（低次数、线性加重）。 */
    STRENGTH,
    /** 减脂期维持力量（保守加重，要求努力程度证据）。 */
    FAT_LOSS_MAINTAIN_STRENGTH,
    /** 一般体能/健康。 */
    GENERAL_FITNESS
}
