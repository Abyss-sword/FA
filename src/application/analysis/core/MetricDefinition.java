package application.analysis.core;

import java.util.List;

/** 指标契约：id/version/单位/公式/所需输入/最小样本；报告、Agent 与导出共同引用。 */
public record MetricDefinition(String id, String version, String label, String unit,
                               String formula, List<String> requiredInputs,
                               int minimumSamples) {
    public MetricDefinition {
        id = id == null || id.isBlank() ? "unknown" : id.trim();
        version = version == null || version.isBlank() ? AnalysisRules.RULE_VERSION : version.trim();
        label = label == null ? "" : label;
        unit = unit == null ? "" : unit;
        formula = formula == null ? "" : formula;
        requiredInputs = requiredInputs == null ? List.of() : List.copyOf(requiredInputs);
        minimumSamples = Math.max(0, minimumSamples);
    }
}
