package application.analysis;

import intelligence.DataCompleteness;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

/**
 * 深度分析统一结果（AN-01 五视图共用）：视图 + 时间窗 + 过滤 + 序列 + 明细 + 警告 + 数据版本 + 来源覆盖 + 分页。
 *
 * <p>UI 契约：</p>
 * <ul>
 *   <li>先看 {@link #dataCompleteness()} 与 {@link #warnings()}，再读 {@link #series()}；
 *       INSUFFICIENT 时不得把空序列当“0 或持平”展示；</li>
 *   <li>每个 {@link AnalysisPoint} / {@link AnalysisSection.Row} 的 sourceIds 可下钻到原始记录；
 *       {@link AnalysisSourceIds} 定义了来源 id 的稳定格式；</li>
 *   <li>{@link #dataVersion()} 是数据指纹版本，数据变化后旧结果不再可信（缓存会据此失效）；</li>
 *   <li>{@link #page()} 描述分页；{@link #totalCount()} / {@link #nextOffset()} 为便捷访问器。</li>
 * </ul>
 *
 * <p>值单位始终是存储口径（kg/cm/%/sets/reps/ratio）；kg↔lb 等展示换算由调用方完成，
 * 不改变本结果中的 rawValue/value。</p>
 */
public record AnalysisResult(AnalysisView view, AnalysisWindow window, AnalysisWindow.Resolved resolvedWindow,
                             AnalysisFilter filter, List<AnalysisSeries> series,
                             List<AnalysisSection> sections, List<String> warnings,
                             DataCompleteness dataCompleteness, String dataVersion,
                             AnalysisSourceCoverage coverage, AnalysisPage page,
                             String datasetVersion, String algorithmVersion, Instant generatedAt) {

    public AnalysisResult {
        if (view == null || window == null || resolvedWindow == null) {
            throw new IllegalArgumentException("分析结果必须包含视图与时间窗");
        }
        filter = filter == null ? AnalysisFilter.none() : filter;
        series = series == null ? List.of() : List.copyOf(series);
        sections = sections == null ? List.of() : List.copyOf(sections);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        if (dataVersion == null || dataVersion.isBlank()) {
            throw new IllegalArgumentException("分析结果必须带数据版本（dataVersion）");
        }
        coverage = coverage == null ? AnalysisSourceCoverage.empty() : coverage;
        page = page == null ? AnalysisPage.unpaged(0) : page;
        datasetVersion = datasetVersion == null || datasetVersion.isBlank() ? dataVersion : datasetVersion.trim();
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? "M3-AN-01 v1" : algorithmVersion.trim();
        generatedAt = generatedAt == null ? Instant.now() : generatedAt;
    }

    /** 是否没有任何可展示点。 */
    public boolean isEmpty() {
        for (AnalysisSeries item : series) {
            if (!item.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** 按 id 查序列。 */
    public Optional<AnalysisSeries> seriesById(String seriesId) {
        for (AnalysisSeries item : series) {
            if (item.id().equals(seriesId)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }

    /** 按 id 查明细区。 */
    public Optional<AnalysisSection> sectionById(String sectionId) {
        for (AnalysisSection item : sections) {
            if (item.id().equals(sectionId)) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }

    /** 分页日期轴总数（未分页时也是完整数量）。 */
    public int totalCount() {
        return page.totalCount();
    }

    /** 下一页 offset；null 表示已到最后一页/未分页。 */
    public Integer nextOffset() {
        return page.nextOffset();
    }

    /** 结果中所有来源 id（去重、按首次出现顺序）。 */
    public List<String> allSourceIds() {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (AnalysisSeries item : series) {
            unique.addAll(item.allSourceIds());
        }
        for (AnalysisSection section : sections) {
            for (AnalysisSection.Row row : section.rows()) {
                unique.addAll(row.sourceIds());
            }
        }
        return List.copyOf(new ArrayList<>(unique));
    }

    /** 所有来源 id 的去重数量。 */
    public int sourceCount() {
        return allSourceIds().size();
    }

    /** 时间窗口径文本（中文）。 */
    public String windowLabel() {
        return resolvedWindow.label();
    }
}
