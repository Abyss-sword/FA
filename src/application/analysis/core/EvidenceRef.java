package application.analysis.core;

import java.time.LocalDate;

/** 可追溯证据：稳定实体 ID + 日期 + 来源，不依赖自然语言。 */
public record EvidenceRef(String type, String id, LocalDate date, String source, String detail) {

    public EvidenceRef {
        type = type == null || type.isBlank() ? "UNKNOWN" : type.trim();
        id = id == null || id.isBlank() ? type + ":missing-id" : id.trim();
        source = source == null || source.isBlank() ? AnalysisRules.SOURCE_LOCAL : source.trim();
        detail = detail == null ? "" : detail;
    }

    public static EvidenceRef session(String sessionId, LocalDate date) {
        return new EvidenceRef("SESSION", sessionId, date, AnalysisRules.SOURCE_LOCAL, "");
    }

    public static EvidenceRef set(String setId, LocalDate date, String detail) {
        return new EvidenceRef("SET", setId, date, AnalysisRules.SOURCE_LOCAL, detail);
    }

    public static EvidenceRef exercise(String exerciseId, String detail) {
        return new EvidenceRef("EXERCISE", exerciseId, null, AnalysisRules.SOURCE_LOCAL, detail);
    }
}
