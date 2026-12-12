package intelligence.nutrition;

import intelligence.JsonText;
import intelligence.Metric;

import java.time.Instant;
import java.util.List;

/**
 * 单个指标的个人基线（ALG-05）：窗口内中位数/四分位分布 + 样本数 + 覆盖周数 + 充分度 + 版本/来源。
 *
 * <p>基线是可查询的结构化历史统计量，不是黑盒模型；随真实数据重建/删除/纠错。
 * 样本不足时 metric.value 为 null，并以 qualityFlags 显式标记。</p>
 *
 * @param metricId    指标 ID（见 PersonalBaselineService.METRIC_*）
 * @param unit        单位
 * @param windowWeeks 统计窗口（周）
 * @param metric      指标信封（value=中位数，null 表示不足）
 * @param p25         25 分位（可空）
 * @param p75         75 分位（可空）
 * @param sampleCount 窗口内样本数
 * @param weeksCovered 窗口内覆盖的周数
 * @param method      方法标识（窗口中位数 + IQR）
 * @param rebuiltAt   重建时间
 * @param sourceIds   来源 ID
 */
public record PersonalBaseline(String metricId, String unit, int windowWeeks, Metric metric,
                               Double p25, Double p75, int sampleCount, int weeksCovered,
                               String method, Instant rebuiltAt, List<String> sourceIds) {

    public PersonalBaseline {
        if (metricId == null || metricId.isBlank()) {
            throw new IllegalArgumentException("基线指标 ID 不能为空");
        }
        if (metric == null) {
            throw new IllegalArgumentException("基线必须包含 Metric 信封");
        }
        if (windowWeeks < 1) {
            throw new IllegalArgumentException("基线窗口必须 >= 1 周");
        }
        if (sampleCount < 0 || weeksCovered < 0) {
            throw new IllegalArgumentException("样本数/覆盖周数不能为负数");
        }
        if (rebuiltAt == null) {
            throw new IllegalArgumentException("基线重建时间不能为空");
        }
        unit = unit == null ? "" : unit.trim();
        method = method == null || method.isBlank() ? "WINDOWED_MEDIAN_IQR" : method.trim();
        sourceIds = sourceIds == null ? List.of() : List.copyOf(sourceIds);
    }

    /** 是否样本充足到可展示中位数。 */
    public boolean isSufficient() {
        return metric.value() != null;
    }

    /** 中位数（不足时为 null）。 */
    public Double median() {
        return metric.value();
    }

    /** 序列化为 JSON（字段顺序固定；不可用值输出 null，不写 0）。 */
    public String toJson() {
        return JsonText.object()
                .string("metricId", metricId)
                .string("unit", unit)
                .number("windowWeeks", windowWeeks)
                .field("metric", metric.toJson())
                .number("p25", p25)
                .number("p75", p75)
                .number("sampleCount", sampleCount)
                .number("weeksCovered", weeksCovered)
                .string("method", method)
                .string("rebuiltAt", rebuiltAt.toString())
                .strings("sourceIds", sourceIds)
                .build();
    }
}
