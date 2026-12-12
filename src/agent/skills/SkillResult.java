package agent.skills;

import intelligence.JsonText;

import java.util.List;

/** Skill 结构化结果：dataJson 是稳定 JSON；version 进入审计/UI。 */
public record SkillResult(String skillId, String version, String dataJson,
                          List<String> evidenceRefs, String algorithmVersion,
                          String dataCompleteness) {

    public SkillResult {
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        dataJson = dataJson == null || dataJson.isBlank() ? "{}" : dataJson;
        algorithmVersion = algorithmVersion == null ? "UNKNOWN" : algorithmVersion;
        dataCompleteness = dataCompleteness == null ? "INSUFFICIENT" : dataCompleteness;
    }

    public String toEnvelopeJson() {
        return JsonText.object()
                .string("skillId", skillId)
                .string("version", version)
                .field("result", dataJson)
                .strings("evidenceRefs", evidenceRefs)
                .string("algorithmVersion", algorithmVersion)
                .string("dataCompleteness", dataCompleteness)
                .build();
    }
}