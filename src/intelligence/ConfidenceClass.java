package intelligence;

/**
 * 建议/决策的置信档次：只表达证据充分程度，不伪造概率数字。
 */
public enum ConfidenceClass {
    /** 证据不足，不能给出可靠动作。 */
    INSUFFICIENT,
    /** 低置信：仅 1 次可比记录、缺失 RIR 或口径受限。 */
    LOW,
    /** 中等置信：≥2 次可比记录且关键字段齐全（仍不是“确定”）。 */
    MODERATE;

    /** 由可比会话数与数据完整度推导置信档次。 */
    public static ConfidenceClass fromEvidence(int comparableSessionCount, DataCompleteness completeness) {
        if (completeness == DataCompleteness.INSUFFICIENT || comparableSessionCount <= 0) {
            return INSUFFICIENT;
        }
        if (comparableSessionCount >= 2 && completeness != DataCompleteness.PARTIAL) {
            return MODERATE;
        }
        return LOW;
    }
}
