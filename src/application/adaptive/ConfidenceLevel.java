package application.adaptive;

import java.util.Locale;

/** 决策置信档：策略 requiredConfidence 与决策 confidence 使用同一把尺子。 */
public enum ConfidenceLevel {
    LOW(1), MODERATE(2), HIGH(3);

    private final int rank;

    ConfidenceLevel(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    public boolean atLeast(ConfidenceLevel required) {
        return required == null || rank >= required.rank;
    }

    /** 宽松解析：NONE/UNKNOWN/PARTIAL→LOW，STEADY→MODERATE；未知按 LOW（不能抬高置信）。 */
    public static ConfidenceLevel parse(String value) {
        if (value == null || value.isBlank()) {
            return LOW;
        }
        return switch (value.trim().toUpperCase(Locale.ROOT)) {
            case "HIGH" -> HIGH;
            case "MODERATE", "MEDIUM", "STEADY" -> MODERATE;
            default -> LOW;
        };
    }

    /** 取两者中较低的置信（保守合并）。 */
    public static ConfidenceLevel lowerOf(ConfidenceLevel left, ConfidenceLevel right) {
        if (left == null) return right;
        if (right == null) return left;
        return left.rank <= right.rank ? left : right;
    }
}
