package application.analysis.core;

import java.util.List;

/** 专业层充分度：按任务/指标/动作独立给出，不把时间跨度当样本量。 */
public record SufficiencyAssessment(AnalysisTask task, String scope, boolean sufficient,
                                    int sampleCount, int requiredSamples, String reasonCode,
                                    String basis, List<EvidenceRef> evidence) {
    public SufficiencyAssessment {
        task = task == null ? AnalysisTask.FATIGUE : task;
        scope = scope == null || scope.isBlank() ? "ALL" : scope.trim();
        sampleCount = Math.max(0, sampleCount);
        requiredSamples = Math.max(0, requiredSamples);
        reasonCode = reasonCode == null || reasonCode.isBlank()
                ? (sufficient ? "OK" : "INSUFFICIENT") : reasonCode;
        basis = basis == null ? "" : basis;
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }
}
