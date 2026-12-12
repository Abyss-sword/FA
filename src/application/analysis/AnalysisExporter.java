package application.analysis;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 深度分析导出（AN-01）：CSV（点表）与 Markdown（完整结果含明细与来源）。
 *
 * <p>CSV 列固定为：view,window,seriesId,seriesLabel,unit,date,value,rawValue,sampleCount,sourceIds。
 * 其中 sourceIds 用竖线分隔；值为存储口径（kg/cm/%/sets/reps/ratio），不做 lb/in 展示换算。
 * Markdown 额外导出警告、明细区、口径说明与来源，便于用户/审计阅读。</p>
 *
 * <p>写出文件时 CSV 使用 UTF-8 BOM，保证 Excel 打开中文不乱码；Markdown 为普通 UTF-8。</p>
 */
public final class AnalysisExporter {

    /** CSV 表头（顺序固定，UI 导出/测试依赖）。 */
    public static final List<String> CSV_COLUMNS = List.of("view", "window", "seriesId", "seriesLabel",
            "unit", "date", "value", "rawValue", "sampleCount", "sourceIds");

    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private AnalysisExporter() {
    }

    /** 导出点表 CSV 文本（不含 BOM）。 */
    public static String toCsv(AnalysisResult result) {
        if (result == null) {
            throw new IllegalArgumentException("分析结果不能为空");
        }
        StringBuilder builder = new StringBuilder();
        builder.append(String.join(",", CSV_COLUMNS)).append('\n');
        for (AnalysisSeries series : result.series()) {
            for (AnalysisPoint point : series.points()) {
                List<String> cells = new ArrayList<>();
                cells.add(result.view().id());
                cells.add(result.windowLabel());
                cells.add(series.id());
                cells.add(series.label());
                cells.add(point.unit());
                cells.add(point.date().toString());
                cells.add(String.valueOf(point.value()));
                cells.add(String.valueOf(point.rawValue()));
                cells.add(String.valueOf(point.sampleCount()));
                cells.add(String.join("|", point.sourceIds()));
                builder.append(csvRow(cells)).append('\n');
            }
        }
        return builder.toString();
    }

