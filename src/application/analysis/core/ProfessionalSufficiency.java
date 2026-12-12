package application.analysis.core;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 专业层充分度：按任务、指标、动作与数据覆盖独立判断。
 *
 * <p>硬约束：时间跨度只是数据覆盖的一部分，不能替代有效组/有效训练次数。风险预测要求
 * 至少 6 次有效训练、12 个有效组、6 个不同训练日且覆盖至少 14 天；不足时不输出风险结论。</p>
 */
public final class ProfessionalSufficiency {

    public static final int RISK_MIN_SESSIONS = 6;
    public static final int RISK_MIN_SETS = 12;
    public static final int RISK_MIN_DAYS = 6;
    public static final int RISK_MIN_SPAN_DAYS = 14;

    private ProfessionalSufficiency() {
    }

    public static Map<AnalysisTask, SufficiencyAssessment> assessAll(AnalysisDataset dataset) {
        Map<AnalysisTask, SufficiencyAssessment> result = new EnumMap<>(AnalysisTask.class);
        for (AnalysisTask task : AnalysisTask.values()) {
            if (task != AnalysisTask.EXERCISE_PROGRESS) {
                result.put(task, assess(dataset, task));
            }
        }
        return result;
    }

    public static SufficiencyAssessment assess(AnalysisDataset dataset, AnalysisTask task) {
        AnalysisDataset data = dataset == null ? null : dataset;
        AnalysisDataset.Counts c = data == null
                ? new AnalysisDataset.Counts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null)
                : data.counts();
        int planExercises = data == null ? 0 : data.exercises().size();
        String basis = basis(c, data == null ? 0 : data.historyDays(), planExercises);
        return switch (task == null ? AnalysisTask.FATIGUE : task) {
            case SCORE -> new SufficiencyAssessment(task, "PLAN", planExercises > 0,
                    planExercises, 1, planExercises > 0 ? "OK" : "NO_PLAN_EXERCISES",
                    basis, List.of());
            case FATIGUE -> new SufficiencyAssessment(task, "ALL",
                    c.effectiveSessions() >= 1 && c.effectiveWorkingSets() >= 1,
                    c.effectiveSessions(), 1,
                    c.effectiveSessions() >= 1 ? "OK" : "NO_EFFECTIVE_SESSION", basis, List.of());
            case PROGRESS -> new SufficiencyAssessment(task, "ALL",
                    c.effectiveSessions() >= 2 && c.effectiveWorkingSets() >= 2
                            && c.distinctTrainingDays() >= 2,
                    c.effectiveSessions(), 2,
                    c.effectiveSessions() >= 2 ? "OK" : "NEED_2_EFFECTIVE_SESSIONS",
                    basis, List.of());
            case RISK -> new SufficiencyAssessment(task, "ALL",
                    c.effectiveSessions() >= RISK_MIN_SESSIONS
                            && c.effectiveWorkingSets() >= RISK_MIN_SETS
                            && c.distinctTrainingDays() >= RISK_MIN_DAYS
                            && (data == null ? 0 : data.historyDays()) >= RISK_MIN_SPAN_DAYS,
                    c.effectiveSessions(), RISK_MIN_SESSIONS,
                    "RISK_SAMPLE_GATE", basis, List.of());
            case INTENSITY -> new SufficiencyAssessment(task, "ALL",
                    c.effectiveWorkingSets() >= 1, c.effectiveWorkingSets(), 1,
                    c.effectiveWorkingSets() >= 1 ? "OK" : "NO_EFFECTIVE_SET", basis, List.of());
            case WEEKLY -> new SufficiencyAssessment(task, "ALL",
                    c.effectiveSessions() >= 1, c.effectiveSessions(), 1,
                    c.effectiveSessions() >= 1 ? "OK" : "NO_EFFECTIVE_SESSION", basis, List.of());
            case SUGGESTION -> new SufficiencyAssessment(task, "ALL",
                    c.effectiveSessions() >= 1, c.effectiveSessions(), 1,
                    c.effectiveSessions() >= 1 ? "OK" : "NO_EFFECTIVE_SESSION", basis, List.of());
            case EXERCISE_PROGRESS -> new SufficiencyAssessment(task, "ALL", false, 0, 2,
                    "USE_FOR_EXERCISE", basis, List.of());
        };
    }

    /** 动作级判断：至少 2 次有效训练、2 个有效组、2 个不同日期。 */
    public static SufficiencyAssessment forExercise(AnalysisDataset dataset, String exerciseName,
                                                     AnalysisTask task) {
        List<AnalysisDataset.SetInfo> sets = new ArrayList<>();
        Set<String> sessions = new LinkedHashSet<>();
        Set<java.time.LocalDate> days = new LinkedHashSet<>();
        if (dataset != null && exerciseName != null) {
            for (AnalysisDataset.SetInfo set : dataset.sets()) {
                if (set.effective() && exerciseName.equals(set.exerciseName())) {
                    sets.add(set);
                    sessions.add(set.sessionId());
                    days.add(set.date());
                }
            }
        }
        boolean sufficient = sessions.size() >= 2 && sets.size() >= 2 && days.size() >= 2;
        String basis = "effectiveSessions=" + sessions.size() + ", effectiveSets=" + sets.size()
                + ", distinctDays=" + days.size();
        List<EvidenceRef> evidence = sets.stream().limit(50)
                .map(set -> EvidenceRef.set(set.id(), set.date(), set.exerciseName())).toList();
        return new SufficiencyAssessment(task == null ? AnalysisTask.EXERCISE_PROGRESS : task,
                exerciseName == null ? "ALL" : exerciseName, sufficient, sessions.size(), 2,
                sufficient ? "OK" : "EXERCISE_SAMPLE_GATE", basis, evidence);
    }

    private static String basis(AnalysisDataset.Counts c, int historyDays, int planExercises) {
        return "effectiveSessions=" + c.effectiveSessions()
                + ", effectiveSets=" + c.effectiveWorkingSets()
                + ", distinctDays=" + c.distinctTrainingDays()
                + ", historyDays=" + historyDays
                + ", planExercises=" + planExercises
                + ", skipped=" + c.skippedSets()
                + ", pending=" + c.pendingSets()
                + ", warmup=" + c.warmupSets();
    }
}
