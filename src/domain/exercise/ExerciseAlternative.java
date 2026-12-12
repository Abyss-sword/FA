package domain.exercise;

/** 替代动作候选（规则生成，非医学等价）；reason 记录肌群/器械/动作模式依据。 */
public record ExerciseAlternative(String exerciseId, String alternativeId, String reason) {

    public ExerciseAlternative {
        if (exerciseId == null || exerciseId.isBlank() || alternativeId == null
                || alternativeId.isBlank()) {
            throw new IllegalArgumentException("替代动作 ID 不能为空");
        }
        if (exerciseId.equals(alternativeId)) {
            throw new IllegalArgumentException("替代动作不能指向自身");
        }
        reason = reason == null ? "" : reason;
    }
}
