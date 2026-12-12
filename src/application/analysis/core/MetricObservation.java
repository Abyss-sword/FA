package application.analysis.core;

import intelligence.DataCompleteness;

import java.time.LocalDate;
import java.util.List;

/** 一次指标观测：值 + 窗口 + 样本 + 充分度 + 证据 + 算法版本。 */
public record MetricObservation(String metricId, MetricDefinition definition, Double value,
                                String unit, String scope, LocalDate windowStart, LocalDate windowEnd,
                                int sampleCount, int effectiveSetCount,
                                DataCompleteness completeness, List<String> qualityFlags,
                                String algorithmVersion, List<EvidenceRef> evidence) {
    public MetricObservation {
        metricId = metricId == null || metricId.isBlank() ? definition.id() : metricId.trim();
        definition = definition == null
                ? new MetricDefinition(metricId, AnalysisRules.RULE_VERSION, metricId, unit, "", List.of(), 0)
                : definition;
        unit = unit == null ? definition.unit() : unit;
        scope = scope == null || scope.isBlank() ? "ALL" : scope.trim();
        sampleCount = Math.max(0, sampleCount);
        effectiveSetCount = Math.max(0, effectiveSetCount);
        completeness = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
        qualityFlags = qualityFlags == null ? List.of() : List.copyOf(qualityFlags);
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? definition.version() : algorithmVersion;
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public boolean available() {
        return value != null && completeness != DataCompleteness.INSUFFICIENT;
    }

    public String windowText() {
        return windowStart == null && windowEnd == null ? "ALL"
                : (windowStart == null ? "…" : windowStart.toString()) + "../"
                + (windowEnd == null ? "…" : windowEnd.toString());
    }
}
