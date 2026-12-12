package domain.exercise;

import java.util.List;

import intelligence.TrackingType;
import model.MuscleGroup;

/**
 * 动作库领域记录（EX-01）：稳定 ID、双语名称、追踪类型、主/辅肌群、来源与许可。
 *
 * <p>纯领域模型：不依赖 JavaFX/SQL/Service。未知字段保持 null 或空列表，不伪造默认值。</p>
 *
 * <p>{@code aliases} 是随记录一起加载的别名快照（通常含规范名）；完整别名/来源/置信度
 * 通过 {@code storage.ExerciseStorage.aliases(exerciseId)} 读取。</p>
 *
 * @param exerciseId      稳定 UUID（内置与自定义动作分别使用确定性命名空间）
 * @param nameZh          中文规范名（内置动作必有；用户动作使用用户输入原文）
 * @param nameEn          英文规范名；未收录时为 null
 * @param aliases         别名快照（可空列表）
 * @param trackingType    追踪类型；无法判断时为 CUSTOM
 * @param equipment       器械；未知为 null
 * @param movementPattern 动作模式；无法判断为 null
 * @param primaryMuscles  主肌群（多对多）
 * @param secondaryMuscles 协同肌群（多对多，启发式标注在 exercise_muscle.attribution）
 * @param parentExerciseId 变式父动作 ID；无父级为 null
 * @param source          来源
 * @param license         资料来源与许可；未知为 null
 * @param customFlag      是否用户自定义动作
 * @param active          是否仍可在选择器中使用
 */
public record ExerciseRecord(
        String exerciseId,
        String nameZh,
        String nameEn,
        List<String> aliases,
        TrackingType trackingType,
        String equipment,
        MovementPattern movementPattern,
        List<MuscleGroup> primaryMuscles,
        List<MuscleGroup> secondaryMuscles,
        String parentExerciseId,
        ExerciseSource source,
        String license,
        boolean customFlag,
        boolean active) {

    public ExerciseRecord {
        if (exerciseId == null || exerciseId.isBlank()) {
            throw new IllegalArgumentException("exerciseId 不能为空");
        }
        if (nameZh == null || nameZh.isBlank()) {
            throw new IllegalArgumentException("nameZh 不能为空");
        }
        nameEn = nameEn == null || nameEn.isBlank() ? null : nameEn.trim();
        aliases = aliases == null ? List.of() : List.copyOf(aliases);
        trackingType = trackingType == null ? TrackingType.CUSTOM : trackingType;
        equipment = equipment == null || equipment.isBlank() ? null : equipment.trim();
        primaryMuscles = primaryMuscles == null ? List.of() : List.copyOf(primaryMuscles);
        secondaryMuscles = secondaryMuscles == null ? List.of() : List.copyOf(secondaryMuscles);
        parentExerciseId = parentExerciseId == null || parentExerciseId.isBlank()
                ? null : parentExerciseId;
        source = source == null ? ExerciseSource.USER : source;
        license = license == null || license.isBlank() ? null : license.trim();
    }

    /** 是否内置动作。 */
    public boolean builtin() {
        return source == ExerciseSource.BUILTIN;
    }

    /** 主肌群是否包含指定肌群。 */
    public boolean hasPrimaryMuscle(MuscleGroup muscleGroup) {
        return muscleGroup != null && primaryMuscles.contains(muscleGroup);
    }
}
