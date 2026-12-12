package intelligence;

import util.SimpleJson;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 指标信封（ALG-01~03 公共输出）：值 + 口径 + 样本量 + 完整度 + 质量标记 + 版本 + 来源。
 *
 * <p>约定：value 为 null 表示“不可计算/数据不足”，绝不写 0 冒充；此时 dataCompleteness 必须是
 * INSUFFICIENT（或 PARTIAL 且有明确说明），调用方必须同时读取 qualityFlags 才能展示。
 */
public record Metric(String metricId, Double value, String unit, MetricWindow window, int sampleCount,
                     DataCompleteness dataCompleteness, Set<String> qualityFlags,
                     String algorithmVersion, List<String> sourceIds) {

    public Metric {
        if (metricId == null || metricId.isBlank()) {
            throw new IllegalArgumentException("metricId 不能为空");
        }
        metricId = metricId.trim();
        value = value == null || !Double.isFinite(value) ? null : value;
        unit = unit == null ? "" : unit.trim();
        sampleCount = Math.max(0, sampleCount);
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        qualityFlags = qualityFlags == null || qualityFlags.isEmpty()
                ? Set.of()
                : Collections.unmodifiableSet(new TreeSet<>(qualityFlags));
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? AlgorithmVersion.CURRENT : algorithmVersion.trim();
        sourceIds = sourceIds == null ? List.of() : List.copyOf(sourceIds);
    }

    /** 便捷构造：使用当前算法版本、无来源 id。 */
    public static Metric of(String metricId, Double value, String unit, MetricWindow window,
                            int sampleCount, DataCompleteness completeness, Set<String> flags) {
        return new Metric(metricId, value, unit, window, sampleCount, completeness, flags,
                AlgorithmVersion.CURRENT, List.of());
    }

    /** 便捷构造：含来源 id（会话/记录/日期）。 */
    public static Metric of(String metricId, Double value, String unit, MetricWindow window,
                            int sampleCount, DataCompleteness completeness, Set<String> flags,
                            List<String> sourceIds) {
        return new Metric(metricId, value, unit, window, sampleCount, completeness, flags,
                AlgorithmVersion.CURRENT, sourceIds);
    }

    /** 不可计算指标：value=null、完整度 INSUFFICIENT。 */
    public static Metric insufficient(String metricId, String unit, MetricWindow window, Set<String> flags) {
        return new Metric(metricId, null, unit, window, 0, DataCompleteness.INSUFFICIENT, flags,
                AlgorithmVersion.CURRENT, List.of());
    }

    /** 是否有可展示的数值。 */
    public boolean isAvailable() {
        return value != null;
    }

    /** 复制并替换来源 id（聚合时逐层追加证据）。 */
    public Metric withSourceIds(List<String> newSourceIds) {
        return new Metric(metricId, value, unit, window, sampleCount, dataCompleteness, qualityFlags,
                algorithmVersion, newSourceIds);
    }

    /** 复制并替换质量标记。 */
    public Metric withQualityFlags(Set<String> newFlags) {
        return new Metric(metricId, value, unit, window, sampleCount, dataCompleteness, newFlags,
                algorithmVersion, sourceIds);
    }

    /** 序列化为 JSON（字段顺序固定，便于审计与测试）。 */
    public String toJson() {
        return JsonText.object()
                .string("metricId", metricId)
                .number("value", value)
                .string("unit", unit)
                .field("window", window == null ? "null" : window.toJson())
                .number("sampleCount", sampleCount)
                .string("dataCompleteness", dataCompleteness.name())
                .strings("qualityFlags", qualityFlags)
                .string("algorithmVersion", algorithmVersion)
                .strings("sourceIds", sourceIds)
                .build();
    }

    /** 从 JSON 还原（解析走 util.SimpleJson）；字段缺失时按“不可计算”保守处理。 */
    public static Metric fromJson(String json) {
        Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(json));
        String metricId = SimpleJson.string(map, "metricId");
        if (metricId == null || metricId.isBlank()) {
            throw new IllegalArgumentException("JSON 缺少 metricId");
        }
        DataCompleteness completeness;
        String rawCompleteness = SimpleJson.string(map, "dataCompleteness");
        try {
            completeness = rawCompleteness == null || rawCompleteness.isBlank()
                    ? DataCompleteness.INSUFFICIENT : DataCompleteness.valueOf(rawCompleteness);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知 dataCompleteness: " + rawCompleteness);
        }
        return new Metric(metricId,
                readDouble(map.get("value")),
                SimpleJson.string(map, "unit"),
                MetricWindow.fromJson(map.get("window")),
                (int) Math.round(SimpleJson.number(map, "sampleCount", 0)),
                completeness,
                readStrings(map.get("qualityFlags")),
                SimpleJson.string(map, "algorithmVersion"),
                readStringList(map.get("sourceIds")));
    }

    private static Double readDouble(Object raw) {
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            return Double.isFinite(value) ? value : null;
        }
        if (raw instanceof String text) {
            try {
                double value = Double.parseDouble(text.trim());
                return Double.isFinite(value) ? value : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Set<String> readStrings(Object raw) {
        Set<String> result = new TreeSet<>();
        for (Object item : SimpleJson.asArray(raw)) {
            if (item != null && !String.valueOf(item).isBlank()) {
                result.add(String.valueOf(item));
            }
        }
        return result;
    }

    private static List<String> readStringList(Object raw) {
        List<String> result = new ArrayList<>();
        for (Object item : SimpleJson.asArray(raw)) {
            if (item != null) {
                result.add(String.valueOf(item));
            }
        }
        return result;
    }
}
