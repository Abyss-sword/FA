package ui.anatomy;

import java.util.Objects;

/**
 * 人体肌群图的一条图例。
 *
 * <p>图例是数据契约的一部分：调用方可以完全替换默认图例（例如来自分析服务的口径说明），
 * 视图只负责把它渲染成“色块 + 文案 + 提示”。
 *
 * <p>{@code level >= 0} 的条目对应量级色块（0 = 无数据灰色，1–4 = 记录量级）；
 * {@code level == -1} 表示非量级的标记条目（计划中 / 近期训练 / 动作目标），
 * 视图会给色块附加对应样式类（虚线、斜线等），避免颜色是唯一状态信号。
 * @param id 稳定条目 id（如 {@code no-data}、{@code level-2}、{@code planned}）
 * @param label 图例文案（由调用方/文案层提供，支持中英文）
 * @param description 图例说明（作为提示与无障碍文本）
 * @param level 量级 0–4；-1 表示非量级标记
 * @param noData 是否表示“无数据”
 * @param planned 是否表示“计划中（未完成）”
 * @param recent 是否表示“近期训练”
 * @param target 是否表示“动作目标”
 */
public record LegendEntry(
        String id,
        String label,
        String description,
        int level,
        boolean noData,
        boolean planned,
        boolean recent,
        boolean target) {

    /** 校验必填字段与 level 取值范围。 */
    public LegendEntry {
        Objects.requireNonNull(id, "id 不能为空");
        Objects.requireNonNull(label, "label 不能为空");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id 不能为空白");
        }
        if (level < -1 || level > 4) {
            throw new IllegalArgumentException("level 只能是 -1（标记）或 0–4（量级）: " + level);
        }
        description = description == null ? "" : description;
    }

    /** 是否为量级色块（0–4）。 */
    public boolean isLevelEntry() {
        return level >= 0;
    }
}

