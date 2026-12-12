package domain.exercise;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

import intelligence.ExerciseMeta;
import intelligence.ExerciseMetaPort;

/**
 * 把 {@link ExerciseRecord}（多对多主/辅肌群 + trackingType）适配为 ALG 引擎使用的
 * {@link ExerciseMeta}；{@code ExerciseMetaPort.find(name)} 按名称查库。
 *
 * <p>这是 M2 EX-01 对 intelligence 包的正式实现；旧的
 * {@code CatalogExerciseMetaPort} 仅保留为内置目录兜底。</p>
 */
public final class ExerciseMetaAdapter implements ExerciseMetaPort {

    private final Function<String, Optional<ExerciseRecord>> lookup;

    public ExerciseMetaAdapter(Function<String, Optional<ExerciseRecord>> lookup) {
        this.lookup = lookup == null ? name -> Optional.empty() : lookup;
    }

    @Override
    public Optional<ExerciseMeta> find(String exerciseName) {
        if (exerciseName == null || exerciseName.isBlank()) {
            return Optional.empty();
        }
        return lookup.apply(exerciseName.trim()).map(ExerciseMetaAdapter::toMeta);
    }

    /** 由动作记录构造引擎元数据；器械“其他/unknown”按未知处理，避免伪造可比性。 */
    public static ExerciseMeta toMeta(ExerciseRecord record) {
        if (record == null) {
            return null;
        }
        List<model.MuscleGroup> primary = record.primaryMuscles();
        List<model.MuscleGroup> secondary = record.secondaryMuscles();
        return new ExerciseMeta(record.trackingType(), normalizeEquipment(record.equipment()),
                primary, secondary);
    }

    /** 目录里的“其他”等占位器械视为未知（空串），让上层显式输出 EQUIPMENT_UNKNOWN。 */
    public static String normalizeEquipment(String equipment) {
        if (equipment == null) {
            return "";
        }
        String trimmed = equipment.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || "其他".equals(trimmed) || "unknown".equals(lower)
                || "other".equals(lower)) {
            return "";
        }
        return trimmed;
    }
}
