package intelligence.nutrition;

import intelligence.JsonText;

/**
 * 本周个人纪录事件：只与“窗口之前的真实历史”比较，没有历史基线不算 PR。
 *
 * @param exerciseName   动作名称
 * @param category       类别（WEIGHT / E1RM）
 * @param valueKg        本次值（kg）
 * @param previousBestKg 窗口前历史最好值（kg）
 * @param sourceId       来源（session:uuid 或 session:日期）
 */
public record PrEvent(String exerciseName, String category, double valueKg, Double previousBestKg,
                      String sourceId) {

    /** 重量 PR 类别。 */
    public static final String CATEGORY_WEIGHT = "WEIGHT";
    /** e1RM PR 类别。 */
    public static final String CATEGORY_E1RM = "E1RM";

    public PrEvent {
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("PR 动作名称不能为空");
        }
        if (!CATEGORY_WEIGHT.equals(category) && !CATEGORY_E1RM.equals(category)) {
            throw new IllegalArgumentException("未知 PR 类别: " + category);
        }
        if (!Double.isFinite(valueKg) || valueKg <= 0) {
            throw new IllegalArgumentException("PR 值必须是正的有限数");
        }
        if (previousBestKg != null && (!Double.isFinite(previousBestKg) || previousBestKg <= 0)) {
            throw new IllegalArgumentException("历史最好值必须是正的有限数或 null");
        }
        exerciseName = exerciseName.trim();
        sourceId = sourceId == null ? "" : sourceId.trim();
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .string("exerciseName", exerciseName)
                .string("category", category)
                .number("valueKg", valueKg)
                .number("previousBestKg", previousBestKg)
                .string("sourceId", sourceId)
                .build();
    }
}
