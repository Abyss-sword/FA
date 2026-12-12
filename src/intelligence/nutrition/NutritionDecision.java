package intelligence.nutrition;

/**
 * ALG-04 决策结果：是否采用新目标、保持当前目标、暂停或转介。
 *
 * <p>约定：只有 {@link #UPDATED} 与 {@link #INITIAL_ESTIMATE} 会采用新的数值目标；
 * 其余决策下若给出 targets，必须是用户原有目标（保持）或明确的安全限制维持水平。</p>
 */
public enum NutritionDecision {
    /** 通过门槛并用 TDEE 候选更新了目标（受单周调整上限约束）。 */
    UPDATED,
    /** 数据不足时给出冷启动初始估计（明确标注，可手改）。 */
    INITIAL_ESTIMATE,
    /** 数据不完整/波动异常，保持当前目标，不强制更新。 */
    KEPT_CURRENT,
    /** 用户声明的特殊情境（训练阶段/旅行/疾病/快速波动）导致暂停自动调整。 */
    PAUSED,
    /** 安全敏感（孕期/医疗/进食障碍/未成年减脂）不自动开处方，建议转专业人士。 */
    REFERRAL_RECOMMENDED,
    /** 完全无数据且无当前目标，不生成目标。 */
    INSUFFICIENT;

    /** 是否会产生新的数值目标。 */
    public boolean adoptsNewTargets() {
        return this == UPDATED || this == INITIAL_ESTIMATE;
    }
}
