package intelligence;

import java.util.Set;

/**
 * 单组可比较表现：只描述实际记录，不做推断（未知 RIR/RPE 用 null）。
 */
public record SetOutcome(double weightKg, int reps, Double rir, Double rpe,
                         boolean completed, boolean failed, boolean pain, boolean warmup) {

    public SetOutcome {
        if (weightKg < 0) {
            throw new IllegalArgumentException("weightKg 不能小于 0");
        }
        if (reps < 0) {
            throw new IllegalArgumentException("reps 不能小于 0");
        }
    }

    public static SetOutcome completed(double weightKg, int reps, Double rir, Double rpe) {
        return new SetOutcome(weightKg, reps, rir, rpe, true, false, false, false);
    }

    public static SetOutcome completed(double weightKg, int reps) {
        return completed(weightKg, reps, null, null);
    }

    public static SetOutcome incomplete(double weightKg, int reps) {
        return new SetOutcome(weightKg, reps, null, null, false, false, false, false);
    }

    public static SetOutcome warmup(double weightKg, int reps) {
        return new SetOutcome(weightKg, reps, null, null, true, false, false, true);
    }

    /** 是否是可用于剂量/负重口径的已完成工作组（非热身、次数>0）。 */
    public boolean validWorkingSet() {
        return completed && !warmup && reps > 0;
    }

    /** 是否带努力程度信息。 */
    public boolean hasEffortSignal() {
        return rir != null || rpe != null;
    }

    /** 估计本组 e1RM；不可估计返回 null，并把原因写入 flags。 */
    public Double e1rmKg(Set<String> flags) {
        return E1rmCalculator.estimate(weightKg, reps, completed, warmup, rir, rpe, failed, flags);
    }

    public SetOutcome withFailed(boolean value) {
        return new SetOutcome(weightKg, reps, rir, rpe, completed, value, pain, warmup);
    }

    public SetOutcome withPain(boolean value) {
        return new SetOutcome(weightKg, reps, rir, rpe, completed, failed, value, warmup);
    }

    public SetOutcome withRir(Double value) {
        return new SetOutcome(weightKg, reps, value, rpe, completed, failed, pain, warmup);
    }
}
