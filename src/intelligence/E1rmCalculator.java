package intelligence;

import java.util.HashSet;
import java.util.Set;

/**
 * e1RM 估计（ALG-01）：Epley = w × (1 + r/30)，只在明确口径内估计。
 *
 * <p>规则：
 * <ul>
 *   <li>单次实际成功重量直接作为实测值，不用 Epley 放大；</li>
 *   <li>只对约 2–10 次、已完成、非热身、非失败的可比负重组估计；</li>
 *   <li>高次数或缺少 RIR/RPE 时不做估计/标低可信，不把未知努力程度当接近力竭。</li>
 * </ul>
 */
public final class E1rmCalculator {

    private E1rmCalculator() {
    }

    /** Epley 公式（不做舍入，保留原始精度给上层统一舍入）。 */
    public static double epley(double weightKg, int reps) {
        return weightKg * (1.0 + reps / 30.0);
    }

    /**
     * 估计单组的 e1RM。
     *
     * @param flags 质量标记收集器（调用方传入可变集合；可为 null）
     * @return 可估计时返回 kg；不可估计返回 null（绝不返回 0）
     */
    public static Double estimate(double weightKg, int reps, boolean completed, boolean warmup,
                                  Double rir, Double rpe, boolean failed, Set<String> flags) {
        Set<String> sink = flags == null ? new HashSet<>() : flags;
        if (!completed) {
            sink.add(QualityFlags.INCOMPLETE_SET_EXCLUDED);
            return null;
        }
        if (warmup) {
            sink.add(QualityFlags.WARMUP_EXCLUDED);
            return null;
        }
        if (!(weightKg > 0)) {
            sink.add(QualityFlags.UNKNOWN_WEIGHT);
            return null;
        }
        if (failed) {
            sink.add(QualityFlags.FAILED_SET);
            return null;
        }
        if (reps <= 0) {
            sink.add(QualityFlags.INVALID_REPS);
            return null;
        }
        if (reps > AlgorithmVersion.E1RM_MAX_REPS) {
            sink.add(QualityFlags.HIGH_REP_RPE_MISSING);
            return null;
        }
        if (reps == AlgorithmVersion.E1RM_MEASURED_REPS) {
            sink.add(QualityFlags.SINGLE_MEASURED);
            return weightKg;
        }
        if (rir == null && rpe == null) {
            sink.add(QualityFlags.RIR_MISSING);
        }
        return epley(weightKg, reps);
    }
}
