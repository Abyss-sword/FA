package ui.today;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;
import service.PlannedWorkoutStore;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M1-08 回归：今日页主行动唯一、完成度正确、建议有界且数据不足显式标记。 */
class TodayStatusResolverTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 29); // 周日

    private static TrainingPlan planWithSessions(LocalDate... dates) {
        TrainingPlan plan = new TrainingPlan("测试计划");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        for (LocalDate date : dates) {
            TrainingSession session = new TrainingSession(date);
            session.addRecord(new TrainingRecord(bench, List.of(new TrainingSet(60, 10)), 8, 0));
            plan.addSession(session);
        }
        return plan;
    }

    private static PlannedWorkoutStore.PlannedWorkout workout(LocalDate date, int sets) {
        return new PlannedWorkoutStore.PlannedWorkout(date, "推力", "push",
                List.of(new PlannedWorkoutStore.PlannedExercise("卧推", sets, 8, 60, 8)));
    }

    @Test
    void emptyHistoryPointsToCreatePlanAndFlagsInsufficientData() {
        TodayStatusResolver.Status status = TodayStatusResolver.resolve(
                planWithSessions(), TODAY, false, 0, List.of());
        assertEquals(TodayStatusResolver.PrimaryAction.CREATE_PLAN, status.primaryAction());
        assertFalse(status.hasDraft());
        assertEquals(0, status.totalSessions());
        assertTrue(status.daysSinceLastTraining() == null);
        assertTrue(status.suggestions().stream().anyMatch(s -> s.kind() == TodayStatusResolver.SuggestionKind.NEED_MORE_DATA && s.insufficientData()));
    }

    @Test
    void draftWinsAsPrimaryAction() {
        TodayStatusResolver.Status status = TodayStatusResolver.resolve(
                planWithSessions(TODAY.minusDays(1)), TODAY, true, 5, List.of(workout(TODAY, 9)));
        assertEquals(TodayStatusResolver.PrimaryAction.CONTINUE_DRAFT, status.primaryAction());
        assertTrue(status.hasDraft());
        assertEquals(5, status.draftSetCount());
    }

    @Test
    void plannedTodayBeatsFreeStart() {
        TodayStatusResolver.Status status = TodayStatusResolver.resolve(
                planWithSessions(TODAY.minusDays(2)), TODAY, false, 0, List.of(workout(TODAY, 9)));
        assertEquals(TodayStatusResolver.PrimaryAction.START_PLANNED, status.primaryAction());
        assertTrue(status.plannedToday());
        assertEquals(9, status.plannedSetsToday());
        assertEquals("push", status.plannedFocus());
    }

    @Test
    void weekProgressAndSuggestionsAreComputedAndCapped() {
        TrainingPlan plan = planWithSessions(TODAY.minusDays(6), TODAY.minusDays(3), TODAY);
        TodayStatusResolver.Status status = TodayStatusResolver.resolve(
                plan, TODAY, false, 0,
                List.of(workout(TODAY.minusDays(6), 9), workout(TODAY.minusDays(4), 9)));
        assertEquals(3, status.weekTrained());
        assertEquals(2, status.weekPlanned());
        assertEquals(1.0, status.weekProgress(), 0.0001);
        assertTrue(status.suggestions().size() <= 3);
        assertTrue(status.suggestions().stream().anyMatch(s -> s.kind() == TodayStatusResolver.SuggestionKind.WEEK_GOAL_MET));
        assertEquals(TodayStatusResolver.PrimaryAction.START_FREE, status.primaryAction());
    }

    @Test
    void longBreakSuggestionAndDaysSinceLastTraining() {
        TrainingPlan plan = planWithSessions(TODAY.minusDays(10), TODAY.minusDays(9), TODAY.minusDays(8));
        TodayStatusResolver.Status status = TodayStatusResolver.resolve(plan, TODAY, false, 0, List.of());
        assertEquals(8, status.daysSinceLastTraining(), "最近一次是 TODAY-8");
        assertTrue(status.suggestions().stream().anyMatch(s -> s.kind() == TodayStatusResolver.SuggestionKind.LONG_BREAK
                ));
    }

    @Test
    void weekNotStartedWhenPlannedButUntrained() {
        TodayStatusResolver.Status status = TodayStatusResolver.resolve(
                planWithSessions(TODAY.minusDays(20)), TODAY, false, 0, List.of(workout(TODAY.minusDays(1), 6)));
        assertTrue(status.suggestions().stream().anyMatch(s -> s.kind() == TodayStatusResolver.SuggestionKind.WEEK_NOT_STARTED));
    }
}