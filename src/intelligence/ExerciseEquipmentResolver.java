package intelligence;

import storage.ExerciseStorage;

import java.util.Locale;

/**
 * 动作器械/最小增量的真实数据源：读取动作库的 equipment 字段，并给出保守的最小负荷增量。
 *
 * <p>动作库缺失/未知器械时返回 null，不猜器械；调用方仍使用默认步长。</p>
 */
public final class ExerciseEquipmentResolver {

    public record EquipmentProfile(String equipment, Double minimumIncrementKg, String source) {
        public static EquipmentProfile empty() {
            return new EquipmentProfile(null, null, "NO_EXERCISE_META");
        }
    }

    private ExerciseEquipmentResolver() {
    }

    public static EquipmentProfile resolve(String exerciseName) {
        if (exerciseName == null || exerciseName.isBlank()) {
            return EquipmentProfile.empty();
        }
        try {
            return new ExerciseStorage().findByName(exerciseName)
                    .map(record -> new EquipmentProfile(record.equipment(),
                            minimumIncrement(record.equipment()), "EXERCISE_LIBRARY"))
                    .orElseGet(EquipmentProfile::empty);
        } catch (RuntimeException unavailable) {
            return new EquipmentProfile(null, null, "EXERCISE_LIBRARY_UNAVAILABLE");
        }
    }

    /** 器械最小增量；未知返回 null，不按动作类型猜。 */
    public static Double minimumIncrement(String equipment) {
        if (equipment == null || equipment.isBlank()) {
            return null;
        }
        String text = equipment.toLowerCase(Locale.ROOT);
        if (text.contains("杠铃") || text.contains("barbell")) {
            return 2.5;
        }
        if (text.contains("哑铃") || text.contains("dumbbell")) {
            return 2.5;
        }
        if (text.contains("壶铃") || text.contains("kettlebell")) {
            return 4.0;
        }
        if (text.contains("器械") || text.contains("machine") || text.contains("cable")
                || text.contains("绳索") || text.contains("史密斯") || text.contains("smitch")) {
            return 5.0;
        }
        return null;
    }
}
