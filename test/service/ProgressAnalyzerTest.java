package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.time.LocalDate;
import java.util.List;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.ProgressLevel;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 进度判定口径回归测试。
 *
 * <p>旧实现用“效率比 = 强度 / 疲劳”判定，加重会导致疲劳上升、效率下降，
 * 于是“加重 10%”被判停滞，“减重+减次数”反而被判强劲进步。这里的用例锁定
 * “加重/加次数必须是进步，减重必须是退步或停滞，不能反向”。
 */
class ProgressAnalyzerTest {

    private final ProgressAnalyzer analyzer =
            new ProgressAnalyzer(new IntensityCalculator(), new FatigueEstimator());

    private static TrainingPlan plan() {
        return new TrainingPlan("测试计划");
    }

    private static Exercise exercise(TrainingPlan plan) {
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        return squat;
    }

    private static void addSession(TrainingPlan plan, Exercise exercise, LocalDate date,
                                   int weight, int reps, int sets) {
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(exercise, weight, reps, sets, 8, 0));
        plan.addSession(session);
    }

    @Test
    @DisplayName("加重 10%（次数不变）→ 不能判停滞，应为进步")
    void weightIncreaseIsProgress() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        addSession(plan, squat, LocalDate.of(2026, 1, 1), 100, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 1, 3), 100, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 1, 5), 110, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 1, 7), 110, 5, 3);

        ProgressLevel level = analyzer.analyzeProgress(plan);
        assertNotEquals(ProgressLevel.STAGNATION, level);
        assertNotEquals(ProgressLevel.REGRESSION, level);
        assertEquals(ProgressLevel.STRONG_PROGRESS, level);
    }

    @Test
    @DisplayName("同重量多做 2 次 → 不能判退步")
    void repIncreaseIsNotRegression() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        addSession(plan, squat, LocalDate.of(2026, 2, 1), 100, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 2, 3), 100, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 2, 5), 100, 7, 3);
        addSession(plan, squat, LocalDate.of(2026, 2, 7), 100, 7, 3);

        ProgressLevel level = analyzer.analyzeProgress(plan);
        assertNotEquals(ProgressLevel.REGRESSION, level);
        assertNotEquals(ProgressLevel.STAGNATION, level);
    }

    @Test
    @DisplayName("减重 10%（次数不变）→ 应判退步")
    void weightDecreaseIsRegression() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        addSession(plan, squat, LocalDate.of(2026, 3, 1), 110, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 3, 3), 110, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 3, 5), 100, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 3, 7), 100, 5, 3);

        assertEquals(ProgressLevel.REGRESSION, analyzer.analyzeProgress(plan));
    }

    @Test
    @DisplayName("重量/次数完全不变 → 停滞")
    void flatTrainingIsStagnation() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        for (int i = 0; i < 6; i++) {
            addSession(plan, squat, LocalDate.of(2026, 4, 1).plusDays(i * 2L), 100, 5, 3);
        }
        assertEquals(ProgressLevel.STAGNATION, analyzer.analyzeProgress(plan));
    }

    @Test
    @DisplayName("会话少于 2 次 → 停滞（数据不足）")
    void tooFewSessions() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        addSession(plan, squat, LocalDate.of(2026, 5, 1), 100, 5, 3);
        assertEquals(ProgressLevel.STAGNATION, analyzer.analyzeProgress(plan));
        assertEquals(ProgressLevel.STAGNATION, analyzer.analyzeProgress(null));
    }

    @Test
    @DisplayName("顺序两个阶段不重叠：前 7 次 100kg、后 7 次 110kg → 强劲进步")
    void nonOverlappingWindows() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        LocalDate start = LocalDate.of(2026, 6, 1);
        for (int i = 0; i < 7; i++) {
            addSession(plan, squat, start.plusDays(i * 2L), 100, 5, 3);
        }
        for (int i = 0; i < 7; i++) {
            addSession(plan, squat, start.plusDays(14 + i * 2L), 110, 5, 3);
        }
        assertEquals(ProgressLevel.STRONG_PROGRESS, analyzer.analyzeProgress(plan));
    }

    @Test
    @DisplayName("阶段强度变化按各动作 e1RM 相对变化平均")
    void strengthChangeCalculation() {
        TrainingPlan plan = plan();
        Exercise squat = exercise(plan);
        addSession(plan, squat, LocalDate.of(2026, 7, 1), 100, 5, 3);
        addSession(plan, squat, LocalDate.of(2026, 7, 3), 110, 5, 3);

        List<TrainingSession> sessions = plan.getSessions();
        double change = analyzer.calculateStrengthChange(
                sessions.subList(0, 1), sessions.subList(1, 2));
        assertEquals((110 * (1 + 5 / 30.0)) / (100 * (1 + 5 / 30.0)) - 1, change, 1e-9);
    }
}
