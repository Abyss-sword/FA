package intelligence.nutrition;

import java.time.LocalDate;

/**
 * 个人基线的单条样本（按指标维护时传入）。
 *
 * @param date     样本日期
 * @param value    样本值（必须有限；缺失样本不应加入）
 * @param sourceId 来源（如 weight:日期 / session:uuid / diet:日期）
 */
public record PersonalBaselineSample(LocalDate date, Double value, String sourceId) {

    public PersonalBaselineSample {
        if (date == null) {
            throw new IllegalArgumentException("基线样本日期不能为空");
        }
        if (value == null || !Double.isFinite(value)) {
            throw new IllegalArgumentException("基线样本值必须是有限数（缺失样本不要加入）");
        }
        sourceId = sourceId == null ? "" : sourceId.trim();
    }
}
