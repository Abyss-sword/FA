package application.adaptive;

import java.time.Instant;
import java.util.Locale;

/**
 * 用户确认的目标状态；3.3 硬化后支持目标数值、单位、目标范围、最小有意义变化与达成状态。
 *
 * <p>目标本身不推断、不自动创建；MAINTAIN 方向与 UP/DOWN 语义不同，使用维持带判断。</p>
 */
public record GoalState(String id, String profileId, String goalType, String targetMetricId,
                        String targetDirection, String targetScope, Double targetValue,
                        int horizonWeeks, String constraintsJson, int priority, String confidence,
                        String state, int revision, String createdAt, String updatedAt,
                        String targetUnit, Double targetRangeLow, Double targetRangeHigh,
                        Double minMeaningfulChange, String achievementState, String achievedAt) {

    public static final String DIRECTION_UP = "UP";
    public static final String DIRECTION_DOWN = "DOWN";
    public static final String DIRECTION_MAINTAIN = "MAINTAIN";

    public static final String ACHIEVEMENT_NOT_STARTED = "NOT_STARTED";
    public static final String ACHIEVEMENT_IN_PROGRESS = "IN_PROGRESS";
    public static final String ACHIEVEMENT_ACHIEVED = "ACHIEVED";
    public static final String ACHIEVEMENT_PARTIALLY = "PARTIALLY_ACHIEVED";
    public static final String ACHIEVEMENT_MISSED = "MISSED";
    public static final String ACHIEVEMENT_NOT_APPLICABLE = "NOT_APPLICABLE";

    /** 兼容 3.3-B 旧构造：新字段取安全默认值。 */
    public GoalState(String id, String profileId, String goalType, String targetMetricId,
                     String targetDirection, String targetScope, Double targetValue,
                     int horizonWeeks, String constraintsJson, int priority, String confidence,
                     String state, int revision, String createdAt, String updatedAt) {
        this(id, profileId, goalType, targetMetricId, targetDirection, targetScope, targetValue,
                horizonWeeks, constraintsJson, priority, confidence, state, revision,
                createdAt, updatedAt, "", null, null, null,
                ACHIEVEMENT_NOT_STARTED, null);
    }

    public GoalState {
        id = required(id, "goal id");
        profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
        goalType = normalizeOrDefault(goalType, "STRENGTH");
        targetMetricId = targetMetricId == null ? "" : targetMetricId.trim();
        targetDirection = normalizeDirection(targetDirection);
        targetScope = targetScope == null ? "" : targetScope.trim();
        targetValue = finiteOrNull(targetValue);
        targetUnit = targetUnit == null ? "" : targetUnit.trim();
        targetRangeLow = finiteOrNull(targetRangeLow);
        targetRangeHigh = finiteOrNull(targetRangeHigh);
        minMeaningfulChange = finiteOrNull(minMeaningfulChange);
        if (minMeaningfulChange != null && minMeaningfulChange < 0) {
            minMeaningfulChange = 0.0;
        }
        if (targetRangeLow != null && targetRangeHigh != null && targetRangeLow > targetRangeHigh) {
            double swap = targetRangeLow;
            targetRangeLow = targetRangeHigh;
            targetRangeHigh = swap;
        }
        horizonWeeks = Math.max(1, horizonWeeks);
        constraintsJson = constraintsJson == null || constraintsJson.isBlank() ? "{}" : constraintsJson;
        confidence = confidence == null ? "" : confidence;
        state = state == null || state.isBlank() ? "ACTIVE" : state.trim().toUpperCase(Locale.ROOT);
        achievementState = normalizeAchievement(achievementState);
        achievedAt = achievedAt == null || achievedAt.isBlank() ? null : achievedAt;
        revision = Math.max(1, revision);
        createdAt = createdAt == null ? Instant.now().toString() : createdAt;
        updatedAt = updatedAt == null ? createdAt : updatedAt;
    }

    public boolean maintain() {
        return DIRECTION_MAINTAIN.equals(targetDirection);
    }

    public boolean active() {
        return "ACTIVE".equals(state);
    }

    public boolean hasBand() {
        return targetRangeLow != null || targetRangeHigh != null;
    }

    /** 维持带下界；范围缺失时退回目标值 ± 最小有意义变化，再缺失返回 null。 */
    public Double bandLow() {
        if (targetRangeLow != null) {
            return targetRangeLow;
        }
        if (targetValue == null) {
            return null;
        }
        return minMeaningfulChange == null ? targetValue : targetValue - minMeaningfulChange;
    }

    public Double bandHigh() {
        if (targetRangeHigh != null) {
            return targetRangeHigh;
        }
        if (targetValue == null) {
            return null;
        }
        return minMeaningfulChange == null ? targetValue : targetValue + minMeaningfulChange;
    }

    /** 最小有意义变化；未显式设置时按参照值的 1% 保守兜底（绝不把 0 当有意义变化）。 */
    public double minChange(Double reference) {
        if (minMeaningfulChange != null && minMeaningfulChange > 0) {
            return minMeaningfulChange;
        }
        double base = 0;
        if (targetValue != null && targetValue != 0) {
            base = Math.abs(targetValue);
        } else if (reference != null && reference != 0) {
            base = Math.abs(reference);
        }
        return base == 0 ? 0.01 : Math.max(0.01, base * 0.01);
    }

    public String versionKey() {
        return id + "@" + revision;
    }

    public GoalState withAchievement(String newAchievementState, String at) {
        String normalized = normalizeAchievement(newAchievementState);
        String achieved = ACHIEVEMENT_ACHIEVED.equals(normalized) ? (at == null ? Instant.now().toString() : at)
                : achievedAt;
        return new GoalState(id, profileId, goalType, targetMetricId, targetDirection, targetScope,
                targetValue, horizonWeeks, constraintsJson, priority, confidence, state, revision,
                createdAt, Instant.now().toString(), targetUnit, targetRangeLow, targetRangeHigh,
                minMeaningfulChange, normalized, achieved);
    }

    public GoalState withRevision(int newRevision) {
        return new GoalState(id, profileId, goalType, targetMetricId, targetDirection, targetScope,
                targetValue, horizonWeeks, constraintsJson, priority, confidence, state,
                Math.max(1, newRevision), createdAt, Instant.now().toString(), targetUnit,
                targetRangeLow, targetRangeHigh, minMeaningfulChange, achievementState, achievedAt);
    }

    private static String normalizeDirection(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case DIRECTION_DOWN, "DECREASE" -> DIRECTION_DOWN;
            case DIRECTION_MAINTAIN, "MAINTENANCE", "HOLD" -> DIRECTION_MAINTAIN;
            default -> DIRECTION_UP;
        };
    }

    private static String normalizeAchievement(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case ACHIEVEMENT_ACHIEVED, ACHIEVEMENT_IN_PROGRESS, ACHIEVEMENT_PARTIALLY,
                 ACHIEVEMENT_MISSED, ACHIEVEMENT_NOT_APPLICABLE, ACHIEVEMENT_NOT_STARTED -> normalized;
            default -> ACHIEVEMENT_NOT_STARTED;
        };
    }

    private static String normalizeOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toUpperCase(Locale.ROOT);
    }

    private static Double finiteOrNull(Double value) {
        return value == null || !Double.isFinite(value) ? null : value;
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        return value.trim();
    }
}