    /** 导出完整结果 Markdown 文本。 */
    public static String toMarkdown(AnalysisResult result) {
        if (result == null) {
            throw new IllegalArgumentException("分析结果不能为空");
        }
        StringBuilder builder = new StringBuilder();
        builder.append("# 深度分析导出 · ").append(result.view().displayNameZh()).append('\n').append('\n');
        builder.append("- 视图：").append(result.view().id()).append("（").append(result.view().displayNameZh()).append("）\n");
        builder.append("- 时间窗：").append(result.windowLabel()).append("（").append(result.resolvedWindow().spec()).append("）\n");
        builder.append("- 过滤：").append(result.filter().describe()).append('\n');
        builder.append("- 数据完整度：").append(result.dataCompleteness().name()).append('\n');
        if (result.dataCompleteness() == intelligence.DataCompleteness.INSUFFICIENT) {
            builder.append("- 数据充分度门槛：数据不足；以下为可追溯原始数据/明细，不构成趋势或风险结论。\n");
        }
        builder.append("- 数据版本：").append(result.dataVersion()).append('\n');
        builder.append("- 统一数据集版本：").append(result.datasetVersion()).append('\n');
        builder.append("- 算法版本：").append(result.algorithmVersion()).append('\n');
        builder.append("- 生成时间：").append(result.generatedAt()).append('\n');
        builder.append("- 来源覆盖：").append(result.coverage().describe()).append('\n');
        builder.append("- 分页：").append(result.page().offset()).append(" / limit ").append(result.page().limit())
                .append(" / 总数 ").append(result.totalCount())
                .append(result.nextOffset() == null ? "" : " / nextOffset " + result.nextOffset()).append('\n');
        builder.append('\n');
        builder.append("## 警告与限制\n\n");
        if (result.warnings().isEmpty()) {
            builder.append("（无）\n");
        } else {
            for (String warning : result.warnings()) {
                builder.append("- ").append(warning).append('\n');
            }
        }
        builder.append('\n');
        builder.append("## 序列\n");
        for (AnalysisSeries series : result.series()) {
            builder.append('\n').append("### ").append(series.label()).append('\n').append('\n');
            builder.append("- id：").append(series.id()).append('\n');
            builder.append("- 单位：").append(series.unit()).append('\n');
            builder.append("- 指标：").append(series.metricId().isBlank() ? "-" : series.metricId()).append('\n');
            builder.append("- 完整度：").append(series.dataCompleteness().name()).append('\n');
            builder.append("- 算法版本：").append(series.algorithmVersion()).append('\n');
            if (!series.note().isBlank()) {
                builder.append("- 口径：").append(series.note()).append('\n');
            }
            if (series.points().isEmpty()) {
                builder.append('\n').append("（无数据：INSUFFICIENT，不生成趋势点）\n");
                continue;
            }
            builder.append('\n').append("| 日期 | 值 | 原始值 | 单位 | 样本数 | 来源 |\n");
            builder.append("|---|---|---|---|---|---|\n");
            for (AnalysisPoint point : series.points()) {
                builder.append("| ").append(point.date()).append(" | ").append(point.value())
                        .append(" | ").append(point.rawValue()).append(" | ").append(mdCell(point.unit()))
                        .append(" | ").append(point.sampleCount()).append(" | ")
                        .append(mdCell(String.join("<br>", point.sourceIds()))).append(" |\n");
            }
            if (!series.gaps().isEmpty()) {
                builder.append('\n').append("缺失区间：");
                for (int i = 0; i < series.gaps().size(); i++) {
                    AnalysisGap gap = series.gaps().get(i);
                    if (i > 0) {
                        builder.append("；");
                    }
                    builder.append(gap.from()).append(" 至 ").append(gap.to())
                            .append("（").append(gap.days()).append(" 天）");
                }
                builder.append('\n');
            }
        }
        builder.append('\n').append("## 明细\n");
        for (AnalysisSection section : result.sections()) {
            builder.append('\n').append("### ").append(section.label()).append('\n').append('\n');
            builder.append("- id：").append(section.id()).append('\n');
            builder.append("- 完整度：").append(section.completeness().name()).append('\n');
            if (!section.note().isBlank()) {
                builder.append("- 说明：").append(section.note()).append('\n');
            }
            builder.append('\n').append("| 日期 | 键 | 标签 | 值 | 单位 | 来源 |\n");
            builder.append("|---|---|---|---|---|---|\n");
            for (AnalysisSection.Row row : section.rows()) {
                builder.append("| ").append(row.date() == null ? "-" : row.date().toString())
                        .append(" | ").append(mdCell(row.key())).append(" | ").append(mdCell(row.label()))
                        .append(" | ").append(mdCell(row.value())).append(" | ").append(mdCell(row.unit()))
                        .append(" | ").append(mdCell(String.join("<br>", row.sourceIds()))).append(" |\n");
            }
        }
        return builder.toString();
    }

    /** 写出 CSV 文件（UTF-8 BOM，返回路径）。 */
    public static Path writeCsv(AnalysisResult result, Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("导出路径不能为空");
        }
        Files.writeString(path, "\uFEFF" + toCsv(result), StandardCharsets.UTF_8);
        return path;
    }

    /** 写出 Markdown 文件（UTF-8，返回路径）。 */
    public static Path writeMarkdown(AnalysisResult result, Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("导出路径不能为空");
        }
        Files.writeString(path, toMarkdown(result), StandardCharsets.UTF_8);
        return path;
    }

    /** 建议的导出文件名（不含目录）：analysis_<view>_<yyyy-MM-dd>.csv。 */
    public static String defaultFileName(AnalysisResult result, String extension) {
        String view = result == null || result.view() == null ? "analysis" : result.view().id();
        String ext = extension == null || extension.isBlank() ? "csv" : extension.trim().replace(".", "");
        return "analysis_" + view + "_" + FILE_DATE.format(result.resolvedWindow().end()) + "." + ext;
    }

    private static String csvRow(List<String> cells) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(csvField(cells.get(i)));
        }
        return builder.toString();
    }

    private static String csvField(String value) {
        String text = value == null ? "" : value;
        if (text.indexOf(',') >= 0 || text.indexOf('"') >= 0 || text.indexOf('\n') >= 0
                || text.indexOf('\r') >= 0) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    private static String mdCell(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }
}
