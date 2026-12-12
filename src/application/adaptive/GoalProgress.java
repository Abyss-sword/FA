package application.adaptive;

import java.util.List;

/** 目标进度视图：当前值、基线、目标值/范围、差距、达成状态与数据版本，供决策与 UI 共用。 */
public record GoalProgress(GoalState goal, String metricId, String metricUnit, Double currentValue,
                           Double baselineValue, String baselineId, String currentWindow,
                           String datasetVersion, String confidence, boolean observationAvailable,
                           String achievementState, Double distanceToTarget, String detail,
                           List<String> limitations) {

    public GoalProgress {
        metricId = metricId == null ? "" : metricId;
        metricUnit = metricUnit == null ? "" : metricUnit;
        baselineId = baselineId == null ? "" : baselineId;
        currentWindow = currentWindow == null ? "" : currentWindow;
        datasetVersion = datasetVersion == null ? "" : datasetVersion;
        confidence = confidence == null ? ConfidenceLevel.LOW.name() : ConfidenceLevel.parse(confidence).name();
        achievementState = achievementState == null ? GoalState.ACHIEVEMENT_NOT_STARTED : achievementState;
        detail = detail == null ? "" : detail;
        limitations = limitations == null ? List.of() : List.copyOf(limitations);
    }

    public Double targetValue() {
        return goal == null ? null : goal.targetValue();
    }

    public double completionRatio() {
        if (goal == null || currentValue == null) {
            return 0;
        }
        Double target = goal.targetValue();
        Double baseline = baselineValue;
        if (goal.maintain()) {
            Double low = goal.bandLow();
            Double high = goal.bandHigh();
            if (low == null || high == null) {
                return 0;
            }
            if (currentValue >= low && currentValue <= high) {
                return 1;
            }
            double width = Math.max(1e-9, high - low);
            return currentValue < low ? Math.max(0, 1 - (low - currentValue) / width)
                    : Math.max(0, 1 - (currentValue - high) / width);
        }
        if (target == null) {
            return 0;
        }
        if (baseline == null) {
            return GoalState.DIRECTION_DOWN.equals(goal.targetDirection())
                    ? (currentValue <= target ? 1 : 0)
                    : (currentValue >= target ? 1 : 0);
        }
        double span = target - baseline;
        if (Math.abs(span) < 1e-9) {
            return 1;
        }
        double ratio = (currentValue - baseline) / span;
        return Math.max(0, Math.min(1, ratio));
    }
}
