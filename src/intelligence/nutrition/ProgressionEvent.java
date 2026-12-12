package intelligence.nutrition;

import intelligence.JsonText;

import java.time.LocalDate;

/**
 * 进阶事件（周期复盘用）：可以是外部（ALG-02 决策）提供的，也可以由复盘从真实表现推导。
 *
 * <p>事件只描述观察到的变化，不推断因果（例如“e1RM 提升”不归因于某个计划改动）。</p>
 *
 * @param date         事件日期
 * @param exerciseName 动作名称
 * @param kind         事件类型（ADVANCE / HOLD / DECLINE / REVIEW）
 * @param description  人类可读说明（审计用）
 * @param origin       来源（PROVIDED / DERIVED）
 */
public record ProgressionEvent(LocalDate date, String exerciseName, String kind, String description,
                               String origin) {

    /** 进阶（提升）事件。 */
    public static final String KIND_ADVANCE = "ADVANCE";
    /** 维持事件。 */
    public static final String KIND_HOLD = "HOLD";
    /** 回落事件。 */
    public static final String KIND_DECLINE = "DECLINE";
    /** 需要人工复核的事件。 */
    public static final String KIND_REVIEW = "REVIEW";
    /** 外部提供的事件。 */
    public static final String ORIGIN_PROVIDED = "PROVIDED";
    /** 复盘推导的事件。 */
    public static final String ORIGIN_DERIVED = "DERIVED";

    public ProgressionEvent {
        if (date == null) {
            throw new IllegalArgumentException("进阶事件日期不能为空");
        }
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("进阶事件动作名称不能为空");
        }
        if (kind == null || kind.isBlank()) {
            throw new IllegalArgumentException("进阶事件类型不能为空");
        }
        origin = origin == null || origin.isBlank() ? ORIGIN_PROVIDED : origin.trim();
        exerciseName = exerciseName.trim();
        kind = kind.trim();
        description = description == null ? "" : description.trim();
    }

    /** 是否为提升事件。 */
    public boolean isAdvance() {
        return KIND_ADVANCE.equals(kind);
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .string("date", date.toString())
                .string("exerciseName", exerciseName)
                .string("kind", kind)
                .string("description", description)
                .string("origin", origin)
                .build();
    }
}
