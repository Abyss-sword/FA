package intelligence.nutrition;

/**
 * 历史建议/提案的处理状态（ALG-05 周报“上次决策结果”）。
 *
 * <p>未采纳（REJECTED/DEFERRED/EXPIRED/PENDING）不等于失败：周报只陈述状态，
 * 不把用户选择归因为训练结果的原因。</p>
 */
public enum DecisionStatus {
    /** 用户已采纳。 */
    ACCEPTED,
    /** 用户明确拒绝。 */
    REJECTED,
    /** 用户稍后处理。 */
    DEFERRED,
    /** 仍待处理（未做决定）。 */
    PENDING,
    /** 已过期失效。 */
    EXPIRED;

    /** 是否已被采纳（只有采纳才可能改变计划）。 */
    public boolean isAdopted() {
        return this == ACCEPTED;
    }

    /** 是否仍待处理。 */
    public boolean isOpen() {
        return this == PENDING || this == DEFERRED;
    }
}
