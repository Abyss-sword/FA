package application.analysis.core;

/** 需要独立充分度判断的专业任务。 */
public enum AnalysisTask {
    SCORE("analysis.section.score"),
    FATIGUE("analysis.section.fatigue"),
    PROGRESS("analysis.section.progress"),
    RISK("analysis.section.risk"),
    INTENSITY("analysis.section.intensity"),
    WEEKLY("analysis.section.weekly"),
    SUGGESTION("analysis.section.suggestion"),
    EXERCISE_PROGRESS("analysis.section.progress");

    private final String labelKey;

    AnalysisTask(String labelKey) {
        this.labelKey = labelKey;
    }

    public String labelKey() {
        return labelKey;
    }
}
