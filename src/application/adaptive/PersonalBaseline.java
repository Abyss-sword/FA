package application.adaptive;

import java.util.List;

/** 同一用户/动作/指标的可比基线；缺失值保留 null，不伪造 0。 */
public record PersonalBaseline(String id, String profileId, String exerciseId, String metricId,
                               Double value, String unit, String windowStart, String windowEnd,
                               int sampleCount, int effectiveSetCount, String method,
                               String algorithmVersion, String completeness, List<String> limitations,
                               String validUntil, List<String> sourceEvidence, String createdAt,
                               String goalId, Integer goalRevision, String datasetVersion) {

    /** 兼容 3.3-B 旧构造：未绑定目标/数据版本。 */
    public PersonalBaseline(String id, String profileId, String exerciseId, String metricId,
                            Double value, String unit, String windowStart, String windowEnd,
                            int sampleCount, int effectiveSetCount, String method,
                            String algorithmVersion, String completeness, List<String> limitations,
                            String validUntil, List<String> sourceEvidence, String createdAt) {
        this(id, profileId, exerciseId, metricId, value, unit, windowStart, windowEnd, sampleCount,
                effectiveSetCount, method, algorithmVersion, completeness, limitations, validUntil,
                sourceEvidence, createdAt, "", null, "");
    }

    public PersonalBaseline {
        id = required(id, "baseline id");
        profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
        exerciseId = exerciseId == null ? "" : exerciseId;
        metricId = required(metricId, "metric id");
        unit = unit == null ? "" : unit;
        sampleCount = Math.max(0, sampleCount);
        effectiveSetCount = Math.max(0, effectiveSetCount);
        method = method == null ? "" : method;
        algorithmVersion = algorithmVersion == null ? "" : algorithmVersion;
        completeness = completeness == null ? "INSUFFICIENT" : completeness;
        limitations = limitations == null ? List.of() : List.copyOf(limitations);
        sourceEvidence = sourceEvidence == null ? List.of() : List.copyOf(sourceEvidence);
        createdAt = createdAt == null ? java.time.Instant.now().toString() : createdAt;
        goalId = goalId == null ? "" : goalId;
        datasetVersion = datasetVersion == null ? "" : datasetVersion;
    }

    public boolean usable() {
        return value != null && !"INSUFFICIENT".equalsIgnoreCase(completeness);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " 不能为空");
        return value.trim();
    }
}
