package application.analysis;

import intelligence.DataCompleteness;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 一条分析序列：稳定 id + 展示标签 + 单位 + 点 + 缺失区间 + 完整度 + 算法版本 + 指标 id。
 *
 * <p>完整度约定与 M2 {@link DataCompleteness} 一致：没有点必须 INSUFFICIENT（不能 FULL）；
 * 有点但存在缺失区间/样本不足时 PARTIAL；全部点齐全才 FULL。</p>
 *
 * <p>{@code cadenceDays} 是该序列的“正常采样节奏”（天，0 表示不按日历日判定缺失），
 * 用于计算 {@link #gaps()} 与 UI 断点：每日测量 1、自然周聚合 7、训练日序列 0。</p>
 *
 * @param id               稳定序列 id（UI 切换/图例/导出用，不随语言变化）
 * @param label            展示标签（中文回退；UI 可用 id 映射 i18n）
 * @param unit             单位/口径（kg、cm、%、sets、reps、ratio）
 * @param points           数据点（按日期升序）
 * @param gaps             缺失区间（可为空）
 * @param dataCompleteness 数据完整度
 * @param algorithmVersion 产生该序列的算法版本
 * @param metricId         对应 M2 指标 id（如 alg01.e1rm.best_kg；自定义序列可为空串）
 * @param note             口径/限制说明（平滑方法、等效组启发式等）
 * @param cadenceDays      正常采样节奏天数（0=不计算日历缺失）
 */
public record AnalysisSeries(String id, String label, String unit, List<AnalysisPoint> points,
                             List<AnalysisGap> gaps, DataCompleteness dataCompleteness,
                             String algorithmVersion, String metricId, String note, int cadenceDays) {

    public AnalysisSeries {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("序列 id 不能为空");
        }
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("序列标签不能为空：" + id);
        }
        id = id.trim();
        label = label.trim();
        unit = unit == null ? "" : unit.trim();
        points = points == null ? List.of() : List.copyOf(points);
        gaps = gaps == null ? List.of() : List.copyOf(gaps);
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? intelligence.AlgorithmVersion.CURRENT : algorithmVersion.trim();
        metricId = metricId == null ? "" : metricId.trim();
        note = note == null ? "" : note.trim();
        if (cadenceDays < 0) {
            throw new IllegalArgumentException("序列采样节奏不能为负数：" + id);
        }
        if (points.isEmpty() && dataCompleteness != DataCompleteness.INSUFFICIENT) {
            throw new IllegalArgumentException("没有数据点的序列必须是 INSUFFICIENT：" + id);
        }
        if (!points.isEmpty() && dataCompleteness == DataCompleteness.INSUFFICIENT) {
            throw new IllegalArgumentException("有数据点的序列不能标记为 INSUFFICIENT：" + id);
        }
        LocalDate previous = null;
        for (AnalysisPoint point : points) {
            if (previous != null && point.date().isBefore(previous)) {
                throw new IllegalArgumentException("序列点必须按日期升序：" + id);
            }
            previous = point.date();
        }
    }

    /** 派生完整度：无点 INSUFFICIENT；有缺口 PARTIAL；否则 FULL。 */
    public static DataCompleteness completenessOf(List<AnalysisPoint> points, List<AnalysisGap> gaps) {
        if (points == null || points.isEmpty()) {
            return DataCompleteness.INSUFFICIENT;
        }
        return gaps == null || gaps.isEmpty() ? DataCompleteness.FULL : DataCompleteness.PARTIAL;
    }

    /** 构造并按点/缺失自动推导完整度。 */
    public static AnalysisSeries of(String id, String label, String unit, List<AnalysisPoint> points,
                                    List<AnalysisGap> gaps, String algorithmVersion, String metricId,
                                    String note, int cadenceDays) {
        return new AnalysisSeries(id, label, unit, points, gaps, completenessOf(points, gaps),
                algorithmVersion, metricId, note, cadenceDays);
    }

    /** 空序列（无数据）：完整度 INSUFFICIENT，点与缺失均为空。 */
    public static AnalysisSeries empty(String id, String label, String unit, String algorithmVersion,
                                       String metricId, String note, int cadenceDays) {
        return new AnalysisSeries(id, label, unit, List.of(), List.of(), DataCompleteness.INSUFFICIENT,
                algorithmVersion, metricId, note, cadenceDays);
    }

    /** 点的数量。 */
    public int pointCount() {
        return points.size();
    }

    /** 是否没有任何可展示点。 */
    public boolean isEmpty() {
        return points.isEmpty();
    }

    /** 是否有可展示数据（完整度不为 INSUFFICIENT）。 */
    public boolean isAvailable() {
        return dataCompleteness != DataCompleteness.INSUFFICIENT;
    }

    /** 首点日期；无点返回 null。 */
    public LocalDate firstDate() {
        return points.isEmpty() ? null : points.get(0).date();
    }

    /** 末点日期；无点返回 null。 */
    public LocalDate lastDate() {
        return points.isEmpty() ? null : points.get(points.size() - 1).date();
    }

    /** 末点；无点返回 null。 */
    public AnalysisPoint lastPoint() {
        return points.isEmpty() ? null : points.get(points.size() - 1);
    }

    /** 序列级来源 id（= 全部点来源去重）；UI 下钻/审计可直接使用。 */
    public List<String> sourceIds() {
        return allSourceIds();
    }

    /** 全部点的来源 id（去重、保持首次出现顺序）。 */
    public List<String> allSourceIds() {
        List<String> result = new ArrayList<>();
        java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>();
        for (AnalysisPoint point : points) {
            unique.addAll(point.sourceIds());
        }
        result.addAll(unique);
        return List.copyOf(result);
    }

    /** 只在保留日期集合内的点；完整度按剩余点重算（空则 INSUFFICIENT），缺口按剩余点重算。 */
    public AnalysisSeries slice(Set<LocalDate> keepDates) {
        if (keepDates == null || points.isEmpty()) {
            return this;
        }
        List<AnalysisPoint> kept = new ArrayList<>();
        for (AnalysisPoint point : points) {
            if (keepDates.contains(point.date())) {
                kept.add(point);
            }
        }
        List<AnalysisGap> newGaps = AnalysisSupport.gaps(kept, cadenceDays, gapReason());
        if (kept.isEmpty()) {
            return new AnalysisSeries(id, label, unit, List.of(), List.of(), DataCompleteness.INSUFFICIENT,
                    algorithmVersion, metricId, note, cadenceDays);
        }
        DataCompleteness completeness = dataCompleteness == DataCompleteness.FULL && newGaps.isEmpty()
                ? DataCompleteness.FULL : DataCompleteness.PARTIAL;
        if (kept.size() < points.size() && completeness == DataCompleteness.FULL) {
            completeness = DataCompleteness.PARTIAL;
        }
        return new AnalysisSeries(id, label, unit, kept, newGaps, completeness,
                algorithmVersion, metricId, note, cadenceDays);
    }

    private String gapReason() {
        return "采样节奏 " + cadenceDays + " 天内没有记录";
    }
}
