package intelligence;

import model.Exercise;
import model.TrainingPlan;
import service.ExerciseCatalog;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 默认动作元数据实现：用现有 {@link ExerciseCatalog} 与 {@link Exercise} 兜底。
 *
 * <p>映射规则：WEIGHTED → WEIGHT_REPS、BODYWEIGHT → BODYWEIGHT_REPS；
 * 主肌群取 {@link Exercise#getMuscleGroup()}，器械取目录中的器械名（“其他”按未知处理），次肌群为空。
 * 待 EX-01 落地后由数据库实现替换，本类仍可作为离线/测试兜底。
 */
public final class CatalogExerciseMetaPort implements ExerciseMetaPort {

    private final Map<String, Exercise> exercises;

    public CatalogExerciseMetaPort(Collection<Exercise> catalog) {
        Map<String, Exercise> byName = new LinkedHashMap<>();
        if (catalog != null) {
            for (Exercise exercise : catalog) {
                if (exercise != null && exercise.getName() != null && !byName.containsKey(exercise.getName())) {
                    byName.put(exercise.getName(), exercise);
                }
            }
        }
        this.exercises = Map.copyOf(byName);
    }

    /** 用某个计划 + 内置目录构造（计划里的自定义动作优先于名称匹配）。 */
    public static CatalogExerciseMetaPort ofPlan(TrainingPlan plan) {
        return new CatalogExerciseMetaPort(ExerciseCatalog.displayList(plan));
    }

    /** 内置动作库的单例兜底实现。 */
    public static CatalogExerciseMetaPort builtIn() {
        return Holder.INSTANCE;
    }

    @Override
    public Optional<ExerciseMeta> find(String exerciseName) {
        if (exerciseName == null || exerciseName.isBlank()) {
            return Optional.empty();
        }
        Exercise exercise = exercises.get(exerciseName.trim());
        if (exercise == null) {
            return Optional.empty();
        }
        TrackingType tracking = exercise.isWeighted() ? TrackingType.WEIGHT_REPS : TrackingType.BODYWEIGHT_REPS;
        String equipment = normalizeEquipment(ExerciseCatalog.equipmentOf(exercise));
        return Optional.of(new ExerciseMeta(tracking, equipment, List.of(exercise.getMuscleGroup()), List.of()));
    }

    /** 目录里的“其他”等占位器械视为未知，让上层显式输出 EQUIPMENT_UNKNOWN。 */
    public static String normalizeEquipment(String equipment) {
        if (equipment == null) {
            return "";
        }
        String trimmed = equipment.trim();
        if (trimmed.isEmpty() || "其他".equals(trimmed)
                || "unknown".equalsIgnoreCase(trimmed) || "other".equalsIgnoreCase(trimmed)) {
            return "";
        }
        return trimmed;
    }

    private static final class Holder {
        private static final CatalogExerciseMetaPort INSTANCE =
                new CatalogExerciseMetaPort(ExerciseCatalog.displayList(new TrainingPlan("内置动作库")));
    }
}
