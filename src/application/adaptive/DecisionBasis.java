package application.adaptive;

import java.util.List;

/**
 * 决策依据快照：实际指标、基线、证据引用、数据版本、置信、策略参数与理由。
 *
 * <p>没有依据的决策只能是 legacy；任何专业结论都必须能回到当时的指标/基线/数据版本。</p>
 */
public record DecisionBasis(String metricId, Double metricValue, String metricUnit, String metricWindow,
                            Double baselineValue, String datasetVersion, String confidence,
                            String rationale, List<String> evidenceRefs, Integer goalRevision,
                            String policyParamsJson, String suggestedDirection, String metricScope) {

    /** 兼容 v15 旧构造：指标范围按空串（表示 ALL/legacy）。 */
    public DecisionBasis(String metricId, Double metricValue, String metricUnit, String metricWindow,
                         Double baselineValue, String datasetVersion, String confidence,
                         String rationale, List<String> evidenceRefs, Integer goalRevision,
                         String policyParamsJson, String suggestedDirection) {
        this(metricId, metricValue, metricUnit, metricWindow, baselineValue, datasetVersion,
                confidence, rationale, evidenceRefs, goalRevision, policyParamsJson,
                suggestedDirection, "");
    }

    public DecisionBasis {
        metricId = metricId == null ? "" : metricId.trim();
        metricUnit = metricUnit == null ? "" : metricUnit.trim();
        metricWindow = metricWindow == null ? "" : metricWindow.trim();
        datasetVersion = datasetVersion == null ? "" : datasetVersion.trim();
        confidence = confidence == null || confidence.isBlank()
                ? ConfidenceLevel.LOW.name() : ConfidenceLevel.parse(confidence).name();
        rationale = rationale == null ? "" : rationale;
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        policyParamsJson = policyParamsJson == null || policyParamsJson.isBlank() ? "{}" : policyParamsJson;
        suggestedDirection = suggestedDirection == null ? "" : suggestedDirection.trim().toUpperCase(java.util.Locale.ROOT);
        metricScope = metricScope == null ? "" : metricScope.trim();
    }

    public static DecisionBasis unknown() {
        return new DecisionBasis("", null, "", "", null, "", ConfidenceLevel.LOW.name(),
                "legacy decision without structured basis", List.of(), null, "{}", "", "");
    }

    public ConfidenceLevel confidenceLevel() {
        return ConfidenceLevel.parse(confidence);
    }

    public boolean hasEvidence() {
        return !evidenceRefs.isEmpty();
    }
}
