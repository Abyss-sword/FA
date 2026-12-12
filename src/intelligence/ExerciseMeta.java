package intelligence;

import model.MuscleGroup;

import java.util.List;

/**
 * 动作元数据（EX-01 动作库的只读视图）：追踪类型、器械、主/次肌群。
 *
 * <p>器械为空串表示未知：比较时按“可比但不确定”处理，并由上层写 EQUIPMENT_UNKNOWN 标记。
 */
public record ExerciseMeta(TrackingType trackingType, String equipment,
                           List<MuscleGroup> primaryMuscles, List<MuscleGroup> secondaryMuscles) {

    public ExerciseMeta {
        trackingType = trackingType == null ? TrackingType.CUSTOM : trackingType;
        equipment = equipment == null ? "" : equipment.trim();
        primaryMuscles = primaryMuscles == null ? List.of() : List.copyOf(primaryMuscles);
        secondaryMuscles = secondaryMuscles == null ? List.of() : List.copyOf(secondaryMuscles);
    }

    /** 器械是否已知。 */
    public boolean equipmentKnown() {
        return !equipment.isEmpty();
    }

    /**
     * 是否与另一份元数据可比：追踪类型必须一致；器械未知时视为“可比但不确定”。
     */
    public boolean comparableWith(ExerciseMeta other) {
        if (other == null) {
            return false;
        }
        if (trackingType != other.trackingType) {
            return false;
        }
        if (equipment.isEmpty() || other.equipment.isEmpty()) {
            return true;
        }
        return equipment.equalsIgnoreCase(other.equipment);
    }

    /** 构造一个负重动作元数据。 */
    public static ExerciseMeta weighted(String equipment, MuscleGroup primary) {
        return new ExerciseMeta(TrackingType.WEIGHT_REPS, equipment,
                primary == null ? List.of() : List.of(primary), List.of());
    }

    /** 构造一个自重动作元数据。 */
    public static ExerciseMeta bodyweight(MuscleGroup primary) {
        return new ExerciseMeta(TrackingType.BODYWEIGHT_REPS, "",
                primary == null ? List.of() : List.of(primary), List.of());
    }
}
