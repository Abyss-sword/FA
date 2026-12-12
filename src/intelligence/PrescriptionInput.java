package intelligence;

/**
 * 进阶处方输入（ALG-02）：组数/次数区间/目标重量/目标 RIR/步长/规则。
 *
 * <p>重量一律使用 kg（显示单位 lb 由 UI 转换，不影响引擎决策）。
 * targetLoadKg 可空：空时由历史最近一次工作组最大重量推断，并标记 LOAD_DERIVED_FROM_HISTORY。
 * targetRir 为目标 RIR 下界（实际 RIR ≥ 该值视为在目标区间内、未过度力竭）。
 * requireRir=true 时缺失 RIR 不允许自动加重，仅提示补充记录。
 */
public record PrescriptionInput(int sets, int repMin, int repMax, Double targetLoadKg, Double targetRir,
                                double loadStepKg, ProgressionRule rule, boolean requireRir,
                                double equipmentStepKg, String trackingType, String equipment) {

    public PrescriptionInput {
        if (sets < 1) {
            throw new IllegalArgumentException("sets 必须大于 0");
        }
        if (repMin < 1 || repMax < repMin) {
            throw new IllegalArgumentException("次数区间非法：repMin>=1 且 repMax>=repMin");
        }
        if (targetLoadKg != null && (!Double.isFinite(targetLoadKg) || targetLoadKg < 0)) {
            throw new IllegalArgumentException("targetLoadKg 必须是非负有限数");
        }
        if (targetRir != null && (!Double.isFinite(targetRir) || targetRir < 0 || targetRir > 10)) {
            throw new IllegalArgumentException("targetRir 必须在 0–10");
        }
        if (!Double.isFinite(loadStepKg) || loadStepKg < 0) {
            throw new IllegalArgumentException("loadStepKg 必须是非负有限数");
        }
        if (!Double.isFinite(equipmentStepKg) || equipmentStepKg < 0) {
            throw new IllegalArgumentException("equipmentStepKg 必须是非负有限数");
        }
        rule = rule == null ? ProgressionRule.DOUBLE_PROGRESSION : rule;
        trackingType = trackingType == null || trackingType.isBlank() ? null : trackingType.trim();
        equipment = equipment == null || equipment.isBlank() ? null : equipment.trim();
    }

    /** 兼容 9 参数构造（不显式指定追踪类型/器械，按历史锚定）。 */
    public PrescriptionInput(int sets, int repMin, int repMax, Double targetLoadKg, Double targetRir,
                             double loadStepKg, ProgressionRule rule, boolean requireRir,
                             double equipmentStepKg) {
        this(sets, repMin, repMax, targetLoadKg, targetRir, loadStepKg, rule, requireRir,
                equipmentStepKg, null, null);
    }

    /** 默认双重渐进处方（8–12 次、2.5kg 步长、有目标 RIR 时要求 RIR）。 */
    public static PrescriptionInput doubleProgression(int sets, int repMin, int repMax,
                                                      Double targetLoadKg, Double targetRir) {
        return new PrescriptionInput(sets, repMin, repMax, targetLoadKg, targetRir,
                AlgorithmVersion.DEFAULT_LOAD_STEP_KG, ProgressionRule.DOUBLE_PROGRESSION,
                targetRir != null, AlgorithmVersion.DEFAULT_LOAD_STEP_KG);
    }

    /** 实际生效的加重步长：器械步长优先，其次处方步长；都为 0 时返回 0（引擎会报 LOAD_STEP_MISSING）。 */
    public double effectiveStepKg() {
        if (equipmentStepKg > 0) {
            return equipmentStepKg;
        }
        return loadStepKg > 0 ? loadStepKg : 0.0;
    }
}
