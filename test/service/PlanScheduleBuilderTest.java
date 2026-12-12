package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PlanScheduleBuilderTest {

    @Test
    @DisplayName("按已有计划排日程，不新增动作")
    void schedulesExistingExercisesOnly() {
        TrainingPlan plan = new TrainingPlan("我的计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        TrainingSet work = new TrainingSet(80, 5);
        work.setRpe(8.0);
        plan.setPlannedSets("卧推", List.of(work));

        List<PlannedWorkoutStore.PlannedWorkout> schedule =
                PlanScheduleBuilder.fromPlan(plan, 2, LocalDate.of(2026, 11, 11));

        assertEquals(2, schedule.size());
        assertEquals("卧推", schedule.get(0).exercises().get(0).name());
        assertEquals(80, schedule.get(0).exercises().get(0).weight(), 1e-9);
        assertEquals(5, schedule.get(0).exercises().get(0).reps());
        assertEquals("深蹲", schedule.get(1).exercises().get(0).name());
        assertEquals(2, plan.getExercises().size());
    }

    @Test
    @DisplayName("AI 日程里不在计划中的动作会被丢掉")
    void dropsUnknownExercises() {
        TrainingPlan plan = new TrainingPlan("我的计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        PlannedWorkoutStore.PlannedWorkout incoming = new PlannedWorkoutStore.PlannedWorkout(
                LocalDate.of(2026, 11, 12),
                "",
                "push",
                List.of(
                        new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8, 60),
                        new PlannedWorkoutStore.PlannedExercise("深蹲", 3, 8, 8, 100)));

        List<PlannedWorkoutStore.PlannedWorkout> kept =
                PlanScheduleBuilder.keepKnownExercises(plan, List.of(incoming));

        assertEquals(1, kept.size());
        assertEquals(1, kept.get(0).exercises().size());
        assertEquals("卧推", kept.get(0).exercises().get(0).name());
        assertTrue(plan.getExerciseByName("深蹲") == null);
    }

    @Test
    @DisplayName("上下文带上用户保存的组数据")
    void contextIncludesPlannedSets() {
        TrainingPlan plan = new TrainingPlan("我的计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        TrainingSet set = new TrainingSet(60, 8);
        set.setRpe(8.0);
        set.setRestSeconds(90);
        plan.setPlannedSets("卧推", List.of(set));

        String text = PlanContextFormatter.formatExercises(plan);
        assertTrue(text.contains("卧推"));
        assertTrue(text.contains("60kgx8"));
        assertTrue(text.contains("RPE8"));
        assertTrue(text.contains("休息90秒"));
    }
}
