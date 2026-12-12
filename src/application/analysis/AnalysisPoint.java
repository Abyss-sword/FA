package application.analysis;

import java.time.LocalDate;
import java.util.List;

/**
 * 分析序列上的一个数据点：值 + 口径 + 原始值 + 样本数 + 来源记录 id。
 *
 * <p>硬性约束：每个点必须至少有一个 {@code sourceIds}，保证“任意选定点能找到来源记录”；
 * 无法追溯到来源的聚合值不能作为点输出（应放进 {@link AnalysisSection} 并写明口径）。</p>
 *
 * <p>单位：{@code rawValue} / {@code unit} 始终是存储或计算口径（重量 kg、长度 cm、次数 reps、
 * 组数 sets、比值 ratio），界面上的 kg/lb、cm/in 换算属于展示层，不改变这里的数据；
 * {@code value} 是同一口径下按统一精度（2 位小数）呈现的值。缺失数据不发布会 value=0 的假点。</p>
 *
 * @param date        数据点日期（本地日历日，含）
 * @param value       展示值（与 rawValue 同口径，统一 2 位小数）
 * @param unit        单位/口径（kg、cm、%、sets、reps、ratio、RPE*min 等）
 * @param rawValue    原始值（测量值或计算结果，未经展示换算）
 * @param sampleCount 该点背后的有效样本数（>=1）
 * @param sourceIds   来源记录 id（如 session:uuid、body:2026-01-02、planned:uuid）
 */
public record AnalysisPoint(LocalDate date, double value, String unit, double rawValue,
                            int sampleCount, List<String> sourceIds) {

    public AnalysisPoint {
        if (date == null) {
            throw new IllegalArgumentException("分析点日期不能为空");
        }
        if (!Double.isFinite(value) || !Double.isFinite(rawValue)) {
            throw new IllegalArgumentException("分析点的值必须是有限数：" + date);
        }
        unit = unit == null ? "" : unit.trim();
        sampleCount = Math.max(1, sampleCount);
        if (sourceIds == null || sourceIds.isEmpty()) {
            throw new IllegalArgumentException("分析点必须可追溯来源（sourceIds 不能为空）：" + date);
        }
        for (String sourceId : sourceIds) {
            if (sourceId == null || sourceId.isBlank()) {
                throw new IllegalArgumentException("分析点的 sourceIds 不能含空白项：" + date);
            }
        }
        sourceIds = List.copyOf(sourceIds);
    }

    /** 单样本点：value 与 rawValue 相同。 */
    public static AnalysisPoint of(LocalDate date, double value, String unit, List<String> sourceIds) {
        return new AnalysisPoint(date, value, unit, value, 1, sourceIds);
    }

    /** 单样本点（可变参数来源）。 */
    public static AnalysisPoint of(LocalDate date, double value, String unit, String... sourceIds) {
        return of(date, value, unit, List.of(sourceIds));
    }

    /** 多样本聚合点。 */
    public static AnalysisPoint aggregate(LocalDate date, double value, String unit, double rawValue,
                                         int sampleCount, List<String> sourceIds) {
        return new AnalysisPoint(date, value, unit, rawValue, sampleCount, sourceIds);
    }

    /** 复制并替换来源。 */
    public AnalysisPoint withSourceIds(List<String> newSourceIds) {
        return new AnalysisPoint(date, value, unit, rawValue, sampleCount, newSourceIds);
    }

    /** 来源 id 拼接文本（导出/日志用）。 */
    public String sourceSummary() {
        return String.join(";", sourceIds);
    }
}
