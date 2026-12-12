package application.analysis;

import intelligence.DataCompleteness;

import java.time.LocalDate;
import java.util.List;

/**
 * 分析明细区：不放进图表的补充事实（汇总、口径、PR 事件、计划 vs 实际行、恢复提示、免责声明）。
 *
 * <p>行可以带日期，也可以不帶（整体汇总）。带日期的行参与分页轴，因此长历史的明细表
 * 与图表按同一日期页切片。行的 {@code value} 是展示文本，无法追溯来源的行不应出现在这里。</p>
 */
public record AnalysisSection(String id, String label, String note, List<Row> rows,
                              DataCompleteness completeness) {

    public AnalysisSection {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("明细区 id 不能为空");
        }
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("明细区标签不能为空：" + id);
        }
        id = id.trim();
        label = label.trim();
        note = note == null ? "" : note.trim();
        rows = rows == null ? List.of() : List.copyOf(rows);
        completeness = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
    }

    /** 明细行：可选日期 + 稳定键 + 展示标签/值 + 来源 id。 */
    public record Row(LocalDate date, String key, String label, String value, String unit,
                      List<String> sourceIds) {

        public Row {
            key = key == null ? "" : key.trim();
            if (label == null || label.isBlank()) {
                throw new IllegalArgumentException("明细行标签不能为空");
            }
            label = label.trim();
            value = value == null ? "" : value;
            unit = unit == null ? "" : unit.trim();
            sourceIds = sourceIds == null ? List.of() : List.copyOf(sourceIds);
        }

        /** 无日期、无单位的文本行。 */
        public static Row text(String key, String label, String value) {
            return new Row(null, key, label, value, "", List.of());
        }

        /** 带来源的文本行。 */
        public static Row text(String key, String label, String value, List<String> sourceIds) {
            return new Row(null, key, label, value, "", sourceIds);
        }

        /** 带日期与来源的数值/文本行。 */
        public static Row dated(LocalDate date, String key, String label, String value, String unit,
                                List<String> sourceIds) {
            return new Row(date, key, label, value, unit, sourceIds);
        }

        /** 来源拼接文本（导出用）。 */
        public String sourceSummary() {
            return String.join(";", sourceIds);
        }
    }

    /** 无 note 的构造。 */
    public static AnalysisSection of(String id, String label, List<Row> rows) {
        return new AnalysisSection(id, label, "", rows, DataCompleteness.FULL);
    }

    /** 带 note 与完整度的构造。 */
    public static AnalysisSection of(String id, String label, String note, List<Row> rows,
                                     DataCompleteness completeness) {
        return new AnalysisSection(id, label, note, rows, completeness);
    }

    /** 是否为带日期的明细（参与分页）。 */
    public List<Row> datedRows() {
        return rows.stream().filter(row -> row.date() != null).toList();
    }

    /** 只保留无日期行与指定日期集合内的行（分页用）。 */
    public AnalysisSection slice(java.util.Set<LocalDate> keepDates) {
        if (keepDates == null) {
            return this;
        }
        List<Row> kept = rows.stream()
                .filter(row -> row.date() == null || keepDates.contains(row.date()))
                .toList();
        return new AnalysisSection(id, label, note, kept, completeness);
    }
}
