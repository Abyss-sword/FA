package application.analysis.core;

import intelligence.DataCompleteness;

import java.util.List;

/** 共享发现对象：结论必须有窗口、单位、算法版本、充分度与证据。 */
public record AnalysisFinding(String id, String kind, String severity, String title, String detail,
                              String window, String unit, String algorithmVersion,
                              DataCompleteness completeness, List<String> metricIds,
                              List<EvidenceRef> evidence, List<String> limitations) {
    public AnalysisFinding {
        id = id == null || id.isBlank() ? "finding:" + kind : id;
        kind = kind == null ? "unknown" : kind;
        severity = severity == null || severity.isBlank() ? "INFO" : severity;
        title = title == null ? "" : title;
        detail = detail == null ? "" : detail;
        window = window == null ? "" : window;
        unit = unit == null ? "" : unit;
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? AnalysisRules.RULE_VERSION : algorithmVersion;
        completeness = completeness == null ? DataCompleteness.PARTIAL : completeness;
        metricIds = metricIds == null ? List.of() : List.copyOf(metricIds);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        limitations = limitations == null ? List.of() : List.copyOf(limitations);
    }

    /** 兼容旧报告的短构造；证据/窗口由调用方后续补齐。 */
    public AnalysisFinding(String kind, String severity, String title, String detail) {
        this("finding:" + kind, kind, severity, title, detail, "", "", AnalysisRules.RULE_VERSION,
                DataCompleteness.PARTIAL, List.of(), List.of(), List.of());
    }
}
