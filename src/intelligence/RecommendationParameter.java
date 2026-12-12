package intelligence;

import util.SimpleJson;

import java.util.Map;

/**
 * 专业建议的具体参数与允许调整范围（P0-1）。
 *
 * <p>建议不能只说“加重”，必须绑定运动、当前重量、建议重量、允许范围与单位；
 * 提案校验会回读这里，越界/动作不符直接拒绝。</p>
 */
public record RecommendationParameter(String exerciseName, double fromWeightKg,
                                      Double targetWeightKg, Double minWeightKg,
                                      Double maxWeightKg, String unit, String source) {

    public RecommendationParameter {
        exerciseName = exerciseName == null ? "" : exerciseName.trim();
        if (exerciseName.isBlank()) {
            throw new IllegalArgumentException("建议动作不能为空");
        }
        if (!Double.isFinite(fromWeightKg) || fromWeightKg < 0) {
            throw new IllegalArgumentException("建议当前重量必须是非负有限数");
        }
        targetWeightKg = normalize(targetWeightKg);
        minWeightKg = normalize(minWeightKg);
        maxWeightKg = normalize(maxWeightKg);
        if (targetWeightKg == null) {
            throw new IllegalArgumentException("建议目标重量不能为空");
        }
        if (minWeightKg == null) minWeightKg = targetWeightKg;
        if (maxWeightKg == null) maxWeightKg = targetWeightKg;
        if (minWeightKg > maxWeightKg) {
            throw new IllegalArgumentException("允许范围下限不能大于上限");
        }
        if (targetWeightKg < minWeightKg - 1e-9 || targetWeightKg > maxWeightKg + 1e-9) {
            throw new IllegalArgumentException("建议目标重量必须落在允许范围内");
        }
        unit = unit == null || unit.isBlank() ? "kg" : unit.trim();
        source = source == null ? "" : source.trim();
    }

    /** 由引擎建议生成带方向的允许范围：加重时下限不低当前重量，减重时上限不高于当前重量。 */
    public static RecommendationParameter forLoad(String exerciseName, double fromWeightKg,
                                                  double targetWeightKg, double stepKg) {
        double step = Double.isFinite(stepKg) && stepKg > 0 ? stepKg : 2.5;
        double from = round(fromWeightKg);
        // 只取器械最小增量的整数倍；推荐值作为上限，一个增量下调作为受约束备选，不加无依据的上浮。
        double rawUnits = (targetWeightKg - from) / step;
        double units = targetWeightKg >= from ? Math.floor(rawUnits + 1e-9)
                : Math.ceil(rawUnits - 1e-9);
        double target = round(from + units * step);
        if (Math.abs(target - from) < 1e-9) {
            // 器械增量取整后没有合法变化时保持当前重量，交给上层按无建议处理；
            // 不能为了“有变化”强行加一个未获引擎认可的最小增量。
            target = from;
        }
        double min;
        double max;
        if (target >= from) {
            min = round(Math.max(0, target - step));
            max = round(target);
        } else {
            min = round(target);
            max = round(Math.min(from, target + step));
        }
        return new RecommendationParameter(exerciseName, from, target, min, max, "kg",
                "PROGRESSION_ENGINE");
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    public boolean contains(double weightKg) {
        return weightKg >= minWeightKg - 1e-9 && weightKg <= maxWeightKg + 1e-9;
    }

    public String toJson() {
        return JsonText.object()
                .string("exerciseName", exerciseName)
                .number("fromWeightKg", fromWeightKg)
                .number("targetWeightKg", targetWeightKg)
                .number("minWeightKg", minWeightKg)
                .number("maxWeightKg", maxWeightKg)
                .string("unit", unit)
                .string("source", source)
                .build();
    }

    public static RecommendationParameter fromJson(String json) {
        if (json == null || json.isBlank() || "null".equals(json.trim())) return null;
        return fromMap(SimpleJson.asObject(SimpleJson.parse(json)));
    }

    public static RecommendationParameter fromMap(Map<String, Object> map) {
        if (map == null) return null;
        return new RecommendationParameter(
                SimpleJson.string(map, "exerciseName"),
                SimpleJson.number(map, "fromWeightKg", 0),
                nullableDouble(map, "targetWeightKg"),
                nullableDouble(map, "minWeightKg"),
                nullableDouble(map, "maxWeightKg"),
                SimpleJson.string(map, "unit"),
                SimpleJson.string(map, "source"));
    }

    private static Double nullableDouble(Map<String, Object> map, String key) {
        Object raw = map.get(key);
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            return Double.isFinite(value) ? value : null;
        }
        return null;
    }

    private static Double normalize(Double value) {
        return value == null || !Double.isFinite(value) || value < 0 ? null : value;
    }
}
