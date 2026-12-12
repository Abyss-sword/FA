package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ExerciseCatalogTest {

    @Test
    @DisplayName("背部按截图细分，选择器能读到动作且不写入计划")
    void backRegionsStayInThePickerCatalog() {
        TrainingPlan plan = new TrainingPlan("库");
        List<Exercise> shown = ExerciseCatalog.displayList(plan);

        Exercise seal = find(shown, "海豹杠铃划船");
        Exercise goat = find(shown, "山羊挺身");
        assertEquals(MuscleGroup.BACK, seal.getMuscleGroup());
        assertEquals("杠铃", ExerciseCatalog.equipmentOf(seal));
        assertEquals(ExerciseType.BODYWEIGHT, goat.getExerciseType());
        assertEquals("自重", ExerciseCatalog.equipmentOf(goat));
        assertEquals(List.of("back.lats", "back.teres", "back.rhomboids", "back.midlowertrap", "back.uppertrap", "back.erector"), ExerciseCatalog.regionKeys(MuscleGroup.BACK));
        assertTrue(ExerciseCatalog.matchesRegion(seal, MuscleGroup.BACK, "back.rhomboids"));
        assertFalse(ExerciseCatalog.matchesRegion(seal, MuscleGroup.BACK, "back.erector"));
        assertTrue(ExerciseCatalog.matchesRegion(goat, MuscleGroup.BACK, "back.erector"));
        assertTrue(plan.getExercises().isEmpty());
    }

    @Test
    @DisplayName("胸部细分仍按名称归入上胸或中下胸")
    void chestRegionsStayNameBased() {
        Exercise incline = new Exercise("上斜杠铃卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        Exercise flat = new Exercise("杠铃片夹胸", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        assertEquals(List.of("upper", "midlower"), ExerciseCatalog.regionKeys(MuscleGroup.CHEST));
        assertTrue(ExerciseCatalog.matchesRegion(incline, MuscleGroup.CHEST, "upper"));
        assertTrue(ExerciseCatalog.matchesRegion(flat, MuscleGroup.CHEST, "midlower"));
        assertTrue(ExerciseCatalog.matchesRegion(flat, MuscleGroup.CHEST, null));
    }

    private static Exercise find(List<Exercise> exercises, String name) {
        return exercises.stream().filter(exercise -> name.equals(exercise.getName())).findFirst().orElseThrow();
    }
}
