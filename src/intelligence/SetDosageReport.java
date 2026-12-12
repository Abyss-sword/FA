package intelligence;

import model.MuscleGroup;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 增肌训练剂量（ALG-01）：直接组与间接组分开列，等效组仅作为可配置的启发式。
 *
 * <p>等效组 = direct + alpha × secondary（alpha 默认 0.5）；禁用等效组时 equivalentSets=directSets，
 * 并带 EQUIVALENT_DISABLED 标记。绝不把等效组当精确肌肉刺激。
 */
public record SetDosageReport(MetricWindow window, double alpha, boolean equivalentEnabled,
                              List<MuscleDosage> muscles, int workingSets, int warmupSets,
                              int incompleteSets, int missingRirSets, int unclassifiedSets,
                              DataCompleteness completeness, Set<String> qualityFlags) {

    public SetDosageReport {
        alpha = Math.max(0.0, alpha);
        muscles = muscles == null ? List.of() : List.copyOf(muscles);
        workingSets = Math.max(0, workingSets);
        warmupSets = Math.max(0, warmupSets);
        incompleteSets = Math.max(0, incompleteSets);
        missingRirSets = Math.max(0, missingRirSets);
        unclassifiedSets = Math.max(0, unclassifiedSets);
        completeness = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
        qualityFlags = qualityFlags == null || qualityFlags.isEmpty()
                ? Set.of() : Collections.unmodifiableSet(new java.util.TreeSet<>(qualityFlags));
    }

    /** 单个肌群剂量。 */
    public record MuscleDosage(MuscleGroup muscle, int directSets, int indirectSets, double equivalentSets) {
        public MuscleDosage {
            if (muscle == null) {
                throw new IllegalArgumentException("肌群不能为空");
            }
            directSets = Math.max(0, directSets);
            indirectSets = Math.max(0, indirectSets);
            if (!Double.isFinite(equivalentSets) || equivalentSets < 0) {
                equivalentSets = directSets;
            }
        }
    }

    /** 按肌群查找剂量；不存在返回 0 剂量（不是 null，便于 UI）。 */
    public MuscleDosage dosageOf(MuscleGroup muscle) {
        for (MuscleDosage dosage : muscles) {
            if (dosage.muscle() == muscle) {
                return dosage;
            }
        }
        return new MuscleDosage(muscle == null ? MuscleGroup.OTHERS : muscle, 0, 0, 0);
    }

    /** 全部肌群等效组之和（仅供汇总展示，不代表精确刺激）。 */
    public double totalEquivalentSets() {
        double total = 0;
        for (MuscleDosage dosage : muscles) {
            total += dosage.equivalentSets();
        }
        return total;
    }

    /** 肌群按枚举顺序的只读映射。 */
    public Map<MuscleGroup, MuscleDosage> byMuscle() {
        Map<MuscleGroup, MuscleDosage> map = new LinkedHashMap<>();
        for (MuscleDosage dosage : muscles) {
            map.put(dosage.muscle(), dosage);
        }
        return Collections.unmodifiableMap(map);
    }
}
