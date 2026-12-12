package intelligence.nutrition;

/**
 * 用户声明的特殊情境：出现任一标记时暂停自动调整并提示，而不是硬算。
 *
 * <p>这些标记由用户/上层应用声明，算法不自行推断（例如不能从训练记录推断旅行）。</p>
 */
public enum NutritionContextFlag {
    /** 处于特殊训练阶段（如备赛峰期、减量周），暂不调整营养目标。 */
    TRAINING_PHASE,
    /** 旅行中（饮食与体重记录条件变化）。 */
    TRAVEL,
    /** 疾病或身体不适。 */
    ILLNESS,
    /** 用户已声明近期体重快速波动（水分/糖原/疾病等）。 */
    RAPID_WEIGHT_FLUCTUATION;

    /** 对应的质量标记/提示码。 */
    public String warningCode() {
        return "CONTEXT_PAUSED_" + name();
    }
}
