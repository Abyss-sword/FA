package domain.exercise;

import model.MuscleGroup;

/**
 * 多对多肌群归属（EX-01）。
 *
 * <p>{@code attribution} 记录依据（目录肌群/区域细分/启发式规则版本），
 * 让“协同肌群”可被追溯为启发式而非生理测量。</p>
 */
public record MuscleAttribution(String exerciseId, MuscleGroup muscleGroup, MuscleRole role,
                                String attribution, int version) {

    public MuscleAttribution {
        if (exerciseId == null || exerciseId.isBlank()) {
            throw new IllegalArgumentException("exerciseId 不能为空");
        }
        if (muscleGroup == null) {
            throw new IllegalArgumentException("muscleGroup 不能为空");
        }
        role = role == null ? MuscleRole.PRIMARY : role;
        attribution = attribution == null ? "" : attribution.trim();
        if (version < 1) {
            throw new IllegalArgumentException("version 必须 >= 1");
        }
    }
}
