package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import model.Exercise;
import model.ExerciseType;
import model.InjuryRiskLevel;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 受伤风险口径回归测试。
 *
 * <p>旧实现把“28 天”与“28 个会话”比较，且 ACWR 按会话窗口而非日历天；
 * 数据不足时只会返回 LOW/MEDIUM。这里的用例锁定：按日历天取窗、高风险可达、
 * 负荷突增能被 ACWR 捕捉。
 */
class InjuryRiskAnalyzerTest {

    private final InjuryRiskAnalyzer analyzer = new InjuryRiskAnalyzer(
            new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator());

    private static TrainingPlan plan() {
        return new TrainingPlan("风险测试计划");
    }

    private static Exercise exercise(TrainingPlan plan) {
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        return squat;
    }

    private static void addSession(TrainingPlan plan, Exercise exercise, LocalDate date,
                                   int weight, int reps, int sets, double rpe) {
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(exercise, weight, reps, sets, rpe, 0));
        plan.addSession(session);
    }

    @Test
    @DisplayName("空计划：历史不足")
    void emptyPlanHasNoHistory() {
        TrainingPlan plan = new TrainingPlan("空计划");
        assertFalse(analyzer.hasSufficientHistory(plan));
        assertEquals(InjuryRiskLevel.LOW, analyzer.analyzeRisk(plan));
    }

    @Test
    @DisplayName("28 个会话压缩在 10 天内 → 历史跨度不足 28 天")
    void manySessionsInShortPeriodIsInsufficient() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < 28; i++) {
            addSession(plan, squat, start.plusDays(i % 10), 100, 5, 3, 8);
        }
        assertFalse(analyzer.hasSufficientHistory(plan), "会话数不等于天数，跨度只有 10 天");
    }

    @Test
    @DisplayName("跨度达到 28 个日历天 → 历史充足")
    void calendarSpanIsSufficient() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        addSession(plan, squat, LocalDate.of(2026, 1, 1), 100, 5, 3, 8);
        addSession(plan, squat, LocalDate.of(2026, 1, 28), 100, 5, 3, 8);
        assertTrue(analyzer.hasSufficientHistory(plan));
    }

    @Test
    @DisplayName("20 次连续高强度训练不能固定返回低风险")
    void highIntensitySessionsAreNotAlwaysLowRisk() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < 20; i++) {
            addSession(plan, squat, start.plusWeeks(i), 100, 5, 3, 10);
        }
        assertTrue(analyzer.hasSufficientHistory(plan));
        assertNotEquals(InjuryRiskLevel.LOW, analyzer.analyzeRisk(plan),
                "连续高强度训练应至少判为中风险");
    }

    @Test
    @DisplayName("近 7 天负荷突增 → ACWR 升高并判高风险")
    void acuteLoadSpikeRaisesACWR() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        LocalDate start = LocalDate.of(2026, 1, 1);
        // 前 6 周：每周一次低负荷
        for (int week = 0; week < 6; week++) {
            addSession(plan, squat, start.plusWeeks(week), 50, 5, 3, 8);
        }
        // 最近 7 天：3 次高负荷 + 1 次低负荷
        LocalDate spikeStart = start.plusWeeks(7);
        addSession(plan, squat, spikeStart, 100, 5, 3, 10);
        addSession(plan, squat, spikeStart.plusDays(2), 100, 5, 3, 10);
        addSession(plan, squat, spikeStart.plusDays(4), 100, 5, 3, 10);

        double acwr = analyzer.calculateACWR(plan);
        assertTrue(acwr > 1.5, "近 7 天负荷翻倍时 ACWR 应 > 1.5，实际 " + acwr);
        assertEquals(InjuryRiskLevel.HIGH, analyzer.analyzeRisk(plan),
                "持续重负荷 + 负荷突增应判高风险");
    }

    @Test
    @DisplayName("历史不足时简化分析仍可给出非低风险（高风险不被吞掉）")
    void limitedDataCanReturnNonLowRisk() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < 6; i++) {
            addSession(plan, squat, start.plusDays(i), 100, 5, 3, 10);
        }
        assertFalse(analyzer.hasSufficientHistory(plan));
        assertNotEquals(InjuryRiskLevel.LOW, analyzer.analyzeRisk(plan));
    }

    @Test
    @DisplayName("平稳训练且历史充足 → 低风险")
    void steadyTrainingIsLowRisk() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int week = 0; week < 10; week++) {
            addSession(plan, squat, start.plusWeeks(week), 60, 8, 2, 6);
        }
        assertTrue(analyzer.hasSufficientHistory(plan));
        assertEquals(InjuryRiskLevel.LOW, analyzer.analyzeRisk(plan));
    }
}
