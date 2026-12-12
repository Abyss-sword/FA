package intelligence;

import util.SimpleJson;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 可执行建议（ALG-01~03 公共输出）：决策 + 理由码 + 证据引用 + 置信档次 + 版本 + 有效期 + 状态。
 *
 * <p>id 由持久化层分配（生成时为 null）；建议只“提出”，是否采纳由用户确认与提案闭环决定。
 * 建议不含概率数字，置信档次只表达证据充分程度；默认有效期 7 天。
 */
public record Recommendation(String id, RecommendationType type, String decision,
                             List<String> reasonCodes, List<String> evidenceRefs,
                             ConfidenceClass confidenceClass, String algorithmVersion,
                             Instant generatedAt, Instant expiresAt, RecommendationStatus status,
                             String subjectId, String summary, RecommendationParameter parameter) {

    /** 兼容旧构造：没有结构化参数（新提案校验会拒绝这种历史建议）。 */
    public Recommendation(String id, RecommendationType type, String decision,
                          List<String> reasonCodes, List<String> evidenceRefs,
                          ConfidenceClass confidenceClass, String algorithmVersion,
                          Instant generatedAt, Instant expiresAt, RecommendationStatus status,
                          String subjectId, String summary) {
        this(id, type, decision, reasonCodes, evidenceRefs, confidenceClass, algorithmVersion,
                generatedAt, expiresAt, status, subjectId, summary, null);
    }

    public Recommendation {
        id = id == null || id.isBlank() ? null : id.trim();
        if (type == null) {
            throw new IllegalArgumentException("建议类型不能为空");
        }
        if (decision == null || decision.isBlank()) {
            throw new IllegalArgumentException("建议结论不能为空");
        }
        decision = decision.trim();
        reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        confidenceClass = confidenceClass == null ? ConfidenceClass.INSUFFICIENT : confidenceClass;
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? AlgorithmVersion.CURRENT : algorithmVersion.trim();
        Instant generated = generatedAt == null ? Instant.now() : generatedAt;
        if (expiresAt == null) {
            expiresAt = generated.plusSeconds(AlgorithmVersion.RECOMMENDATION_VALIDITY_DAYS * 86400L);
        }
        generatedAt = generated;
        status = status == null ? RecommendationStatus.ACTIVE : status;
        subjectId = subjectId == null ? "" : subjectId.trim();
        summary = summary == null ? "" : summary.trim();
    }

    /** 是否已过期（按给定时刻判断，ACTIVE 状态才可能过期）。 */
    public boolean isExpired(Instant now) {
        Instant reference = now == null ? Instant.now() : now;
        return status == RecommendationStatus.ACTIVE && !reference.isBefore(expiresAt);
    }

    /** 复制并改变状态（仓储/提案闭环使用，不修改原记录）。 */
    public Recommendation withStatus(RecommendationStatus newStatus) {
        return new Recommendation(id, type, decision, reasonCodes, evidenceRefs, confidenceClass,
                algorithmVersion, generatedAt, expiresAt, newStatus, subjectId, summary, parameter);
    }

    /** 复制并绑定具体参数/允许范围。 */
    public Recommendation withParameter(RecommendationParameter newParameter) {
        return new Recommendation(id, type, decision, reasonCodes, evidenceRefs, confidenceClass,
                algorithmVersion, generatedAt, expiresAt, status, subjectId, summary, newParameter);
    }

    /** 复制并分配持久化 id。 */
    public Recommendation withId(String newId) {
        return new Recommendation(newId, type, decision, reasonCodes, evidenceRefs, confidenceClass,
                algorithmVersion, generatedAt, expiresAt, status, subjectId, summary, parameter);
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .string("id", id)
                .string("type", type.name())
                .string("decision", decision)
                .strings("reasonCodes", reasonCodes)
                .strings("evidenceRefs", evidenceRefs)
                .string("confidenceClass", confidenceClass.name())
                .string("algorithmVersion", algorithmVersion)
                .string("generatedAt", generatedAt.toString())
                .string("expiresAt", expiresAt.toString())
                .string("status", status.name())
                .string("subjectId", subjectId)
                .string("summary", summary)
                .field("parameter", parameter == null ? "null" : parameter.toJson())
                .build();
    }

    /** 从 JSON 还原（时间用 ISO-8601 Instant）。 */
    public static Recommendation fromJson(String json) {
        Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(json));
        RecommendationType type;
        try {
            type = RecommendationType.valueOf(SimpleJson.string(map, "type"));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知建议类型: " + SimpleJson.string(map, "type"));
        }
        RecommendationStatus status;
        String rawStatus = SimpleJson.string(map, "status");
        try {
            status = rawStatus == null || rawStatus.isBlank() ? RecommendationStatus.ACTIVE
                    : RecommendationStatus.valueOf(rawStatus);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知建议状态: " + rawStatus);
        }
        ConfidenceClass confidence;
        String rawConfidence = SimpleJson.string(map, "confidenceClass");
        try {
            confidence = rawConfidence == null || rawConfidence.isBlank()
                    ? ConfidenceClass.INSUFFICIENT : ConfidenceClass.valueOf(rawConfidence);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知 confidenceClass: " + rawConfidence);
        }
        return new Recommendation(
                emptyToNull(SimpleJson.string(map, "id")),
                type,
                SimpleJson.string(map, "decision"),
                readStrings(map.get("reasonCodes")),
                readStrings(map.get("evidenceRefs")),
                confidence,
                SimpleJson.string(map, "algorithmVersion"),
                parseInstant(SimpleJson.string(map, "generatedAt")),
                parseInstant(SimpleJson.string(map, "expiresAt")),
                status,
                SimpleJson.string(map, "subjectId"),
                SimpleJson.string(map, "summary"),
                parseParameter(map.get("parameter")));
    }

    @SuppressWarnings("unchecked")
    private static RecommendationParameter parseParameter(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            return RecommendationParameter.fromMap((Map<String, Object>) map);
        }
        if (raw instanceof String text) {
            return RecommendationParameter.fromJson(text);
        }
        return null;
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Instant parseInstant(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(text.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static List<String> readStrings(Object raw) {
        List<String> result = new ArrayList<>();
        for (Object item : SimpleJson.asArray(raw)) {
            if (item != null) {
                result.add(String.valueOf(item));
            }
        }
        return result;
    }
}
