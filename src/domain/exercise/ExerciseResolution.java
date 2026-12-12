package domain.exercise;

import java.util.List;

/**
 * 一次动作名称解析结果。
 *
 * <p>约定：</p>
 * <ul>
 *   <li>{@code exerciseId} 非空且 {@code unknown=false} 才表示可直接挂接；</li>
 *   <li>{@code unknown=true} 时不得静默分配内置 ID；{@code customCandidateId} 是
 *       确定性自定义 ID，可交给调用方决定是否落库；</li>
 *   <li>LOW/MEDIUM 结果必须保留 reasons 与 candidates，供 UI 人工确认；</li>
 *   <li>未知/歧义不被描述成“精确匹配”。</li>
 * </ul>
 */
public record ExerciseResolution(String exerciseId, MatchConfidence confidence,
                                 List<String> reasons, String matchedAlias, boolean unknown,
                                 String customCandidateId, List<Candidate> candidates) {

    /** 模糊候选（用于 UI 手动确认；score 为名称相似度/包含度，不是生理等价）。 */
    public record Candidate(String exerciseId, String nameZh, double score, String reason) {

        public Candidate {
            if (exerciseId == null || exerciseId.isBlank()) {
                throw new IllegalArgumentException("候选 exerciseId 不能为空");
            }
            score = Math.max(0.0, Math.min(1.0, score));
        }
    }

    public ExerciseResolution {
        reasons = reasons == null ? List.of() : List.copyOf(reasons);
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        matchedAlias = matchedAlias == null || matchedAlias.isBlank() ? null : matchedAlias;
        customCandidateId = customCandidateId == null || customCandidateId.isBlank()
                ? null : customCandidateId;
        if (unknown) {
            exerciseId = null;
            confidence = MatchConfidence.LOW;
        } else if (exerciseId == null) {
            throw new IllegalArgumentException("非未知解析结果必须有 exerciseId");
        }
        confidence = confidence == null ? MatchConfidence.LOW : confidence;
    }

    /** 是否已挂接到确定动作（非未知）。 */
    public boolean matched() {
        return !unknown && exerciseId != null;
    }

    /** 是否需要人工确认（LOW/MEDIUM 或未知）。 */
    public boolean needsConfirmation() {
        return unknown || confidence != MatchConfidence.HIGH;
    }

    /** 已匹配的高置信结果。 */
    public static ExerciseResolution high(String exerciseId, String reason) {
        return new ExerciseResolution(exerciseId, MatchConfidence.HIGH, List.of(reason), null,
                false, null, List.of());
    }

    /** 未知结果：保留确定性自定义候选，不伪造内置 ID。 */
    public static ExerciseResolution unknown(String customCandidateId, List<String> reasons,
                                             List<Candidate> candidates) {
        return new ExerciseResolution(null, MatchConfidence.LOW, reasons, null, true,
                customCandidateId, candidates);
    }
}
