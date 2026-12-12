package intelligence;

/**
 * 建议生命周期状态：生成即 ACTIVE；只有用户显式确认/拒绝或过期才改变，不自动采纳。
 */
public enum RecommendationStatus {
    /** 有效期内的活跃建议。 */
    ACTIVE,
    /** 用户已确认（是否真正落库由提案闭环负责）。 */
    ACCEPTED,
    /** 用户已拒绝。 */
    REJECTED,
    /** 超过 expiresAt 后失效。 */
    EXPIRED,
    /** 被更新的建议取代（同一对象的新版本）。 */
    SUPERSEDED;

    /** 是否仍处于可操作状态。 */
    public boolean isOpen() {
        return this == ACTIVE;
    }
}
