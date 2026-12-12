package intelligence.nutrition;

import intelligence.JsonText;

import java.time.LocalDate;

/**
 * 一条历史决策结果（来自建议/提案闭环的只读投影，不写库）。
 *
 * @param date    决策日期
 * @param type    决策类型（例如 PROGRESSION / RECOVERY / NUTRITION）
 * @param status  处理状态
 * @param summary 摘要（人类可读，供审计）
 */
public record DecisionRecord(LocalDate date, String type, DecisionStatus status, String summary) {

    public DecisionRecord {
        if (date == null) {
            throw new IllegalArgumentException("决策日期不能为空");
        }
        if (status == null) {
            throw new IllegalArgumentException("决策状态不能为空");
        }
        type = type == null || type.isBlank() ? "UNKNOWN" : type.trim();
        summary = summary == null ? "" : summary.trim();
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .string("date", date.toString())
                .string("type", type)
                .string("status", status.name())
                .string("summary", summary)
                .build();
    }
}
